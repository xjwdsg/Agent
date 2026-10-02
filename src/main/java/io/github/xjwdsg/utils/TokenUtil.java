package io.github.xjwdsg.utils;

import io.github.xjwdsg.config.PropertyConfig.JwtConfiguration;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.SignatureException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Component
public class TokenUtil {
    private final String secret;
    private final long expire;
    private final SecretKeySpec signingKey;

    public TokenUtil(JwtConfiguration jwtConfiguration) {
        this.secret = jwtConfiguration.getSecretKey();
        this.expire = jwtConfiguration.getExpire();
        // JWT 密钥强度校验：HS256 要求密钥至少 256 bit（32 字节），弱密钥直接启动失败而非线上暴露
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT secret 长度不足 32 字节（HS256 要求 >= 256 bit），请配置强随机密钥");
        }
        // 用原始字符串的 UTF-8 字节作为密钥，不走 Base64 解码，避免 secret 含特殊字符或长度非 4 倍数时报错
        this.signingKey = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    //生成Token，token中可以放很多变量，注意token中不要
    //
    // 放涉密信息，因为这里只采用Base64编码，不是加密
    public String generateToken(String username){
        Map<String,Object> map = new HashMap<>();
        map.put("username",username);
        map.put("created",new Date());
        return Jwts.builder()
                .setClaims(map)
                .setSubject(username)
                // jti：每个 token 唯一标识，用于登出/改密后的黑名单失效（P1-24）
                .setId(UUID.randomUUID().toString().replace("-", ""))
                .setIssuedAt(new Date())
                .setExpiration(new Date(System.currentTimeMillis() + expire))
                .signWith(SignatureAlgorithm.HS256, signingKey)
                .compact();
    }
    //从token中获取指定的username，这里一般都是subjet
    public String getUsernameFromToken(String token){
        try{
            Claims claims = Jwts.parser()
                    .setSigningKey(signingKey)
                    .parseClaimsJws(token).getBody();
            return claims.getSubject();
        }catch (ExpiredJwtException e){
            // token 过期是常态业务分支（会话过期），warn 记录即可，不打印 token 全文
            log.warn("token已过期");
            return null;
        }catch (SignatureException e){
            log.warn("token签名校验失败（token 可能被篡改或密钥不匹配）");
            return null;
        }catch (MalformedJwtException e){
            log.warn("token格式非法");
            return null;
        }catch (Exception e){
            log.warn("token解析失败", e);
            return null;
        }
    }
    /** 提取 token 的 jti（黑名单用）；解析失败返回 null */
    public String getJtiFromToken(String token){
        try{
            Claims claims = Jwts.parser()
                    .setSigningKey(signingKey)
                    .parseClaimsJws(token).getBody();
            return claims.getId();
        }catch (Exception e){
            return null;
        }
    }
    /** 计算 token 剩余有效毫秒数（登出黑名单 TTL 用）；无效 token 返回 0 */
    public long getRemainingMillis(String token){
        try{
            Claims claims = Jwts.parser()
                    .setSigningKey(signingKey)
                    .parseClaimsJws(token).getBody();
            long remaining = claims.getExpiration().getTime() - System.currentTimeMillis();
            return Math.max(0, remaining);
        }catch (Exception e){
            return 0;
        }
    }
}
