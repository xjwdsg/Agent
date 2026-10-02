package io.github.xjwdsg.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.xjwdsg.Mapper.LlmMapper;
import io.github.xjwdsg.Mapper.CommonMapper;
import io.github.xjwdsg.dto.Chat;
import io.github.xjwdsg.dto.Session;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.util.List;

@Service
public class LlmService {
    @Autowired
    private CommonMapper commonMapper;
    @Autowired
    private LlmMapper llmmapper;
    public List<Session> history(Integer id) {
        List<Session> sessions = llmmapper.history(id);
        return sessions;
    }

    public List<Chat> getMessage(Integer sessionId,Integer userId) {
        LambdaQueryWrapper<Chat> chatLambdaQueryWrapper = new LambdaQueryWrapper<>();
        chatLambdaQueryWrapper.eq(Chat::getSessionId,sessionId).eq(Chat::getUserId,userId);
        return llmmapper.selectList(chatLambdaQueryWrapper);
    }
    public void saveMessage(Chat chat) {
        llmmapper.insert(chat);
    }
    public Integer getSessionId() {
        Integer sessionId = llmmapper.getSessionId();
        return sessionId == null ? 1 : sessionId + 1;
    }
    public int deleteMessage(Integer sessionId, Integer userId) {
        int i = llmmapper.deleteMessage(sessionId,userId);
        int j = llmmapper.deleteSession(sessionId,userId);
        return i+j;
    }

    /** 新建会话行（sessionid 表）：写入会话号 + 标题。重名/重复调用会主键冲突，调用方保证新会话号唯一 */
    public int insertSession(Integer sessionId, Integer userId, String title) {
        Date date = new Date(System.currentTimeMillis());
        return llmmapper.insertSession(sessionId, userId, title, date);
    }
}
