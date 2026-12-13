package com.wms.realtime.push;

import com.wms.realtime.push.PushService.SubscribeRequest;
import com.wms.realtime.push.PushService.SubscriptionView;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Web Push subscriptions of the signed-in user (design doc 8.28). */
@RestController
@RequestMapping("/api/v1/push")
@PreAuthorize("isAuthenticated()")
public class PushController {

    private final PushService push;

    public PushController(PushService push) {
        this.push = push;
    }

    @GetMapping("/public-key")
    public Map<String, String> publicKey() {
        return Map.of("publicKey", push.publicKey());
    }

    @GetMapping("/subscriptions")
    public List<SubscriptionView> mine() {
        return push.mine();
    }

    /** Subscribes this browser (or updates which notifications it gets); the same endpoint again replaces it. */
    @PostMapping("/subscriptions")
    public SubscriptionView subscribe(@RequestBody SubscribeRequest body, HttpServletRequest req) {
        return push.subscribe(body, req.getHeader(HttpHeaders.USER_AGENT));
    }

    @DeleteMapping("/subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unsubscribe(@RequestParam String endpoint) {
        push.unsubscribe(endpoint);
    }

    @DeleteMapping("/subscriptions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        push.delete(id);
    }

    @PostMapping("/test")
    public Map<String, Integer> test() {
        return Map.of("devices", push.test());
    }
}
