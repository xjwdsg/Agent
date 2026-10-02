package io.github.xjwdsg.Mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.xjwdsg.dto.CodeAgentMemory;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface CodeAgentMemoryMapper extends BaseMapper<CodeAgentMemory> {

    /** 查询某会话的全部任务记忆，按 round_no 升序（摘要行 round_no=0 排最前） */
    @Select("SELECT * FROM code_agent_memory WHERE user_id = #{userId} AND session_id = #{sessionId} ORDER BY round_no ASC")
    List<CodeAgentMemory> listBySession(Integer userId, Integer sessionId);

    /** 某会话当前最大 round_no，无记录返回 0 */
    @Select("SELECT COALESCE(MAX(round_no), 0) FROM code_agent_memory WHERE user_id = #{userId} AND session_id = #{sessionId}")
    Integer maxRoundNo(Integer userId, Integer sessionId);

    /** 删除某会话的全部任务记忆（会话清理时调用） */
    @Delete("DELETE FROM code_agent_memory WHERE user_id = #{userId} AND session_id = #{sessionId}")
    int deleteBySession(Integer userId, Integer sessionId);
}
