package com.example.service;

import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

@Service
public class OrderService {

    private static Map<Long, Map<String, Object>> orderCache = new HashMap<>();

    public Map<String, Object> getOrder(Long id) {
        if (orderCache.containsKey(id)) {
            return orderCache.get(id);
        }
        return null;
    }

    public void updateOrderWithLock(Long id, Map<String, Object> orderData) {
        orderCache.put(id, orderData);
    }

    public static Map<Long, Map<String, Object>> getOrderCache() {
        return orderCache;
    }
}
