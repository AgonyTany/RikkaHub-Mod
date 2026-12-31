# 第16阶段发布前置修复：开发候选，不是正式发行

## 已验收基线、版本与合并

- 开发父提交：`8fb5faf199ee6e7f1793d5c0f915945554454414`（第15阶段 CI 52947408888）；正式父提交：`4b7956727c0abddafbe0fc8a06a3c0b14cd2e804`（正式 v3.5.1.5）。固定上游 RikkaHub 3.5.1、commit `d5ff9163dd2302e65faeb55017dc01646a066298`。
- 在独立检出上执行真实合并，原冲突 .github/workflows/release.yml、旧 manifest.py、patch.py。两套工程的职责已有模块化实现：保留 `tools/manifest.py`、`docs/release.md`、`tools/prepare.py`、`patches/`；旧脚本和两份重复 Kotlin 拷贝不重新放入发布工程。
- 用正式父提交的原 patch.py 在固定上游独立执行，并与第15阶段已组装的开发源码对比。旧脚本修改或创建的14条路径中，12条 Kotlin 除原旧脚本插入的日期型首行注释外逐字节相同。其中包含官方与可选 Codex CLI 登录、两种登录对应 reasoning 过滤、用量、OAuth JSON/Form 刷新、原生 RikkaConfirmDialog 及 trailing 参数修复、Firebase 兼容。剩余 Gradle 仅增加 mod/host；UpdateChecker 保留原发布 URL 验证并扩展为已通过测试的四路查询及错误卡处理。维护主分支独有的 README 登录说明。没有重写已验收业务源码或宣称实际登录过。
- 查询公开上游 tag、仓库正式 tag 及版本规则；当前下一候选修订6，`3.5.1.6` / `20506`（固定 upstream versionCode=205，`code*100+revision`）。原签名/包名、arm64-v8a 和旧共存 3.4.1.3 通道不变。新候选不是新正式 tag，不修改 main 或 updates。发布时重新核对最新上游和已公开版本；变化须重新验收，不静默改版本。

## 四种相互隔离的工作流操作

| operation | 入口 | 签名与制品 | 公开权限 |
|---|---|---|---|
| verify（默认） | main/dev push、定时及普通手动检查 | 当存在待验版本时运行原有 Python/JVM/Android 模拟器回归及未签名 APK；已有版本的 main 检查可按重复保护跳过构建，不上传 | 无 |
| trial | owner 对 dev/plugins 的首次手动 dispatch，明确 SHA、版本、单一 age 公钥 | 独立临时测试签名；仅上传 `trial.zip.age` 密文，不使用正式签名 Secret | 无 |
| draft | 对未来经批准衔接后的 main 的首次 owner 手动 dispatch，SHA/版本严格匹配固定基线 | 完整 CI 通过后才正式签名、封存并创建未公开草稿；草稿真实资产读回验收与独立不可变 proof artifact | 仅创建/上传草稿，不公开 |
| publish | **另一次**首次 owner 手动 dispatch，明确 main SHA、版本、已核验草稿数字 ID、原草稿 run ID、独立 proof artifact ID 与可信摘要 | 不重新签名；实际下载独立 CI proof 与草稿、核验6资产、证书、独立重组源码、更新JSON和原 draft CI 完整成功 | 仅通过校验才发布现有草稿；公开后再验，成功才镜像 |

所有 privileged 操作要求仓库、分支、owner + triggering actor、manual event、run attempt=1、完整 SHA 及版本匹配；自动 push/schedule 不得进入。旧正式分支尚未接收这些改动，**不能认为旧 main 的原自动发布流程已停止**。不得在旧 main 上测试新工作流。只有未来用户批准正式衔接后才可改变 main，且必须重新验收目标。

试装仅用于未安装同包名应用的独立测试机/全新模拟器，不是原正式同签覆盖升级包；不得为此卸载现有应用或清空数据。公开仓的 Actions 制品只可上传经独立接收公钥加密的临时试装密文。真正build 明确依赖 check 与 device 均成功，且只有完成全部构建/JVM及 APK 身份检查才可能生成及上传密文；交付须核对全量 CI、工作流正确候选/操作者、密文 SHA 和实际验签。持有接收私钥的可信机器才能解密；不保存或上传私钥，临时密钥失效须重新授权生成新的试装密文，不能尝试恢复私钥。正式同签试装仍需另行明确授权与可证明的私有签名交付路径。

正式草稿门保留原完整测试，要求候选不存在同版本正式发布、tag、重复草稿；创建并逐件上传后停止在 draft 状态。仅另行授权 draft 动作时，会将未签名 APK 与公开源码归档作为 Actions 中间产物上传（公开仓不可称该中转完全私密），正式签名 APK 不上传公共 Actions 制品。资产集合固定原四件加 `release-assets.json`、`SHA256SUMS`，具体见 [release-assets.md](release-assets.md)。最终公开必须另行手动指定数字 draft ID、原 draft run ID、由已核验的历史运行记录提供的独立 proof artifact ID 与压缩包 SHA-256，不接受从可变草稿清单自报 run ID。草稿作业在实际读回六件全部通过后才独占生成 proof，绑定候选、run、release、每个远端资产 ID/大小/SHA、说明及实际源码树摘要，单独上传 GitHub Actions v4 immutable artifact（仅非敏感证明JSON，不是第七份发布资产、不含 APK 或密钥）。公开作业校验历史 owner run 同 SHA/版本、check/build/device/draft 成功、proof上传步骤成功及 publish 跳过，从精确 run 取未过期 proof、按 ID 下载并核对可信 ZIP SHA 和内容；再独立检出固定上游并实际重组，逐一核对草稿全部真实资产字节与 proof、源码归档与重组整树。任何缺失、过期、被替换的资产或自洽重算的草稿均拒绝。出错不自动删除草稿；公开后校验失败停止镜像并报告，不盲目改 tag/撤销。GitHub API 不提供跨资产和公开的原子事务，外部有写权限者仍可能并发修改；因此读回检查靠近公开且公开后再次验证。

具体试装 CLI 见 [trial-package.md](trial-package.md)，未来发布资产 CLI 见 [release-assets.md](release-assets.md)。所有真实签名、创建正式草稿、最终公开及 updates 变更均非本轮授权范围。签名链路的离线真实证明使用一次性测试证书与合成 APK，不使用正式密钥；草稿校验模拟 REST 输入及真实固定上游 source tar，不冒称真实正式草稿验收。物理真机及真实账号、现存网络异常与国内独立更新服务仍是独立待验事项。
