package com.shanyangcode.infinitechatagent.service;

public interface GroupSessionStore {
    void save(String tokenHash, String userId, long ttlSeconds);
    String userId(String tokenHash);
    void delete(String tokenHash);
    boolean allowAttempt(String key, int limit, int seconds);
}
