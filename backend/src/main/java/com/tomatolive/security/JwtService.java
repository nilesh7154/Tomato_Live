package com.tomatolive.security;

import com.tomatolive.auth.UserRole;
import com.tomatolive.config.JwtProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

@Service
public class JwtService {

    private final SecretKey signingKey;
    private final JwtProperties jwtProperties;
    private final Clock clock;

    public JwtService(JwtProperties jwtProperties, Clock clock) {
        if (jwtProperties.secret() == null || jwtProperties.secret().getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("app.jwt.secret must be configured with at least 32 bytes");
        }
        this.signingKey = Keys.hmacShaKeyFor(jwtProperties.secret().getBytes(StandardCharsets.UTF_8));
        this.jwtProperties = jwtProperties;
        this.clock = clock;
    }

    public String generateToken(UUID userId, UUID actorId, String email, UserRole role) {
        Instant now = clock.instant();
        Instant expiry = now.plusMillis(jwtProperties.expirationMs());

        var builder = Jwts.builder()
                .subject(userId.toString())
                .claim("email", email)
                .claim("role", role.name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(signingKey, Jwts.SIG.HS256);

        if (actorId != null) {
            builder.claim("actorId", actorId.toString());
        }
        return builder.compact();
    }

    public AuthenticatedUser parseUser(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(signingKey)
                .clock(() -> Date.from(clock.instant()))
                .build()
                .parseSignedClaims(token)
                .getPayload();

        UUID userId = UUID.fromString(claims.getSubject());
        String email = claims.get("email", String.class);
        String roleName = claims.get("role", String.class);
        String actorIdStr = claims.get("actorId", String.class);

        UUID actorId = (actorIdStr != null && !actorIdStr.isBlank()) ? UUID.fromString(actorIdStr) : null;
        UserRole role = UserRole.valueOf(roleName);

        return new AuthenticatedUser(userId, actorId, email, "", role, true);
    }
}
