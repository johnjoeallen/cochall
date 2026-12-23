package net.classesarecode.triplej.cochall.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Hashes and checks recovery PINs. There are only a million of them, so a slow hash alone would not protect a copy of the database:
 * the PIN is first keyed with {@code COCHALL_SECRET}, which is not in the database, and the result is what is hashed. Changing the
 * secret therefore invalidates every PIN. With no secret set the PIN is hashed as it is: the random key used for SSH keys then
 * would lose every PIN at each restart.
 */
@Component
class RecoveryPins {

    private final PasswordEncoder encoder;
    private final byte[] key; // null when no secret is set

    RecoveryPins(PasswordEncoder encoder, @Value("${shellogue.secret:}") String secret) {
        this.encoder = encoder;
        this.key = secret == null || secret.isBlank() ? null
                : hmac(secret.getBytes(StandardCharsets.UTF_8), "cochall recovery pin"); // a key of its own, not the one that encrypts SSH keys
    }

    String hash(String pin) { return encoder.encode(keyed(pin)); }

    boolean matches(String pin, String hash) { return pin != null && hash != null && encoder.matches(keyed(pin), hash); }

    private String keyed(String pin) { return key == null ? pin : Base64.getEncoder().encodeToString(hmac(key, pin)); }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
