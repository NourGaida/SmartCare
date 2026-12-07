package com.smartcare.api.push;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PushConfigTest {
    @Test void eitherMissingKeyDisablesWithoutDemandingOtherConfiguration() {
        for (String missing : List.of("VAPID_PUBLIC_KEY", "VAPID_PRIVATE_KEY")) {
            Map<String, String> env = new HashMap<>(PushFixtures.environment()); env.remove(missing);
            env.put("PUSH_ENDPOINT_ALLOWLIST", "invalid"); env.remove("VAPID_SUBJECT");
            assertFalse(new PushConfig(env).enabled());
        }
        assertTrue(PushFixtures.config().enabled());
        var env = new HashMap<>(PushFixtures.environment()); env.remove("VAPID_SUBJECT");
        assertFalse(new PushConfig(env).enabled());
        env.put("VAPID_SUBJECT", PushFixtures.SUBJECT); env.put("VAPID_PRIVATE_KEY", PushFixtures.RECEIVER_PRIVATE);
        assertFalse(new PushConfig(env).enabled(), "mismatched keys must not advertise an unusable service");
    }

    @Test void endpointsUseExactHostOrWildcardDotBoundaryWithoutDns() {
        PushConfig config = PushFixtures.config();
        for (String endpoint : List.of("https://fcm.googleapis.com/a", "https://updates.push.services.mozilla.com/a",
                "https://web.push.apple.com/a", "https://wns2.notify.windows.com/a")) assertNotNull(config.endpoint(endpoint));
        assertEquals("https://fcm.googleapis.com/a?q=1", config.endpoint("HTTPS://FCM.GOOGLEAPIS.COM:443/a?q=1").toString());
        for (String endpoint : List.of("http://fcm.googleapis.com/a", "https://127.0.0.1/a", "https://[::1]/a",
                "https://2130706433/a", "https://fcm.googleapis.com.evil.test/a", "https://evilfcm.googleapis.com/a",
                "https://notify.windows.com/a", "https://evilnotify.windows.com/a", "https://fcm.googleapis.com@evil.test/a",
                "https://u@fcm.googleapis.com/a", "https://fcm.googleapis.com/a#fragment", "https://fcm.googleapis.com:8443/a",
                "https://fcm.googleapis.com./a", "https://fcm%2egoogleapis.com/a", "https://fcm.googleapis.com\\@evil.test/a"))
            assertThrows(IllegalArgumentException.class, () -> config.endpoint(endpoint), endpoint);
        Map<String, String> env = new HashMap<>(PushFixtures.environment()); env.put("PUSH_ENDPOINT_ALLOWLIST", "web.push.apple.com");
        assertThrows(IllegalArgumentException.class, () -> new PushConfig(env).endpoint("https://fcm.googleapis.com/a"));
        env.put("PUSH_ENDPOINT_ALLOWLIST", "");
        assertTrue(new PushConfig(env).enabled());
        assertNotNull(new PushConfig(env).endpoint("https://fcm.googleapis.com/a"));
    }
}
