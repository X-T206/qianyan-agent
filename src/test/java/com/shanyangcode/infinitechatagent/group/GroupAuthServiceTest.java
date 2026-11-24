package com.shanyangcode.infinitechatagent.group;

import static org.assertj.core.api.Assertions.*;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.common.GroupJson;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.service.*;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class GroupAuthServiceTest {

    private GroupAuthService auth;
    private final Map<String, String> sessions = new ConcurrentHashMap<>();
    private GroupRequests.Auth registration;

    @BeforeEach
    void setUp() {
        GroupServiceTest fixture = new GroupServiceTest();
        fixture.setUp();
        auth = new GroupAuthService();
        ReflectionTestUtils.setField(auth, "groupRepository", fixture.repository);
        ReflectionTestUtils.setField(auth, "passwordHasher", new PasswordHasher());
        ReflectionTestUtils.setField(
            auth,
            "groupSessionStore",
            new GroupSessionStore() {
                public void save(String hash, String id, long ttl) {
                    sessions.put(hash, id);
                }

                public String userId(String hash) {
                    return sessions.get(hash);
                }

                public void delete(String hash) {
                    sessions.remove(hash);
                }

                public boolean allowAttempt(String key, int limit, int seconds) {
                    return true;
                }
            }
        );
        registration = new GroupRequests.Auth();
        registration.setUsername("New_User");
        registration.setDisplayName("测试成员");
        registration.setPassword("a-valid-test-password");
    }

    @Test
    void userIdentityComesFromAServerSideSessionAndTokensAreHashedAtRest() {
        var user = auth.register(registration, "127.0.0.1");
        assertThat(user.getUsername()).isEqualTo("new_user");
        assertThat(GroupJson.write(user)).doesNotContain("passwordHash", user.getPasswordHash());
        String token = auth.createSession(user);
        assertThat(sessions).doesNotContainKey(token).containsKey(GroupAuthService.digest(token));
        assertThat(auth.authenticate(token).getId()).isEqualTo(user.getId());
        auth.logout(token);
        assertThatThrownBy(() -> auth.authenticate(token)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> auth.authenticate("forged")).isInstanceOf(BusinessException.class);
    }

    @Test
    void duplicateRegistrationAndInvalidCredentialsAreRejected() {
        auth.register(registration, "127.0.0.1");
        assertThatThrownBy(() -> auth.register(registration, "127.0.0.1")).isInstanceOf(BusinessException.class);
        assertThat(auth.login(registration, "127.0.0.1").getUsername()).isEqualTo("new_user");
        registration.setPassword("wrong-password");
        assertThatThrownBy(() -> auth.login(registration, "127.0.0.1")).isInstanceOf(BusinessException.class);
    }
}
