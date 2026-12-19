package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class DataEaseClientTest {

    /** Builds a /dekey payload the way DataEase RsaUtils#publicKey does and logs in against it. */
    @Test
    void decodesDekeyAndEncryptsCredentialsTheServerCanDecrypt() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        String publicKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        String aesKey = "abcdEFGH12345678";
        Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
        aes.init(
                Cipher.ENCRYPT_MODE,
                new SecretKeySpec(aesKey.getBytes(StandardCharsets.UTF_8), "AES"),
                new IvParameterSpec("0000000000000000".getBytes(StandardCharsets.UTF_8)));
        String dekey =
                Base64.getEncoder()
                                .encodeToString(
                                        aes.doFinal(publicKey.getBytes(StandardCharsets.UTF_8)))
                        + Base64.getUrlEncoder()
                                .encodeToString("-pk_separator-".getBytes(StandardCharsets.UTF_8))
                        + aesKey;

        String secret = DataEaseClient.rsa("DataEase@123456", DataEaseClient.publicKey(dekey));

        Cipher rsa = Cipher.getInstance("RSA");
        rsa.init(Cipher.DECRYPT_MODE, pair.getPrivate());
        assertThat(
                        new String(
                                rsa.doFinal(Base64.getDecoder().decode(secret)),
                                StandardCharsets.UTF_8))
                .isEqualTo("DataEase@123456");
    }
}
