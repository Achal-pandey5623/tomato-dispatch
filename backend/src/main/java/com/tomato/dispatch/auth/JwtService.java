package com.tomato.dispatch.auth;

import com.tomato.dispatch.config.TomatoProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;

@Service
public class JwtService {

    private final SecretKey signingKey;
    private final long expirationSeconds;
    private final Clock clock;

    public JwtService(TomatoProperties properties, Clock clock) {
        byte[] keyBytes = properties.getJwt().getSecret().getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < 32) {
            byte[] padded = new byte[32];
            System.arraycopy(keyBytes, 0, padded, 0, keyBytes.length);
            keyBytes = padded;
        }
        this.signingKey = Keys.hmacShaKeyFor(keyBytes);
        this.expirationSeconds = properties.getJwt().getExpirationSeconds();
        this.clock = clock;
    }

    public String issueToken(String userId, String actorId, String email, Role role) {
        Instant now = clock.instant();
        Instant exp = now.plusSeconds(expirationSeconds);
        return Jwts.builder()
                .subject(userId)
                .claim("actor_id", actorId)
                .claim("email", email)
                .claim("role", role.name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(signingKey)
                .compact();
    }

    public AuthPrincipal parseToken(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();

        String userId = claims.getSubject();
        String actorId = claims.get("actor_id", String.class);
        String email = claims.get("email", String.class);
        String roleStr = claims.get("role", String.class);
        return new AuthPrincipal(userId, actorId != null ? actorId : userId, email, Role.valueOf(roleStr));
    }
}
