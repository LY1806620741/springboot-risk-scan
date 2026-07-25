package com.example.service;

import com.example.mapper.OrderMapper;
import com.example.mapper.UserMapper;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Service
public class UserOrderService {

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private RedissonClient redissonClient;

    public Map<String, Object> placeOrderWithUserUpdate(Map<String, Object> order) {
        Long userId = Long.valueOf(order.get("userId").toString());

        Map<String, Object> userUpdate = new HashMap<>();
        userUpdate.put("id", userId);
        userUpdate.put("orderCount", "increment");

        userMapper.update(userUpdate);
        orderMapper.insert(order);

        return order;
    }

    public Map<String, Object> cancelOrder(Long orderId) {
        Map<String, Object> order = orderMapper.findById(orderId);
        if (order == null) {
            throw new RuntimeException("Order not found");
        }

        Long userId = Long.valueOf(order.get("userId").toString());

        RLock orderLock = redissonClient.getLock("order:" + orderId);
        RLock userLock = redissonClient.getLock("user:" + userId);

        try {
            orderLock.lock();
            userLock.lock();

            order.put("status", "CANCELLED");
            orderMapper.update(order);

            Map<String, Object> userUpdate = new HashMap<>();
            userUpdate.put("id", userId);
            userUpdate.put("orderCount", "decrement");
            userMapper.update(userUpdate);

            return order;
        } finally {
            userLock.unlock();
            orderLock.unlock();
        }
    }
}
