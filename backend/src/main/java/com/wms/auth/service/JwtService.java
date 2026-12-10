package com.wms.auth.service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Service;

/**
 * Issues and verifies short-lived access tokens. Permissions travel inside the token,
 * so authorization checks need no database round trip.
 */
@Service
public class JwtService {

    private final SecretKey key;
    private final AuthProperties props;

    public JwtService(AuthProperties props) {
        byte[] secret = props.jwtSecret().getBytes(StandardCharsets.UTF_8);
        if (secret.length < 32) {
            throw new IllegalStateException("wms.auth.jwt-secret must be at least 32 bytes");
        }
        this.key = Keys.hmacShaKeyFor(secret);
        this.props = props;
    }

    public String issue(Long userId, String username, Set<String> permissions, Set<Long> warehouseIds, boolean allWarehouses) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("username", username)
                .claim("permissions", List.copyOf(permissions))
                .claim("warehouses", List.copyOf(warehouseIds))
                .claim("allWarehouses", allWarehouses)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(props.accessTokenTtl())))
                .signWith(key)
                .compact();
    }

    public long ttlSeconds() {
        return props.accessTokenTtl().toSeconds();
    }

    public Optional<AuthenticatedUser> verify(String token) {
        try {
            Claims claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
            @SuppressWarnings("unchecked")
            List<String> perms = claims.get("permissions", List.class);
            @SuppressWarnings("unchecked")
            List<Number> whs = claims.get("warehouses", List.class);
            Set<Long> warehouseIds = new HashSet<>();
            if (whs != null) {
                whs.forEach(n -> warehouseIds.add(n.longValue()));
            }
            return Optional.of(new AuthenticatedUser(Long.valueOf(claims.getSubject()),
                    claims.get("username", String.class), new HashSet<>(perms == null ? List.of() : perms),
                    warehouseIds, Boolean.TRUE.equals(claims.get("allWarehouses", Boolean.class))));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
