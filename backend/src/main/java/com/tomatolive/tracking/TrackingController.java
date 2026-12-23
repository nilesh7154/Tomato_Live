package com.tomatolive.tracking;

import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Order Tracking", description = "Real-time Server-Sent Events (SSE) order tracking and Haversine ETA")
public class TrackingController {

    private final TrackingService trackingService;

    public TrackingController(TrackingService trackingService) {
        this.trackingService = trackingService;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(
            summary = "Stream live order tracking updates via SSE",
            description = "Emits an initial 'tracking' snapshot, live rider coordinates, status changes, Haversine ETA estimates, and periodic 'heartbeat' events."
    )
    public SseEmitter trackOrder(
            @PathVariable UUID id,
            @Parameter(description = "Optional SSE Last-Event-ID for reconnection")
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId
    ) {
        AuthenticatedUser currentUser = SecurityUtils.requireCurrentUser();
        return trackingService.subscribe(currentUser, id, lastEventId);
    }
}
