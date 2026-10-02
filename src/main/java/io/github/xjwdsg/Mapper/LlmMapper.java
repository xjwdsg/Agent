package io.github.xjwdsg.Mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.xjwdsg.dto.Chat;
import io.github.xjwdsg.dto.Session;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.sql.Date;
import java.util.List;

@Mapper
public interface LlmMapper extends BaseMapper<Chat> {
    List<Session> history(Integer id);
    @Select("SELECT MAX(sessionid) FROM chat")
    Integer getSessionId();
    @Delete("DELETE FROM chat WHERE sessionid = #{sessionId} AND user_id = #{userId}")
    int deleteMessage(Integer sessionId,Integer userId);
    @Delete("DELETE FROM sessionid WHERE sessionid = #{sessionId} AND userid = #{userId}")
    int deleteSession(Integer sessionId,Integer userId);
    /** 新建会话行（INSERT 语义，非更新——方法名与语义保持一致，避免误用） */
    @Insert("INSERT INTO sessionid (sessionid,userid,title,create_time) VALUES(#{sessionId},#{userId},#{title},#{date})")
    int insertSession(@Param("sessionId") Integer sessionId,
                      @Param("userId") Integer userId,
                      @Param("title") String title,
                      @Param("date") Date date);
}
