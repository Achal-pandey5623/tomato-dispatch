package com.tomato.dispatch.actor;

import com.tomato.dispatch.auth.JwtService;
import com.tomato.dispatch.auth.Role;
import com.tomato.dispatch.common.AppException;
import com.tomato.dispatch.common.IdGenerator;
import com.tomato.dispatch.config.TomatoProperties;
import com.tomato.dispatch.location.RiderLocationStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/eval")
@Tag(name = "Eval Hooks", description = "Feature-flagged test harness endpoints enabled via EVAL_HOOKS_ENABLED=true")
public class EvalActorsController {

    private final TomatoProperties properties;
    private final UserRepository userRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final RiderLocationStore locationStore;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public EvalActorsController(TomatoProperties properties,
                                UserRepository userRepository,
                                RestaurantRepository restaurantRepository,
                                RiderRepository riderRepository,
                                RiderLocationStore locationStore,
                                JwtService jwtService,
                                PasswordEncoder passwordEncoder,
                                Clock clock) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.locationStore = locationStore;
        this.jwtService = jwtService;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    public record NearLocation(@NotNull Double lat, @NotNull Double lng) {}

    public record CreateActorsRequest(
            @Min(0) @Max(500) int riders,
            @Min(0) @Max(200) int restaurants,
            @Min(0) @Max(500) int customers,
            @Valid NearLocation near,
            @Min(1) @Max(10) Integer riderCapacity
    ) {}

    public record RiderActor(String id, String token, int capacity) {}
    public record SimpleActor(String id, String token) {}

    public record CreateActorsResponse(
            List<RiderActor> riders,
            List<SimpleActor> restaurants,
            List<SimpleActor> customers
    ) {}

    @PostMapping("/actors")
    @Transactional
    @Operation(summary = "Seed eval riders, restaurants, and customers near a coordinate")
    public CreateActorsResponse createActors(@Valid @RequestBody CreateActorsRequest req) {
        if (!properties.getEval().isHooksEnabled()) {
            throw AppException.notFound("EVAL_DISABLED", "Eval hooks are disabled on this deployment");
        }

        double baseLat = req.near() != null ? req.near().lat() : 12.9716;
        double baseLng = req.near() != null ? req.near().lng() : 77.5946;
        int capacity = req.riderCapacity() != null ? req.riderCapacity() : 2;
        Instant now = clock.instant();
        String dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());

        List<RiderActor> createdRiders = new ArrayList<>(req.riders());
        for (int i = 0; i < req.riders(); i++) {
            String userId = IdGenerator.prefixed("usr");
            String riderId = IdGenerator.prefixed("rdr");
            String email = riderId + "@eval.tomato.local";
            String name = "Eval Rider " + (i + 1);

            userRepository.save(new UserEntity(userId, email, dummyHash, Role.RIDER, name, now));
            double lat = baseLat + jitter(i, 0.008);
            double lng = baseLng + jitter(i + 7, 0.008);
            RiderEntity rider = new RiderEntity(riderId, userId, name, capacity, true, lat, lng, now, now);
            riderRepository.save(rider);
            locationStore.upsert(riderId, lat, lng, now);

            String token = jwtService.issueToken(userId, riderId, email, Role.RIDER);
            createdRiders.add(new RiderActor(riderId, token, capacity));
        }

        List<SimpleActor> createdRestaurants = new ArrayList<>(req.restaurants());
        for (int i = 0; i < req.restaurants(); i++) {
            String userId = IdGenerator.prefixed("usr");
            String restId = IdGenerator.prefixed("rst");
            String email = restId + "@eval.tomato.local";
            String name = "Eval Restaurant " + (i + 1);

            userRepository.save(new UserEntity(userId, email, dummyHash, Role.RESTAURANT, name, now));
            double lat = baseLat + jitter(i + 3, 0.005);
            double lng = baseLng + jitter(i + 11, 0.005);
            restaurantRepository.save(new RestaurantEntity(restId, userId, name, lat, lng, now));

            String token = jwtService.issueToken(userId, restId, email, Role.RESTAURANT);
            createdRestaurants.add(new SimpleActor(restId, token));
        }

        List<SimpleActor> createdCustomers = new ArrayList<>(req.customers());
        for (int i = 0; i < req.customers(); i++) {
            String userId = IdGenerator.prefixed("usr");
            String email = userId + "@eval.tomato.local";
            String name = "Eval Customer " + (i + 1);

            userRepository.save(new UserEntity(userId, email, dummyHash, Role.CUSTOMER, name, now));
            String token = jwtService.issueToken(userId, userId, email, Role.CUSTOMER);
            createdCustomers.add(new SimpleActor(userId, token));
        }

        return new CreateActorsResponse(createdRiders, createdRestaurants, createdCustomers);
    }

    private double jitter(int seed, double maxDelta) {
        double normalized = ((seed * 37 % 100) / 100.0) * 2.0 - 1.0;
        return normalized * maxDelta;
    }
}
