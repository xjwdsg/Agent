package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Code Agent 任务级记忆（对应表 code_agent_memory）。
 * 一条记录 = 一次完整任务：用户输入 + concluder 最终汇报 + 文件变更。
 * summary 非空的行是"压缩摘要行"（round_no=0），承载被压缩的旧任务。
 */
@Data
@Builder
@TableName("code_agent_memory")
public class CodeAgentMemory {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("user_id")
    private Integer userId;

    @TableField("session_id")
    private Integer sessionId;

    @TableField("round_no")
    private Integer roundNo;

    @TableField("user_question")
    private String userQuestion;

    @TableField("agent_summary")
    private String agentSummary;

    @TableField("file_changes")
    private String fileChanges;

    private String summary;

    @TableField("create_time")
    private LocalDateTime createTime;
}
