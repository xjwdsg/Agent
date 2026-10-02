package io.github.xjwdsg.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.xjwdsg.Mapper.CommonMapper;
import io.github.xjwdsg.bean.Result;
import io.github.xjwdsg.dto.ChangePassword;
import io.github.xjwdsg.dto.User;
import io.github.xjwdsg.utils.TokenUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequestMapping("/user")
public class UserController {
    private CommonMapper commonMapper;
    public UserController(CommonMapper commonMapper){
        this.commonMapper = commonMapper;
    }
    @PostMapping("/change-message")
    public Result changeMessage(@RequestBody @Valid ChangePassword changePassword){
        int user = commonMapper.selectByUnameAndPwdFromUser(changePassword.getUsername(), changePassword.getOldPassword());
        if(user == 0) {
            log.warn("修改密码失败: 用户名或旧密码错误, username={}", changePassword.getUsername());
            return Result.error("用户名或密码错误");
        }
        LambdaQueryWrapper<User> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(User::getUsername,changePassword.getUsername()).eq(User::getPassword,changePassword.getOldPassword());
        User tempUser  = new User();
        tempUser.setUsername(changePassword.getUsername());
        tempUser.setPassword(changePassword.getNewPassword());
        commonMapper.update(tempUser,queryWrapper);
        log.info("修改密码成功: username={}", changePassword.getUsername());
        return Result.ok("密码修改成功",null);
    }
}
