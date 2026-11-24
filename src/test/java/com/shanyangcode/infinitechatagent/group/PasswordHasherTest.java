package com.shanyangcode.infinitechatagent.group;

import static org.assertj.core.api.Assertions.assertThat;

import com.shanyangcode.infinitechatagent.service.PasswordHasher;
import org.junit.jupiter.api.Test;

class PasswordHasherTest {

    @Test
    void saltedHashesVerifyAndRejectWrongOrMalformedPasswords() {
        var hasher = new PasswordHasher();
        String first = hasher.hash("password-for-tests");
        String second = hasher.hash("password-for-tests");
        assertThat(first).isNotEqualTo(second).doesNotContain("password-for-tests");
        assertThat(hasher.matches("password-for-tests", first)).isTrue();
        assertThat(hasher.matches("wrong-password", first)).isFalse();
        assertThat(hasher.matches("password-for-tests", "invalid")).isFalse();
        assertThat(hasher.matches(null, first)).isFalse();
    }
}
