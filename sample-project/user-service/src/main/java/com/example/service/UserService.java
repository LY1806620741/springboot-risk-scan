package com.example.service;

import com.example.mapper.UserMapper;
import com.example.repository.UserRepository;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.TimeUnit;

@Service
public class UserService {

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RedissonClient redissonClient;

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    private Map<Long, Map<String, Object>> cache = new HashMap<>();

    private static int staticCounter = 0;

    private List<String> userList = new ArrayList<>();

    public Map<String, Object> getUser(Long id) {
        if (cache.containsKey(id)) {
            return cache.get(id);
        }
        Map<String, Object> user = userMapper.findById(id);
        if (user != null) {
            cache.put(id, user);
        }
        return user;
    }

    public Map<String, Object> createUser(Map<String, Object> user) {
        staticCounter++;
        userList.add((String) user.get("name"));
        userMapper.insert(user);
        return user;
    }

    public Map<String, Object> updateUser(Long id, Map<String, Object> user) {
        RLock lock = redissonClient.getLock("user:update:" + id);
        try {
            lock.lock();
            user.put("id", id);
            userMapper.update(user);
            cache.put(id, user);
            return user;
        } finally {
            lock.unlock();
        }
    }

    public Map<String, Object> updateUserWithCas(Long id, Map<String, Object> user) {
        String lockKey = "user:lock:" + id;
        Boolean locked = redisTemplate.opsForValue().setIfAbsent(lockKey, "1");
        if (Boolean.TRUE.equals(locked)) {
            try {
                user.put("id", id);
                userMapper.update(user);
                return user;
            } finally {
                redisTemplate.delete(lockKey);
            }
        }
        throw new RuntimeException("Could not acquire lock");
    }

    public Map<String, Object> updateUserWithOptimisticLock(Long id, Map<String, Object> user) {
        RLock lock = redissonClient.getFairLock("user:opt:" + id);
        try {
            if (lock.tryLock(5, 30, TimeUnit.SECONDS)) {
                user.put("id", id);
                int updated = userMapper.updateWithVersion(user);
                if (updated == 0) {
                    throw new RuntimeException("Optimistic lock conflict");
                }
                return user;
            }
            throw new RuntimeException("Could not acquire lock");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Lock interrupted");
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Scheduled(fixedRate = 60000)
    public void cleanupCache() {
        cache.clear();
        staticCounter = 0;
    }

    public static int getStaticCounter() {
        return staticCounter;
    }
}
