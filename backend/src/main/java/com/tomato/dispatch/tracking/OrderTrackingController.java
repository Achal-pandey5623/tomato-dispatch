package com.tomato.dispatch.tracking;

import com.tomato.dispatch.auth.AuthPrincipal;
import com.tomato.dispatch.order.OrderDtos;
import com.tomato.dispatch.order.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Tracking", description = "Live order tracking stream (SSE) with rider location and ETA updates")
public class OrderTrackingController {

    private final OrderService orderService;
    private final RealtimeBroker realtimeBroker;

    public OrderTrackingController(OrderService orderService, RealtimeBroker realtimeBroker) {
        this.orderService = orderService;
        this.realtimeBroker = realtimeBroker;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Subscribe to live SSE stream for order status, rider location, and ETA")
    public SseEmitter trackOrder(@PathVariable("id") String orderId,
                                 @AuthenticationPrincipal AuthPrincipal principal) {
        OrderDtos.OrderResponse snapshot = orderService.getOrder(orderId, principal);
        return realtimeBroker.subscribe(orderId, snapshot);
    }
}
