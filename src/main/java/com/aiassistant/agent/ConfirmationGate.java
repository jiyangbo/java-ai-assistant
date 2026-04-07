package com.aiassistant.agent;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;

/**
 * 人工确认门 —— 在危险操作执行前暂停，等待用户通过前端确认/拒绝
 *
 * 工作流：
 *   1. AgentEngine 调用 request() → 向前端推送 "confirm" SSE 事件 → 阻塞当前虚拟线程
 *   2. 用户点击"允许/拒绝" → 前端 POST /api/session/{id}/confirm
 *   3. AgentController 调用 respond() → 解除阻塞 → 工具继续执行或返回"已取消"
 *
 * 超时（默认 60s）后自动取消，防止连接泄漏。
 * 默认关闭（A.confirm-dangerous-tools=false）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConfirmationGate {

    private final ToolEventBus toolEventBus;
    private final SettingsManager settingsManager;

    // sessionId -> 等待队列
    private final ConcurrentHashMap<String, SynchronousQueue<Boolean>> pending = new ConcurrentHashMap<>();

    /**
     * 请求用户确认。当 enabled=false 或无会话上下文时直接放行。
     * 阻塞当前虚拟线程直到用户响应或超时。
     *
     * @return true = 允许执行；false = 拒绝或超时
     */
    public boolean request(String sessionId, String toolName, String description) {
        if (!settingsManager.getBoolean("confirm-dangerous-tools", false) || sessionId == null) return true;

        SynchronousQueue<Boolean> queue = new SynchronousQueue<>();
        pending.put(sessionId, queue);

        // 通知前端弹出确认对话框
        toolEventBus.emit(sessionId, new ToolEventBus.ToolEvent(toolName, "confirm", description));
        log.info("[ConfirmationGate] 等待用户确认: session={} tool={}", sessionId, toolName);

        try {
            int timeoutSeconds = settingsManager.getInt("confirmation-timeout-seconds", 60);
            Boolean result = queue.poll(timeoutSeconds, TimeUnit.SECONDS);
            if (result == null) {
                log.warn("[ConfirmationGate] 超时（{}s），操作取消: session={}", timeoutSeconds, sessionId);
                return false;
            }
            log.info("[ConfirmationGate] 用户{}: session={} tool={}",
                    result ? "允许" : "拒绝", sessionId, toolName);
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            pending.remove(sessionId);
        }
    }

    /** 用户提交确认结果（由 AgentController 调用） */
    public boolean respond(String sessionId, boolean confirmed) {
        SynchronousQueue<Boolean> queue = pending.get(sessionId);
        if (queue == null) {
            log.warn("[ConfirmationGate] 无待确认操作: session={}", sessionId);
            return false;
        }
        return queue.offer(confirmed);
    }

    public boolean isEnabled() { return settingsManager.getBoolean("confirm-dangerous-tools", false); }

    public boolean hasPending(String sessionId) {
        return pending.containsKey(sessionId);
    }
}