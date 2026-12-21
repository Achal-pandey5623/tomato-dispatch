package com.tomato.dispatch.location;

import com.tomato.dispatch.auth.AuthPrincipal;
import com.tomato.dispatch.auth.Role;
import com.tomato.dispatch.common.AppException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Riders", description = "Rider location ingestion and active offer management")
public class RiderLocationController {

    private final RiderLocationService locationService;

    public RiderLocationController(RiderLocationService locationService) {
        this.locationService = locationService;
    }

    public record LocationPingRequest(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng,
            Instant timestamp
    ) {}

    @PostMapping("/{id}/location")
    @Operation(summary = "Ingest rider GPS ping (every ~5s)")
    public Map<String, Object> updateLocation(@PathVariable("id") String riderId,
                                              @Valid @RequestBody LocationPingRequest req,
                                              @AuthenticationPrincipal AuthPrincipal principal) {
        if (!principal.isAdmin() && !(principal.role() == Role.RIDER && principal.actorId().equals(riderId))) {
            throw AppException.forbidden("FORBIDDEN", "Only this rider or an admin may update location");
        }
        RiderLocationStore.RiderLocation saved = locationService.ingestLocation(riderId, req.lat(), req.lng(), req.timestamp());
        return Map.of(
                "rider_id", saved.riderId(),
                "lat", saved.lat(),
                "lng", saved.lng(),
                "online", true,
                "updated_at", saved.updatedAt()
        );
    }
}
