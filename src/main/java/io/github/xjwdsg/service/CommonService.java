package io.github.xjwdsg.service;

import io.github.xjwdsg.Mapper.CommonMapper;
import io.github.xjwdsg.dto.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class CommonService {
    @Autowired
    private CommonMapper commonMapper;
    public boolean selectByUnameAndPwd(String username,String pwd){
        int i = commonMapper.selectByUnameAndPwdFromUser(username, pwd);
        if( i != 0)
            return true;
        return false;
    }

    public boolean insertUser(String username,String pwd) {
        User user = User.builder().username(username).password(pwd).build();
        int result = commonMapper.insert(user);
        return result > 0 ? true : false;
    }
}
