package com.tomatolive.support;

import com.sun.net.httpserver.HttpServer;
import com.tomatolive.auth.UserRole;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.dispatch.DispatchStatus;
import com.tomatolive.order.*;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.tracking.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderToolsTest {
    private final UUID customer = UUID.randomUUID(), id = UUID.randomUUID();
    private final AuthenticatedUser caller = new AuthenticatedUser(UUID.randomUUID(), customer,
            "owner@example.org", "", UserRole.CUSTOMER, true);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final OrderStatusHistoryRepository history = mock(OrderStatusHistoryRepository.class);
    private final TrackingService tracking = mock(TrackingService.class);

    @Test
    void everyToolRefusesAnUnrelatedCustomer() {
        Order order = mock(Order.class);
        when(order.getCustomerId()).thenReturn(UUID.randomUUID());
        when(orders.findById(id)).thenReturn(Optional.of(order));
        var tools = new OrderTools(caller, id, orders, history, tracking);
        assertThrows(ForbiddenException.class, tools::getOrderStatus);
        assertThrows(ForbiddenException.class, tools::getOrderTimeline);
        assertThrows(ForbiddenException.class, tools::getRiderLocation);
        assertThrows(ForbiddenException.class, tools::getEstimatedDeliveryTime);
        assertThrows(ForbiddenException.class, tools::classifyDelayReason);
        verifyNoInteractions(history, tracking);
    }

    @Test
    @SuppressWarnings("unchecked")
    void springAiExecutesRequestedToolButNeverEchoesProviderClaims() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String input = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] response = """
                    {"id":"test","object":"chat.completion","created":12345,"model":"test",
                    "choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant",
                    "content":"DELIVERED","tool_calls":[{"id":"call_a","type":"function",
                    "function":{"name":"getOrderStatus","arguments":"{}"}}]}}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(input.contains("getOrderStatus") ? 200 : 400, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            var api = OpenAiApi.builder().baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                    .apiKey("test").build();
            ObjectProvider<ChatClient.Builder> builders = mock(ObjectProvider.class);
            when(builders.getIfAvailable()).thenReturn(ChatClient.builder(OpenAiChatModel.builder().openAiApi(api).build()));
            var service = new SupportService(orders, history, tracking, mock(JdbcTemplate.class), builders, "test");
            Order order = mock(Order.class);
            when(order.getCustomerId()).thenReturn(customer);
            when(orders.findById(id)).thenReturn(Optional.of(order));
            when(tracking.buildSnapshotForOrder(id)).thenReturn(new TrackingEventPayload(id, OrderStatus.READY,
                    DispatchStatus.SEARCHING, null, null, null, 12, true, false, "UNASSIGNED", Instant.now()));
            var result = service.ask(caller, new SupportController.Question(id, "Status?"));
            assertTrue(result.usedLlm());
            assertEquals(Set.of("getOrderStatus"), result.tools());
            assertTrue(result.answer().contains("READY"));
            assertFalse(result.answer().contains("DELIVERED"));
        } finally {
            server.stop(0);
        }
    }
}
