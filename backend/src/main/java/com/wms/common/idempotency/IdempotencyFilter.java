package com.wms.common.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ErrorCode;
import com.wms.common.error.GlobalExceptionHandler;
import com.wms.common.idempotency.IdempotencyStore.Entry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Idempotency-Key handling for writes (design doc 8.15), the same contract as Stripe and most payment / WMS APIs:
 * the first request with a key runs and its response is kept for 24 h; a retry with the same key and the same
 * request gets that response again (header Idempotency-Replayed: true) without running anything; a retry while the
 * first is still running gets 409 REQUEST_IN_PROGRESS; the same key on another request gets 422.
 * 5xx responses are not kept, so the client may retry. Keys are scoped per user.
 */
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";
    public static final String REPLAYED = "Idempotency-Replayed";
    private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Duration IN_PROGRESS_TTL = Duration.ofSeconds(60);

    private final IdempotencyStore store;
    private final GlobalExceptionHandler errors;
    private final ObjectMapper json;
    private final Duration ttl;

    public IdempotencyFilter(IdempotencyStore store, GlobalExceptionHandler errors, ObjectMapper json, Duration ttl) {
        this.store = store;
        this.errors = errors;
        this.json = json;
        this.ttl = ttl;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getHeader(HEADER) == null || !WRITES.contains(request.getMethod())
                || !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Long userId = CurrentUser.idOrNull();
        if (userId == null) {
            // Unauthenticated: let security answer 401
            chain.doFilter(request, response);
            return;
        }
        String key = request.getHeader(HEADER).trim();
        if (!KEY.matcher(key).matches()) {
            problem(response, ErrorCode.IDEMPOTENCY_KEY_INVALID);
            return;
        }
        byte[] body = request.getInputStream().readAllBytes();
        String fingerprint = fingerprint(request, body);
        String storeKey = "idem:" + userId + ":" + key;

        Entry existing = store.claim(storeKey, Entry.inProgress(fingerprint), IN_PROGRESS_TTL);
        if (existing != null) {
            if (!existing.fingerprint().equals(fingerprint)) {
                problem(response, ErrorCode.IDEMPOTENCY_KEY_REUSED);
            } else if (Entry.IN_PROGRESS.equals(existing.state())) {
                problem(response, ErrorCode.REQUEST_IN_PROGRESS);
            } else {
                replay(response, existing);
            }
            return;
        }

        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(new CachedBodyRequest(request, body), wrapped);
        } catch (IOException | ServletException | RuntimeException e) {
            store.remove(storeKey);
            throw e;
        }
        int status = wrapped.getStatus();
        if (status >= 500) {
            store.remove(storeKey);
        } else {
            store.save(storeKey, new Entry(Entry.DONE, fingerprint, status, wrapped.getContentType(),
                    wrapped.getHeader(HttpHeaders.LOCATION),
                    Base64.getEncoder().encodeToString(wrapped.getContentAsByteArray())), ttl);
        }
        wrapped.copyBodyToResponse();
    }

    private void replay(HttpServletResponse response, Entry e) throws IOException {
        response.setStatus(e.status());
        response.setHeader(REPLAYED, "true");
        if (e.contentType() != null) {
            response.setContentType(e.contentType());
        }
        if (e.location() != null) {
            response.setHeader(HttpHeaders.LOCATION, e.location());
        }
        byte[] bytes = e.body() == null ? new byte[0] : Base64.getDecoder().decode(e.body());
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }

    private void problem(HttpServletResponse response, ErrorCode code) throws IOException {
        response.setStatus(code.status().value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        json.writeValue(response.getOutputStream(), errors.problem(code));
    }

    /** Method, path, query and body: the same key on anything else is a client bug. */
    private static String fingerprint(HttpServletRequest r, byte[] body) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((r.getMethod() + " " + r.getRequestURI() + "?" + (r.getQueryString() == null ? "" : r.getQueryString()) + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            md.update(body);
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Lets the controller read the body again after the filter consumed it for the fingerprint. */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return in.read(b, off, len);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
