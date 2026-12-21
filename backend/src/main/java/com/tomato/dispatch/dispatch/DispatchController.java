package com.tomato.dispatch.dispatch;

import com.tomato.dispatch.auth.AuthPrincipal;
import com.tomato.dispatch.auth.Role;
import com.tomato.dispatch.common.AppException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Riders", description = "Rider location ingestion and active offer management")
public class DispatchController {

    private final DispatchService dispatchService;

    public DispatchController(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @GetMapping("/{id}/offers")
    @Operation(summary = "List active pending dispatch offers for a rider")
    public Map<String, Object> getOffers(@PathVariable("id") String riderId,
                                         @AuthenticationPrincipal AuthPrincipal principal) {
        if (!principal.isAdmin() && !(principal.role() == Role.RIDER && principal.actorId().equals(riderId))) {
            throw AppException.forbidden("FORBIDDEN", "Only this rider or an admin can view these offers");
        }
        List<Map<String, Object>> offers = dispatchService.getActiveOffersForRider(riderId);
        return Map.of("offers", offers);
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @Operation(summary = "Atomically accept a dispatch offer (enforces single rider per order & rider capacity)")
    public Map<String, Object> acceptOffer(@PathVariable("id") String riderId,
                                           @PathVariable("offerId") String offerId,
                                           @AuthenticationPrincipal AuthPrincipal principal) {
        return dispatchService.acceptOffer(riderId, offerId, principal);
    }

    @PostMapping("/{id}/offers/{offerId}/decline")
    @Operation(summary = "Decline a pending dispatch offer and immediately trigger re-dispatch")
    public Map<String, Object> declineOffer(@PathVariable("id") String riderId,
                                            @PathVariable("offerId") String offerId,
                                            @AuthenticationPrincipal AuthPrincipal principal) {
        return dispatchService.declineOffer(riderId, offerId, principal);
    }
}
