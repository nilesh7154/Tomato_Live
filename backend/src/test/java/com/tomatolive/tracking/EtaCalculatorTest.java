package com.tomatolive.tracking;

import com.tomatolive.config.TrackingProperties;
import com.tomatolive.location.RiderLocationSnapshot;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.restaurant.Restaurant;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EtaCalculatorTest {
    @Test
    void approachingCustomerReducesRemainingTravelAndTerminalStatesStopEstimation() {
        var calculator = new EtaCalculator(new TrackingProperties(0, 0, 25, 4, 8, 2));
        var order = mock(Order.class);
        var restaurant = mock(Restaurant.class);
        when(order.getStatus()).thenReturn(OrderStatus.PICKED_UP);
        when(order.getDeliveryLat()).thenReturn(19.0);
        when(order.getDeliveryLng()).thenReturn(72.0);
        UUID rider = UUID.randomUUID();
        var far = new RiderLocationSnapshot(rider, 19.1, 72, Instant.EPOCH, null, true);
        var close = new RiderLocationSnapshot(rider, 19.01, 72, Instant.EPOCH.plusSeconds(60), null, true);
        assertEquals(29, calculator.calculate(order, restaurant, far).etaMinutes());
        assertEquals(5, calculator.calculate(order, restaurant, close).etaMinutes());
        when(order.getStatus()).thenReturn(OrderStatus.DELIVERED);
        assertEquals(0, calculator.calculate(order, restaurant, close).etaMinutes());
        when(order.getStatus()).thenReturn(OrderStatus.CANCELLED);
        assertNull(calculator.calculate(order, restaurant, close).etaMinutes());
    }
}
