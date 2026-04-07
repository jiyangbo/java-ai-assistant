# Changelog

所有版本记录遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 规范。

---

## [v1.4.0] - 2026-03-05

### Added - 记忆系统
- `MemoryManager` — 文件型持久化记忆，每条记忆存为 `memory-dir/{key}.json`
- `MemoryTool` — AI 可调用的记忆工具：`saveMemory` / `recallMemory` / `listMemories` / `searchMemory` / `deleteMemory`
- `SystemPromptBuilder` 自动将记忆摘要注入 System Prompt，AI 每轮对话均可感知历史记忆

### Added - 工具增强
- `GitTool.gitRun()` — 封装全套 git 操作，参数化执行避免注入风险
- `CodeSandboxTool.runCode()` — 代码执行沙箱，支持 **Python / Node.js / Bash / Java**，写临时文件执行后自动清理

### Added - 多 Agent 协作
- `SubAgentTool.delegateToSubAgent()` — 独立隔离子 Agent，有完整工具访问权限，不污染主会话上下文
- `TaskPlannerTool.createPlan()` — 声明式执行计划，输出 Checklist 格式便于追踪
- `TaskPlannerTool.runParallelSubtasks()` — 并发委托最多 5 个子任务给独立 Sub-Agent，自动汇总结果

### Added - MCP Server
- 引入 `spring-ai-mcp-server-webmvc-spring-boot-starter` 依赖
- `McpServerConfig` 将 shell / fetch / git / code / memory / database 工具暴露为 MCP 协议端点
- 接入地址：`http://localhost:8080/mcp/sse`，支持 Cursor、Claude Desktop、VS Code 等 MCP 客户端

### Added - Web UI 改进
- 左侧**会话侧边栏**：列出所有历史会话（标题 + 更新时间 + 消息数），支持点击切换
- **新建会话**按钮
- 侧边栏折叠/展开切换按钮
- 工具调用可视化辅助函数 `appendToolCall()`（前端预留，可配合后端 `event:tool` SSE 事件触发）

### Changed
- `SessionManager` 新增会话元数据（`SessionMeta`：title / createdAt / updatedAt / messageCount）
- `AgentController` 新增 `GET /api/sessions` 和 `GET /api/session/{id}/history` 接口
- `AgentEngine` 注册全套新工具（memory / git / sandbox / subagent / planner）
- `application.yml` 新增 `A.memory-dir` / `A.sandbox-timeout-seconds` 配置项

---

## [v1.3.0] - 2026-03-05

### Added - 静态资源本地化
- 将所有 CDN 依赖下载到 `static/lib/` 目录，实现**完全离线可用**
  - `lib/marked/marked.min.js`
  - `lib/highlight.js/highlight.min.js`（全量 UMD bundle）
  - `lib/highlight.js/styles/github-dark.min.css` + `github.min.css`
  - `lib/katex/katex.min.js` + `katex.min.css` + `fonts/`（60 个字体文件）

### Fixed
- 修复 `hljs is not defined` 错误：原 `lib/core.min.js` 是 CommonJS 格式（`module.exports`），浏览器无法直接识别
- 改用 `@highlightjs/cdn-assets@11/highlight.min.js`（UMD 全量包），`window.hljs` 正确挂载

---

## [v1.2.0] - 2026-03-04

### Added
- `DatabaseTool` — JDBC 结构化查询工具，支持 MySQL / PostgreSQL / SQLite / H2，结果格式化为 Markdown 表格
- `SkillWatcher` — 基于 `WatchService` 监听 `skills-dir`，外部 SKILL.md 文件变动时自动热重载，无需重启
- `BrowserLauncher` — 应用启动后自动打开浏览器（可通过 `A.auto-open-browser=false` 关闭）

---

## [v1.1.0] - 2026-03-03

### Added - Web UI
- `static/index.html` — 完整前端聊天界面
  - SSE 流式接收，逐 Token 实时渲染
  - Markdown 渲染：marked@12（标题 / 列表 / 表格 / 代码块 / 引用）
  - 代码高亮：highlight.js@11（Java / Python / JavaScript / Bash / SQL / JSON / XML / YAML / TypeScript / Go / Rust / C++）
  - 数学公式：KaTeX@0.16（行内 `$...$` + 块级 `$$...$$`）
  - 明/暗主题切换，偏好持久化到 localStorage
  - 用户头像自定义（Emoji 快选 / 任意文字 / 上传图片），持久化到 localStorage
  - 会话标识徽章（显示 sessionId 前 8 位）
  - 快捷提示词区块

---

## [v1.0.0] - 2026-03-01

### Added - 初始版本
- **技术栈**：Spring Boot 3.3.4 + Spring AI 1.0.0 + Java 21
- `AgentEngine` — 核心决策引擎，驱动 Tool-Use 自主循环（同步 + 流式双模式）
  - 用 `MethodToolCallbackProvider` 解决 CGLIB 代理导致 `@Tool` 扫描失败的问题
- `ShellTool` — `exec` / `readFile` / `writeFile`，支持管道/重定向，超时保护，输出截断
- `WebFetchTool` — HTTP 抓取 + HTML→Markdown 转换，SSRF 防护（拦截内网地址）
- `SkillTool` — `readSkill()` 让 AI 按需读取完整 SKILL.md 内容
- `SkillRegistry` — 启动时扫描内置 + 外部 Skills，构建 `<available_skills>` 注入
- `SessionManager` — 多会话历史管理，超出 `historyLimit×2` 自动剪枝保留最新对话
- `AgentController` — REST API：`POST /api/chat`（同步）/ `POST /api/chat/stream`（SSE 流式）/ `DELETE /api/session/{id}`
- `CliRunner` — 命令行交互模式（`A.cli-mode=true` 启用）
- `SystemPromptBuilder` — 组合 运行环境 + 工具原则 + Skills 列表 + 回复风格
- `AiConfig` — 多模型后端：**Anthropic (Claude)** / **OpenAI (GPT)** / **通义千问（阿里百炼）**，通过 `A.model-provider` 切换
- 内置 3 个 Skills：`web-search` / `shell` / `http-fetch`