package io.github.xjwdsg.controller;

import io.github.xjwdsg.Mapper.CommonMapper;
import io.github.xjwdsg.bean.Result;
import io.github.xjwdsg.dto.EmailRequest;
import io.github.xjwdsg.dto.LoginRequest;
import io.github.xjwdsg.dto.RegisterRequest;
import io.github.xjwdsg.interceptor.AuthInterceptor;
import io.github.xjwdsg.service.CommonService;
import io.github.xjwdsg.utils.EmailUtil;
import io.github.xjwdsg.utils.TokenUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.concurrent.TimeUnit;

@Tag(name = "通用接口",description = "用户登录注册接口")
@Slf4j
@RestController
public class CommonController {
    @Autowired
    private CommonService commonService;
    @Autowired
    private TokenUtil tokenUtil;
    @Autowired
    private RedisTemplate redisTemplate;
    @Autowired
    private EmailUtil emailUtil;
    @Autowired
    private CommonMapper commonMapper;

    @Operation(summary = "用户登录",
               description = "根据用户名和密码进行用户登录（POST + JSON body，避免凭证出现在 URL/访问日志）",
               method = "POST",
               tags = {"通用接口"} )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "201",description = "用户登录成功")
    })
    @PostMapping("/login")
    public Result login(@RequestBody @Valid LoginRequest req){
        String username = req.getUsername();
        String password = req.getPassword();
        boolean result = commonService.selectByUnameAndPwd(username,password);
        String token = tokenUtil.generateToken(username);
        Integer id = commonMapper.selectIdByUsername(username);
        if(result){
            //表示登录身份是用户（注意：不打印 token 全文，防止会话凭证进日志）
            log.info("用户登录成功, 用户:{}, id:{}", username, id);
            HashMap<String, String> map = new HashMap<>();
            map.put("token", token);
            map.put("id", id == null ? "0" : String.valueOf(id));
            return Result.ok("登录成功",map);
            //201表示用户登录
        }else{
            return Result.error("用户名或密码错误");
        }
    }

    @Operation(
            summary = "用户/司机注册接口",
            description = "支持用户和司机两种角色注册，需要邮箱验证码验证（POST + JSON body）"
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "注册成功",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = Result.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "注册失败（用户名已存在/验证码错误/参数错误）",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = Result.class))
            )
    })
    @PostMapping("/register")
    public Result register(@RequestBody @Valid RegisterRequest req){
        String username = req.getUsername();
        String password = req.getPassword();
        boolean result = commonService.selectByUnameAndPwd(username,password);
        if(result){
            return Result.error("用户名已存在");
        }
        boolean verifyOk = emailUtil.verifyCode(username, req.getEmailcode());
        if(!verifyOk){
            return Result.error("验证码错误");
        }
        log.info("验证码正确");
        boolean insertOk = commonService.insertUser(username, password);
        if(insertOk)
            return Result.ok("注册成功",null);
        else
            return Result.error("注册失败");
    }

    @Operation(summary = "发送邮箱验证码", method = "POST", tags = {"通用接口"})
    @PostMapping("/send-email")
    public Result sendEmail(@RequestBody @Valid EmailRequest req){
        log.info("发送验证码邮件: {}", req.getUsername());
        emailUtil.sendVerifyCode(req.getUsername());
        return Result.ok("发送成功!",null);
    }

    /**
     * 登出：把当前 token 的 jti 加入 Redis 黑名单（TTL = token 剩余有效期），
     * 之后 AuthInterceptor 校验到该 jti 即拒绝，实现"登出立即失效"（P1-24）。
     */
    @PostMapping("/logout")
    public Result logout(HttpServletRequest request){
        String token = request.getHeader("authorization");
        if (token == null || token.isBlank()) {
            return Result.ok("已退出登录", null);   // 无 token 也视为登出成功
        }
        String jti = tokenUtil.getJtiFromToken(token);
        long remaining = tokenUtil.getRemainingMillis(token);
        if (jti != null && remaining > 0) {
            redisTemplate.opsForValue().set(
                    AuthInterceptor.JWT_BLACKLIST_PREFIX + jti, "1", remaining, TimeUnit.MILLISECONDS);
            log.info("用户登出，token 已加入黑名单: jti={}, 剩余有效期={}ms", jti, remaining);
        }
        return Result.ok("退出成功", null);
    }
}
