# RikkaHub Mod · 非官方原包名版

基于 [RikkaHub](https://github.com/rikkahub/rikkahub) 的正式版构建，AGPL-3.0。与官方签名不同，不能与官方版共存或直接覆盖。请先完整迁移工作区和备份数据。旧共存版更新通道停留在 3.4.1.3。仅提供 arm64-v8a。

- 针对 ChatGPT 订阅请求，排除不兼容的明文 reasoning.content，保留摘要及加密状态，不修改本地对话。
- ChatGPT 订阅保留官方登录，另提供「Codex CLI 登录（旧版）」，走 chatgpt.com 的 Codex 后端并可显示 5 小时和每周用量。
- 在原更新界面展示上游发布说明和本版说明。更新源仅指向此仓库的正式 Release。
- 每 6 小时检查上游最新正式版。末位版本为本版修订号。上游变动造成补丁失配时停止构建，不发布错误包。
- 不使用原作者的 Firebase 配置。应用 ID：`me.rerere.rikkahub`。

[正式发布及对应源码](../../releases/latest) · 每个版本的 `source.tar.gz` 包含修改后源码和上游许可；构建步骤见 `.github/workflows/release.yml`。

APK 签名证书 SHA-256：`67:AB:7A:2F:65:91:75:7F:D7:00:D5:D4:ED:F1:16:12:F6:56:82:1E:48:98:C2:AB:A8:D4:D3:33:8C:FA:D1:D9`。
