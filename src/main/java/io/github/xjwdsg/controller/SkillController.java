package io.github.xjwdsg.controller;

import io.github.xjwdsg.Mapper.SkillMapper;
import io.github.xjwdsg.bean.Result;
import io.github.xjwdsg.dto.SkillRequest;
import io.github.xjwdsg.service.SkillService;
import io.github.xjwdsg.utils.TokenUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/**
 * AI Skill 在线创建器接口
 * <p>
 * 鉴权：由 {@link io.github.xjwdsg.interceptor.AuthInterceptor} 统一拦截（deny-by-default），
 * 本控制器所有接口都需在 Header Authorization 携带 token（无效 token 返回 code=401），
 * 控制器内再解析一次以获取真实 userId。
 * <p>
 * 响应体统一为 Result {code, data, message}，code=200 成功；业务失败返回非 200 + message。
 */
@Slf4j
@Tag(name = "AI Skill 技能管理", description = "AI Skill 在线创建器：创建/列表/详情/删除/更新")
@RestController
@RequestMapping("/api")
public class SkillController {

    @Autowired
    private SkillService skillService;
    @Autowired
    private SkillMapper skillMapper;
    @Autowired
    private TokenUtil tokenUtil;

    /**
     * 从 Authorization 头解析当前登录用户的真实 id。
     * token 无效或用户不存在时返回 null。
     */
    private Long currentUserId(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String username = tokenUtil.getUsernameFromToken(token);
        if (username == null) {
            return null;
        }
        return skillMapper.selectUserIdByUsername(username);
    }

    /** 创建 Skill：写磁盘 + 写元数据 + 写文件清单 */
    @PostMapping("/create-skill")
    @Operation(summary = "创建 Skill", description = "把 Skill 写入 skills/ 目录并记录元数据与文件清单")
    public Result createSkill(@RequestHeader(value = "Authorization", required = false) String token,
                              @RequestBody @Valid SkillRequest req) {
        Long userId = currentUserId(token);
        if (userId == null) {
            return new Result(401, "未登录或登录已过期", null);
        }
        return skillService.createSkill(userId, req);
    }

    /** 技能列表：按当前登录用户隔离，返回目录树（文件夹 + 技能） */
    @GetMapping("/skills")
    @Operation(summary = "技能列表", description = "列出当前用户的技能目录树（按 userId 隔离，status=1）")
    public Result listSkills(@RequestHeader(value = "Authorization", required = false) String token) {
        Long userId = currentUserId(token);
        if (userId == null) {
            return new Result(401, "未登录或登录已过期", null);
        }
        return skillService.listSkills(userId);
    }

    /** 技能目录树：按当前登录用户隔离，逐级展开到具体技能目录下的文件 */
    @GetMapping("/skills/tree")
    @Operation(summary = "技能目录树", description = "返回完整目录树：文件夹→技能→SKILL.md/分组文件夹→文件，可逐级展开到具体技能目录下的文件")
    public Result listSkillTree(@RequestHeader(value = "Authorization", required = false) String token) {
        Long userId = currentUserId(token);
        if (userId == null) {
            return new Result(401, "未登录或登录已过期", null);
        }
        return skillService.listSkillTree(userId);
    }

    /** 技能详情：元数据 + references/assets/scripts 文件内容 */
    @GetMapping("/skill/{name}")
    @Operation(summary = "技能详情", description = "获取技能元数据及各分组文件内容")
    public Result getSkill(@RequestHeader(value = "Authorization", required = false) String token,
                           @PathVariable("name") String name,
                           @RequestParam(value = "parentPath", defaultValue = "") String parentPath) {
        Long userId = currentUserId(token);
        if (userId == null) {
            return new Result(401, "未登录或登录已过期", null);
        }
        return skillService.getSkillDetail(userId, name, parentPath);
    }

    /** 删除技能：软删除（status=0），列表不再展示 */
    @DeleteMapping("/skill/{name}")
    @Operation(summary = "删除技能", description = "软删除（status 置 0）")
    public Result deleteSkill(@RequestHeader(value = "Authorization", required = false) String token,
                              @PathVariable("name") String name,
                              @RequestParam(value = "parentPath", defaultValue = "") String parentPath) {
        Long userId = currentUserId(token);
        if (userId == null) {
            return new Result(401, "未登录或登录已过期", null);
        }
        return skillService.deleteSkill(userId, name, parentPath);
    }

    /** 更新技能：复用创建请求体，重写 SKILL.md 与文件内容 */
    @PutMapping("/skill/{name}")
    @Operation(summary = "更新技能", description = "复用 create-skill 请求体，覆盖 SKILL.md 与文件内容")
    public Result updateSkill(@RequestHeader(value = "Authorization", required = false) String token,
                              @PathVariable("name") String name,
                              @RequestParam(value = "parentPath", defaultValue = "") String parentPath,
                              @RequestBody @Valid SkillRequest req) {
        Long userId = currentUserId(token);
        if (userId == null) {
            return new Result(401, "未登录或登录已过期", null);
        }
        return skillService.updateSkill(userId, name, parentPath, req);
    }
}
