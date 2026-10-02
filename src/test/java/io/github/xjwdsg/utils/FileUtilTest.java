package io.github.xjwdsg.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * FileUtil 单元测试。
 * 覆盖：合法扩展名放行、非法扩展名拒绝、无扩展名（P1-21 越界回归）、空/空串。
 */
class FileUtilTest {

    @Test
    void allowedExtensions_shouldPass() {
        assertTrue(FileUtil.judgeRealType("report.doc"));
        assertTrue(FileUtil.judgeRealType("report.pdf"));
        assertTrue(FileUtil.judgeRealType("note.txt"));
        assertTrue(FileUtil.judgeRealType("README.md"));
        assertTrue(FileUtil.judgeRealType("report.docx"));
    }

    @Test
    void disallowedExtensions_shouldReject() {
        assertFalse(FileUtil.judgeRealType("evil.exe"));
        assertFalse(FileUtil.judgeRealType("script.sh"));
        assertFalse(FileUtil.judgeRealType("archive.zip"));
        assertFalse(FileUtil.judgeRealType("image.png"));
    }

    @Test
    void noExtension_shouldRejectWithoutException() {
        // P1-21 回归：无扩展名文件原实现 substring(-1) 越界抛异常，现在应返回 false
        assertFalse(FileUtil.judgeRealType("README"));
        assertFalse(FileUtil.judgeRealType("noext"));
    }

    @Test
    void emptyOrNull_shouldReject() {
        assertFalse(FileUtil.judgeRealType(null));
        assertFalse(FileUtil.judgeRealType(""));
        assertFalse(FileUtil.judgeRealType("   "));
    }

    @Test
    void trailingDot_shouldReject() {
        assertFalse(FileUtil.judgeRealType("file."));
        assertFalse(FileUtil.judgeRealType("."));
    }

    @Test
    void mixedCaseExtension_shouldBeRejected() {
        // 白名单是小写；大写扩展名拒绝（保持严格）
        assertFalse(FileUtil.judgeRealType("REPORT.PDF"));
    }
}