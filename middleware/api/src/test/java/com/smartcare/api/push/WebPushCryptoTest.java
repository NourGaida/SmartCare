package com.smartcare.api.push;

import org.junit.jupiter.api.Test;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.*;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WebPushCryptoTest {
    private static byte[] b(String encoded) { return Base64.getUrlDecoder().decode(encoded); }

    @Test void appendixAByteForByteIncludingEveryIntermediateAndFullBody() throws Exception {
        byte[] salt = b("DGv6ra1nlYgDCS1FRnbzlw");
        KeyPair sender = new KeyPair(WebPushCrypto.publicKey(b(PushFixtures.PUBLIC)), WebPushCrypto.privateKey(b(PushFixtures.PRIVATE)));
        var keys = WebPushCrypto.derive(b(PushFixtures.RECEIVER), b(PushFixtures.AUTH), salt, sender.getPrivate(), b(PushFixtures.PUBLIC));
        assertArrayEquals(b("kyrL1jIIOHEzg3sM2ZWRHDRB62YACZhhSlknJ672kSs"), keys.shared());
        assertArrayEquals(b("Snr3JMxaHVDXHWJn5wdC52WjpCtd2EIEGBykDcZW32k"), keys.prkKey());
        assertArrayEquals(b("S4lYMb_L0FxCeq0WhDx813KgSYqU26kOyzWUdsXYyrg"), keys.ikm());
        assertArrayEquals(b("09_eUZGrsvxChDCGRCdkLiDXrReGOEVeSCdCcPBSJSc"), keys.prk());
        assertArrayEquals(b("oIhVW04MRdy2XN9CiKLxTg"), keys.cek());
        assertArrayEquals(b("4h_95klXJ5E_qnoN"), keys.nonce());
        byte[] plaintext = "When I grow up, I want to be a watermelon".getBytes(StandardCharsets.US_ASCII);
        byte[] body = WebPushCrypto.encrypt(plaintext, b(PushFixtures.RECEIVER), b(PushFixtures.AUTH), salt, sender);
        assertArrayEquals(b("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8"), Arrays.copyOf(body, 86));
        assertArrayEquals(b("8pfeW0KbunFT06SuDKoJH9Ql87S1QUrdirN6GcG7sFz1y1sqLgVi1VhjVkHsUoEsbI_0LpXMuGvnzQ"), Arrays.copyOfRange(body, 86, body.length));
        assertArrayEquals(b("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN"), body);
    }

    @Test void vapidSignatureVerifiesWithTheAdvertisedKeyAndCorrectClaims() throws Exception {
        Instant now = Instant.parse("2026-12-07T10:00:00Z");
        String header = WebPushCrypto.authorization(PushFixtures.config(), URI.create("https://fcm.googleapis.com/private/path"), now);
        String[] tokens = header.substring("vapid t=".length()).split(", k=");
        assertEquals(PushFixtures.PUBLIC, tokens[1]);
        String[] jwt = tokens[0].split("\\.");
        assertEquals("{\"typ\":\"JWT\",\"alg\":\"ES256\"}", new String(b(jwt[0]), StandardCharsets.UTF_8));
        var claims = jakarta.json.Json.createReader(new java.io.StringReader(new String(b(jwt[1]), StandardCharsets.UTF_8))).readObject();
        assertEquals("https://fcm.googleapis.com", claims.getString("aud"));
        assertEquals(now.getEpochSecond() + 3600, claims.getJsonNumber("exp").longValue());
        assertEquals(PushFixtures.SUBJECT, claims.getString("sub"));
        Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(WebPushCrypto.publicKey(b(tokens[1])));
        verifier.update((jwt[0] + "." + jwt[1]).getBytes(StandardCharsets.US_ASCII));
        assertEquals(64, b(jwt[2]).length);
        assertTrue(verifier.verify(b(jwt[2])));
    }

    /** Receiver-side implementation, used to check exact application plaintext in dispatch tests. */
    static byte[] decrypt(byte[] body) throws Exception {
        ByteBuffer input = ByteBuffer.wrap(body);
        byte[] salt = new byte[16]; input.get(salt);
        assertEquals(4096, input.getInt()); assertEquals(65, Byte.toUnsignedInt(input.get()));
        byte[] sender = new byte[65]; input.get(sender);
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(WebPushCrypto.privateKey(b(PushFixtures.RECEIVER_PRIVATE)));
        agreement.doPhase(WebPushCrypto.publicKey(sender), true);
        byte[] prkKey = hmac(b(PushFixtures.AUTH), agreement.generateSecret());
        byte[] label = "WebPush: info\0".getBytes(StandardCharsets.US_ASCII);
        byte[] info = ByteBuffer.allocate(label.length + 131).put(label).put(b(PushFixtures.RECEIVER)).put(sender).put((byte) 1).array();
        byte[] prk = hmac(salt, hmac(prkKey, info));
        byte[] cek = Arrays.copyOf(hmac(prk, "Content-Encoding: aes128gcm\0\1".getBytes(StandardCharsets.US_ASCII)), 16);
        byte[] nonce = Arrays.copyOf(hmac(prk, "Content-Encoding: nonce\0\1".getBytes(StandardCharsets.US_ASCII)), 12);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] plaintext = cipher.doFinal(Arrays.copyOfRange(body, 86, body.length));
        assertEquals(2, plaintext[plaintext.length - 1]);
        return Arrays.copyOf(plaintext, plaintext.length - 1);
    }
    private static byte[] hmac(byte[] key, byte[] value) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(key, "HmacSHA256")); return mac.doFinal(value);
    }
}
