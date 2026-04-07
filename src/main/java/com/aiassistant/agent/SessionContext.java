package com.aiassistant.agent;

/**
 * 线程本地会话上下文 —— 在工具 callback 包装器中设置，工具方法内部可读取
 *
 * 解决问题：Spring AI 在内部线程调用工具回调，需要一种方式将 sessionId 传递进去，
 * 而不修改工具方法签名。通过 ThreadLocal 在 sessionCallbacks() 包装器中注入。
 *
 * 注意：不要与 Spring AI 的 org.springframework.ai.tool.execution.ToolContext 混淆。
 */
public class SessionContext {

    private static final ThreadLocal<String> SESSION = new ThreadLocal<>();

    public static void set(String sessionId) {
        SESSION.set(sessionId);
    }

    public static String get() {
        return SESSION.get();
    }

    public static void clear() {
        SESSION.remove();
    }
}