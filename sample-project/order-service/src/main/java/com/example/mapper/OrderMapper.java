package com.example.mapper;

import org.apache.ibatis.annotations.*;

import java.util.Map;

@Mapper
public interface OrderMapper {

    @Select("SELECT * FROM orders WHERE id = #{id}")
    Map<String, Object> findById(@Param("id") Long id);

    @Insert("INSERT INTO orders (user_id, amount, status) VALUES (#{userId}, #{amount}, 'CREATED')")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Map<String, Object> order);

    @Update("UPDATE orders SET status = #{status}, amount = #{amount} WHERE id = #{id}")
    int update(Map<String, Object> order);

    @Delete("DELETE FROM orders WHERE id = #{id}")
    int deleteById(@Param("id") Long id);
}
