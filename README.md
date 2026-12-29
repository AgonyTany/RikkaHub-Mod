# RikkaHub Mod · 非官方独立版

基于 [RikkaHub](https://github.com/rikkahub/rikkahub) 的正式版构建，AGPL-3.0。与原版独立安装，数据不自动迁移。仅提供 arm64-v8a。

- 针对 ChatGPT 订阅请求，排除不兼容的明文 reasoning.content，保留摘要及加密状态，不修改本地对话。
- 在原更新界面展示上游发布说明和本版说明。更新源仅指向此仓库的正式 Release。
- 每 6 小时检查上游最新正式版。末位版本为本版修订号。上游变动造成补丁失配时停止构建，不发布错误包。
- 不使用原作者的 Firebase 配置。独立应用 ID：`me.rerere.rikkahub.zifei`。

[正式发布及对应源码](../../releases/latest) · 每个版本的 `source.tar.gz` 包含修改后源码和上游许可；构建步骤见 `.github/workflows/release.yml`。

APK 签名证书 SHA-256：`67:AB:7A:2F:65:91:75:7F:D7:00:D5:D4:ED:F1:16:12:F6:56:82:1E:48:98:C2:AB:A8:D4:D3:33:8C:FA:D1:D9`。
