package com.example.common.auth;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PasswordHasherTests {

    @Test
    void hashesAreVerifiable() {
        String hash = PasswordHasher.hash("student123");
        assertThat(PasswordHasher.matches("student123", hash)).isTrue();
    }

    @Test
    void wrongPasswordIsRejected() {
        String hash = PasswordHasher.hash("student123");
        assertThat(PasswordHasher.matches("student124", hash)).isFalse();
        assertThat(PasswordHasher.matches("", hash)).isFalse();
        assertThat(PasswordHasher.matches("STUDENT123", hash)).isFalse();
    }

    @Test
    void sameInputProducesDifferentHashesBecauseSaltIsRandom() {
        assertThat(PasswordHasher.hash("same-password")).isNotEqualTo(PasswordHasher.hash("same-password"));
    }

    @Test
    void storedHashFormatIsSelfDescribing() {
        assertThat(PasswordHasher.hash("x")).startsWith("pbkdf2_sha256$120000$");
    }

    /**
     * The seeded demo rows and any legacy row created before login existed have
     * password_hash = NULL. Such an account must never be loggable.
     */
    @Test
    void unusableStoredHashesNeverMatch() {
        assertThat(PasswordHasher.matches("anything", null)).isFalse();
        assertThat(PasswordHasher.matches("anything", "")).isFalse();
        assertThat(PasswordHasher.matches("anything", "not-a-hash")).isFalse();
        assertThat(PasswordHasher.matches("anything", "bcrypt$1$abc$def")).isFalse();
        assertThat(PasswordHasher.matches("anything", "pbkdf2_sha256$0$$")).isFalse();
        assertThat(PasswordHasher.matches("anything", "pbkdf2_sha256$120000$notbase64!$x")).isFalse();
        assertThat(PasswordHasher.matches(null, PasswordHasher.hash("x"))).isFalse();
    }

    @Test
    void hashesFromSeedDataAreAccepted() {
        // The exact literals committed in data.sql, so a bad copy/paste there fails the build.
        assertThat(PasswordHasher.matches(
                "student123",
                "pbkdf2_sha256$120000$T9FPZolvD9LltalRW8KuEg==$216KOxx7MxTYk2lC5guIAxUnCvmg4tFzubKijoPxPPY="
        )).isTrue();
        assertThat(PasswordHasher.matches(
                "teacher123",
                "pbkdf2_sha256$120000$tuGecQ/1/VJ2JNFYe2zyHw==$izMmv+nzJBpO7Y+mX0Jfm5smasaaQ3Mzum2tsKKLh/0="
        )).isTrue();
    }
}
