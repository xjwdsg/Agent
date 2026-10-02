-- ============================================================
-- carFinal 数据库初始化脚本（MySQL 8.x）
-- 库名：car
-- 说明：本文件为数据库结构参考，供初始搭建。
--       生产环境建议引入 Flyway / Liquibase 管理迁移（而不是手动执行本文件）。
--       风险提示：users.password 当前为明文存储，请改造为 BCrypt/argon2 哈希。
-- ============================================================

CREATE DATABASE IF NOT EXISTS `car` DEFAULT CHARACTER SET utf8mb4;
USE `car`;

-- ---------------- 用户表 ----------------
CREATE TABLE IF NOT EXISTS `users` (
  `id` int NOT NULL AUTO_INCREMENT COMMENT '用户id自增',
  `username` varchar(255) DEFAULT NULL COMMENT '用户名',
  `password` varchar(255) DEFAULT NULL COMMENT '密码（注意：应改造为哈希存储）',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ---------------- 会话表 ----------------
-- 注意：表名就叫 sessionid（与 chat 表的 sessionid 列同名，使用勿混淆）。
-- 主键为用户+会话的联合主键。
CREATE TABLE IF NOT EXISTS `sessionid` (
  `userid` int NOT NULL,
  `sessionid` int NOT NULL,
  `title` varchar(255) DEFAULT NULL,
  `create_time` date DEFAULT NULL,
  PRIMARY KEY (`userid`,`sessionid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ---------------- 消息表 ----------------
-- 主键为独立自增 id；sessionid 为普通列（一个会话可有多条消息）。
-- 列名 user_id（与实体 Chat.userId 对齐）。
CREATE TABLE IF NOT EXISTS `chat` (
  `id` int NOT NULL AUTO_INCREMENT,
  `sessionid` int DEFAULT NULL,
  `role` int DEFAULT NULL,
  `content` text,
  `create_time` datetime DEFAULT NULL,
  `user_id` int DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_chat_session` (`sessionid`),
  KEY `idx_chat_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ---------------- Skill 系列表（占位，DDL 待补充） ----------------
-- 主键为独立自增 id；sessionid 为普通列（一个会话可有多条消息）。
-- 列名 user_id（与实体 Chat.userId 对齐）。
-- CREATE TABLE IF NOT EXISTS `skill` (...);       -- 见 SkillMapper / SkillMapper.xml
-- CREATE TABLE IF NOT EXISTS `skill_file` (...);  -- 见 SkillFileMapper / SkillFileMapper.xml

-- ---------------- 其他业务表（占位） ----------------
-- document      -> DocumentMapper.xml（列含 user_id, document_id, title）
-- code_agent_memory -> CodeAgentMemoryMapper（列含 user_id, session_id, round_no）
