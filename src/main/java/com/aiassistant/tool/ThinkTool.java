package com.aiassistant.tool;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * ReAct 思考工具 —— 强制模型在行动前外化推理过程
 *
 * 当 A.react-mode=true 时，系统提示词要求模型在调用任何其他工具之前
 * 必须先调用 think()，输出其推理/规划内容。
 *
 * 设计思路：
 *   - think() 本身不做任何实质操作，只是给模型一个"合法的输出渠道"
 *   - 模型调用 think() 时，推理内容以 tool_start 事件推送到前端展示
 *   - 强迫模型将内部 monologue 外化，解决"跳过思考直接行动"的问题
 */
@Slf4j
@Component
public class ThinkTool {

    @Tool(description = """
            Think through a problem before taking action. Use this tool to:
            - Plan the steps needed for a complex task
            - Reason about which tools to use and in what order
            - Analyze intermediate results and decide next steps
            - Re-plan when a step fails
            This is your internal reasoning space — call it BEFORE using any other tool.
            """)
    public String think(
            @ToolParam(description = "Your reasoning, step-by-step plan, or analysis of the current situation") String reasoning
    ) {
        log.info("[Think]\n{}", reasoning);
        // 返回简短确认，避免 token 浪费
        return "Thought recorded. Proceed with your plan.";
    }
}