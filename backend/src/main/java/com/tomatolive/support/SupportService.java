package com.tomatolive.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.order.*;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.tracking.TrackingService;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class SupportService {
    public record Answer(@JsonProperty("order_id") UUID orderId, String answer,
                         @JsonProperty("used_llm") boolean usedLlm,
                         @JsonProperty("tools_invoked") Set<String> tools) {}

    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final TrackingService tracking;
    private final JdbcTemplate db;
    private final ChatClient client;

    SupportService(OrderRepository orders, OrderStatusHistoryRepository history, TrackingService tracking,
                   JdbcTemplate db, ObjectProvider<ChatClient.Builder> builders,
                   @Value("${spring.ai.openai.api-key:}") String key) {
        this.orders = orders;
        this.history = history;
        this.tracking = tracking;
        this.db = db;
        var builder = key.isBlank() || key.equals("not-configured") ? null : builders.getIfAvailable();
        this.client = builder == null ? null : builder.build();
    }

    Answer ask(AuthenticatedUser user, SupportController.Question request) {
        long start = System.nanoTime();
        UUID id = request.orderId();
        var tools = new OrderTools(user, id, orders, history, tracking);
        var customer = tools.authorize().getCustomerId();
        boolean used = false;
        if (client != null) {
            try {
                client.prompt().system("Call one tool most relevant to the order question. Never supply order facts yourself.")
                        .user(request.question()).tools(tools).call().content();
                used = !tools.calls.isEmpty();
            } catch (RuntimeException unavailable) {
                // Recheck access below even after a failed tool invocation.
                used = false;
            }
        }
        tools.authorize();
        var snapshot = tracking.buildSnapshotForOrder(id);
        String reason = OrderTools.reason(snapshot);
        String answer = "Order " + snapshot.status() + ". " + reason + ". "
                + OrderTools.location(snapshot) + " " + OrderTools.eta(snapshot);
        if (tools.calls.contains("getOrderTimeline") ||
                request.question().toLowerCase(Locale.ROOT).matches(".*(history|timeline|when was).*")) {
            answer += " Timeline " + tools.getOrderTimeline();
        }
        if (tools.calls.contains("getOrderStatus")) answer += " Dispatch " + snapshot.dispatchStatus() + ".";
        db.update("""
                insert into support_logs(id,order_id,customer_id,question,answer,used_llm,delay_reason,tools_invoked,latency_ms)
                values (?,?,?,?,?,?,?,?,?)
                """, UUID.randomUUID(), id, customer, request.question(), answer, used, reason,
                String.join(",", tools.calls), (System.nanoTime() - start) / 1_000_000);
        return new Answer(id, answer, used, Set.copyOf(tools.calls));
    }
}
