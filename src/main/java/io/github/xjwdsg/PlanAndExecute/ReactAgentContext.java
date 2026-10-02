package io.github.xjwdsg.PlanAndExecute;

/**
 * ReactAgent 请求级上下文（ThreadLocal）。
 * <p>
 * 把「历史背景 + 当前技能上下文」放到系统消息里，而不是混入用户消息，
 * 避免这些系统注入的内容被当作"用户输入"落库（react_chat）并在前端历史里展示。
 * sync 工具循环在 boundedElastic 线程上同步执行，systemMessageProvider 与工具调用同线程，
 * 因此能读到本请求绑定的额外系统上下文；无绑定时返回 REACT_SYSTEM_MESSAGE 本身，不影响其他调用方。
 */
public final class ReactAgentContext {
    private static final ThreadLocal<String> SYSTEM_EXTRA = new ThreadLocal<>();

    private ReactAgentContext() {
    }

    /** 绑定当前请求的额外系统上下文（ReactAgentImp.execute 在 sync 循环前调用） */
    public static void setSystemExtra(String extra) {
        SYSTEM_EXTRA.set(extra);
    }

    /** 读取当前请求的额外系统上下文（Llmconfig 的 systemMessageProvider 中调用） */
    public static String getSystemExtra() {
        return SYSTEM_EXTRA.get();
    }

    /** 释放当前请求的额外系统上下文（sync 循环结束后调用） */
    public static void clearSystemExtra() {
        SYSTEM_EXTRA.remove();
    }
}
