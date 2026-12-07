package com.smartcare.api.push;

import jakarta.json.Json;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;

/** RFC 8291 single-record aes128gcm and RFC 8292 ES256, using JDK providers only. */
public final class WebPushCrypto {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ECParameterSpec CURVE = curve();
    private WebPushCrypto() {}

    static ECParameterSpec curve() {
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            return parameters.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException error) { throw new IllegalStateException("P-256 unavailable", error); }
    }

    static byte[] decode(String value, int length) {
        if (value == null || !value.matches("[A-Za-z0-9_-]+")) throw invalid();
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(value);
            if (bytes.length != length || !encode(bytes).equals(value)) throw invalid();
            return bytes;
        } catch (IllegalArgumentException error) { throw invalid(); }
    }

    static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }

    static PublicKey publicKey(byte[] raw) {
        if (raw.length != 65 || raw[0] != 4) throw invalid();
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(raw, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(raw, 33, 65));
        BigInteger p = ((ECFieldFp) CURVE.getCurve().getField()).getP();
        if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0
                || !y.multiply(y).mod(p).equals(x.pow(3).add(CURVE.getCurve().getA().multiply(x))
                .add(CURVE.getCurve().getB()).mod(p))) throw invalid();
        try { return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), CURVE)); }
        catch (GeneralSecurityException error) { throw invalid(); }
    }

    static PrivateKey privateKey(byte[] raw) {
        BigInteger scalar = new BigInteger(1, raw);
        if (raw.length != 32 || scalar.signum() == 0 || scalar.compareTo(CURVE.getOrder()) >= 0) throw invalid();
        try { return KeyFactory.getInstance("EC").generatePrivate(new ECPrivateKeySpec(scalar, CURVE)); }
        catch (GeneralSecurityException error) { throw invalid(); }
    }

    static byte[] publicBytes(PublicKey key) {
        ECPoint point = ((ECPublicKey) key).getW();
        return ByteBuffer.allocate(65).put((byte) 4).put(unsigned(point.getAffineX())).put(unsigned(point.getAffineY())).array();
    }

    private static byte[] unsigned(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] result = new byte[32];
        System.arraycopy(raw, Math.max(0, raw.length - 32), result, Math.max(0, 32 - raw.length), Math.min(32, raw.length));
        return result;
    }

    static KeyPair newKeyPair() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
        return generator.generateKeyPair();
    }

    public static byte[] encrypt(byte[] plaintext, String p256dh, String auth) throws GeneralSecurityException {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return encrypt(plaintext, decode(p256dh, 65), decode(auth, 16), salt, newKeyPair());
    }

    static byte[] encrypt(byte[] plaintext, byte[] receiver, byte[] auth, byte[] salt, KeyPair sender)
            throws GeneralSecurityException {
        if (plaintext.length > 3993 || auth.length != 16 || salt.length != 16) throw invalid();
        byte[] senderPublic = publicBytes(sender.getPublic());
        Derived keys = derive(receiver, auth, salt, sender.getPrivate(), senderPublic);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keys.cek(), "AES"), new GCMParameterSpec(128, keys.nonce()));
        byte[] padded = Arrays.copyOf(plaintext, plaintext.length + 1);
        padded[plaintext.length] = 2;
        byte[] encrypted = cipher.doFinal(padded);
        return ByteBuffer.allocate(86 + encrypted.length).put(salt).putInt(4096).put((byte) 65)
                .put(senderPublic).put(encrypted).array();
    }

    record Derived(byte[] shared, byte[] prkKey, byte[] ikm, byte[] prk, byte[] cek, byte[] nonce) {
        @Override public String toString() { return "Derived[redacted]"; }
    }

    static Derived derive(byte[] receiver, byte[] auth, byte[] salt, PrivateKey sender, byte[] senderPublic)
            throws GeneralSecurityException {
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(sender);
        agreement.doPhase(publicKey(receiver), true);
        byte[] shared = agreement.generateSecret();
        byte[] prkKey = hmac(auth, shared);
        byte[] prefix = "WebPush: info\0".getBytes(StandardCharsets.US_ASCII);
        byte[] info = ByteBuffer.allocate(prefix.length + 131).put(prefix).put(receiver).put(senderPublic).put((byte) 1).array();
        byte[] ikm = hmac(prkKey, info);
        byte[] prk = hmac(salt, ikm);
        byte[] cek = Arrays.copyOf(hmac(prk, "Content-Encoding: aes128gcm\0\1".getBytes(StandardCharsets.US_ASCII)), 16);
        byte[] nonce = Arrays.copyOf(hmac(prk, "Content-Encoding: nonce\0\1".getBytes(StandardCharsets.US_ASCII)), 12);
        return new Derived(shared, prkKey, ikm, prk, cek, nonce);
    }

    private static byte[] hmac(byte[] key, byte[] value) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(value);
    }

    static String authorization(PushConfig config, URI endpoint, Instant now) throws GeneralSecurityException {
        String header = encode("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.US_ASCII));
        String origin = "https://" + endpoint.getHost() + (endpoint.getPort() == -1 || endpoint.getPort() == 443 ? "" : ":" + endpoint.getPort());
        String claims = Json.createObjectBuilder().add("aud", origin).add("exp", now.plusSeconds(3600).getEpochSecond())
                .add("sub", config.subject()).build().toString();
        String signingInput = header + "." + encode(claims.getBytes(StandardCharsets.UTF_8));
        Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
        signer.initSign(config.privateKey(), RANDOM);
        signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return "vapid t=" + signingInput + "." + encode(signer.sign()) + ", k=" + config.publicKey();
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid push key"); }
}
