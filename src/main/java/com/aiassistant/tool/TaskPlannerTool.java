package com.aiassistant.tool;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.*;

/**
 * 任务规划器工具 —— 将复杂任务拆解为有序步骤并追踪执行状态
 *
 * 设计思路：
 *   AI 调用 createPlan() 声明执行计划 → 调用 runParallelSubtasks() 并行执行独立步骤
 *   → 最终汇总结果。纯 Java 实现，无外部依赖。
 *
 * 两种模式：
 *   1. createPlan   —— 声明计划（日志记录 + 返回结构），AI 自行按步骤执行
 *   2. runParallel  —— 将多个子任务并发委托给 Sub-Agent，等待全部完成后汇总
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskPlannerTool {

    private final SubAgentTool subAgentTool;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Tool(description = """
            Declare a multi-step execution plan for a complex task.
            This helps organize your approach before executing steps.
            Returns the plan formatted as a checklist so you can track progress.
            Steps should be ordered; use runParallelSubtasks() for independent steps that can run concurrently.
            """)
    public String createPlan(
            @ToolParam(description = "High-level goal of the plan") String goal,
            @ToolParam(description = "Ordered list of steps, one per line") String steps
    ) {
        String[] stepList = steps.split("\n");
        StringBuilder plan = new StringBuilder();
        plan.append("## Plan: ").append(goal).append("\n\n");
        int i = 1;
        for (String step : stepList) {
            String s = step.trim();
            if (!s.isEmpty()) {
                plan.append("- [ ] **Step ").append(i++).append("**: ").append(s).append("\n");
            }
        }
        plan.append("\nPlan created. Proceed to execute each step.");
        log.info("任务计划:\n{}", plan);
        return plan.toString();
    }

    @Tool(description = """
            Run multiple independent subtasks in PARALLEL using sub-agents, then aggregate the results.
            Use this when subtasks have no dependencies on each other (e.g., searching multiple sources,
            running separate analyses, or processing independent data sets).
            Each subtask is delegated to a separate sub-agent with full tool access.
            Returns all results labeled by subtask.
            Maximum 5 parallel subtasks to avoid overloading.
            """)
    public String runParallelSubtasks(
            @ToolParam(description = "JSON array of subtask descriptions, e.g.: [\"task1\", \"task2\", \"task3\"]")
            String subtasksJson
    ) {
        List<String> tasks = parseJsonArray(subtasksJson);
        if (tasks.isEmpty()) return "ERROR: No subtasks provided. Pass a JSON array of task strings.";
        if (tasks.size() > 5) {
            tasks = tasks.subList(0, 5);
            log.warn("并行任务数超过 5，截断到 5 个");
        }

        log.info("并行执行 {} 个子任务", tasks.size());

        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        List<Future<String>> futures = tasks.stream()
                .map(task -> pool.submit(() -> subAgentTool.delegateToSubAgent(task, null)))
                .toList();
        pool.shutdown();

        StringBuilder result = new StringBuilder();
        result.append("## Parallel Execution Results (").append(tasks.size()).append(" subtasks)\n\n");

        for (int i = 0; i < futures.size(); i++) {
            result.append("### Subtask ").append(i + 1).append(": ").append(tasks.get(i)).append("\n\n");
            try {
                String output = futures.get(i).get(5, TimeUnit.MINUTES);
                result.append(output).append("\n\n");
            } catch (TimeoutException e) {
                result.append("ERROR: Subtask timed out after 5 minutes\n\n");
                futures.get(i).cancel(true);
            } catch (Exception e) {
                result.append("ERROR: ").append(e.getMessage()).append("\n\n");
            }
        }

        return result.toString();
    }

    private List<String> parseJsonArray(String json) {
        if (json == null) return List.of();
        try {
            return MAPPER.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            log.warn("解析子任务 JSON 失败: {}", e.getMessage());
            return List.of();
        }
    }
}