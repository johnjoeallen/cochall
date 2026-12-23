package net.classesarecode.triplej.cochall.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RecoveryPinsTests {

    private final org.springframework.security.crypto.password.PasswordEncoder encoder = new PasswordConfig().passwordEncoder();

    @Test
    void withASecretTheDatabaseAloneCannotCheckAGuess() {
        var pins = new RecoveryPins(encoder, "a long random secret");
        String hash = pins.hash("482915");
        assertThat(pins.matches("482915", hash)).isTrue();
        assertThat(pins.matches("482916", hash)).isFalse();
        assertThat(encoder.matches("482915", hash)).as("hashing the PIN alone does not find it").isFalse();
        assertThat(new RecoveryPins(encoder, "another secret").matches("482915", hash)).isFalse();
    }

    @Test
    void withNoSecretAPinStillWorksAfterARestart() {
        String hash = new RecoveryPins(encoder, "").hash("482915");
        assertThat(new RecoveryPins(encoder, "").matches("482915", hash)).isTrue();
    }
}
