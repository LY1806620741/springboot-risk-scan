package com.example.service;

import com.example.mapper.OrderMapper;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

@Service
public class OrderService {

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private RedissonClient redissonClient;

    private static Map<Long, Map<String, Object>> orderCache = new HashMap<>();

    public Map<String, Object> getOrder(Long id) {
        if (orderCache.containsKey(id)) {
            return orderCache.get(id);
        }
        Map<String, Object> order = orderMapper.findById(id);
        if (order != null) {
            orderCache.put(id, order);
        }
        return order;
    }

    public void updateOrderWithLock(Long id, Map<String, Object> orderData) {
        RLock lock = redissonClient.getLock("order:update:" + id);
        lock.lock();

        orderData.put("id", id);
        orderMapper.update(orderData);
        orderCache.put(id, orderData);
    }

    public static Map<Long, Map<String, Object>> getOrderCache() {
        return orderCache;
    }
}
