package io.github.xjwdsg.utils;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.util.Random;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class EmailUtil {
    @Autowired
    private JavaMailSender mailSender;
    @Autowired
    private RedisTemplate redisTemplate;
    @Value("${spring.mail.username}")
    private String fromEmail;
    public void sendVerifyCode(String toEmail){
        String code = String.valueOf(new Random().nextInt(899999)+100000);
        String rediskey = "email:"+toEmail;
        redisTemplate.opsForValue().set(rediskey,code,5, TimeUnit.MINUTES);
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message,true,"UTF-8");
            helper.setFrom(fromEmail);
            helper.setTo(toEmail);
            helper.setSubject("验证码");
            String content = """
                    <!DOCTYPE html>
                    <html>
                    <head>
                        <meta charset="UTF-8">
                        <meta name="viewport" content="width=device-width, initial-scale=1.0">
                        <title>验证码邮件</title>
                        <style>
                            /* 邮件兼容性样式 - 使用内联样式为主，这里作为后备 */
                            body {
                                margin: 0;
                                padding: 0;
                                background-color: #f6f9fc;
                                font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif;
                            }
                        </style>
                    </head>
                    <body style="margin: 0; padding: 0; background-color: #f6f9fc; font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif;">
                    <table width="100%" cellpadding="0" cellspacing="0" border="0" align="center" bgcolor="#f6f9fc" style="background-color: #f6f9fc; width: 100%;">
                        <tr>
                            <td align="center" style="padding: 40px 20px;">
                                <!-- 主邮件卡片 -->
                                <table width="100%" max-width="480px" cellpadding="0" cellspacing="0" border="0" align="center" style="max-width: 480px; width: 100%; background-color: #ffffff; border-radius: 24px; box-shadow: 0 10px 40px rgba(0,0,0,0.08);">
                    
                                    <!-- 头部渐变区域 -->
                                    <tr>
                                        <td bgcolor="#4361ee" style="background: linear-gradient(135deg, #4361ee 0%, #b5179e 100%); border-radius: 24px 24px 0 0; padding: 40px 30px 30px 30px;" align="center">
                                            <div style="width: 70px; height: 70px; background-color: rgba(255,255,255,0.2); border-radius: 60px; margin-bottom: 20px; display: inline-block; line-height: 70px;">
                                                <span style="color: white; font-size: 36px;">✉️</span>
                                            </div>
                                            <h1 style="color: white; margin: 0; font-size: 28px; font-weight: 600; letter-spacing: 1px;">安全验证</h1>
                                            <p style="color: rgba(255,255,255,0.9); margin: 10px 0 0 0; font-size: 16px;">请使用以下验证码完成操作</p>
                                        </td>
                                    </tr>
                    
                                    <!-- 内容区域 -->
                                    <tr>
                                        <td style="padding: 40px 30px;" bgcolor="#ffffff">
                    
                                            <!-- 问候语 -->
                                            <p style="margin: 0 0 10px 0; color: #333; font-size: 18px; font-weight: 500;">亲爱的用户，您好！</p>
                                            <p style="margin: 0 0 25px 0; color: #666; font-size: 15px; line-height: 1.6;">
                                                您正在请求登录/注册操作，为了保障您的账号安全，请使用以下验证码：
                                            </p>
                    
                                            <!-- 验证码区域 - 重点突出 -->
                                            <table width="100%" cellpadding="0" cellspacing="0" border="0" style="margin: 30px 0; background-color: #f8faff; border-radius: 16px; border: 2px dashed #4361ee;" bgcolor="#f8faff">
                                                <tr>
                                                    <td align="center" style="padding: 30px 20px;">
                                                        <div style="font-size: 14px; color: #4361ee; letter-spacing: 2px; margin-bottom: 10px; font-weight: 600;">验证码</div>
                                                        <div style="font-size: 48px; font-weight: 700; color: #333; letter-spacing: 8px; font-family: 'Courier New', monospace;">"""+code+"""
                                                        </div>
                                                        <div style="font-size: 14px; color: #999; margin-top: 15px; background-color: #fff; padding: 8px 16px; border-radius: 30px; display: inline-block;">
                                                            ⏰ 有效期 5 分钟
                                                        </div>
                                                    </td>
                                                </tr>
                                            </table>
                    
                                            <!-- 安全提示 -->
                                            <table width="100%" cellpadding="0" cellspacing="0" border="0" style="margin: 30px 0 20px 0;">
                                                <tr>
                                                    <td style="padding: 20px; background-color: #fff9e6; border-radius: 12px;" bgcolor="#fff9e6">
                                                        <p style="margin: 0 0 8px 0; color: #b26b00; font-size: 14px; font-weight: 600;">⚠️ 安全提醒</p>
                                                        <p style="margin: 0; color: #804d00; font-size: 13px; line-height: 1.5;">
                                                            请勿将验证码告知他人，工作人员不会向您索要此验证码。<br>
                                                            如非本人操作，请忽略此邮件。
                                                        </p>
                                                    </td>
                                                </tr>
                                            </table>
                    
                                            <!-- 请求信息 -->
                                            <table width="100%" cellpadding="0" cellspacing="0" border="0" style="margin-top: 30px; border-top: 1px solid #eee;">
                                                <tr>
                                                    <td style="padding: 20px 0 0 0;">
                                                        <p style="margin: 0 0 5px 0; color: #999; font-size: 13px;">请求时间：{{time}}</p>
                                                        <p style="margin: 0; color: #999; font-size: 13px;">请求IP：{{ip}}</p>
                                                    </td>
                                                </tr>
                                            </table>
                                        </td>
                                    </tr>
                    
                                    <!-- 底部区域 -->
                                    <tr>
                                        <td style="padding: 25px 30px; background-color: #fafafa; border-top: 1px solid #eee; border-radius: 0 0 24px 24px;" bgcolor="#fafafa" align="center">
                                            <p style="margin: 0; color: #999; font-size: 13px;">© 2024 你的应用名称 · 守护你的账号安全</p>
                                            <p style="margin: 5px 0 0 0; color: #ccc; font-size: 12px;">本邮件由系统自动发送，请勿回复</p>
                                        </td>
                                    </tr>
                                </table>
                    
                                <!-- 页脚说明 -->
                                <table width="100%" max-width="480px" cellpadding="0" cellspacing="0" border="0" align="center" style="max-width: 480px; width: 100%; margin-top: 20px;">
                                    <tr>
                                        <td align="center" style="padding: 10px; color: #999; font-size: 12px;">
                                            需要帮助？请联系 support@yourapp.com
                                        </td>
                                    </tr>
                                </table>
                            </td>
                        </tr>
                    </table>
                    </body>
                    </html>
                    """;
            helper.setText(content,true);
            mailSender.send(message);
        } catch (MessagingException e) {
            // 带堆栈记录发送失败（含收件人），再向上抛出
            log.error("发送验证码邮件失败: to={}", toEmail, e);
            throw new RuntimeException(e);
        }
    }
    public boolean verifyCode(String toEmail,String code){
        String rediskey = "email:"+toEmail;
        String redisCode = (String)redisTemplate.opsForValue().get(rediskey);
        if(code.equals(redisCode)){
            return true;
        }
        return false;
    }
}
