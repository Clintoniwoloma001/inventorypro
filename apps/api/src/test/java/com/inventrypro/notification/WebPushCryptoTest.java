package com.inventrypro.notification;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;

import static com.inventrypro.notification.WebPushCrypto.b64;
import static com.inventrypro.notification.WebPushCrypto.decode;
import static org.assertj.core.api.Assertions.assertThat;

class WebPushCryptoTest {

    /** The worked example in RFC 8291, appendix A. */
    @Test
    void encryptsTheRfc8291Example() throws Exception {
        KeyPair as = new KeyPair(
                WebPushCrypto.publicKey(decode("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8")),
                WebPushCrypto.privateKey(decode("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw")));
        byte[] body = WebPushCrypto.encrypt(
                "When I grow up, I want to be a watermelon".getBytes(StandardCharsets.UTF_8),
                decode("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"),
                decode("BTBZMqHH6r4Tts7J_aSIgg"), as, decode("DGv6ra1nlYgDCS1FRnbzlw"));
        assertThat(b64(body)).isEqualTo(
                "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN");
    }

    @Test
    void vapidTokenIsAVerifiableEs256Jwt() throws Exception {
        KeyPair k = WebPushCrypto.generateKeyPair();
        String pub = b64(WebPushCrypto.rawPublic((ECPublicKey) k.getPublic()));
        String priv = b64(WebPushCrypto.rawPrivate((ECPrivateKey) k.getPrivate()));
        String header = WebPushCrypto.vapidAuthorization("https://fcm.googleapis.com", "mailto:ops@example.com", pub, priv, 1_900_000_000L);

        assertThat(header).startsWith("vapid t=").endsWith(", k=" + pub);
        String jwt = header.substring("vapid t=".length(), header.indexOf(", k="));
        String[] parts = jwt.split("\\.");
        assertThat(new String(decode(parts[0]), StandardCharsets.UTF_8)).isEqualTo("{\"typ\":\"JWT\",\"alg\":\"ES256\"}");
        assertThat(new String(decode(parts[1]), StandardCharsets.UTF_8))
                .isEqualTo("{\"aud\":\"https://fcm.googleapis.com\",\"exp\":1900000000,\"sub\":\"mailto:ops@example.com\"}");
        byte[] sig = decode(parts[2]);
        assertThat(sig).hasSize(64);

        Signature v = Signature.getInstance("SHA256withECDSAinP1363Format");
        v.initVerify(WebPushCrypto.publicKey(decode(pub)));
        v.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(v.verify(sig)).isTrue();
    }

    @Test
    void rejectsKeysThatAreNotP256Points() {
        assertThat(WebPushCrypto.validPublicKey("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4")).isTrue();
        assertThat(WebPushCrypto.validPublicKey("not-a-key")).isFalse();
        assertThat(WebPushCrypto.validPublicKey(b64(new byte[65]))).isFalse();
    }
}
