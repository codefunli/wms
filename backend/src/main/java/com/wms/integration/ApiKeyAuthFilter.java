package com.wms.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.common.error.ErrorCode;
import com.wms.common.error.GlobalExceptionHandler;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates the integration API with the X-API-Key header and applies the client's request limit. Only
 * /api/v1/integrations/** looks at the header, and those paths need a key: a user's JWT has no SCOPE_ authorities,
 * so it is refused there too.
 */
@Component
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-API-Key";
    private static final Logger log = LoggerFactory.getLogger(ApiKeyAuthFilter.class);

    private final ApiClientService clients;
    private final RateLimiter limiter;
    private final GlobalExceptionHandler errors;
    private final ObjectMapper json;

    public ApiKeyAuthFilter(ApiClientService clients, RateLimiter limiter, GlobalExceptionHandler errors, ObjectMapper json) {
        this.clients = clients;
        this.limiter = limiter;
        this.errors = errors;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/v1/integrations/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader(HEADER);
        ApiClientService.Principal p = key == null ? null : clients.authenticate(key.trim()).orElse(null);
        if (p != null) {
            RateLimiter.Decision d = decide(p);
            if (d != null) {
                response.setHeader("X-RateLimit-Limit", String.valueOf(d.limit()));
                response.setHeader("X-RateLimit-Remaining", String.valueOf(d.remaining()));
                if (!d.allowed()) {
                    response.setHeader("Retry-After", String.valueOf(d.retryAfterSeconds()));
                    response.setStatus(ErrorCode.RATE_LIMITED.status().value());
                    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                    json.writeValue(response.getOutputStream(),
                            errors.problem(ErrorCode.RATE_LIMITED, d.limit(), d.retryAfterSeconds()));
                    return;
                }
            }
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(p.user(), null,
                    p.user().permissions().stream().map(SimpleGrantedAuthority::new).toList()));
        }
        chain.doFilter(request, response);
    }

    /** Fails open: if the counter store is down, integrations keep working rather than all getting errors. */
    private RateLimiter.Decision decide(ApiClientService.Principal p) {
        try {
            return limiter.acquire(p.clientId(), p.rateLimit(), Instant.now());
        } catch (RuntimeException e) {
            log.warn("Rate limit check failed for API client {}: {}", p.clientId(), e.toString());
            return null;
        }
    }
}
