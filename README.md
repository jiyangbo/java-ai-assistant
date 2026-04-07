# Java AI Assistant

轻量级 Java AI 助手，实现了 OpenClaw 的核心能力：**自主决策 + Tool-Use 循环 + Skill 系统**。

基于 Spring Boot 3 + Spring AI，支持 Claude / GPT-4o 等主流模型。

---

## 核心架构

```
用户输入
   │
   ▼
AgentEngine.chat()
   │
   ├── SystemPromptBuilder.build()
   │      ├── 运行环境信息
   │      └── Skills 摘要列表（name + description）
   │
   ├── SessionManager  →  拼装历史消息
   │
   └── ChatClient（Spring AI）
          │
          └── Tool-Use 循环（自动）
                 ├── LLM 推理 → 决定调用哪个工具
                 ├── 执行工具（ShellTool / WebFetchTool / SkillTool）
                 ├── 工具结果追加消息
                 └── LLM 继续推理 → 直到返回最终文本
```

### 三类工具

| 工具 | 对应 OpenClaw | 说明 |
|------|--------------|------|
| `ShellTool.exec()` | `exec` 工具 | 执行 shell 命令、数据库查询、脚本 |
| `ShellTool.writeFile()` | `write` 工具 | 保存文件到 workspace |
| `ShellTool.readFile()` | `read` 工具 | 读取文件内容 |
| `WebFetchTool.fetchPage()` | `web_fetch` 工具 | HTTP 抓取网页 → Markdown |
| `SkillTool.readSkill()` | `read` + Skills 系统 | AI 主动读取 SKILL.md |

### Skill 工作流程

```
1. System Prompt 注入所有 Skill 的 name + description（精简摘要）
2. AI 收到用户任务后，扫描 <available_skills> 列表
3. AI 决定：这个任务匹配 "shell" skill
4. AI 主动调用 read_skill("shell") 获取完整指导
5. AI 按照 SKILL.md 里的最佳实践执行任务
```

---

## 快速开始

### 1. 配置 API Key

```bash
export ANTHROPIC_API_KEY=sk-ant-xxx
```

或在 `application.yml` 中设置：
```yaml
spring.ai.anthropic.api-key: sk-ant-xxx
```

### 2. 启动服务

```bash
mvn spring-boot:run
```

### 3. 调用 API

```bash
# 基础对话
curl -X POST http://localhost:8080/api/chat \
  -H "Content-Type: application/json" \
  -d '{"message": "查询一下本机有没有安装 python3", "sessionId": "test"}'

# 数据库查询
curl -X POST http://localhost:8080/api/chat \
  -H "Content-Type: application/json" \
  -d '{"message": "连接 postgres://user:pass@localhost/mydb，查询 users 表有多少条记录", "sessionId": "test"}'

# 网页抓取
curl -X POST http://localhost:8080/api/chat \
  -H "Content-Type: application/json" \
  -d '{"message": "抓取 https://httpbin.org/json 的内容并解析", "sessionId": "test"}'
```

### 4. 本地 CLI 模式（开发调试）

```bash
AI_CLI_MODE=true mvn spring-boot:run
```

---

## 添加自定义 Skill

在 `~/.ai-assistant/skills/` 目录下创建文件夹和 `SKILL.md`：

```
~/.ai-assistant/skills/
└── my-database/
    └── SKILL.md
```

**SKILL.md 格式：**

```markdown
---
name: my-database
description: "Query our internal PostgreSQL database at db.internal:5432.
Use when: user asks about orders, users, products, revenue stats.
NOT for: other databases or external APIs."
---

# My Database Skill

## Connection
```bash
psql "postgresql://readonly:secret@db.internal:5432/prod"
```

## Common Queries

### 今日订单数
```bash
psql "postgresql://..." -c "SELECT count(*) FROM orders WHERE created_at >= CURRENT_DATE;"
```

### 用户统计
```bash
psql "postgresql://..." -c "
SELECT date_trunc('month', created_at) AS month, count(*)
FROM users GROUP BY 1 ORDER BY 1 DESC LIMIT 6;"
```
```

**重启服务后即可使用。** AI 会自动发现并在合适时机调用该 Skill。

---

## 添加自定义工具

1. 创建带 `@Tool` 注解的 Spring Bean：

```java
@Component
public class MyTool {
    
    @Tool(description = "Send notification to Slack channel")
    public String sendSlack(
            @ToolParam(description = "Slack channel name") String channel,
            @ToolParam(description = "Message text") String message) {
        // 实现逻辑
        return "Sent to #" + channel;
    }
}
```

2. 在 `AgentEngine` 的 `.tools()` 中注入：

```java
@Autowired
private MyTool myTool;

// 在 chat() 方法中：
.tools(shellTool, webFetchTool, skillTool, myTool)
```

---

## 切换 LLM 模型

**切换到 OpenAI GPT-4o：**

`application.yml`：
```yaml
spring.ai.openai.api-key: ${OPENAI_API_KEY}
```

`AiConfig.java`：
```java
@Bean
public ChatClient chatClient(OpenAiChatModel chatModel) {
    return ChatClient.builder(chatModel).build();
}
```

**切换到本地 Ollama：**
```yaml
spring.ai.ollama.base-url: http://localhost:11434
spring.ai.ollama.chat.options.model: qwen2.5:14b
```

---

## 项目结构

```
src/main/java/com/aiassistant/
├── AiAssistantApplication.java     # Spring Boot 启动类
├── agent/
│   ├── AgentEngine.java            # 核心决策引擎（Tool-Use 循环）
│   ├── AgentController.java        # REST API 控制器
│   ├── CliRunner.java              # 命令行交互模式
│   └── SystemPromptBuilder.java    # System Prompt 构建
├── skill/
│   ├── SkillEntry.java             # Skill 元数据模型
│   └── SkillRegistry.java          # Skill 扫描、加载、注册
├── session/
│   └── SessionManager.java         # 多会话历史管理
├── tool/
│   ├── ShellTool.java              # exec / read / write 工具
│   ├── WebFetchTool.java           # HTTP 抓取工具
│   └── SkillTool.java              # read_skill 工具
└── config/
    └── AiConfig.java               # Spring AI 配置

src/main/resources/
├── application.yml                 # 应用配置
└── skills/                         # 内置 Skills
    ├── web-search/SKILL.md
    ├── shell/SKILL.md
    └── http-fetch/SKILL.md
```
