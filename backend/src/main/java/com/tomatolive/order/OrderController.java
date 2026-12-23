package com.tomatolive.order;

import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders", description = "Order creation with idempotency, state machine transitions, and retrieval")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @Operation(summary = "Create a new order (supports Idempotency-Key header)")
    public ResponseEntity<OrderResponse> createOrder(
            @Parameter(description = "Client-supplied idempotency key scoped to the authenticated customer")
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request
    ) {
        AuthenticatedUser currentUser = SecurityUtils.requireCurrentUser();
        OrderService.CreateOrderResult result = orderService.createOrder(currentUser, idempotencyKey, request);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(result.order());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get order details and status history")
    public ResponseEntity<OrderResponse> getOrder(@PathVariable UUID id) {
        AuthenticatedUser currentUser = SecurityUtils.requireCurrentUser();
        return ResponseEntity.ok(orderService.getOrder(currentUser, id));
    }

    @PostMapping("/{id}/status")
    @Operation(summary = "Transition order status along the validated lifecycle")
    public ResponseEntity<OrderResponse> updateStatus(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateOrderStatusRequest request
    ) {
        AuthenticatedUser currentUser = SecurityUtils.requireCurrentUser();
        return ResponseEntity.ok(orderService.updateStatus(currentUser, id, request));
    }
}
