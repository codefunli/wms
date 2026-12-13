package com.wms.integration;

import com.wms.common.web.ActionRequest;
import com.wms.common.web.PageResponse;
import com.wms.integration.IntegrationDtos.ClientRequest;
import com.wms.integration.IntegrationDtos.ClientView;
import com.wms.integration.IntegrationDtos.ClientWithKey;
import com.wms.integration.IntegrationDtos.DeliveryView;
import com.wms.integration.IntegrationDtos.WebhookRequest;
import com.wms.integration.IntegrationDtos.WebhookView;
import com.wms.integration.IntegrationDtos.WebhookWithSecret;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Administration of API clients and webhooks (design doc 7.4.9). */
@RestController
@RequestMapping("/api/v1")
@PreAuthorize("hasAuthority('INTEGRATION_MANAGE')")
public class IntegrationAdminController {

    private final ApiClientService clients;
    private final WebhookService webhooks;

    public IntegrationAdminController(ApiClientService clients, WebhookService webhooks) {
        this.clients = clients;
        this.webhooks = webhooks;
    }

    @GetMapping("/api-clients")
    public List<ClientView> clients() {
        return clients.list();
    }

    /** Calls per minute for clients without a limit of their own. */
    @GetMapping("/api-clients/defaults")
    public java.util.Map<String, Integer> clientDefaults() {
        return java.util.Map.of("rateLimitPerMinute", clients.defaultRateLimit());
    }

    @GetMapping("/api-clients/{id}")
    public ClientView client(@PathVariable Long id) {
        return clients.get(id);
    }

    @PostMapping("/api-clients")
    @ResponseStatus(HttpStatus.CREATED)
    public ClientWithKey createClient(@Valid @RequestBody ClientRequest body) {
        return clients.create(body);
    }

    @PutMapping("/api-clients/{id}")
    public ClientView updateClient(@PathVariable Long id, @Valid @RequestBody ClientRequest body) {
        return clients.update(id, body);
    }

    @PostMapping("/api-clients/{id}/rotate-key")
    public ClientWithKey rotateKey(@PathVariable Long id, @RequestBody ActionRequest body) {
        return clients.rotate(id, body.version());
    }

    @PostMapping("/api-clients/{id}/deactivate")
    public ClientView deactivate(@PathVariable Long id, @RequestBody ActionRequest body) {
        return clients.setActive(id, body.version(), false);
    }

    @PostMapping("/api-clients/{id}/activate")
    public ClientView activate(@PathVariable Long id, @RequestBody ActionRequest body) {
        return clients.setActive(id, body.version(), true);
    }

    @GetMapping("/webhooks")
    public List<WebhookView> webhooks(@RequestParam(required = false) Long clientId) {
        return webhooks.list(clientId);
    }

    @GetMapping("/webhooks/{id}")
    public WebhookView webhook(@PathVariable Long id) {
        return webhooks.get(id);
    }

    @PostMapping("/webhooks")
    @ResponseStatus(HttpStatus.CREATED)
    public WebhookWithSecret createWebhook(@Valid @RequestBody WebhookRequest body) {
        return webhooks.create(body);
    }

    @PutMapping("/webhooks/{id}")
    public WebhookView updateWebhook(@PathVariable Long id, @Valid @RequestBody WebhookRequest body) {
        return webhooks.update(id, body);
    }

    @DeleteMapping("/webhooks/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteWebhook(@PathVariable Long id, @RequestParam Long version) {
        webhooks.delete(id, version);
    }

    @PostMapping("/webhooks/{id}/rotate-secret")
    public WebhookWithSecret rotateSecret(@PathVariable Long id, @RequestBody ActionRequest body) {
        return webhooks.rotateSecret(id, body.version());
    }

    @PostMapping("/webhooks/{id}/test")
    public Map<String, Long> test(@PathVariable Long id) {
        return Map.of("deliveryId", webhooks.test(id));
    }

    @GetMapping("/webhooks/{id}/deliveries")
    public PageResponse<DeliveryView> deliveries(@PathVariable Long id, @RequestParam(required = false) String status,
                                                 @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return webhooks.deliveries(id, status, Math.max(0, page), Math.max(1, Math.min(size, 100)));
    }

    @PostMapping("/webhook-deliveries/{id}/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retry(@PathVariable Long id) {
        webhooks.retry(id);
    }
}
