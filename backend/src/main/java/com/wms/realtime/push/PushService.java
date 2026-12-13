package com.wms.realtime.push;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.realtime.NotificationService;
import com.wms.realtime.NotificationService.NotificationView;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.context.NoSuchMessageException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Web Push (design doc 8.28): personal notifications reach the devices of a user who has no WMS page open, even with
 * the browser closed or the PDA screen off. Pages that are open already get the notification over STOMP, so they
 * are not pushed twice. Sending happens after commit on a small thread pool; a push service that answers 404 or 410
 * means the subscription has expired and it is removed. Push is a convenience: failures are logged, never thrown.
 */
@Service
public class PushService {

    private static final Logger log = LoggerFactory.getLogger(PushService.class);
    public static final String TEST = "TEST";
    private static final int MAX_PER_USER = 20;
    private static final int MAX_FAILURES = 10;
    private static final Set<String> CODES = Set.of(NotificationService.TASK_ASSIGNED, NotificationService.ADJUSTMENT_PENDING,
            NotificationService.ADJUSTMENT_APPROVED, NotificationService.ADJUSTMENT_REJECTED,
            NotificationService.TRANSFER_IN_TRANSIT, NotificationService.STOCK_ALERTS);
    /** Parameters of each code in the order of the message placeholders {0}, {1}… */
    private static final Map<String, List<String>> ARGS = Map.of(
            NotificationService.TASK_ASSIGNED, List.of("taskNo", "taskType"),
            NotificationService.ADJUSTMENT_PENDING, List.of("adjNo"),
            NotificationService.ADJUSTMENT_APPROVED, List.of("adjNo"),
            NotificationService.ADJUSTMENT_REJECTED, List.of("adjNo", "reason"),
            NotificationService.TRANSFER_IN_TRANSIT, List.of("transferNo", "from", "inboundOrderNo"),
            NotificationService.STOCK_ALERTS, List.of("warehouse", "LOW_STOCK", "EXPIRING"));

    public record SubscribeRequest(String endpoint, String p256dh, String auth, List<String> codes) {
    }

    public record SubscriptionView(Long id, String endpoint, String userAgent, List<String> codes, Instant createdAt,
                                   Instant lastSuccessAt, int failureCount) {
    }

    private record Subscription(Long id, String endpoint, String p256dh, String auth, String codes) {
    }

    private record Vapid(PrivateKey privateKey, byte[] publicKey, String publicKeyText) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final MessageSource messages;
    private final SimpUserRegistry online;
    private final boolean allowInsecure;
    private final List<String> allowedHosts;
    private final String subject;
    private final String configuredPublic;
    private final String configuredPrivate;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "web-push");
        t.setDaemon(true);
        return t;
    });
    private volatile Vapid vapid;

    public PushService(JdbcTemplate jdbc, ObjectMapper json, MessageSource messages, SimpUserRegistry online,
                       @Value("${wms.push.allow-insecure:false}") boolean allowInsecure,
                       @Value("${wms.push.allowed-hosts:fcm.googleapis.com,push.services.mozilla.com,notify.windows.com,push.apple.com}") List<String> allowedHosts,
                       @Value("${wms.push.subject:mailto:admin@localhost}") String subject,
                       @Value("${wms.push.vapid-public-key:}") String configuredPublic,
                       @Value("${wms.push.vapid-private-key:}") String configuredPrivate) {
        this.jdbc = jdbc;
        this.json = json;
        this.messages = messages;
        this.online = online;
        this.allowInsecure = allowInsecure;
        this.allowedHosts = allowedHosts.stream().map(String::trim).filter(h -> !h.isEmpty()).toList();
        this.subject = subject;
        this.configuredPublic = configuredPublic;
        this.configuredPrivate = configuredPrivate;
    }

    @PreDestroy
    void stop() {
        pool.shutdown();
    }

    /** The server's public key, for PushManager.subscribe({ applicationServerKey }). */
    public String publicKey() {
        return vapid().publicKeyText();
    }

    // ---------- subscriptions of the signed-in user

    @Transactional
    public SubscriptionView subscribe(SubscribeRequest req, String userAgent) {
        Long me = CurrentUser.require().id();
        URI uri = checkEndpoint(req.endpoint());
        byte[] p256dh = decode(req.p256dh());
        byte[] auth = decode(req.auth());
        try {
            WebPushCrypto.publicKey(p256dh);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new ApiException(ErrorCode.PUSH_SUBSCRIPTION_INVALID);
        }
        if (auth.length != 16) {
            throw new ApiException(ErrorCode.PUSH_SUBSCRIPTION_INVALID);
        }
        String codes = codes(req.codes());
        // A device that changes hands keeps its endpoint: it now belongs to whoever subscribed last
        Long id = jdbc.queryForObject("""
                insert into push_subscriptions (user_id, endpoint, p256dh, auth, codes, user_agent, created_by)
                values (?, ?, ?, ?, ?, ?, ?)
                on conflict (endpoint) do update set user_id = excluded.user_id, p256dh = excluded.p256dh, auth = excluded.auth,
                    codes = excluded.codes, user_agent = excluded.user_agent, failure_count = 0, updated_at = now(), updated_by = excluded.created_by
                returning id""", Long.class, me, uri.toString(), req.p256dh(), req.auth(), codes, cut(userAgent, 255), me);
        jdbc.update("""
                delete from push_subscriptions where user_id = ? and id not in (
                  select id from push_subscriptions where user_id = ? order by coalesce(updated_at, created_at) desc limit ?)""",
                me, me, MAX_PER_USER);
        return mine().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    @Transactional
    public void unsubscribe(String endpoint) {
        jdbc.update("delete from push_subscriptions where user_id = ? and endpoint = ?", CurrentUser.require().id(), endpoint);
    }

    @Transactional
    public void delete(Long id) {
        jdbc.update("delete from push_subscriptions where user_id = ? and id = ?", CurrentUser.require().id(), id);
    }

    @Transactional(readOnly = true)
    public List<SubscriptionView> mine() {
        return jdbc.query("""
                select id, endpoint, user_agent, codes, created_at, last_success_at, failure_count from push_subscriptions
                where user_id = ? order by coalesce(updated_at, created_at) desc""",
                (rs, i) -> new SubscriptionView(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4) == null ? List.copyOf(CODES.stream().sorted().toList()) : List.of(rs.getString(4).split(",")),
                        rs.getTimestamp(5).toInstant(), rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant(), rs.getInt(7)),
                CurrentUser.require().id());
    }

    /** Sends a test notification to every device of the signed-in user, open pages or not. */
    @Transactional(readOnly = true)
    public int test() {
        Long me = CurrentUser.require().id();
        List<Subscription> subs = subscriptions(me);
        Map<String, Object> payload = payload(me, TEST, Map.of(), "/pda", null);
        subs.forEach(s -> pool.submit(() -> send(s, payload, false)));
        return subs.size();
    }

    // ---------- delivery

    /** A personal notification was stored: push it after commit when the user has no WMS page open. */
    public void notified(Long userId, NotificationView n) {
        Runnable task = () -> {
            if (online.getUser(String.valueOf(userId)) != null) {
                return;
            }
            try {
                List<Subscription> subs = subscriptions(userId).stream()
                        .filter(s -> s.codes() == null || Arrays.asList(s.codes().split(",")).contains(n.code())).toList();
                if (subs.isEmpty()) {
                    return;
                }
                Map<String, Object> payload = payload(userId, n.code(), n.params(), n.link(), n.id());
                boolean urgent = NotificationService.TASK_ASSIGNED.equals(n.code());
                subs.forEach(s -> pool.submit(() -> send(s, payload, urgent)));
            } catch (RuntimeException e) {
                log.warn("Web push for user {} not sent: {}", userId, e.toString());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    pool.submit(task);
                }
            });
        } else {
            pool.submit(task);
        }
    }

    private void send(Subscription s, Map<String, Object> payload, boolean urgent) {
        try {
            URI uri = checkEndpoint(s.endpoint());
            Vapid v = vapid();
            byte[] body = WebPushCrypto.encrypt(json.writeValueAsBytes(payload), decode(s.p256dh()), decode(s.auth()));
            String audience = uri.getScheme() + "://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
            String authorization = WebPushCrypto.vapid(audience, subject, Instant.now().plus(Duration.ofHours(12)).getEpochSecond(),
                    v.privateKey(), v.publicKey());
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                    .header("Authorization", authorization)
                    .header("Content-Encoding", "aes128gcm")
                    .header("Content-Type", "application/octet-stream")
                    .header("TTL", "86400")
                    .header("Urgency", urgent ? "high" : "normal")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofString());
            int status = res.statusCode();
            if (status >= 200 && status < 300) {
                jdbc.update("update push_subscriptions set last_success_at = now(), failure_count = 0 where id = ?", s.id());
            } else if (status == 404 || status == 410) {
                // The browser dropped the subscription (unsubscribed, data cleared, expired)
                jdbc.update("delete from push_subscriptions where id = ?", s.id());
            } else {
                failed(s, "HTTP " + status + " " + cut(res.body(), 200));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            failed(s, e.toString());
        }
    }

    private void failed(Subscription s, String why) {
        log.warn("Web push to subscription {} failed: {}", s.id(), why);
        jdbc.update("delete from push_subscriptions where id = ? and failure_count + 1 >= ?", s.id(), MAX_FAILURES);
        jdbc.update("update push_subscriptions set failure_count = failure_count + 1 where id = ?", s.id());
    }

    /** Title and text in the user's language; the service worker shows them as they are. */
    private Map<String, Object> payload(Long userId, String code, Map<String, Object> params, String link, Long id) {
        String lang = jdbc.queryForList("select locale from users where id = ?", String.class, userId).stream().findFirst().orElse("vi");
        Locale locale = Locale.forLanguageTag(lang);
        Object[] args = ARGS.getOrDefault(code, List.of()).stream().map(k -> {
            Object v = params.get(k);
            if ("taskType".equals(k) && v != null) {
                return text("enum." + v, locale, v.toString());
            }
            return v == null ? "" : v;
        }).toArray();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("title", text("push." + code + ".title", locale, "WMS"));
        p.put("body", messages.getMessage("push." + code, args, code, locale));
        p.put("link", link == null ? "/" : link);
        p.put("tag", id == null ? code : code + "-" + id);
        p.put("code", code);
        return p;
    }

    private String text(String key, Locale locale, String fallback) {
        try {
            return messages.getMessage(key, null, locale);
        } catch (NoSuchMessageException e) {
            return fallback;
        }
    }

    private List<Subscription> subscriptions(Long userId) {
        return jdbc.query("select id, endpoint, p256dh, auth, codes from push_subscriptions where user_id = ? order by id",
                (rs, i) -> new Subscription(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)), userId);
    }

    /**
     * Only HTTPS to the push services of the browsers (the server posts to this address: no SSRF to internal hosts).
     * wms.push.allow-insecure lifts it for tests and local development.
     */
    URI checkEndpoint(String endpoint) {
        URI uri;
        try {
            uri = URI.create(endpoint == null ? "" : endpoint.trim());
        } catch (IllegalArgumentException e) {
            throw new ApiException(ErrorCode.PUSH_SUBSCRIPTION_INVALID);
        }
        if (uri.getHost() == null || uri.getScheme() == null || endpoint.length() > 1000) {
            throw new ApiException(ErrorCode.PUSH_SUBSCRIPTION_INVALID);
        }
        if (allowInsecure) {
            return uri;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        boolean known = allowedHosts.stream().anyMatch(h -> host.equals(h) || host.endsWith("." + h));
        if (!"https".equals(uri.getScheme()) || !known || uri.getUserInfo() != null) {
            throw new ApiException(ErrorCode.PUSH_SUBSCRIPTION_INVALID);
        }
        return uri;
    }

    private String codes(List<String> codes) {
        if (codes == null || codes.isEmpty() || Set.copyOf(codes).containsAll(CODES)) {
            return null;
        }
        if (!CODES.containsAll(codes)) {
            throw new ApiException(ErrorCode.PUSH_SUBSCRIPTION_INVALID);
        }
        return String.join(",", codes.stream().distinct().sorted().toList());
    }

    /** The VAPID key pair: from the configuration, else the one stored, else a new one stored now. */
    private Vapid vapid() {
        Vapid v = vapid;
        if (v != null) {
            return v;
        }
        synchronized (this) {
            if (vapid == null) {
                String pub = configuredPublic;
                String priv = configuredPrivate;
                if (pub.isBlank() || priv.isBlank()) {
                    List<String[]> row = jdbc.query("select public_key, private_key from push_vapid_keys where id = 1",
                            (rs, i) -> new String[] {rs.getString(1), rs.getString(2)});
                    if (row.isEmpty()) {
                        KeyPair kp = WebPushCrypto.newKeyPair();
                        Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
                        jdbc.update("insert into push_vapid_keys (id, public_key, private_key) values (1, ?, ?) on conflict (id) do nothing",
                                b64.encodeToString(WebPushCrypto.encode(kp.getPublic())), b64.encodeToString(WebPushCrypto.encode(kp.getPrivate())));
                        row = jdbc.query("select public_key, private_key from push_vapid_keys where id = 1",
                                (rs, i) -> new String[] {rs.getString(1), rs.getString(2)});
                        log.info("Generated the Web Push (VAPID) key pair");
                    }
                    pub = row.get(0)[0];
                    priv = row.get(0)[1];
                }
                try {
                    vapid = new Vapid(WebPushCrypto.privateKey(decode(priv)), decode(pub), pub);
                } catch (GeneralSecurityException e) {
                    throw new IllegalStateException("Invalid VAPID key pair", e);
                }
            }
            return vapid;
        }
    }

    private static byte[] decode(String b64) {
        try {
            return Base64.getUrlDecoder().decode(b64 == null ? "" : b64.trim().replace('+', '-').replace('/', '_').replace("=", ""));
        } catch (IllegalArgumentException e) {
            throw new ApiException(ErrorCode.PUSH_SUBSCRIPTION_INVALID);
        }
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
