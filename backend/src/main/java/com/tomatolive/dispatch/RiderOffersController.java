package com.tomatolive.dispatch;

import com.tomatolive.dispatch.service.OfferAcceptanceService;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Rider Dispatch Offers", description = "Polling and atomic acceptance of delivery dispatch offers")
public class RiderOffersController {

    private final OfferAcceptanceService acceptanceService;

    public RiderOffersController(OfferAcceptanceService acceptanceService) {
        this.acceptanceService = acceptanceService;
    }

    @GetMapping("/{id}/offers")
    @Operation(summary = "List active pending offers for the authenticated rider")
    public ResponseEntity<RiderOffersResponse> getOffers(@PathVariable UUID id) {
        AuthenticatedUser currentUser = SecurityUtils.requireCurrentUser();
        return ResponseEntity.ok(acceptanceService.getPendingOffers(currentUser, id));
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @Operation(summary = "Atomically accept a dispatch offer (no request body required)")
    public ResponseEntity<OfferAcceptedResponse> acceptOffer(
            @PathVariable UUID id,
            @PathVariable UUID offerId
    ) {
        AuthenticatedUser currentUser = SecurityUtils.requireCurrentUser();
        return ResponseEntity.ok(acceptanceService.acceptOffer(currentUser, id, offerId));
    }
}
