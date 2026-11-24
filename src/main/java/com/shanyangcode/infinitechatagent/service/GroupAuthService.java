package com.shanyangcode.infinitechatagent.service;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.common.ErrorCode;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.User;
import com.shanyangcode.infinitechatagent.repository.GroupRepository;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
public class GroupAuthService {

    public static final long SESSION_TTL = 86_400;
    public static final String COOKIE_NAME = "qianyan_session";
    public static final String USER_ATTRIBUTE = "group.authenticatedUser";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Resource
    private GroupRepository groupRepository;

    @Resource
    private GroupSessionStore groupSessionStore;

    @Resource
    private PasswordHasher passwordHasher;

    public User register(GroupRequests.Auth request, String remoteAddress) {
        throttle("register:" + remoteAddress, 5);
        String username = username(request.getUsername());
        if (
            request.getPassword() == null || request.getPassword().length() < 8 || request.getPassword().length() > 128
        ) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "密码长度应为 8～128 个字符");
        }
        String displayName = request.getDisplayName() == null ? username : request.getDisplayName().trim();
        if (displayName.isBlank() || displayName.length() > 40) throw new BusinessException(
            ErrorCode.PARAMS_ERROR,
            "昵称长度应为 1～40 个字符"
        );
        User user = new User();
        user.setId(UUID.randomUUID().toString());
        user.setUsername(username);
        user.setDisplayName(displayName);
        user.setPasswordHash(passwordHasher.hash(request.getPassword()));
        user.setCreatedAt(Instant.now());
        try {
            groupRepository.insertUser(user);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.USER_ALREADY_EXISTS, "用户名已存在");
        }
        return user;
    }

    public User login(GroupRequests.Auth request, String remoteAddress) {
        throttle("login:" + remoteAddress, 10);
        String username = username(request.getUsername());
        throttle("account:" + username, 10);
        User user = groupRepository.userByUsername(username);
        if (user == null || !passwordHasher.matches(request.getPassword(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.LOGIN_ERROR);
        }
        return user;
    }

    public String createSession(User user) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        groupSessionStore.save(digest(token), user.getId(), SESSION_TTL);
        return token;
    }

    public User authenticate(String token) {
        if (token == null || token.length() < 32 || token.length() > 128) throw new BusinessException(
            ErrorCode.NOT_LOGIN_ERROR
        );
        String userId = groupSessionStore.userId(digest(token));
        User user = userId == null ? null : groupRepository.user(userId);
        if (user == null) throw new BusinessException(ErrorCode.TOKEN_EXPIRED);
        return user;
    }

    public void logout(String token) {
        if (token != null) groupSessionStore.delete(digest(token));
    }

    public void throttle(String key, int limit) {
        if (!groupSessionStore.allowAttempt(digest(key), limit, 60)) {
            throw new BusinessException(ErrorCode.SYSTEM_BUSY, "操作过于频繁，请稍后再试");
        }
    }

    public static String digest(String text) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))
            );
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String username(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_]{3,32}")) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "用户名应为 3～32 位字母、数字或下划线");
        }
        return value.toLowerCase(Locale.ROOT);
    }
}
