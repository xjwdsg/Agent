package io.github.xjwdsg.dto;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 请求体 DTO 的 Bean Validation 约束测试（P1-13 回归）。
 * 验证 @NotBlank/@Size/@NotNull 等注解确实生效。
 */
class DtoValidationTest {

    private static Validator validator;

    @BeforeAll
    static void setUp() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            validator = factory.getValidator();
        }
    }

    // ── ChangePassword ─────────────────────────────────────

    @Test
    void changePassword_empty_shouldViolate() {
        Set<ConstraintViolation<ChangePassword>> violations = validator.validate(new ChangePassword());
        assertFalse(violations.isEmpty());
        assertEquals(3, violations.size());   // username / oldPassword / newPassword 三个 @NotBlank
    }

    @Test
    void changePassword_valid_shouldPass() {
        ChangePassword req = new ChangePassword();
        req.setUsername("admin");
        req.setOldPassword("old123");
        req.setNewPassword("new123");
        assertTrue(validator.validate(req).isEmpty());
    }

    @Test
    void changePassword_shortNewPassword_shouldViolate() {
        ChangePassword req = new ChangePassword();
        req.setUsername("admin");
        req.setOldPassword("old123");
        req.setNewPassword("123");           // < 6 位
        Set<ConstraintViolation<ChangePassword>> violations = validator.validate(req);
        assertFalse(violations.isEmpty());
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("newPassword")));
    }

    // ── MultiAgentRequest ───────────────────────────────────

    @Test
    void multiAgentRequest_missingQuestion_shouldViolate() {
        MultiAgentRequest req = new MultiAgentRequest();
        req.setSessionId(1);
        req.setRole(java.util.List.of(1, 2));
        Set<ConstraintViolation<MultiAgentRequest>> violations = validator.validate(req);
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("question")));
    }

    @Test
    void multiAgentRequest_missingSession_shouldViolate() {
        MultiAgentRequest req = new MultiAgentRequest();
        req.setQuestion("测试问题");
        Set<ConstraintViolation<MultiAgentRequest>> violations = validator.validate(req);
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("sessionId")));
    }

    @Test
    void multiAgentRequest_valid_shouldPass() {
        MultiAgentRequest req = new MultiAgentRequest();
        req.setQuestion("测试问题");
        req.setSessionId(5);
        assertTrue(validator.validate(req).isEmpty());
    }

    // ── SkillRequest ────────────────────────────────────────

    @Test
    void skillRequest_missingCore_shouldViolate() {
        SkillRequest req = new SkillRequest();
        req.setName("my-skill");
        Set<ConstraintViolation<SkillRequest>> violations = validator.validate(req);
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("coreInstructions")));
    }

    @Test
    void skillRequest_valid_shouldPass() {
        SkillRequest req = new SkillRequest();
        req.setName("my-skill");
        req.setCoreInstructions("SKILL.md content here");
        assertTrue(validator.validate(req).isEmpty());
    }
}