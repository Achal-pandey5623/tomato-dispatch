package com.tomato.dispatch.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.dispatch.common.AppException;
import com.tomato.dispatch.order.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;

@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments", description = "Signed payment webhook verification and idempotent processing")
public class PaymentWebhookController {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookController.class);

    private final PaymentSignatureVerifier signatureVerifier;
    private final PaymentWebhookEventRepository eventRepository;
    private final OrderService orderService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public PaymentWebhookController(PaymentSignatureVerifier signatureVerifier,
                                    PaymentWebhookEventRepository eventRepository,
                                    OrderService orderService,
                                    ObjectMapper objectMapper,
                                    Clock clock) {
        this.signatureVerifier = signatureVerifier;
        this.eventRepository = eventRepository;
        this.orderService = orderService;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @PostMapping("/webhook")
    @Transactional
    @Operation(summary = "Receive signed payment webhook (HMAC-SHA256 via X-Signature header)")
    public Map<String, Object> handleWebhook(
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestBody byte[] rawBody) {

        signatureVerifier.verify(signature, rawBody);

        String rawText = new String(rawBody, StandardCharsets.UTF_8);
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (Exception ex) {
            throw AppException.badRequest("INVALID_JSON", "Malformed JSON webhook body");
        }

        String eventId = root.path("id").asText(null);
        String eventType = root.path("type").asText(null);
        JsonNode data = root.path("data");
        String orderId = data.path("order_id").asText(null);
        BigDecimal amount = data.hasNonNull("amount") ? data.path("amount").decimalValue() : null;

        if (eventId == null || eventId.isBlank() || eventType == null || eventType.isBlank()) {
            throw AppException.badRequest("INVALID_WEBHOOK_EVENT", "Webhook event must include non-empty id and type");
        }

        if (eventRepository.existsById(eventId)) {
            return Map.of("status", "already_processed", "event_id", eventId, "order_id", orderId != null ? orderId : "");
        }

        try {
            eventRepository.saveAndFlush(new PaymentWebhookEvent(
                    eventId,
                    eventType,
                    orderId,
                    amount,
                    rawText,
                    clock.instant()
            ));
        } catch (DataIntegrityViolationException dup) {
            return Map.of("status", "already_processed", "event_id", eventId, "order_id", orderId != null ? orderId : "");
        }

        if ("payment.succeeded".equals(eventType)) {
            if (orderId == null || orderId.isBlank()) {
                throw AppException.badRequest("MISSING_ORDER_ID", "data.order_id is required for payment.succeeded");
            }
            boolean updated = orderService.markPaymentSucceeded(orderId, amount);
            log.info("Processed payment.succeeded webhook event {} for order {} (updated={})", eventId, orderId, updated);
            return Map.of("status", updated ? "processed" : "already_paid", "event_id", eventId, "order_id", orderId);
        }

        return Map.of("status", "ignored", "event_id", eventId, "type", eventType);
    }
}
