package com.tomato.dispatch.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.dispatch.auth.AuthPrincipal;
import com.tomato.dispatch.common.AppException;
import com.tomato.dispatch.config.TomatoProperties;
import com.tomato.dispatch.order.OrderEntity;
import com.tomato.dispatch.order.OrderRepository;
import com.tomato.dispatch.order.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class AiSupportService {

    private static final Logger log = LoggerFactory.getLogger(AiSupportService.class);
    private static final Pattern ORDER_ID_PATTERN = Pattern.compile("(ord_[a-zA-Z0-9]+)");

    private final SupportTools tools;
    private final OrderRepository orderRepository;
    private final OrderService orderService;
    private final TomatoProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public AiSupportService(SupportTools tools,
                            OrderRepository orderRepository,
                            OrderService orderService,
                            TomatoProperties properties,
                            ObjectMapper objectMapper) {
        this.tools = tools;
        this.orderRepository = orderRepository;
        this.orderService = orderService;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> ask(String requestedOrderId, String question, AuthPrincipal principal) {
        String orderId = requestedOrderId;
        if ((orderId == null || orderId.isBlank()) && question != null) {
            Matcher m = ORDER_ID_PATTERN.matcher(question);
            if (m.find()) {
                orderId = m.group(1);
            }
        }
        if (orderId == null || orderId.isBlank()) {
            throw AppException.badRequest("MISSING_ORDER_ID", "Please provide order_id or include the order ID (e.g., ord_...) in your question");
        }

        final String resolvedOrderId = orderId;
        OrderEntity order = orderRepository.findById(resolvedOrderId)
                .orElseThrow(() -> AppException.notFound("ORDER_NOT_FOUND", "Order not found: " + resolvedOrderId));
        orderService.assertCanViewOrder(order, principal);

        // Always gather ground-truth data through real tool calls — never invent a status
        List<SupportTools.ToolCallResult> toolCalls = new ArrayList<>();
        SupportTools.ToolCallResult statusTool = tools.getOrderStatus(orderId);
        SupportTools.ToolCallResult riderTool = tools.getRiderAndEta(orderId);
        SupportTools.ToolCallResult dispatchTool = tools.getDispatchState(orderId);
        SupportTools.ToolCallResult delayTool = tools.classifyDelayReason(orderId);
        SupportTools.ToolCallResult timelineTool = tools.getOrderTimeline(orderId);

        toolCalls.add(statusTool);
        toolCalls.add(riderTool);
        toolCalls.add(dispatchTool);
        toolCalls.add(delayTool);
        toolCalls.add(timelineTool);

        String mode = "deterministic_tools";
        String answer;

        String apiKey = properties.getAi().getApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            String llmAnswer = tryGenerateGroundedLlmAnswer(question, toolCalls, apiKey);
            if (llmAnswer != null) {
                answer = llmAnswer;
                mode = "llm_grounded_tools";
            } else {
                answer = buildDeterministicAnswer(question, statusTool, riderTool, dispatchTool, delayTool);
            }
        } else {
            answer = buildDeterministicAnswer(question, statusTool, riderTool, dispatchTool, delayTool);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("order_id", orderId);
        response.put("status", statusTool.result().get("status"));
        response.put("delay_reason", delayTool.result().get("reason_code"));
        response.put("answer", answer);
        response.put("mode", mode);
        response.put("tool_calls", toolCalls.stream().map(tc -> Map.of(
                "tool", tc.tool(),
                "arguments", tc.arguments(),
                "result", tc.result()
        )).toList());
        return response;
    }

    private String buildDeterministicAnswer(String question,
                                            SupportTools.ToolCallResult statusTool,
                                            SupportTools.ToolCallResult riderTool,
                                            SupportTools.ToolCallResult dispatchTool,
                                            SupportTools.ToolCallResult delayTool) {
        String q = question != null ? question.toLowerCase() : "";
        boolean asksWhyLate = q.contains("late") || q.contains("delay") || q.contains("slow") || q.contains("why");

        String orderId = String.valueOf(statusTool.result().get("order_id"));
        String status = String.valueOf(statusTool.result().get("status"));
        String paymentStatus = String.valueOf(statusTool.result().get("payment_status"));
        String delayCode = String.valueOf(delayTool.result().get("reason_code"));
        String delaySummary = String.valueOf(delayTool.result().get("summary"));

        StringBuilder sb = new StringBuilder();
        sb.append("Order ").append(orderId).append(" is currently ").append(status);
        sb.append(" (payment: ").append(paymentStatus).append("). ");

        boolean riderAssigned = Boolean.TRUE.equals(riderTool.result().get("rider_assigned"));
        if (riderAssigned) {
            sb.append("Assigned rider: ").append(riderTool.result().get("rider_id"));
            Object online = riderTool.result().get("rider_online");
            if (Boolean.FALSE.equals(online)) {
                sb.append(" (currently offline)");
            } else {
                sb.append(" (online)");
            }
            Object etaMinutes = riderTool.result().get("eta_minutes");
            Object etaSeconds = riderTool.result().get("eta_seconds");
            if (etaMinutes != null && !"DELIVERED".equals(status) && !"CANCELLED".equals(status)) {
                sb.append(", estimated arrival in ~").append(etaMinutes).append(" min (").append(etaSeconds).append("s)");
            }
            sb.append(". ");
        } else if ("READY".equals(status)) {
            sb.append("No rider is assigned yet (pending offers: ")
                    .append(dispatchTool.result().get("pending_offers"))
                    .append(", expired: ")
                    .append(dispatchTool.result().get("expired_offers"))
                    .append("). ");
        }

        if (asksWhyLate || !"ON_TIME".equals(delayCode)) {
            sb.append("Delay classification: ").append(delayCode).append(" — ").append(delaySummary);
        }

        return sb.toString().trim();
    }

    private String tryGenerateGroundedLlmAnswer(String question,
                                                List<SupportTools.ToolCallResult> toolCalls,
                                                String apiKey) {
        try {
            String toolContext = objectMapper.writeValueAsString(toolCalls);
            Map<String, Object> body = Map.of(
                    "model", properties.getAi().getModel(),
                    "temperature", 0.0,
                    "messages", List.of(
                            Map.of("role", "system", "content",
                                    "You are Tomato Dispatch support. Answer strictly using the provided verified tool call outputs. Never invent statuses, ETAs, rider names, or delay reasons. Be concise and factual."),
                            Map.of("role", "user", "content",
                                    "Question: " + question + "\nVerified tool outputs JSON:\n" + toolContext)
                    )
            );
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(properties.getAi().getApiUrl()))
                    .timeout(Duration.ofSeconds(12))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                JsonNode root = objectMapper.readTree(response.body());
                String text = root.path("choices").path(0).path("message").path("content").asText(null);
                if (text != null && !text.isBlank()) {
                    return text.trim();
                }
            } else {
                log.warn("AI provider returned HTTP {}; falling back to deterministic grounded answer", response.statusCode());
            }
        } catch (Exception ex) {
            log.warn("AI provider call failed ({}); falling back to deterministic grounded answer", ex.getMessage());
        }
        return null;
    }
}
