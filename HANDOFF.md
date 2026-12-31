# RikkaHub Mod 交接说明

## 目标
在官方 RikkaHub 3.5.1 基础上做自签名修改版（原包名 `me.rerere.rikkahub`，应用名 RikkaHub），加一套插件系统。按 16 个阶段推进，每阶段测试通过再进下一阶段。现在在第 12 阶段（插件市场），13～16 未开始。

## 仓库
- 主仓库 `AgonyTany/RikkaHub-Mod`。`main` 是正式版 v3.5.1.5，不要动。开发分支 `dev/plugins`（27c16c34），所有开发都在这里。
- 插件市场 `AgonyTany/RikkaHub-Plugins`（示例插件 Text Count）。
- 主仓库 `updates` 分支是更新清单镜像，供 CDN 读取。
- 设计说明看 `dev/plugins` 的 `docs/phase*.md` 和 `README.md`；补丁在 `patches/`，新增模块在 `modules/`。

## 当前构建
run 52916978488：check、build 通过，device 失败。
原因：`modules/host/src/androidTest/java/me/rerere/mod/MarketUiTest.kt` 第 26 行。`MarketPage` 新增了 `library` 参数，调用还是旧签名。改成 `MarketPage(LibraryState(), Marketplace.DEFAULT, {}, store, null, {zip}) { ... }` 后重跑。

## 必须先处理
提交 9a61c35 加了网络错误细分文案：`modules/host/src/main/java/me/rerere/mod/NetworkReason.kt`、`strings.xml` 里的 `mod_net_*`、`patches/95-dispatch.patch` 里的 `NetworkReason.describe`。用户已决定不要细分，保留原版笼统提示，重点是减少报错本身。请撤回这部分。

## 未解决
- 不开 VPN 时检查更新失败：开发分支已改四路检测，正式版还是旧地址；国内独立更新接口没有部署。
- 聊天频繁提示“网络连接已断开，正在重试（3/3）”：根因没确定。手机实测 chatgpt.com、api.openai.com、cdn.jsdelivr.net 的 TLS 握手间歇失败。不要靠改文案掩盖。

## 后续阶段
13 第三方插件兼容（DSH、Codex、Claude Code，按能力逐项，不承诺完全兼容）；14 SDK 文档、模板、示例；15 全面测试与性能；16 最终验收后合并 `main` 发布。

## 用户规则
- 原版功能和布局默认不变；新增界面尽量复用原版组件，跟随主题，不突兀。
- 插件权限尽可能大，但可停用、可回滚；全局默认只有“标准权限”“开发者权限”。
- 输入框不加按钮：`@` 工作区文件、`$` Skills、`#` 可主动调用的工具型插件；选中项行内显示，可整体删除。
- 「＋」→ 扩展管理 → 插件：所有插件的全局开关；`#` 仍只列对话工具插件。
- 指定插件优先调用，其他插件可辅助；未指定时由模型判断。
- 备份：“文件”选项包含插件系统；两项全选后长按备份是加密完整备份（本地工作区、Rootfs、SSH 凭据）。
- 每阶段做完再进下一阶段，不要求速度；技术方案自行择优，只有涉及功能、数据安全或必须用户决定时才问。
- 不动 `main` 和正式版，不发布未完成的版本，不用用户的模型额度，不碰真实凭据。
- 正式发布要等用户验收。

## 注意
CI 只在 `main` 和 `dev/plugins` 触发，发布只在 `main`。以远端提交为准。
