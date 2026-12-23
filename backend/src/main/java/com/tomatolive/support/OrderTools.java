package com.tomatolive.support;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.order.*;
import com.tomatolive.security.*;
import com.tomatolive.tracking.*;
import org.springframework.ai.tool.annotation.Tool;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

// One instance per question. The model cannot choose a customer or order ID.
public final class OrderTools {
    private final AuthenticatedUser caller;
    private final UUID id;
    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final TrackingService tracking;
    final Set<String> calls = ConcurrentHashMap.newKeySet();

    OrderTools(AuthenticatedUser caller, UUID id, OrderRepository orders,
               OrderStatusHistoryRepository history, TrackingService tracking) {
        this.caller = caller;
        this.id = id;
        this.orders = orders;
        this.history = history;
        this.tracking = tracking;
    }

    Order authorize() {
        Order order = orders.findById(id).orElseThrow(() ->
                new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));
        SecurityUtils.requireCustomerAccess(caller, order.getCustomerId());
        return order;
    }

    private TrackingEventPayload read(String name) {
        authorize();
        calls.add(name);
        return tracking.buildSnapshotForOrder(id);
    }

    @Tool(description = "Current order and dispatch status", returnDirect = true)
    public String getOrderStatus() {
        var s = read("getOrderStatus");
        return s.status() + " / " + s.dispatchStatus();
    }

    @Tool(description = "Chronological order milestones", returnDirect = true)
    public String getOrderTimeline() {
        authorize();
        calls.add("getOrderTimeline");
        return history.findByOrderIdOrderByChangedAtAsc(id).stream()
                .map(h -> h.getToStatus() + " at " + h.getChangedAt()).toList().toString();
    }

    @Tool(description = "Where is the delivery rider?", returnDirect = true)
    public String getRiderLocation() {
        return location(read("getRiderLocation"));
    }

    @Tool(description = "Estimated minutes until delivery", returnDirect = true)
    public String getEstimatedDeliveryTime() {
        return eta(read("getEstimatedDeliveryTime"));
    }

    @Tool(description = "Explain delay using the last verified stage", returnDirect = true)
    public String classifyDelayReason() {
        return reason(read("classifyDelayReason"));
    }

    static String location(TrackingEventPayload s) {
        if (s.status().isTerminal()) return "Tracking ended.";
        return "LIVE".equals(s.locationStatus()) ? "Rider at " + s.lat() + ", " + s.lng() + "."
                : "Rider location is " + s.locationStatus() + ".";
    }

    static String eta(TrackingEventPayload s) {
        return s.status().isTerminal() || s.etaMinutes() == null ? "No active ETA."
                : "Estimated delivery in " + s.etaMinutes() + " min.";
    }

    static String reason(TrackingEventPayload s) {
        return switch (s.status()) {
            case PLACED -> "Awaiting restaurant acceptance";
            case ACCEPTED -> "Restaurant has not marked the order ready";
            case READY -> s.riderId() == null ? "Waiting for rider assignment" : "Awaiting pickup";
            case PICKED_UP -> s.locationStale() ? "No fresh rider position" : "In transit";
            case CANCELLED, DELIVERED -> "Order closed";
        };
    }
}
