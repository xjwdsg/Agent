-- ============================================================
-- ai-coding-agent 数据库初始化脚本（MySQL 8.x）
-- 库名：car
-- 说明：覆盖项目全部 13 张业务表，供初始搭建一键导入：
--       mysql -u root -p < docs/schema.sql
--       生产环境建议引入 Flyway / Liquibase 管理后续迁移。
-- ============================================================

CREATE DATABASE IF NOT EXISTS `car` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `car`;

-- ============================================================
-- 1. 用户与认证
-- ============================================================

-- 用户表（对应实体：User）
CREATE TABLE IF NOT EXISTS `users` (
  `id` INT NOT NULL AUTO_INCREMENT COMMENT '用户ID（自增主键）',
  `username` VARCHAR(255) NOT NULL COMMENT '用户名',
  `password` VARCHAR(255) NOT NULL COMMENT '密码（建议后续迁移为 BCrypt/Argon2 哈希）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_users_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户表';

-- ============================================================
-- 2. 主对话（RAG / 通用问答）与记忆压缩
-- ============================================================

-- 会话表（对应实体：Session；注意表名即为 sessionid，与 chat.sessionid 列同名）
CREATE TABLE IF NOT EXISTS `sessionid` (
  `userid` INT NOT NULL COMMENT '用户ID',
  `sessionid` INT NOT NULL COMMENT '会话ID',
  `title` VARCHAR(255) DEFAULT NULL COMMENT '会话标题',
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`userid`, `sessionid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='主对话会话表';

-- 主对话消息表（对应实体：Chat）
CREATE TABLE IF NOT EXISTS `chat` (
  `id` INT NOT NULL AUTO_INCREMENT COMMENT '消息自增主键',
  `sessionid` INT NOT NULL COMMENT '会话ID',
  `role` INT NOT NULL COMMENT '角色（1=用户，0=AI助手）',
  `content` MEDIUMTEXT COMMENT '消息内容',
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `user_id` INT NOT NULL COMMENT '用户ID',
  PRIMARY KEY (`id`),
  KEY `idx_chat_user_session` (`user_id`, `sessionid`),
  KEY `idx_chat_session` (`sessionid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='主对话消息表';

-- 主对话记忆压缩摘要表（对应实体：Conclusion）
CREATE TABLE IF NOT EXISTS `conclusion` (
  `user_id` INT NOT NULL COMMENT '用户ID',
  `session_id` INT NOT NULL COMMENT '会话ID',
  `content` MEDIUMTEXT COMMENT 'LLM 压缩后的历史对话摘要',
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '摘要更新时间',
  PRIMARY KEY (`user_id`, `session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='主对话记忆压缩摘要表';

-- ============================================================
-- 3. RAG 文档元数据
-- ============================================================

-- 文档元数据表（对应实体：Document / DocumentMapper.xml）
CREATE TABLE IF NOT EXISTS `document` (
  `user_id` INT NOT NULL COMMENT '所属用户ID',
  `document_id` BIGINT NOT NULL COMMENT '用户维度文档ID',
  `title` VARCHAR(255) NOT NULL COMMENT '文档名称/标题',
  PRIMARY KEY (`user_id`, `document_id`),
  KEY `idx_document_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='RAG知识库文档元数据表';

-- ============================================================
-- 4. Code Agent（Plan-and-Execute）任务记忆
-- ============================================================

-- Code Agent 任务级记忆表（对应实体：CodeAgentMemory）
-- round_no = 0 表示历史任务压缩摘要行，round_no >= 1 表示单轮任务明细
CREATE TABLE IF NOT EXISTS `code_agent_memory` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `user_id` INT NOT NULL COMMENT '用户ID',
  `session_id` INT NOT NULL COMMENT '会话ID',
  `round_no` INT NOT NULL COMMENT '轮次号（0=压缩摘要行，>=1=任务明细行）',
  `user_question` MEDIUMTEXT COMMENT '用户输入任务',
  `agent_summary` MEDIUMTEXT COMMENT 'Concluder 输出的最终汇报',
  `file_changes` TEXT COMMENT '本轮变更的文件路径列表',
  `summary` MEDIUMTEXT COMMENT '压缩摘要内容（仅 round_no=0 非空）',
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  KEY `idx_code_memory_session_round` (`user_id`, `session_id`, `round_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='Code Agent任务级记忆表';

-- ============================================================
-- 5. ReactAgent（Skill 工具执行智能体）消息与记忆压缩
-- ============================================================

-- ReactAgent 对话消息表（对应实体：ReactAgentChat）
CREATE TABLE IF NOT EXISTS `react_chat` (
  `id` INT NOT NULL AUTO_INCREMENT COMMENT '消息自增主键',
  `sessionid` INT NOT NULL COMMENT '会话ID',
  `user_id` INT NOT NULL COMMENT '用户ID',
  `role` INT NOT NULL COMMENT '角色（1=用户，0=AI助手）',
  `content` MEDIUMTEXT COMMENT '消息内容',
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  KEY `idx_react_chat_user_session` (`user_id`, `sessionid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='ReactAgent对话消息表';

-- ReactAgent 记忆压缩摘要表（对应实体：ReactConclusion）
CREATE TABLE IF NOT EXISTS `react_conclusion` (
  `user_id` INT NOT NULL COMMENT '用户ID',
  `session_id` INT NOT NULL COMMENT '会话ID',
  `content` MEDIUMTEXT COMMENT 'LLM 压缩后的历史执行摘要',
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '摘要更新时间',
  PRIMARY KEY (`user_id`, `session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='ReactAgent记忆压缩摘要表';

-- ============================================================
-- 6. 多智能体讨论（MultiAiPlus）
-- ============================================================

-- 多智能体会话表（对应实体：MultiAgentSession）
CREATE TABLE IF NOT EXISTS `multi_agent_session` (
  `user_id` INT NOT NULL COMMENT '用户ID',
  `session_id` INT NOT NULL COMMENT '多智能体会话ID',
  `agent_id` VARCHAR(255) DEFAULT NULL COMMENT '参与角色编号列表（逗号分隔，如 0,1,3,4）',
  `title` VARCHAR(512) DEFAULT NULL COMMENT '讨论主题/初始问题',
  PRIMARY KEY (`user_id`, `session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='多智能体讨论会话表';

-- 多智能体发言记录表（对应实体：MultiAgentChat）
CREATE TABLE IF NOT EXISTS `multi_agent_chat` (
  `id` INT NOT NULL AUTO_INCREMENT COMMENT '发言自增主键',
  `session_id` INT NOT NULL COMMENT '多智能体会话ID',
  `user_id` INT NOT NULL COMMENT '用户ID',
  `role` INT NOT NULL COMMENT '发言角色编号（-1=用户，0~7=AgentRole）',
  `content` MEDIUMTEXT COMMENT '发言内容',
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '发言时间',
  PRIMARY KEY (`id`),
  KEY `idx_multi_chat_user_session` (`user_id`, `session_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='多智能体讨论消息表';

-- 多智能体记忆压缩缓存表（对应实体：MemoryCache）
CREATE TABLE IF NOT EXISTS `memory_cache` (
  `id` INT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `user_id` INT NOT NULL COMMENT '用户ID',
  `session_id` INT NOT NULL COMMENT '多智能体会话ID',
  `content` MEDIUMTEXT COMMENT '压缩后的多轮讨论摘要',
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '摘要时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_memory_cache_user_session` (`user_id`, `session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='多智能体记忆压缩摘要表';

-- ============================================================
-- 7. AI Skill 技能管理
-- ============================================================

-- 技能元数据表（对应实体：Skill / SkillMapper.xml）
CREATE TABLE IF NOT EXISTS `skill` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '技能主键ID',
  `user_id` BIGINT NOT NULL COMMENT '所属用户ID',
  `parent_path` VARCHAR(512) NOT NULL DEFAULT '' COMMENT '上级目录（相对 skills/，空串表示根目录）',
  `name` VARCHAR(128) NOT NULL COMMENT '技能名称（目录名）',
  `description` VARCHAR(1024) DEFAULT NULL COMMENT '技能简短描述',
  `core_instructions` MEDIUMTEXT COMMENT 'SKILL.md 核心指令正文',
  `storage_path` VARCHAR(1024) DEFAULT NULL COMMENT '磁盘存储相对路径',
  `status` TINYINT NOT NULL DEFAULT 1 COMMENT '状态（1=正常，0=软删除）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_skill_user_status_updated` (`user_id`, `status`, `updated_at`),
  KEY `idx_skill_lookup` (`user_id`, `parent_path`(191), `name`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI Skill元数据表';

-- 技能文件清单表（对应实体：SkillFile / SkillFileMapper.xml）
CREATE TABLE IF NOT EXISTS `skill_file` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '文件记录主键ID',
  `skill_id` BIGINT NOT NULL COMMENT '关联 skill.id',
  `group_type` VARCHAR(32) NOT NULL COMMENT '分组类型（references / assets / scripts）',
  `filename` VARCHAR(255) NOT NULL COMMENT '文件名（含扩展名）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  KEY `idx_skill_file_skill_group` (`skill_id`, `group_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI Skill文件清单表';
