package com.smartcare.api.push;

import jakarta.enterprise.context.ApplicationScoped;
import java.net.URI;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.*;
import java.util.logging.Logger;

@ApplicationScoped
public class PushConfig {
    private static final String DEFAULT_HOSTS = "fcm.googleapis.com,updates.push.services.mozilla.com,web.push.apple.com,*.notify.windows.com";
    private static final String HOST = "(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{0,62}";
    private final String publicKey;
    private final PrivateKey privateKey;
    private final String subject;
    private final List<String> hosts;
    private final boolean enabled;

    public PushConfig() { this(System.getenv()); }

    public PushConfig(Map<String, String> environment) {
        String pub = environment.getOrDefault("VAPID_PUBLIC_KEY", "").strip();
        String priv = environment.getOrDefault("VAPID_PRIVATE_KEY", "").strip();
        String contact = environment.getOrDefault("VAPID_SUBJECT", "").strip();
        PrivateKey key = null;
        List<String> allowed = List.of();
        boolean valid = false;
        if (!pub.isEmpty() && !priv.isEmpty()) {
            try {
                var publicPart = WebPushCrypto.publicKey(WebPushCrypto.decode(pub, 65));
                key = WebPushCrypto.privateKey(WebPushCrypto.decode(priv, 32));
                Signature signature = Signature.getInstance("SHA256withECDSAinP1363Format");
                signature.initSign(key);
                signature.update(new byte[] {1});
                byte[] proof = signature.sign();
                signature.initVerify(publicPart);
                signature.update(new byte[] {1});
                if (!signature.verify(proof)) throw new IllegalArgumentException();
                URI uri = URI.create(contact);
                if (!("mailto".equals(uri.getScheme()) && uri.getSchemeSpecificPart().contains("@"))
                        && !("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null))
                    throw new IllegalArgumentException();
                String configuredHosts = environment.getOrDefault("PUSH_ENDPOINT_ALLOWLIST", "").strip();
                allowed = Arrays.stream((configuredHosts.isEmpty() ? DEFAULT_HOSTS : configuredHosts).split(",", -1))
                        .map(String::strip).map(value -> value.toLowerCase(Locale.ROOT)).toList();
                for (String host : allowed) if (!(host.startsWith("*.") ? host.substring(2) : host).matches(HOST))
                    throw new IllegalArgumentException();
                valid = true;
            } catch (Exception invalid) {
                Logger.getLogger(PushConfig.class.getName()).warning("Web Push disabled: invalid VAPID or allowlist configuration");
            }
        }
        publicKey = pub; privateKey = key; subject = contact; hosts = allowed; enabled = valid;
    }

    public boolean enabled() { return enabled; }
    public String publicKey() { return publicKey; }
    PrivateKey privateKey() { return privateKey; }
    String subject() { return subject; }

    /** Validates without DNS or network calls; wildcard matching requires a dot boundary. */
    public URI endpoint(String endpoint) {
        try {
            if (endpoint == null || endpoint.length() > 2048) throw new IllegalArgumentException();
            URI uri = URI.create(endpoint);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443) || !host.matches(HOST)
                    || hosts.stream().noneMatch(allowed -> allowed.startsWith("*.")
                    ? host.endsWith(allowed.substring(1)) && host.length() > allowed.length() - 1 : host.equals(allowed)))
                throw new IllegalArgumentException();
            return URI.create("https://" + host + (uri.getRawPath().isEmpty() ? "/" : uri.getRawPath())
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid push endpoint");
        }
    }

    @Override public String toString() { return "PushConfig[enabled=" + enabled + "]"; }
}
