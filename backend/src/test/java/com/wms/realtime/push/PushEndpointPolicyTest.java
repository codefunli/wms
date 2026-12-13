package com.wms.realtime.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.wms.common.error.ApiException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The server only posts to the browsers' push services over HTTPS (no SSRF to internal hosts). */
class PushEndpointPolicyTest {

    final PushService push = new PushService(null, null, null, null, false,
            List.of("fcm.googleapis.com", "push.services.mozilla.com", "notify.windows.com", "push.apple.com"), "mailto:a@b", "", "");

    @Test
    void acceptsKnownPushServicesOnly() {
        assertThat(push.checkEndpoint("https://fcm.googleapis.com/fcm/send/abc").getHost()).isEqualTo("fcm.googleapis.com");
        assertThat(push.checkEndpoint("https://updates.push.services.mozilla.com/wpush/v2/x")).isNotNull();
        assertThat(push.checkEndpoint("https://wns2-db5p.notify.windows.com/w/?token=x")).isNotNull();
        assertThat(push.checkEndpoint("https://web.push.apple.com/QGx")).isNotNull();
        for (String bad : new String[] {"http://fcm.googleapis.com/fcm/send/abc", "https://evil.example.com/x", "https://fcm.googleapis.com.evil.io/x",
                "https://169.254.169.254/latest", "https://user@fcm.googleapis.com/x", "not a url", ""}) {
            assertThatThrownBy(() -> push.checkEndpoint(bad)).as(bad).isInstanceOf(ApiException.class);
        }
    }
}
