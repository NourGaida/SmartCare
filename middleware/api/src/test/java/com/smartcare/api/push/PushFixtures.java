package com.smartcare.api.push;

import jakarta.json.Json;
import java.util.Map;

/** Public RFC 8291 example material; never deployment keys or a deployment contact. */
public final class PushFixtures {
    public static final String PUBLIC = "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8";
    public static final String PRIVATE = "yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw";
    public static final String RECEIVER = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4";
    public static final String RECEIVER_PRIVATE = "q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94";
    public static final String AUTH = "BTBZMqHH6r4Tts7J_aSIgg";
    public static final String SUBJECT = "https://www.rfc-editor.org/rfc/rfc8292";
    private PushFixtures() {}
    public static PushConfig config() { return new PushConfig(environment()); }
    public static Map<String, String> environment() {
        return Map.of("VAPID_PUBLIC_KEY", PUBLIC, "VAPID_PRIVATE_KEY", PRIVATE, "VAPID_SUBJECT", SUBJECT);
    }
    public static String body(String endpoint) {
        return Json.createObjectBuilder().add("endpoint", endpoint).add("userId", "forged-user")
                .add("keys", Json.createObjectBuilder().add("p256dh", RECEIVER).add("auth", AUTH)).build().toString();
    }
}
