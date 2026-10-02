package io.github.xjwdsg.Codex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * WorkspaceGuard 路径守卫单元测试（LLM 文件工具的安全边界）。
 * 覆盖：正常相对路径放行、目录穿越拒绝、工作区外绝对路径拒绝。
 */
class WorkspaceGuardTest {

    @TempDir
    Path tempDir;

    private WorkspaceGuard guard() {
        return new WorkspaceGuard(tempDir.toString());
    }

    @Test
    void relativePathWithinWorkspace_shouldResolve() {
        WorkspaceGuard guard = guard();
        Path resolved = guard.resolve("a/b/file.txt");
        assertTrue(resolved.startsWith(guard.root()));
        assertTrue(resolved.toString().endsWith("file.txt"));
    }

    @Test
    void parentTraversal_shouldReject() {
        WorkspaceGuard guard = guard();
        assertThrows(SecurityException.class, () -> guard.resolve("../evil.txt"));
        assertThrows(SecurityException.class, () -> guard.resolve("../../etc/passwd"));
        assertThrows(SecurityException.class, () -> guard.resolve("a/../../../outside"));
    }

    @Test
    void absolutePathOutsideWorkspace_shouldReject() {
        WorkspaceGuard guard = guard();
        // 用系统临时目录（不在工作区内）的绝对路径
        String outside = System.getProperty("java.io.tmpdir");
        assertThrows(SecurityException.class, () -> guard.resolve(outside));
    }

    @Test
    void emptyOrNullPath_shouldReject() {
        WorkspaceGuard guard = guard();
        assertThrows(SecurityException.class, () -> guard.resolve(null));
        assertThrows(SecurityException.class, () -> guard.resolve(""));
        assertThrows(SecurityException.class, () -> guard.resolve("   "));
    }

    @Test
    void rootShouldMatchConfiguredDirectory() {
        WorkspaceGuard guard = guard();
        assertEquals(tempDir.toAbsolutePath().normalize(), guard.root());
    }
}