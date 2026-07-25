package com.example.controller;

import com.example.service.UserOrderService;
import com.example.service.OrderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/orders")
public class OrderController {

    @Autowired
    private UserOrderService userOrderService;

    @Autowired
    private OrderService orderService;

    @PostMapping("/place")
    public Map<String, Object> placeOrder(@RequestBody Map<String, Object> order) {
        return userOrderService.placeOrderWithUserUpdate(order);
    }

    @PostMapping("/{id}/cancel")
    public Map<String, Object> cancelOrder(@PathVariable Long id) {
        return userOrderService.cancelOrder(id);
    }

    @GetMapping("/{id}")
    public Map<String, Object> getOrder(@PathVariable Long id) {
        return orderService.getOrder(id);
    }
}
