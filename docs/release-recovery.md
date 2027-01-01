# 正常发布准备失败后的只读诊断与恢复边界

本说明只针对**已另行批准**使用新发布流程的正式操作者。当前开发分支不授权任何正式签名、草稿创建、公开、删除或 `updates` 写入；旧 main 是否已采用新保护必须另行核实。状态判断工具不会访问 GitHub、读令牌、执行任何签名或写远端。工作流的明确 owner / SHA / 版本 / 首次手动运行、双阶段授权、真实资产及独立历史证明校验全部保持不变。状态判断不是验收门，也不能作为脚本自动执行远端变更的条件。

## 先停止，再核实真实状态

不要从失败步骤、超时、运行取消、命令返回值或本地存在文件推断远端状态。创建草稿、逐件上传、公开和镜像是分别可能成功的操作；一次请求超时不等于其远端未执行。记录原 run ID（不是 job ID）、首次 attempt、精确候选 SHA、目标 tag、目标数字 release ID（若已存在）、最后成功的步骤、真实 tag 对象最终解析至的 commit、全部目标匹配 release 列表及完整分页资产清单；另独立记录原成功草稿 proof artifact ID、所属 run、候选及可信 ZIP 摘要、是否过期。所有观察必须来自经批准的只读查看，不能以缺失权限、半页列表或 API 异常当作“没有草稿”。不得把审批或 proof 说成已完成，仅因本地 JSON 自报。

镜像恢复额外需要实际最新**公开且非预发布** release 身份、其唯一完整资产集合尤其 `original.json` 的真实发布资产 ID/大小/摘要、`updates` 的准确 ref 和实际树；树须符合现有 `mirror.py` 约定的唯一 `original.json` 文件。比较该文件的真实原始字节 SHA256，而不是把版本号、重新格式化的 JSON、可变缓存或 API 计数当成相同内容。

## 观察结果与允许考虑的下一步

| 观察 | 分类 | 处理（仍须相应授权与原门） |
|---|---|---|
| 未取得完整最新、tag、目标 release 分页；请求超时、远端状态未知 | `unknown_snapshot` | 保留日志，重新获取批准范围内只读观察；不能重发创建或公开。 |
| 完整观察确认没有目标 release 且目标 tag 不存在、当前 main 是选定候选、版本比最新公开更高 | `draft_target_recheck` | 仅可让 owner 另行批准新的正常首次 draft 运行；仍先实际通过原 `draft-target` 和全量构建/测试/正式签名/封存门。不是自动创建。 |
| 留下部分资产、缺失/重复/失败的远端资产，原草稿 run 不是完整成功，proof 未上传、过期、缺失或身份不同 | `draft_blocked` | 保留该未公开草稿及证据，隔离并请 owner 决定单独恢复处置。本流程没有自动恢复失败 run、在失败草稿上补写历史 proof 或重复创建同版本的接口。禁止绕过重复目标检查、从可变 release 清单推导历史身份、盲目重签/补传或公开。 |
| 当前仍是唯一、正确的未公开草稿，六资产元数据及原成功草稿 run/独立 proof 观察相符，当前 main 仍为该候选且版本更新 | `draft_review_recheck` | 只是有待原门核验。公开失败若实际仍为 draft，必须重新获得 owner **另一次**正常首次 publish 授权，使用原数字 release/run/artifact ID与可信 ZIP SHA；严格遵循 `fetch-proof`、`verify-existing`、临公开前 `verify-draft` 和 `current-target`。禁止 rerun 失败工作流产生 attempt 2，也不根据本工具结果公开。 |
| 现有 tag 指向其他 commit、目标 release 重复、公开/草稿身份与候选或最新状态矛盾、草稿 main 已变化 | `state_conflict` | 停止；需 owner 逐项查明并单独批准恢复，不自主移动或删除 tag、修改正式分支或重复发布。 |
| 已观察到精确候选**公开**，但不再是最新公开版本 | `public_not_latest` | 不重新公开，也不可把旧版本镜像写回 `updates`。 |
| 已观察到精确最新公开候选，`updates/original.json` 原始字节摘要与当前资产声明摘要一致，目录树也符合约定 | `public_mirror_matches_observed` | 可能是前次写入已完成而响应丢失。避免重复镜像；记录“观察到摘要相符”，不是独立全资产或签名验收。 |
| 已观察到精确最新公开候选，镜像确实不同/不存在，并持有原成功草稿经独立身份验证、原始可信摘要绑定且未过期的历史 proof | `public_mirror_recheck` | 仅可**另行授权镜像恢复**。先完成下面公开后只读复验；不能再公开、重签、重建草稿或重生成更新 JSON。 |
| 已观察到精确最新公开候选，镜像不同/不存在，但原已认证并保留的 proof/历史身份不成立 | `public_mirror_blocked` | HOLD。当前 `fetch-proof` 内部先走 `current-target`，已公开且正是 latest 的同版本会被拒绝，不能从可变 release 资产重造独立 proof，也不能降低该门。需要另行审批的恢复方案；缺失/过期材料不算已验。 |
| 已观察到公开候选，但镜像 ref/树/字节未知或有额外文件 | `public_mirror_unknown` | 继续准确读证据，禁止覆写未知树。 |

## 已公开但最后镜像失败：原只读验收仍必须全部成立

- 确认公开请求是否实际成功。如果目标 release 已公开，不要再执行 publish；`current-target` 检查必须要求目标版本比最新公开更新，重复运行并不是恢复手段。
- 原成功草稿首次 owner run 的历史独立 proof 及其原可信 artifact ID / ZIP SHA、候选、数字 release ID、tag 必须仍可证明。工作流公开前曾成功核验并下载的独立 proof 若需用于后续恢复，须有之前认证的原始文件及可信来源记录；不能从草稿/公开资产、已写过的 manifest 或当前摘要新造证明。过期、丢失或来源不确定一律暂停，此处不引入替代历史证明取得路径。
- 使用该发布的**准确原候选干净检出**（不能默认用当前 main 新内容）重新从固定上游独立组装、执行原 `prepare.py` / `verify.py`。当前 `release_assets.py verify-published` 要求已经具备完整的六件本地封存资产目录、原历史 proof、原草稿 run ID、同一 release ID、精确候选/版本/上游及独立参考源、真实 aapt/apksigner。其全部 GitHub 操作是只读 GET，并再次真实下载/比对公开身份、tag、资产 ID 大小 SHA、签名及实际源树。若失败作业临时目录已丢失，只能另行批准从**准确资产 ID**只读取回原文件及已认证 proof 后复验；`verify-published` 不是接收任意空目录或自行生成证明的接口。不可通过手工生成新的 receipt 或签名包恢复。
- 只有完整原验证成立、目标仍是最新公开且授权明确允许这一项镜像写入时，才可由 owner 使用现有镜像流程对**刚复验的原 `original.json` 文件字节**单独恢复。现有 `mirror.py` 在实际同步前要求最新 tag 与公开资产 SHA 匹配，并只维护 `updates`；这项自身检查不是全资产、真实签名和历史 proof 校验的替代。不要重新运行 `manifest.py`、重算时间、更改 JSON 序列化、使用旧缓存、改正式 tag 或退回旧镜像。同步后再次只读核对 ref、树与实际原始字节摘要。若最新 release 已前进，停止，不回写旧版本。
- 本说明不提供远端写/删除/公开命令，也不新增旁路或自动恢复 workflow。真实镜像若需操作，必须有另行明确授权和原只读验证结果；本次只实现本地判断。

## 本地诊断输入

`tools/release_recovery.py` 只读取操作者提供的**本地清理后观察 JSON**并输出分类；不获取真实 GitHub 数据、不验证用户自报数据的真实性、签名、proof 或资产字节。退出码 0 仅表示生成了分类，**永不表示允许执行写入**。输出总含 `writes_allowed:false`、`is_release_verification:false`。使用精确候选 checkout（含对应 `baseline.json`）；以下命令仅操作本地文件：

```bash
python3 tools/release_recovery.py --snapshot observations.json --candidate <独立指定的候选40位SHA> --version <该检出固定版本>
```

观察字段（所有 ID 和 SHA 取已获授权、刚完成的实际只读观察；不得把示例值填为事实）：

| 字段 | 内容 |
|---|---|
| `schema`, `repository`, `complete`, `main_sha` | schema=1，仓库精确，只有完整分页/目标tag/最新/分支等均已明确时 complete=true；main 当前已解析 commit SHA。 |
| `latest` | 数字 id、`tag_name`、明确 `draft:false` / `prerelease:false`。 |
| `target_tag_sha` | 已实际解析的目标 tag commit SHA，或已确认无此 tag 时 null；未知时 complete=false，不能用 null 代替未知。 |
| `matching_releases` | 完整分页后准确匹配目标 tag 的所有 release 记录，不存在才是 []。每项 id、tag_name、target_commitish、name、draft、prerelease；assets 含 name、id、size、state、digest（sha256:...），不需要正文、令牌、APK、签名或任何私密信息。 |
| `history` | 若观测到原成功草稿，保留 run_id、release_id、candidate_sha、tag、run_attempt、status、conclusion、实际5个 jobs 的结论映射 check/build/device/draft/publish、proof_upload 结论、proof_artifact_id、proof_digest（可信 ZIP SHA256 不带前缀）、proof_origin_run_id、proof_origin_candidate_sha、proof_artifact_name、proof_expired，以及 retained_authenticated_proof（只有之前认证的原始历史证明与出处实际保留才为 true）。若未建立证据填 null；这些观察仍不能替代现有门。 |
| `updates` | 已确认无此 ref：`{"state":"absent"}`；准确只读观察现有 ref：state=present、ref_sha、only_original_json（完整树恰含唯一原文件）、original_sha256（真实文件字节 SHA256 不带前缀）；未知/未查为 null。 |

实际运行记录应独立保留原证据，JSON 只作为本地判读摘要。若更新发布流程、改变版本或恢复方案，仍应重跑全量测试和正式审查。本地单测只用虚构无敏感的普通失败/成功观察，无网络、真实账号、远端草稿、签名或正式镜像操作。

相关原合同：[发布前置](phase16-release.md) · [发布资产校验](release-assets.md)。
