package dev.wallpaperhub.platform.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class IdempotencyKeyTest {

    @Test
    void aKeyHasOneToSixtyFourLettersDigitsDashesAndUnderscores() {
        String uuid = "6b0a3f6e-91c4-4f3a-8d2b-0c1f5e7a9d44";
        assertThat(IdempotencyKey.isValid(uuid)).isTrue();
        assertThat(IdempotencyKey.isValid("a")).isTrue();
        assertThat(IdempotencyKey.isValid("a".repeat(64))).isTrue();
        assertThat(IdempotencyKey.isValid("snake_case-Key9")).isTrue();
    }

    @Test
    void anythingElseIsNotAKey() {
        assertThat(IdempotencyKey.isValid(null)).isFalse();
        assertThat(IdempotencyKey.isValid("")).isFalse();
        assertThat(IdempotencyKey.isValid("a".repeat(65))).isFalse();
        assertThat(IdempotencyKey.isValid("with space")).isFalse();
        assertThat(IdempotencyKey.isValid("line\nbreak")).isFalse();
        assertThat(IdempotencyKey.isValid("k:ey")).isFalse();
    }

    @Test
    void theHashOfARequestIsTheSha256InHex() {
        assertThat(IdempotencyKey.requestHash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
