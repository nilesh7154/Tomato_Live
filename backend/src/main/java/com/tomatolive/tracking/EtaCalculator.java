package com.tomatolive.tracking;

import com.tomatolive.common.util.GeoUtils;
import com.tomatolive.config.TrackingProperties;
import com.tomatolive.location.RiderLocationSnapshot;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.restaurant.Restaurant;
import org.springframework.stereotype.Service;

@Service
public class EtaCalculator {

    public record EtaResult(Integer etaMinutes, boolean isEstimate, double remainingKm) {
    }

    private final TrackingProperties trackingProperties;

    public EtaCalculator(TrackingProperties trackingProperties) {
        this.trackingProperties = trackingProperties;
    }

    public EtaResult calculate(Order order, Restaurant restaurant, RiderLocationSnapshot riderLocation) {
        OrderStatus status = order.getStatus();
        if (status == OrderStatus.DELIVERED) {
            return new EtaResult(0, false, 0.0);
        }
        if (status == OrderStatus.CANCELLED) {
            return new EtaResult(null, false, 0.0);
        }

        double speedKmph = trackingProperties.averageSpeedKmph();
        if (status == OrderStatus.PICKED_UP) {
            double remainingKm = (riderLocation != null)
                    ? GeoUtils.haversineKm(riderLocation.lat(), riderLocation.lng(), order.getDeliveryLat(), order.getDeliveryLng())
                    : GeoUtils.haversineKm(restaurant.getLat(), restaurant.getLng(), order.getDeliveryLat(), order.getDeliveryLng());
            int travelMinutes = (int) Math.ceil((remainingKm / speedKmph) * 60.0);
            int totalMinutes = Math.max(1, travelMinutes + trackingProperties.deliveryBufferMinutes());
            return new EtaResult(totalMinutes, true, roundTwoDecimals(remainingKm));
        }

        // Before pickup: rider -> restaurant (when available) + restaurant -> customer + configurable pickup/prep delays
        double restaurantToCustomerKm = GeoUtils.haversineKm(
                restaurant.getLat(), restaurant.getLng(), order.getDeliveryLat(), order.getDeliveryLng());
        double riderToRestaurantKm = 0.0;
        if (riderLocation != null) {
            riderToRestaurantKm = GeoUtils.haversineKm(
                    riderLocation.lat(), riderLocation.lng(), restaurant.getLat(), restaurant.getLng());
        }

        double totalKm = riderToRestaurantKm + restaurantToCustomerKm;
        int travelMinutes = (int) Math.ceil((totalKm / speedKmph) * 60.0);
        int delayMinutes = trackingProperties.pickupDelayMinutes() + trackingProperties.deliveryBufferMinutes();
        if (status == OrderStatus.PLACED || status == OrderStatus.ACCEPTED) {
            delayMinutes += trackingProperties.prepDelayMinutes();
        }
        int totalMinutes = Math.max(1, travelMinutes + delayMinutes);
        return new EtaResult(totalMinutes, true, roundTwoDecimals(totalKm));
    }

    private double roundTwoDecimals(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
