package io.github.xjwdsg.dto;

import lombok.Data;

/**
 * 文档元数据（document 表一行）。
 * 字段全部小写驼峰（documentId / userId / fileName），
 * 避免大写开头字段名带来的序列化/ORM 映射歧义（P2-9）。
 */
@Data
public class Document {
    private Integer documentId;
    private Integer userId;
    private String fileName;
}
