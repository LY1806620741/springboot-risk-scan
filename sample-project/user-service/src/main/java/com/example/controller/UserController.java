package com.example.controller;

import com.example.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/users")
public class UserController {

    @Autowired
    private UserService userService;

    private int requestCount = 0;

    @GetMapping("/{id}")
    public Map<String, Object> getUser(@PathVariable Long id) {
        requestCount++;
        return userService.getUser(id);
    }

    @PostMapping
    public Map<String, Object> createUser(@RequestBody Map<String, Object> user) {
        requestCount++;
        return userService.createUser(user);
    }

    @PutMapping("/{id}")
    public Map<String, Object> updateUser(@PathVariable Long id, @RequestBody Map<String, Object> user) {
        requestCount++;
        return userService.updateUser(id, user);
    }

    @PutMapping("/{id}/cas")
    public Map<String, Object> updateUserWithCas(@PathVariable Long id, @RequestBody Map<String, Object> user) {
        return userService.updateUserWithCas(id, user);
    }

    @PutMapping("/{id}/optimistic")
    public Map<String, Object> updateUserWithOptimisticLock(@PathVariable Long id, @RequestBody Map<String, Object> user) {
        return userService.updateUserWithOptimisticLock(id, user);
    }

    public int getRequestCount() {
        return requestCount;
    }
}
