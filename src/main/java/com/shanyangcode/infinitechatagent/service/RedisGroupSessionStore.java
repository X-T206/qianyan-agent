package com.shanyangcode.infinitechatagent.service;

import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.stereotype.Service;
import redis.clients.jedis.JedisPooled;

@Service
public class RedisGroupSessionStore implements GroupSessionStore {

    @Resource(name = "groupRedis")
    private JedisPooled redis;

    @Override
    public void save(String tokenHash, String userId, long ttlSeconds) {
        redis.setex("group:session:" + tokenHash, ttlSeconds, userId);
    }

    @Override
    public String userId(String tokenHash) {
        return redis.get("group:session:" + tokenHash);
    }

    @Override
    public void delete(String tokenHash) {
        redis.del("group:session:" + tokenHash);
    }

    @Override
    public boolean allowAttempt(String key, int limit, int seconds) {
        Object count = redis.eval(
            "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],ARGV[1]) end; return n",
            List.of("group:rate:" + key),
            List.of(String.valueOf(seconds))
        );
        return ((Number) count).longValue() <= limit;
    }
}
