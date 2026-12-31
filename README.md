# RikkaHub Mod · 非官方原包名版

基于 [RikkaHub](https://github.com/rikkahub/rikkahub) 的正式版构建，AGPL-3.0。与官方签名不同，不能与官方版共存或直接覆盖。请先完整迁移工作区和备份数据。旧共存版更新通道停留在 3.4.1.3。仅提供 arm64-v8a。

- 针对 ChatGPT 订阅请求，排除不兼容的明文 reasoning.content，保留摘要及加密状态，不修改本地对话。
- 在原更新界面展示上游发布说明和本版说明。更新源仅指向此仓库的正式 Release。
- 每 6 小时检查上游最新正式版。末位版本为本版修订号。上游变动造成补丁失配时停止构建，不发布错误包。
- 不使用原作者的 Firebase 配置。应用 ID：`me.rerere.rikkahub`。

[正式发布及对应源码](../../releases/latest) · 每个版本的 `source.tar.gz` 包含修改后源码和上游许可；构建步骤见 `.github/workflows/release.yml`。

APK 签名证书 SHA-256：`67:AB:7A:2F:65:91:75:7F:D7:00:D5:D4:ED:F1:16:12:F6:56:82:1E:48:98:C2:AB:A8:D4:D3:33:8C:FA:D1:D9`。

## 01 · 开发工作树

`dev/plugins` 只运行无签名验证，不上传安装包、不调用发布机密。`main` 为正式渠道，合并前沿用原有工作流。版本配置集中在 `baseline.json`；本阶段沿用原版本，不发新版本。

1. 在独立的干净目录检出 `baseline.json` 中指定的上游 commit，命名为 `src-upstream`。不要在日常工作目录直接套补丁。
2. 执行 `python3 -m unittest discover -s tests -v`；`python3 tools/prepare.py src-upstream 3.5.1 d5ff9163dd2302e65faeb55017dc01646a066298`；`python3 tools/verify.py src-upstream 3.5.1.5`。
3. 使用工作流中的 JDK 21、Android SDK、Node 22 和 pnpm 11，安装 web-ui 锁定依赖，在组装目录执行 `./gradlew :mod:plugin-api:testDebugUnitTest :mod:plugin-core:testDebugUnitTest :mod:host:testDebugUnitTest assembleGithubRelease`。

`patches/` 仅保存宿主接入差异，按序统一预检；不得跳过冲突。`modules/` 原样映射到上游 `mod/`，现有 `:mod:host`、`:mod:plugin-api`、`:mod:plugin-core`，后续按实际实现增加模块。`tools/resolve.py` 负责校验发布目标，`tools/manifest.py` 生成原包名版清单；旧共存版沿用 `legacy.json`。正式发行需递增修订号或采用更新的上游版本。更新前先在开发分支重跑验证。正式签名只在独立的发布任务执行。

[阶段 02：宿主 SDK 与生命周期](docs/phase02.md) · [阶段 13：第三方静态技能兼容](docs/phase13.md) · [SDK v1 开发指南、模板与示例](docs/sdk.md)
