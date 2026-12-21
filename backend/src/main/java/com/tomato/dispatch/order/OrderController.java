package com.tomato.dispatch.order;

import com.tomato.dispatch.auth.AuthPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders", description = "Order creation, state transitions, and lookup")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @Operation(summary = "Place a new order (idempotent via Idempotency-Key header)")
    public ResponseEntity<OrderDtos.OrderResponse> createOrder(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody OrderDtos.CreateOrderRequest req,
            @AuthenticationPrincipal AuthPrincipal principal) {
        OrderService.CreateOrderResult result = orderService.createOrder(principal, idempotencyKey, req);
        return ResponseEntity.status(result.httpStatus()).body(result.body());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get order details including status, total, rider location, and ETA")
    public OrderDtos.OrderResponse getOrder(
            @PathVariable("id") String orderId,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return orderService.getOrder(orderId, principal);
    }

    @PostMapping("/{id}/status")
    @Operation(summary = "Transition order status according to the order state machine")
    public OrderDtos.OrderResponse updateStatus(
            @PathVariable("id") String orderId,
            @Valid @RequestBody OrderDtos.UpdateOrderStatusRequest req,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return orderService.transitionStatus(orderId, req, principal);
    }
}
