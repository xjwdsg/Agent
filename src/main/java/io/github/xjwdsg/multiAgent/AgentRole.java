package io.github.xjwdsg.multiAgent;

import io.github.xjwdsg.multiAgent.agent.Backend;
import io.github.xjwdsg.multiAgent.agent.BussinessAnalyzor;
import io.github.xjwdsg.multiAgent.agent.FrontEngineer;
import io.github.xjwdsg.multiAgent.agent.ProductManager;
import io.github.xjwdsg.multiAgent.agent.ProductOperator;
import io.github.xjwdsg.multiAgent.agent.Qa;
import io.github.xjwdsg.multiAgent.agent.Security;
import io.github.xjwdsg.multiAgent.agent.Uer;

/**
 * 多智能体角色枚举。
 * 每个角色对应一个 0~9 之间的基础编号，并关联其在 agent 包下对应的 AiServices 接口。
 */
public enum AgentRole {

    /** 顺序: 业务方→产品经理→用户研究员→后端→前端→安全→质量保障→产品运营 */
    BUSINESS_ANALYZOR(0, "业务方", BussinessAnalyzor.class),
    PRODUCT_MANAGER(1, "产品经理", ProductManager.class),
    USER_RESEARCHER(2, "用户研究员", Uer.class),
    BACKEND_ENGINEER(3, "后端开发工程师", Backend.class),
    FRONTEND_ENGINEER(4, "前端开发工程师", FrontEngineer.class),
    SECURITY(5, "安全工程师", Security.class),
    QA(6, "质量保障", Qa.class),
    PRODUCT_OPERATOR(7, "产品运营", ProductOperator.class);

    /** 0~9 之间的基础编号 */
    private final int code;
    /** 角色中文名 */
    private final String roleName;
    /** 对应的 agent 接口类型（用于从 Spring 容器取出对应 Bean） */
    private final Class<?> agentClass;

    AgentRole(int code, String roleName, Class<?> agentClass) {
        this.code = code;
        this.roleName = roleName;
        this.agentClass = agentClass;
    }

    public int getCode() {
        return code;
    }

    public String getRoleName() {
        return roleName;
    }

    public Class<?> getAgentClass() {
        return agentClass;
    }

    /** 按编号查找角色（编号范围 0~7，均在 0~9 之内） */
    public static AgentRole fromCode(int code) {
        for (AgentRole role : values()) {
            if (role.code == code) {
                return role;
            }
        }
        throw new IllegalArgumentException("未知角色编号: " + code);
    }
}
