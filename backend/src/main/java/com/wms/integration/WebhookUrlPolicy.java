package com.wms.integration;

import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Webhooks make the server send requests to addresses typed by users: without limits that reaches internal services
 * (SSRF). Only HTTPS to public addresses is allowed, checked when saved and again before every send, because a name
 * can later resolve somewhere else. wms.webhooks.allow-insecure lifts this for local development only.
 */
@Component
public class WebhookUrlPolicy {

    private final boolean allowInsecure;

    public WebhookUrlPolicy(@Value("${wms.webhooks.allow-insecure:false}") boolean allowInsecure) {
        this.allowInsecure = allowInsecure;
    }

    public URI check(String url) {
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw invalid(url);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (uri.getHost() == null || uri.getUserInfo() != null || !(scheme.equals("https") || (allowInsecure && scheme.equals("http")))) {
            throw invalid(url);
        }
        if (!allowInsecure) {
            try {
                for (InetAddress a : InetAddress.getAllByName(uri.getHost())) {
                    if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress()
                            || a.isMulticastAddress() || isUniqueLocal(a)) {
                        throw invalid(url);
                    }
                }
            } catch (UnknownHostException e) {
                throw invalid(url);
            }
        }
        return uri;
    }

    /** IPv6 fc00::/7 (the IPv6 counterpart of private ranges). */
    private static boolean isUniqueLocal(InetAddress a) {
        byte[] b = a.getAddress();
        return b.length == 16 && (b[0] & 0xFE) == 0xFC;
    }

    private static ApiException invalid(String url) {
        return new ApiException(ErrorCode.WEBHOOK_URL_INVALID, url);
    }
}
