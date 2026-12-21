package com.tomato.dispatch.auth;

import com.tomato.dispatch.actor.RestaurantEntity;
import com.tomato.dispatch.actor.RestaurantRepository;
import com.tomato.dispatch.actor.RiderEntity;
import com.tomato.dispatch.actor.RiderRepository;
import com.tomato.dispatch.actor.UserEntity;
import com.tomato.dispatch.actor.UserRepository;
import com.tomato.dispatch.common.AppException;
import com.tomato.dispatch.common.IdGenerator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Auth", description = "JWT registration and login for customers, restaurants, riders, and admins")
public class AuthController {

    private final UserRepository userRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final Clock clock;

    public AuthController(UserRepository userRepository,
                          RestaurantRepository restaurantRepository,
                          RiderRepository riderRepository,
                          PasswordEncoder passwordEncoder,
                          JwtService jwtService,
                          Clock clock) {
        this.userRepository = userRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.clock = clock;
    }

    public record RegisterRequest(
            @NotBlank @Email String email,
            @NotBlank String password,
            @NotBlank String name,
            @NotNull Role role,
            Double lat,
            Double lng,
            @Min(1) @Max(10) Integer capacity
    ) {}

    public record LoginRequest(
            @NotBlank @Email String email,
            @NotBlank String password
    ) {}

    public record AuthResponse(
            String id,
            String userId,
            String email,
            String name,
            Role role,
            String token
    ) {}

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    @Operation(summary = "Register a new user and issue JWT")
    public AuthResponse register(@Valid @RequestBody RegisterRequest req) {
        String email = req.email().trim().toLowerCase();
        if (userRepository.existsByEmail(email)) {
            throw AppException.conflict("EMAIL_EXISTS", "An account with this email already exists");
        }

        Instant now = clock.instant();
        String userId = IdGenerator.prefixed("usr");
        UserEntity user = new UserEntity(userId, email, passwordEncoder.encode(req.password()), req.role(), req.name(), now);
        userRepository.save(user);

        String actorId = userId;
        if (req.role() == Role.RESTAURANT) {
            String restId = IdGenerator.prefixed("rst");
            double lat = req.lat() != null ? req.lat() : 12.9716;
            double lng = req.lng() != null ? req.lng() : 77.5946;
            restaurantRepository.save(new RestaurantEntity(restId, userId, req.name(), lat, lng, now));
            actorId = restId;
        } else if (req.role() == Role.RIDER) {
            String riderId = IdGenerator.prefixed("rdr");
            int cap = req.capacity() != null ? req.capacity() : 2;
            riderRepository.save(new RiderEntity(riderId, userId, req.name(), cap, false, req.lat(), req.lng(), null, now));
            actorId = riderId;
        }

        String token = jwtService.issueToken(userId, actorId, email, req.role());
        return new AuthResponse(actorId, userId, email, user.getName(), user.getRole(), token);
    }

    @PostMapping("/login")
    @Operation(summary = "Authenticate and issue JWT")
    public AuthResponse login(@Valid @RequestBody LoginRequest req) {
        String email = req.email().trim().toLowerCase();
        UserEntity user = userRepository.findByEmail(email)
                .orElseThrow(() -> AppException.unauthorized("INVALID_CREDENTIALS", "Invalid email or password"));

        if (!passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw AppException.unauthorized("INVALID_CREDENTIALS", "Invalid email or password");
        }

        String actorId = user.getId();
        if (user.getRole() == Role.RESTAURANT) {
            actorId = restaurantRepository.findFirstByOwnerUserId(user.getId())
                    .map(RestaurantEntity::getId)
                    .orElse(user.getId());
        } else if (user.getRole() == Role.RIDER) {
            actorId = riderRepository.findByUserId(user.getId())
                    .map(RiderEntity::getId)
                    .orElse(user.getId());
        }

        String token = jwtService.issueToken(user.getId(), actorId, email, user.getRole());
        return new AuthResponse(actorId, user.getId(), email, user.getName(), user.getRole(), token);
    }

    @GetMapping("/me")
    @Operation(summary = "Inspect authenticated principal")
    public Map<String, Object> me(@AuthenticationPrincipal AuthPrincipal principal) {
        return Map.of(
                "user_id", principal.userId(),
                "actor_id", principal.actorId(),
                "email", principal.email(),
                "role", principal.role().name()
        );
    }
}
