package com.example.mapper;

import org.apache.ibatis.annotations.*;

import java.util.Map;

@Mapper
public interface UserMapper {

    @Select("SELECT * FROM users WHERE id = #{id}")
    Map<String, Object> findById(@Param("id") Long id);

    @Insert("INSERT INTO users (name, email, version) VALUES (#{name}, #{email}, 1)")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Map<String, Object> user);

    @Update("UPDATE users SET name = #{name}, email = #{email} WHERE id = #{id}")
    int update(Map<String, Object> user);

    @Update("UPDATE users SET name = #{name}, email = #{email}, version = version + 1 WHERE id = #{id} AND version = #{version}")
    int updateWithVersion(Map<String, Object> user);

    @Delete("DELETE FROM users WHERE id = #{id}")
    int deleteById(@Param("id") Long id);
}
