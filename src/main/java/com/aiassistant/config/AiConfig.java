package com.aiassistant.config;

import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Spring AI ChatClient 配置
 *
 * 支持三种模型后端，通过 application.yml 的 A.model-provider 切换：
 *   - anthropic（默认）：Claude 系列
 *   - openai：GPT 系列
 *   - qwen：通义千问（阿里百炼，兼容 OpenAI 接口）
 *
 * 千问接入原理：
 *   阿里云百炼平台的通义千问系列模型完全兼容 OpenAI Chat API 规范，
 *   只需将 OpenAI 的 base-url 指向百炼接口地址，api-key 换成 DashScope Key 即可。
 *   不需要额外引入任何新依赖，spring-ai-starter-model-openai 完全够用。
 */
@Configuration
public class AiConfig {

    @Value("${A.model-provider:anthropic}")
    private String modelProvider;

    /**
     * 默认使用 Anthropic (Claude)
     * 需要在 application.yml 中配置：
     *   spring.ai.anthropic.api-key: ${ANTHROPIC_API_KEY}
     */
    @Bean
    @Primary
    @ConditionalOnProperty(name = "A.model-provider", havingValue = "anthropic", matchIfMissing = true)
    public ChatClient anthropicChatClient(AnthropicChatModel chatModel) {
        return ChatClient.builder(chatModel).build();
    }

    /**
     * 使用 OpenAI (GPT 系列)
     * 需要在 application.yml 中配置：
     *   spring.ai.openai.api-key: ${OPENAI_API_KEY}
     *   spring.ai.openai.chat.options.model: gpt-4o
     */
    @Bean
    @ConditionalOnProperty(name = "A.model-provider", havingValue = "openai")
    public ChatClient openaiChatClient(OpenAiChatModel chatModel) {
        return ChatClient.builder(chatModel).build();
    }

    /**
     * 使用通义千问（阿里云百炼平台）
     *
     * 千问走的是 OpenAiChatModel，通过修改 base-url 指向百炼接口实现：
     *   spring.ai.openai.api-key: ${DASHSCOPE_API_KEY}
     *   spring.ai.openai.base-url: https://dashscope.aliyuncs.com/compatible-mode
     *   spring.ai.openai.chat.options.model: qwen-max
     *
     * 注意：base-url 末尾不要加 /v1，Spring AI 会自动补充
     */
    @Bean
    @ConditionalOnProperty(name = "A.model-provider", havingValue = "qwen")
    public ChatClient qwenChatClient(OpenAiChatModel chatModel) {
        return ChatClient.builder(chatModel).build();
    }
}
