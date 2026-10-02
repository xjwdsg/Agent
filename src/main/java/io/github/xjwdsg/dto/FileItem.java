package io.github.xjwdsg.dto;

import lombok.Data;

/**
 * 文件项（references / assets / scripts 三个分组共用）
 * content 语义：references/assets 为富文本 HTML 字符串或上传原文；scripts 为纯文本代码
 */
@Data
public class FileItem {
    /** 文件名（含后缀） */
    private String filename;

    /** 文件内容原文 */
    private String content;
}
