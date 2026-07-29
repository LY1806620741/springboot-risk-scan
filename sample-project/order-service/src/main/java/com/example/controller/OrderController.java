package com.example.controller;

import com.example.common.api.ApiResult;
import com.example.common.constant.ErrorCode;
import com.example.service.OrderService;
import com.example.service.UserOrderService;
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
    public ApiResult placeOrder(@RequestBody Map<String, Object> order) {
        try {
            return ApiResult.success().put("order", userOrderService.placeOrderWithUserUpdate(order));
        } catch (RuntimeException e) {
            return ApiResult.fail(ErrorCode.INTERNAL_ERROR, e.getMessage());
        }
    }

    @PostMapping("/{id}/cancel")
    public ApiResult cancelOrder(@PathVariable Long id) {
        try {
            return ApiResult.success().put("order", userOrderService.cancelOrder(id));
        } catch (RuntimeException e) {
            return ApiResult.fail(ErrorCode.NOT_FOUND, e.getMessage());
        }
    }

    @GetMapping("/{id}")
    public ApiResult getOrder(@PathVariable Long id) {
        Map<String, Object> order = orderService.getOrder(id);
        if (order == null) {
            return ApiResult.fail(ErrorCode.NOT_FOUND, "Order not found");
        }
        return ApiResult.success().put("order", order);
    }
}
