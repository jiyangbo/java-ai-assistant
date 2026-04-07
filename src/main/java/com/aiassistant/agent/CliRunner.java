package com.aiassistant.agent;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Scanner;

/**
 * 命令行交互模式 —— 本地开发测试用
 *
 * 启动方式：在 application.yml 中设置
 *   A.cli-mode: true
 *
 * 或者用环境变量：
 *   AI_CLI_MODE=true java -jar app.jar
 *
 * 使用：
 *   > 帮我抓取 https://httpbin.org/get 的内容
 *   > 查询一下本机有没有安装 python3
 *   > exit  （退出）
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "A.cli-mode", havingValue = "true")
public class CliRunner implements CommandLineRunner {

    private final AgentEngine agentEngine;
    private static final String SESSION_ID = "cli-session";

    @Override
    public void run(String... args) {
        Scanner scanner = new Scanner(System.in);
        System.out.println("\n=== Java AI Assistant (CLI Mode) ===");
        System.out.println("输入问题开始对话，输入 'exit' 退出，'clear' 清空会话\n");

        while (true) {
            System.out.print("You: ");
            String input = scanner.nextLine().trim();

            if (input.isEmpty()) continue;
            if ("exit".equalsIgnoreCase(input) || "quit".equalsIgnoreCase(input)) {
                System.out.println("再见！");
                break;
            }
            if ("clear".equalsIgnoreCase(input)) {
                agentEngine.clearSession(SESSION_ID);
                System.out.println("(会话已清空)\n");
                continue;
            }

            System.out.println("AI: (思考中...)");
            long start = System.currentTimeMillis();

            String reply = agentEngine.chat(SESSION_ID, input);
            long elapsed = System.currentTimeMillis() - start;

            System.out.println("AI: " + reply);
            System.out.printf("    (%.1f秒)\n\n", elapsed / 1000.0);
        }

        scanner.close();
    }
}
