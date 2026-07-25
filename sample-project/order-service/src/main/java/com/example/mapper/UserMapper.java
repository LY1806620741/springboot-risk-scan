package com.example.mapper;

import org.apache.ibatis.annotations.*;

import java.util.Map;

@Mapper
public interface UserMapper {

    @Select("SELECT * FROM users WHERE id = #{id}")
    Map<String, Object> findById(@Param("id") Long id);

    @Update("UPDATE users SET name = #{name}, order_count = order_count + 1 WHERE id = #{id}")
    int update(Map<String, Object> user);
}
