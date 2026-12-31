# 13 · 第三方插件的静态技能适配

本阶段是能力级兼容，不是第三方应用或插件运行时的移植。插件管理仍使用原生包、权限、启停、回滚及备份机制。用户在原有「扩展管理 → 插件 → 安装 → 本地 ZIP」选择文件，确认预览后安装；默认关闭。启用后，通过输入框 `$` 显式选择导入的技能（助手的技能模式须为 MANUAL 或 MIXED；AUTO、OFF 沿用既有规则，不执行这种显式引用）。不会向模型自动注入静态技能，不改变 `#` 工具选择或既有原生技能设置。

## 已适配子集及输入

| 来源 | 已适配的本地 ZIP |
|---|---|
| OpenAI Agent Plugins / Codex | 根 `plugin.json`，`$schema` 为 `https://agent-plugins.org/schemas/1.0.0/plugin.schema.json`，静态 `skills/<name>/SKILL.md`；或传统 `.codex-plugin/plugin.json` 和默认 `skills/`、显式技能根目录 |
| Claude Code | `.claude-plugin/plugin.json`，静态 `skills/<name>/SKILL.md` 或显式技能根目录 |
| DeepSeek Harness (DSH) | DSH 本地技能的版本化静态 ZIP 导出：根 `package.json` 标注 name、version，包含 `.dsh/skills/` 或 `.agents/skills/`（二选一），目录 `<name>/SKILL.md` 或平面 `<name>.md` |

所有格式只接受明确的包名、三段数字版本、无歧义的静态技能路径；可有专门的根级 README/LICENSE 等纯文本文档，不执行、不导入其他资产。ZIP 可有一个外层包目录。Skill frontmatter 采用受限的单行 `name`、`description`，可含 `user-invocable: true`、`disable-model-invocation: true/false`（导入后统一为用户手动选择）；不支持任意 YAML、工具权限、子代理、模型选择、外部引用执行或动态模板。例：

```md
---
name: greeting
description: 用一句简短的中文问候。
---
根据用户提供的场合，写一句得体的中文问候。
```

原始外部格式中的目录名称应等于 skill 的 name。已知命令、hooks、MCP（stdio 或远程）、LSP、apps、agents、脚本、依赖安装、Node/Cordis、二进制以及依赖这些能力的混合包，均不作为可运行插件安装。不会自动连接网络、安装 npm 或运行脚本。DSH 的 `dsh.bundle.patch` 是 Node/Cordis 运行配置；例如 T-Auto/dsh-ops 并不是只读技能压缩包，不能在此运行。原生插件市场和 GitHub 安装的原始哈希/格式约束不变；本阶段转换只在本地 ZIP 入口进行。

## 运行边界

- 压缩包总量、项数、单项和解压后总量均受限，禁止路径越界、重复及多格式歧义。仅转换静态技能文本；原始 ZIP 不在宿主代码执行路径中。拒绝超限或损坏输入，不做部分安装。
- 转换只生成原生清单、`Kind.SKILL` 和返回 JSON 字符串常量的脚本。保留命名空间 `compat.<family>.p<digest>`；原生包读取（包括恢复或升级）也强制校验该命名空间仅具有静态脚本结构及 `script.run` 权限。外部清单不能授予其他权限。不同版本/正文进入原有身份摘要，原授权不复制给变化后的包。
- 导入文本是由用户明确选择后载入的第三方说明，不是新权限或系统指令；不能使现有工具越过原授权规则。安装、恢复和更新都不会自动启用。停用、卸载和更新使用原生注册代次与生命周期，而不是复制到不可统一撤回的系统技能目录。
- 兼容范围仅上述静态子集。其他版本/格式或尚未实测的客户端行为不作完全兼容承诺。

## 规范来源（2026-12-31 核对）

- OpenAI: https://developers.openai.com/plugins/build/plugins
- OpenAI Skills: https://developers.openai.com/plugins/build/skills
- Claude Code: https://code.claude.com/docs/en/plugins/manifest-reference
- DSH 技能: https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/subsystems/skills.md
- DSH 插件: https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/user/develop/basic/publish.md
- DSH 运行型插件示例: https://github.com/T-Auto/dsh-ops/tree/v0.3.0

## 验收

先验证各种格式转换、ZIP及清单边界、身份/版本相容、静态 JSON 转义、非静态保留命名空间拒绝。再验证本地选择、预览取消/确认、默认关闭、`$` 显式候选和载入、停用及回滚。须通过既有全部 JVM/设备测试及本阶段设备用例；只通过解析或源码预检不等于完成设备验收。
