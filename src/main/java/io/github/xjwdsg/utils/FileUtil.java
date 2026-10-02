package io.github.xjwdsg.utils;

import java.util.Set;

/**
 * 文件校验工具。
 * <p>
 * 修复（P1-21）：原实现无扩展名文件 {@code lastIndexOf(".")} 返回 -1，直接
 * {@code substring(-1)} 抛 StringIndexOutOfBoundsException；现改为先判空/判无扩展名。
 * 注意：本方法只校验文件名扩展名（客户端声明），不校验文件真实内容——真实类型
 * 需配合 magic-byte 检查，见上传接口的后续改造。
 */
public class FileUtil {

    /** 允许的上传扩展名白名单 */
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            ".doc", ".pdf", ".txt", ".md", ".docx"
    );

    /**
     * 校验文件名扩展名是否在允许范围内。
     *
     * @param path 客户端原始文件名
     * @return true 表示扩展名合法；空/无扩展名/非法扩展名返回 false（不再越界抛异常）
     */
    public static boolean judgeRealType(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot == path.length() - 1) {
            // 无扩展名（lastIndexOf = -1）或以 "." 结尾（扩展名为空）——直接拒绝
            return false;
        }
        return ALLOWED_EXTENSIONS.contains(path.substring(dot));
    }
}