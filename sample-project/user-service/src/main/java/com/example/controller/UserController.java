package com.example.controller;

import com.example.common.api.ApiResult;
import com.example.common.constant.ErrorCode;
import com.example.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/users")
public class UserController {

    @Autowired
    private UserService userService;

    /**
     * NOTE: instance mutable state in a Spring singleton - the risk scanner should
     * flag this as a concurrency risk (shared mutable state, non-thread-safe).
     */
    private int requestCount = 0;

    @GetMapping("/{id}")
    public ApiResult getUser(@PathVariable Long id) {
        requestCount++;
        Map<String, Object> user = userService.getUser(id);
        if (user == null) {
            return ApiResult.fail(ErrorCode.NOT_FOUND, "User not found");
        }
        return ApiResult.success().put("user", user).put("requestCount", requestCount);
    }

    @PostMapping
    public ApiResult createUser(@RequestBody Map<String, Object> user) {
        requestCount++;
        return ApiResult.success().put("user", userService.createUser(user));
    }

    @PutMapping("/{id}")
    public ApiResult updateUser(@PathVariable Long id, @RequestBody Map<String, Object> user) {
        requestCount++;
        return ApiResult.success().put("user", userService.updateUser(id, user));
    }

    @PutMapping("/{id}/cas")
    public ApiResult updateUserWithCas(@PathVariable Long id, @RequestBody Map<String, Object> user) {
        try {
            return ApiResult.success().put("user", userService.updateUserWithCas(id, user));
        } catch (RuntimeException e) {
            return ApiResult.fail(ErrorCode.LOCK_BUSY, e.getMessage());
        }
    }

    @PutMapping("/{id}/optimistic")
    public ApiResult updateUserWithOptimisticLock(@PathVariable Long id, @RequestBody Map<String, Object> user) {
        try {
            return ApiResult.success().put("user", userService.updateUserWithOptimisticLock(id, user));
        } catch (RuntimeException e) {
            return ApiResult.fail(ErrorCode.OPT_LOCK_FAIL, e.getMessage());
        }
    }

    public int getRequestCount() {
        return requestCount;
    }
}
