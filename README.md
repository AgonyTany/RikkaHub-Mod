# RikkaHub Mod · 非官方原包名版

基于 [RikkaHub](https://github.com/rikkahub/rikkahub) 的正式版构建，AGPL-3.0。与官方签名不同，不能与官方版共存或直接覆盖。请先完整迁移工作区和备份数据。旧共存版更新通道停留在 3.4.1.3。仅提供 arm64-v8a。

- 针对 ChatGPT 订阅请求，排除不兼容的明文 reasoning.content，保留摘要及加密状态，不修改本地对话。
- ChatGPT 订阅保留官方登录，另提供「Codex CLI 登录（旧版）」，走 chatgpt.com 的 Codex 后端并可显示 5 小时和每周用量。
- 在原更新界面展示上游发布说明和本版说明。更新源仅指向此仓库的正式 Release。
- 每 6 小时检查上游最新正式版；自动检查及分支 push 只验证，不自动签名或公开。末位版本为本版修订号。上游变动造成补丁失配时停止构建，不发布错误包。
- 不使用原作者的 Firebase 配置。应用 ID：`me.rerere.rikkahub`。

[正式发布及对应源码](../../releases/latest) · 每个版本的 `source.tar.gz` 包含修改后源码和上游许可；构建步骤见 `.github/workflows/release.yml`。

APK 签名证书 SHA-256：`67:AB:7A:2F:65:91:75:7F:D7:00:D5:D4:ED:F1:16:12:F6:56:82:1E:48:98:C2:AB:A8:D4:D3:33:8C:FA:D1:D9`。

## 01 · 开发工作树

`dev/plugins` 的自动 CI 仅运行无签名验证，不上传明文安装包或调用发布机密。当前开发候选基于固定上游 3.5.1，修订6（3.5.1.6 / 20506），**不是已发布版本**。`main` 为正式渠道；本阶段不修改现有正式分支、标签或更新镜像。版本配置集中在 `baseline.json`。

以下仅为本地普通验证（不签名、不创建或公开 Release、不上传 APK）。使用隔离的 Linux 测试环境；当前普通 CI 锁定 ubuntu-26.04、JDK 21.0.13.1+2-LTS、Node 22.24.0、pnpm 11.29.2、Python 3.14.4、Android SDK build-tools 37.0.0，其余 SDK 版本和校验值见 tools/toolchain-lock.json。安装确切版本，设置 ANDROID_HOME，并阅读 [固定工具链](docs/toolchain.md)。在本仓库根目录开始，在独立干净目录检出 baseline.json 固定的上游 commit，分别命名为 src-upstream（构建）及 src-device（设备回归），不得在已有日常工作树直接套补丁或重用已组装目录。各步骤使用独立临时日志目录；失败保存该目录证据，不得复用旧日志冒称本次结果。

**准备确切 JDK（隔离 Linux x64 环境）：** 在运行以下所有验证步骤的同一个 Bash 会话中执行一次。使用锁中的官方归档、校验 SHA-256 后再解包，采用独立的临时工具缓存目录；不替换系统 Java，也不依赖宿主机的旧版本缓存。其他工具及 ANDROID_HOME 按上文准备。

```bash
set -euo pipefail
export RUNNER_TOOL_CACHE="$(mktemp -d)"
jdk_archive="$(mktemp --suffix=.tar.gz)"
curl --fail --location --silent --show-error "$(python3 tools/toolchain.py java-url)" --output "$jdk_archive"
python3 tools/toolchain.py java-archive "$jdk_archive"
export JAVA_HOME="$RUNNER_TOOL_CACHE/Java_jdkfile_jdk/21.0.13-100000002.0.LTS/x64"
mkdir -p "$JAVA_HOME"
tar -xzf "$jdk_archive" --strip-components=1 -C "$JAVA_HOME"
export PATH="$JAVA_HOME/bin:$PATH"
```

**源码及普通测试门：**

```bash
set -euo pipefail
python3 tools/toolchain.py workflow
set -euo pipefail
export RUNNER_TEMP="$(mktemp -d)"
python3 -m unittest discover -s tests -v 2>&1 | tee "$RUNNER_TEMP/rikka-ci-python.log"
python3 tools/prepare.py src-upstream 3.5.1 d5ff9163dd2302e65faeb55017dc01646a066298
python3 tools/verify.py src-upstream 3.5.1.6
python3 tools/device-backup-rules.py src-upstream
python3 tools/toolchain.py source src-upstream
python3 tools/toolchain.py runtime
```

**设备回归门（独立、一次性模拟器环境）：** 与 CI 一样先执行设备门，再构建。仅在有独立 Linux/KVM、确切 SDK 与 sudo 权限的测试机上运行；脚本会安装 API 34 x86_64 模拟器资源、调整 KVM 权限并创建/替换名为 modtest 的 AVD，运行前确认无其他 ADB 设备连接。不得在有用户数据的设备上执行。缺环境须明确记为未验。

```bash
set -euo pipefail
export RUNNER_TEMP="$(mktemp -d)"
python3 -m unittest discover -s tests -v 2>&1 | tee "$RUNNER_TEMP/rikka-ci-python.log"
python3 tools/prepare.py src-device 3.5.1 d5ff9163dd2302e65faeb55017dc01646a066298
python3 tools/verify.py src-device 3.5.1.6
python3 tools/device-backup-rules.py src-device
python3 tools/toolchain.py source src-device
python3 tools/toolchain.py runtime
(
  cd src-device
  printf 'Device evidence directory: %s\n' "$RUNNER_TEMP"
  (cd web-ui && pnpm install --frozen-lockfile)
  chmod +x gradlew && bash ../tools/device-test.sh
)
python3 tools/toolchain.py resolved --device
```

设备脚本包含 154 项 Android 源清单、实际 Android 测试报告、五项性能及三张合成截图校验。应用和语音模块使用动态生成的精确 JUnit4 Suite，避免 AGP 逗号选择器漏类。保留临时日志和截图；模拟器通过不等于实体设备已验。

**未签名构建及完整 JVM 报告门：** 执行与当前 CI 相同的命令。test_reports.py 的 --run-selected 参数从实际源清单生成十一次精确 Gradle 选定调用（含 AI 专用 Release 参数、terminal、document 与 workspace 的 Debug 任务；Java 与审核过的混合类使用精确方法筛选，不运行持有或禁用的方法），随后校验全部 1853 项 JVM 精确报告身份。unsigned.apk 仅为本地未签名产物，请使用空的隔离工作区。

```bash
set -euo pipefail
export RUNNER_TEMP="$(mktemp -d)"
printf 'Build evidence directory: %s\n' "$RUNNER_TEMP"
(
  cd src-upstream
  set -euo pipefail
  (cd web-ui && pnpm install --frozen-lockfile)
  chmod +x gradlew
  ./gradlew :mod:plugin-api:testDebugUnitTest :mod:plugin-core:testDebugUnitTest :mod:plugin-runtime:testDebugUnitTest :mod:host:testDebugUnitTest assembleGithubRelease
  python3 ../tools/test_reports.py --run-selected .
  python3 ../tools/test_reports.py .
  python3 ../tools/regression-fixtures/run.py . 2>&1 | tee "$RUNNER_TEMP/rikka-ci-supplemental.log"
  python3 ../tools/toolchain.py resolved
  cp app/build/outputs/apk/github/release/*-arm64-v8a-release*.apk ../unsigned.apk
)
```

**APK 身份门：** 在仓库根目录，使用锁定 SDK 的 aapt 验证包名、版本号及唯一 ARM64 ABI：

```bash
VERSION=3.5.1.6
CODE=20506
set -eu
aapt="$ANDROID_HOME/build-tools/37.0.0/aapt"
"$aapt" dump badging unsigned.apk > badging.txt
grep -F "package: name='me.rerere.rikkahub'" badging.txt | grep -F "versionName='$VERSION'"
grep -Fx "native-code: 'arm64-v8a'" badging.txt
if [ -n "$CODE" ]; then grep -F "package: name='me.rerere.rikkahub'" badging.txt | grep -F "versionCode='$CODE'"; fi
```

以上为当前源码、设备、全部 JVM 和构建身份门。普通 CI 在成功或失败时收集白名单证据，仅允许声明的 JSON 与实际校验通过的合成截图，不上传 APK、任意日志或真实用户数据；本地保留临时日志即可，不调用 CI 上传步骤。任何步骤未运行或失败应据实记录；不使用本地无签名包冒称正式发行。

`patches/` 仅保存宿主接入差异，按序统一预检；不得跳过冲突。`modules/` 原样映射到上游 `mod/`，现有 `:mod:host`、`:mod:plugin-api`、`:mod:plugin-core`、`:mod:plugin-runtime`。`tools/resolve.py` 负责校验发布目标，`tools/manifest.py` 生成原包名版清单；旧共存版沿用 `legacy.json`。正式发行需递增修订号或采用更新的上游版本。更新前先在开发分支重跑验证。候选工作流将自动验证、临时测试签名试装、正式签名草稿与最终公开分离；只有经过明确授权的 owner 手动请求才可执行对应动作。正式签名只在单独的草稿任务执行；公开须另行批准及复验已验证草稿。详见 [第16阶段发布前置](docs/phase16-release.md)、[加密试装](docs/trial-package.md) 和 [发布资产校验](docs/release-assets.md)。

[阶段 02：宿主 SDK 与生命周期](docs/phase02.md) · [阶段 13：第三方静态技能兼容](docs/phase13.md) · [SDK v1 开发指南、模板与示例](docs/sdk.md)
