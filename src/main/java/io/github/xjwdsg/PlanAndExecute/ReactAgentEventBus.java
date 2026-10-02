package io.github.xjwdsg.PlanAndExecute;

import reactor.core.publisher.Sinks;

/**
 * 把 ReactAgent 同步工具循环期间的"执行进度"实时推送给前端的事件通道。
 * <p>
 * 用 ThreadLocal 绑定当前请求的 Sinks.Many：sync 工具循环在 boundedElastic 线程上同步执行，
 * Llmconfig 里配置的 beforeToolExecution/afterToolExecution 回调与工具调用运行在同一线程，
 * 因此能读到当前请求的 sink 并 tryEmitNext 进度；无请求线程上下文时 emit 为 no-op，不影响其他调用方。
 */
public final class ReactAgentEventBus {
    private static final ThreadLocal<Sinks.Many<String>> CURRENT = new ThreadLocal<>();

    private ReactAgentEventBus() {
    }
    /** 当前请求线程绑定进度通道（ReactAgentImp.execute 在 sync 循环前调用） */
    public static void bind(Sinks.Many<String> sink) {
        CURRENT.set(sink);
    }

    /** 释放当前请求线程的进度通道（sync 循环结束后调用） */

    public static void unbind() {
        CURRENT.remove();
    }

    /** 推送一条进度消息；没有绑定的请求线程时忽略（no-op） */
    public static void emit(String message) {
        Sinks.Many<String> sink = CURRENT.get();
        if (sink != null) {
            sink.tryEmitNext(message);
        }
    }
}
