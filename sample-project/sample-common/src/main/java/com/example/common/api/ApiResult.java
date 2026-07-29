package com.example.common.api;

import java.util.HashMap;
import java.util.Map;

/**
 * Standard API response wrapper shared across sample services.
 *
 * <p>Kept dependency-free (plain Map-like structure) so it can be used by both
 * order-service and user-service without dragging in extra contracts.</p>
 */
public class ApiResult {

    private int code;
    private String message;
    private Map<String, Object> data;

    public ApiResult() {
        this.data = new HashMap<>();
    }

    public ApiResult(int code, String message) {
        this();
        this.code = code;
        this.message = message;
    }

    public static ApiResult success() {
        return new ApiResult(0, "OK");
    }

    public static ApiResult fail(int code, String message) {
        return new ApiResult(code, message);
    }

    public ApiResult put(String key, Object value) {
        this.data.put(key, value);
        return this;
    }

    public int getCode() { return code; }
    public void setCode(int code) { this.code = code; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public Map<String, Object> getData() { return data; }
    public void setData(Map<String, Object> data) { this.data = data; }
}
