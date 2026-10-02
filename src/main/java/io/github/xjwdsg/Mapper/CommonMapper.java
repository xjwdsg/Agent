package io.github.xjwdsg.Mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.xjwdsg.dto.User;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface CommonMapper extends BaseMapper<User> {
    int selectByUnameAndPwdFromUser(@Param("username") String username,@Param("password") String pwd);
    Integer selectIdByUsername(@Param("username") String username);
}
