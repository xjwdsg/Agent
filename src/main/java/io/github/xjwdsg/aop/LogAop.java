package io.github.xjwdsg.aop;

import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.*;
import org.springframework.context.annotation.Configuration;

@Slf4j
@Aspect
@Configuration
public class LogAop {
    @Pointcut("@annotation(io.github.xjwdsg.annotation.ImportantMethodLog)")
    public void pointCut(){}

    @Before("pointCut()")
    public void before(JoinPoint joinPoint){
         log.info(joinPoint.getSignature().toString()+ " 开始执行");
    }
    @AfterReturning("pointCut()")
    public void afterReturning(JoinPoint joinPoint){
         log.info(joinPoint.getSignature().toString()+ " 正常返回");
    }
    @After("pointCut()")
    public void after(JoinPoint joinPoint){
         log.info(joinPoint.getSignature().toString()+ " 执行结束");
    }
    @AfterThrowing("pointCut()")
    public void afterThrowing(JoinPoint joinPoint){
         log.error(joinPoint.getSignature().toString()+ " 执行异常");
    }
}
