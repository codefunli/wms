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
    private final SessionGuard guard;

    public JwtService(AuthProperties props, SessionGuard guard) {
        byte[] secret = props.jwtSecret().getBytes(StandardCharsets.UTF_8);
        if (secret.length < 32) {
            throw new IllegalStateException("wms.auth.jwt-secret must be at least 32 bytes");
        }
        this.key = Keys.hmacShaKeyFor(secret);
        this.props = props;
        this.guard = guard;
    }

    /** ownerId: the owner of a client user, null for warehouse staff. */
    public String issue(Long userId, String username, Set<String> permissions, Set<Long> warehouseIds, boolean allWarehouses,
                        Long ownerId) {
        Instant now = Instant.now();
        var builder = Jwts.builder();
        if (ownerId != null) {
            builder.claim("owner", ownerId);
        }
        return builder
                .subject(String.valueOf(userId))
                .claim("username", username)
                .claim("permissions", List.copyOf(permissions))
                .claim("warehouses", List.copyOf(warehouseIds))
                .claim("allWarehouses", allWarehouses)
                .issuedAt(Date.from(now))
                // Millisecond issue time: the standard iat has whole seconds, too coarse to compare with a revocation
                .claim("iatMs", now.toEpochMilli())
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
            Long userId = Long.valueOf(claims.getSubject());
            Number iatMs = claims.get("iatMs", Number.class);
            Instant issued = iatMs != null ? Instant.ofEpochMilli(iatMs.longValue())
                    : claims.getIssuedAt() == null ? null : claims.getIssuedAt().toInstant();
            if (guard != null && !guard.accepts(userId, issued)) {
                return Optional.empty();
            }
            Number owner = claims.get("owner", Number.class);
            return Optional.of(new AuthenticatedUser(Long.valueOf(claims.getSubject()),
                    claims.get("username", String.class), new HashSet<>(perms == null ? List.of() : perms),
                    warehouseIds, Boolean.TRUE.equals(claims.get("allWarehouses", Boolean.class)),
                    owner == null ? null : owner.longValue()));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
