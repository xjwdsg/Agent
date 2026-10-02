package io.github.xjwdsg.Mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.xjwdsg.dto.ChatHistory;
import io.github.xjwdsg.dto.Session;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface SessionMapper extends BaseMapper<Session> {
}
