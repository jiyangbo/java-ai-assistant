---
name: ppt-generation
description: "制作 PPT / 演示文稿 / 幻灯片。触发词：制作PPT、做个演示、生成幻灯片、做个汇报、做个课件。"
---

# PPT 生成 Skill

## 工具说明

使用 `generatePpt` 工具生成演示文稿，生成后自动显示下载卡片，**不需要再调用 `shareFile`**。

---

## 标准流程

### 第一步：了解需求
先和用户确认：
- 主题是什么？
- 大概几页？有无具体章节要求？
- 是否指定模板风格？（如有，调用 `listPptTemplates` 查看可用模板）

### 第二步：规划结构
在脑中（或输出给用户）确定幻灯片结构，典型结构：
```
1. cover     — 封面
2. content   — 目录/概述（用 bullets 列出各章节）
3. section   — 章节一标题页
4. content   — 章节一内容（1-2页）
5. section   — 章节二标题页
6. content   — 章节二内容（1-2页）
...
N. closing   — 结束页
```

### 第三步：调用 generatePpt

构造 JSON 时的注意事项：
- **bullets 每条不超过 30 字**，提炼关键词，不写长句
- **每页 bullets 不超过 6 条**，宁可多分几页也别堆在一页
- **section 页起分隔作用**，每个主要章节前都加一个
- **cover 的 subtitle** 写副标题、日期或部门名
- **closing 的 subtitle** 写"欢迎提问"或联系方式

```json
{
  "template": "business",
  "slides": [
    {"type": "cover",   "title": "2024年度工作总结", "subtitle": "研发部 · 2025年1月"},
    {"type": "content", "title": "汇报目录",
     "bullets": ["一、年度核心成果", "二、项目进展回顾", "三、团队建设", "四、2025年计划"]},
    {"type": "section", "title": "一、年度核心成果"},
    {"type": "content", "title": "核心数据",
     "bullets": ["交付功能模块 12 个，按时完成率 95%", "系统可用性 99.7%，较去年提升 0.5%",
                 "线上 Bug 数量下降 42%", "研发周期平均缩短 18%"]},
    {"type": "section", "title": "二、项目进展回顾"},
    {"type": "two_column", "title": "项目对比",
     "left_title": "顺利完成", "left_bullets": ["用户中心重构", "支付链路优化", "数据看板 v2"],
     "right_title": "延期/挑战", "right_bullets": ["推荐系统延期 2 周", "跨端兼容问题较多"]},
    {"type": "section", "title": "四、2025年计划"},
    {"type": "content", "title": "重点方向",
     "bullets": ["推进 AI 能力集成", "完成微服务拆分第二阶段", "建立自动化测试体系", "扩充团队至 20 人"]},
    {"type": "closing", "title": "感谢聆听", "subtitle": "欢迎提问与交流"}
  ]
}
```

---

## Slide 类型速查

| type | 用途 | 必填字段 | 可选字段 |
|------|------|----------|----------|
| `cover` | 封面 | `title` | `subtitle` |
| `section` | 章节分隔 | `title` | — |
| `content` | 内容页 | `title` | `bullets[]` |
| `two_column` | 双栏对比 | `title`, `left_title`, `right_title` | `left_bullets[]`, `right_bullets[]` |
| `closing` | 结束页 | `title` | `subtitle` |

---

## 模板选择

- **无模板**：省略 `template` 字段或填 `"default"`，使用内置深海蓝专业配色
- **有模板**：先调用 `listPptTemplates` 查看文件名，填入 `template` 字段（不含 .pptx）
  - 用户的模板放在 workspace 下的 `ppttemplate/` 目录

---

## 常见场景示例

### 工作汇报（8-12页）
封面 → 目录 → [章节 → 内容×2] × 3 → 结束

### 产品介绍（6-8页）
封面 → 产品概述 → 核心功能×2 → 竞品对比(two_column) → 商业模式 → 结束

### 培训课件（10-15页）
封面 → 学习目标 → [章节 → 内容×2-3] × 3 → 课程总结 → 结束

---

## 注意事项

- 生成后**不要再调用 `shareFile`**，`generatePpt` 已内置触发下载
- 如用户提供了大量内容，**先整理提炼再生成**，不要把原文直接塞进 bullets
- 中文内容优先，`微软雅黑` 字体，全程无需用户安装任何依赖
