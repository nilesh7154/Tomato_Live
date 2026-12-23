package com.tomatolive.location;

import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Rider Location", description = "Real-time rider GPS ingestion backed by Redis GEO")
public class RiderLocationController {

    private final RiderLocationService locationService;

    public RiderLocationController(RiderLocationService locationService) {
        this.locationService = locationService;
    }

    @PostMapping("/{id}/location")
    @Operation(summary = "Ingest rider GPS coordinates (every 5s)")
    public ResponseEntity<RiderLocationResponse> updateLocation(
            @PathVariable UUID id,
            @Valid @RequestBody RiderLocationRequest request
    ) {
        AuthenticatedUser currentUser = SecurityUtils.requireCurrentUser();
        SecurityUtils.requireRiderAccess(currentUser, id);
        return ResponseEntity.ok(locationService.ingestLocation(id, request));
    }
}
