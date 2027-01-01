# 发布资产封存与独立只读复验

仅服务于已批准、固定上游和明确候选的发布准备，不自动创建、上传、公开或镜像任何 release，不读取签名密钥。`tools/release_assets.py` 的全部远端调用为 GitHub REST GET；环境中的 GitHub CLI 负责自己的认证，本工具不显示令牌或响应原文。失败返回非零，工作流必须停止。

## 顺序与接口

下列命令均须在实际候选的干净 Git checkout 内执行，使用同一固定 `--version`、`--code`、`--upstream-sha`、`--candidate`。`--run-id` 必须显式指定负责构建草稿的 GitHub Actions run ID（并非 job ID）。后续公开操作由已确认的历史成功 run 和独立 artifact ID/SHA 输入确定，不能从远端可重新编辑的 manifest 自动选定历史 run。以下仅为验证器接口示意，不是执行签名或发布的命令：

```bash
python3 tools/release_assets.py stamp-source --directory src \
  --version "$VERSION" --code "$CODE" --upstream-sha "$UPSTREAM_SHA" \
  --candidate "$GITHUB_SHA" --run-id "$GITHUB_RUN_ID"
```

`stamp-source` 应在源码组装成功后、生成 `source.tar.gz` 前执行。验证实际 `src` 的固定 upstream Git HEAD、Gradle 版本和包名、候选模块及 SDK 测试 fixture 内容；独占写入 `MOD-RELEASE-SOURCE.json`，绑定版本、upstream、candidate、run ID 及全部文件内容/符号链接的整树摘要。归档使用 `tar --exclude=.git -C src -czf source.tar.gz .`。源包无需解压即可复验：拒绝异常路径、重复、越界链接、链接下面的子项、超限、额外/缺失的 `mod` 文件及树摘要或标记不匹配。保留上游合法的相对符号链接，不接触实际凭据。

草稿和公开验收须另行从固定上游 SHA 检出全新 `release-reference` 源码树，执行当前候选的 `prepare.py` 与 `verify.py`。每次 `prepare` 及 `verify-*` 都要传 `--reference-source release-reference`；不得使用待验 tar 解包、带 stamp 的源包或远端元数据作为独立参考。验证器读取参考 Git HEAD、Gradle、mod/SDK 文件和整树内容 SHA，与 tar 实际内容逐字节摘要比对；即使对替换后的 tar 自行重算 stamp、manifest 和 SHA256SUMS 仍无法通过。

在独立资产目录中只放实际已签名 APK、`source.tar.gz`、`update.json`、`original.json` 四件；原始构建的未签名 APK 必须在目录之外，且不可再次签名已有签名的输入：

```bash
python3 tools/release_assets.py prepare --directory "$ASSETS" \
  --version "$VERSION" --code "$CODE" --upstream-sha "$UPSTREAM_SHA" \
  --candidate "$GITHUB_SHA" --run-id "$GITHUB_RUN_ID" \
  --reference-source release-reference \
  --aapt "$AAPT" --apksigner "$APKSIGNER" --unsigned "$UNSIGNED_APK"
```

使用真实 `aapt`、`apksigner verify --verbose --print-certs` 确认包名、版本名、版本号、仅 arm64-v8a、唯一允许的证书指纹及有效 v2/v3 签名；签名后的非 JAR 签名元数据 ZIP 载荷逐项与未签名构建一致。若某个打包/签名工具无法验证，立即拒绝。SHA 校验不替代 APK 签名验证。原版独立的 `update.json` 必须与 `legacy.json` 原始字节一致；`original.json` 必须含正确版本、规范 UTC 时间、本版说明及唯一正确 APK 名称/地址/大小，不接受重复键。

**时间语义（兼容既有字段）**

- `original.json` 的 `publishedAt`：草稿资产准备时间（`tools/manifest.py` 生成该不可变资产时的 UTC 时刻），不是上游发布时间，也不是本版正式公开时间。
- GitHub 已公开 Release API 的 `published_at`：实际公开发布时间，可能明显晚于草稿资产准备时间；草稿尚未公开时不存在可靠的实际公开时刻。
- 应用优先从 GitHub Release API 读取实际公开时间；备用 JSON（正式 Release 资产、raw、CDN 镜像）为兼容旧客户端仍沿用 `publishedAt`，只能提供已封存的准备时间，不保证与 API 时间一致。更新详情当前直接展示日期，并不标注来源；不能据备用日期推定准确的对外发布时间。
- 保留既有 JSON 字段与校验格式，原版/旧通道行为不变。`original.json` 封存后不改写，否则原草稿 proof、资产 SHA256 和镜像的字节一致性将失效。以 GitHub 已公开 Release 记录确认真实发布时间，不靠重新生成草稿元数据、签名或发布动作补写这一字段。

生成 `release-assets.json`（包含候选、run ID、上游、包、ABI、版本、签名指纹及四件实际产物大小/SHA256）和 `SHA256SUMS`（精确覆盖另外五件，不自包含）。不得使用旧的 manifest 或额外资产、重复文件、缺失文件、其他候选或版本。不能将尚未验证的本地文件夹当作已经可发布。

- 初次 `verify-draft`: 与 `prepare` 相同身份参数（包括原构建 `--run-id` 和独立 `--reference-source`），加 `--release-id <数字ID>`、两个验证工具路径及 `--proof-out release-readback-proof.json`，不传 `--unsigned`。目录为完整已封存6件。另行创建/上传草稿后才调用；真实远端6件全部下载、本地复验、独立源树及前后快照通过后才独占写入 proof，不允许覆盖，不作为第7个 release asset。
- 后续 `verify-existing`、`verify-draft`、`verify-published`: 一律要求已经从原草稿历史成功 run 的独立不可变 Actions artifact 获取并核验的 `--proof release-readback-proof.json`、显式原 `--run-id`、同一 release ID 和独立 `--reference-source`。所有字段及六件资产名称、ID、大小、SHA256 和说明摘要均须与原 proof 完全一致。`verify-existing` 的下载目标目录必须为空；全部实际远端下载及本地验收成功后才放入目标目录。`verify-published` 还要求已公开、非预发布及实际 tag 指向同一候选。

独立 proof 由原构建并实际核验成功的草稿 job 上传为固定名称的不可覆盖 Actions artifact（不是发布资产），包含精确 repository/candidateCommit/upstreamCommit/version/versionCode/runId、releaseId、tag、签名与ABI、独立源码树摘要、release notes 摘要，以及六件实际远端资产的名称/ID/大小/SHA。后续工作流必须用独立显式 run ID、artifact ID、artifact ZIP SHA 查验原 owner 成功 run、不可过期、唯一对应 artifact、真实下载字节和唯一 proof JSON；缺失或不符立即停止。校验器不会自行从可变 release manifest 获准确定 run，也不会在后续重验中生成新的历史 proof。

这三项通过精确 ID 列出草稿/发布及全部分页资产，不以 tag 下载可能混淆的文件。逐件通过资产 ID 下载实际二进制、验证大小和 GitHub 声明的 SHA256、复验本地封存及源/签名/JSON。下载前后重新读取 release、资产 ID/摘要/状态及 tag 引用（草稿时 tag 可以不存在；若存在必须解析至候选）。任何内容或快照变化都停止。下载计数变化不视为篡改。独立 proof 防止发布资产被整体替换后重新自洽封存；独立参考源防止错误源码在初次或再次封存时被纳入；两者互补，不可替代。检查不意味着 GitHub API 提供原子化发布事务：调用者仍须采用准确 release ID、重新检查最终授权/候选状态，公开后再次核验，只有成功才镜像；不能阻止外部写权限持有者在最后一次读取之后并发修改。

GitHub 实际接口依据（2026-12-31 核对）：[Release assets](https://docs.github.com/en/rest/releases/assets)、[Releases](https://docs.github.com/en/rest/releases/releases)、[gh api](https://cli.github.com/manual/gh_api)。草稿文件下载通过 `Accept: application/octet-stream` 处理真实资产响应（由 gh 客户端处理 200/302，核对实际内容不接受仅元数据）；列表使用 `--paginate --slurp`。

## 验证边界

`tests/test_release_assets.py` 使用模拟 REST 服务和 Android 验证工具响应验证正反例，无真实签名、凭据、GitHub 草稿或发布。使用错误源码重新计算 tree stamp/manifest/SHA 的攻击型回归须在原版本实证失败、修复后由原 proof 及独立参考树分别拒绝；另测试同内容更换资产ID、缺失/错误proof，以及发生竞态不能留下proof。实际固定上游源码 tar 的组装与复验另行执行；真实证书及签名 apk 只能由已批准工作流在其实际工具环境内验证。本门不代替正式 CI、签名秘钥保全或发布审批，也不保证外部人员不操作远端。
