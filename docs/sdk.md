# RikkaHub Mod 插件开发 SDK v1

面向开发者。当前开发基线为 RikkaHub 3.5.1，宿主 ABI `api: 1`。SDK 的公开第三方交付格式是原生 ZIP（清单 + 同步 JavaScript + 可选数据），不是把 Kotlin、DEX、Node 或桌面插件直接装进 Android。本文按当前源码说明已接通的能力；枚举存在不代表运行时已开放。

## 1. 五分钟开始

在本仓库根目录、Python 3.9 或更高版本的环境执行：

```sh
python3 tools/plugin_sdk.py new my-plugin --id example.my-plugin --name "My plugin"
python3 tools/plugin_sdk.py pack my-plugin my-plugin.zip
```

命令不运行 JavaScript、不访问网络、不覆盖已有目录或 ZIP。可先修改新目录中的清单和脚本再打包；输出应位于源目录外。Windows 的 PowerShell 与 Linux/macOS 的 shell 均可使用上述单行命令（Python 命令可能需使用系统实际的 Python 3.9+ 命令名）。本地工具负责结构预检，Android 原生解析和运行权限才是最终验收。

App 内：**设置 → 扩展管理 → 插件 → 安装 → 本地 ZIP**，选择生成的 ZIP，阅读来源、权限、版本、内容摘要后确认。安装时不执行脚本，默认停用。启用后，在输入框键入 `#` 并选择工具型插件。不要输入普通文字假装已选择，选择器生成的引用才用于调度。插件列表的开关管理全部插件；停用后不存在活动工具。完整测试使用本仓库示例，不依赖任何模型接口、账号、真实文件或远程工作区。

## 2. 原生包

```
plugin.json
scripts/
  main.js
icon.png            # 可选，由清单声明
workspace/
  note.txt          # 可选、显式授权后才可同步的文本资源
```

一个最小 LOAD 工具的 `plugin.json`：

```json
{
  "id": "example.greeting",
  "name": "Greeting",
  "version": "1.0.0",
  "category": "TOOL",
  "api": 1,
  "description": "Offline greeting",
  "permissions": ["script.run"],
  "contributions": [
    {"key": "main", "kind": "CHAT_TOOL", "invocation": "LOAD", "description": "Greet the supplied name"}
  ]
}
```

`scripts/main.js`：

```js
({input}) => "Hello, " + input.trim()
```

每项 contribution 都对应根目录 `scripts/<key>.js`。脚本必须是能接收一个 JSON 值并同步返回可 JSON 序列化结果的**函数表达式**；不是 npm 包、ES module、异步函数、命令行程序。宿主为 CHAT_TOOL 提供 `{"input":"…"}`；不自动传入 API key、聊天历史、workspace ID 或 Java 对象。返回字符串直接呈现；普通 JSON 对象/数组可以作为 LOAD 工具结果。DIRECT/WORKFLOW 走显式直接执行路径时不可返回 null 或带有 `nativeCall` 的对象。必须处理空输入、类型、长度等异常情形，不应依赖副作用。

### 清单字段

| 字段 | v1 规则 |
|---|---|
| id | 1–96 字符：整体首字符为 a-z，后续允许 a-z 0-9 _ -；点可分隔非空段，后续段可从数字、下划线或短横线开始（例如 example.2）。精确正则 `[a-z][a-z0-9_-]*(?:[.][a-z0-9_-]+)*`。不要使用 host.* 或 compat.* 保留区。独立插件使用自己的唯一命名空间。 |
| name | 展示名，1–128 字符、首尾无空白及控制字符；为兼容行内选择器，SDK 工具额外拒绝 U+E000–U+F8FF 私用标记字符。不是稳定身份。 |
| version | 三段非负整数，每段最多9位，不可有多余前导零，例如 1.2.3。更新须严格增大。 |
| category | TOOL / FUNCTION / APPEARANCE；分组标签，不授予执行能力。 |
| api | 整数 1。 |
| dependencies | 可选对象：其他插件 ID → 其最低版本。最多64项，不允许自依赖，不自动下载或启用依赖。 |
| description | 可选 ≤4096 字符。 |
| icon | 可选相对 PNG 路径，按清单引用并打包；不下载远程图片。 |
| permissions | 已知权限键的去重数组，最多64项；原生运行包必须声明 script.run。没有声明的权限直接拒绝。 |
| contributions | 1–128 个不同 key。key 同 id 的小写命名规则。kind 为下表所定义；description 可选 ≤1024 字符，priority 默认为0，范围 -1000…1000。 |

`CHAT_TOOL` 必须声明 invocation（LOAD / DIRECT / WORKFLOW），其他 kind 不允许 invocation。`HOOK` 必须指定 hook（USER_TEXT、ASSISTANT_TEXT、TOOL_INPUT、TOOL_OUTPUT），其他 kind 不允许。仅 `UI` 可声明 slot：INPUT、PLUS、EXTENSIONS、DRAWER、SETTINGS、MESSAGE、THEME；这只是 SDK 合同，不表示第三方 UI 能实际绘制。

### 文件限制

- ZIP 文件及**总解压正文**各最多 4 MiB；文件与目录项合计 1–160 项，不允许 ZIP 注释、多卷、重复/含歧义路径。
- 其他单项最多96 KiB，PNG最多256 KiB；路径最多256字符，每个段以 ASCII 字母、数字或下划线开头，其余可含点、短横线、下划线，不接受隐藏路径、绝对路径或 `..`。模板打包器还会拒绝符号链接、多余文件和目录逃逸。
- JSON 清单、JS 与 workspace 资源均使用 UTF-8。清单 JSON 的字符数上限65536。workspace 只支持直接名下的 UTF-8 文本文档，文件名为 ASCII 字母数字下划线开头、其后至多96个字母数字下划线点短横线。不能包含根文件系统或凭据。
- SDK 打包器比直接原生读取更严格，是为可靠交付而设计的预检查；成功打包不代表脚本语义正确或可安全运行。

## 3. 已接通能力与调用规则

| kind / 能力 | 现在如何调用，边界 |
|---|---|
| CHAT_TOOL / LOAD | 活动且被插件模式选中的条目加入模型工具目录。显式 `#` 可要求优先调用；只有单个 LOAD 或唯一 key=main 时可选确定的主工具。宿主工具有独立审批，模型不能靠工具描述自动获得权限。未被显式直接执行完成的 DIRECT/WORKFLOW 也可能作为已选 CHAT_TOOL 进入此工具目录；仍会按其申明和权限校验。 |
| CHAT_TOOL / DIRECT | 用户显式选择且新输入的活动轮次可执行一个直接动作，需要 `script.run`、`chat.current`；结果作为该轮内容而非新授权。拒绝 nativeCall。 |
| CHAT_TOOL / WORKFLOW | 本 ABI 暂与 DIRECT 共享同一条直接执行路径，不是多步骤工作流引擎；同样要求显式调用、一个明确主动作、chat.current。 |
| HOOK | 仅现有的用户/助手文本及插件工具文本输入/输出挂钩实际接通，不修改图像/思考/工具调用ID。同步 JSON 字符串入/字符串出；异常或不合格结果保持之前文本。priority 较高先运行。需开发者模式及 script.run、hook.install、chat.current，输入类还需 request.modify，输出类还需 response.modify，敏感权限须获准。 |
| SKILL | 第 13 阶段转换的保留 compat.* 静态技能使用 `$` 手动选择，技能模式须 MANUAL/MIXED。不要手写保留 namespace，不将原生 Kind.SKILL 宣告为一般技能扩展 API。参见 [兼容边界](phase13.md)。 |
| SERVICE / UI / SEARCH / PROVIDER / MCP / COMMAND | SDK 类型/合同存在，但并无通用第三方后台服务、UI渲染/主题替换、模型提供者、自动 MCP 服务或命令宿主入口。不可仅声明 Kind 就承诺这些功能。MARKET 是安装来源管理，不是新的运行 kind。 |

当前插件模式语义：AUTO 默认集合加用户明确 `#` 选择，MANUAL 仅显式选择，MIXED 默认与显式合并，OFF 停止该轮插件工具及自动文本挂钩。启用的工具参与默认集合，是否被调用仍由显式选择和模型判断。普通文本中的 `#`、`$` 与模型输出均不会凭空生成已选择的引用。兼容静态技能不更改 AUTO/OFF 的语义。

脚本运行于独立 UID 的有界 QuickJS VM，每次建立新实例，不注入 fetch、Node、浏览器、任意文件系统、Java 或原生反射桥。每次脚本最多5秒、32 MiB VM内存、256 KiB栈；JSON输入/序列化输出各最多48×1024字符；同一时刻只接受一个脚本执行。异常对外返回故障类别；连续三次失败暂停活动注册代次，用户可重新启用。取消和停用拒收旧代次结果；宿主已实际执行的外部动作不保证可撤销。

### 受控原生工具委托（进阶）

通过模型工具执行路径（典型是 LOAD）可返回以下协议的数据结构；显式直接执行的 DIRECT/WORKFLOW 不接受委托。这是宿主**按当前轮已存在的工具和授权**选择的请求，不是 JS 获取宿主对象。例如对已经存在且可调用的原生 skill 读取：

```js
({input}) => ({nativeCall:{port:"SKILL",name:"use_skill",args:{name:input.trim()}}})
```

上述本地技能示例对应声明至少 `script.run` 与 `tools.invoke`，本地技能应省略 `args.server`。如果技能来自已配置的 MCP 服务，按照已开放工具提供的 `<server>` 标识传入非空白的 `args.server`，还必须声明并获准 `network`；空白值不会选择服务器。没有相应已启用工具或权限时会失败；不会自行安装技能或建立新的连接。进阶端口覆盖：

| port | 当前条件下绑定的宿主工具 | 额外权限（script.run 之外） |
|---|---|---|
| SKILL | use_skill（本地省略 args.server；服务器使用非空白 args.server） | 本地：tools.invoke；服务器：tools.invoke, network |
| SEARCH | search_web | tools.invoke, network |
| MCP | 已有 mcp__ 前缀工具 | tools.invoke, network |
| HISTORY | recent_chats / conversation_search | tools.invoke, chat.history |
| MEMORY | memory_list / memory_read | tools.invoke, memory |
| FILE_READ | workspace_read_file | tools.invoke, files.read |
| FILE_WRITE | workspace_write_file / workspace_edit_file | tools.invoke, files.write |
| TERMINAL | workspace_shell | tools.invoke, shell |
| SYNC | 已安装包内 workspace/ 已声明文本资源，经宿主资源同步 | tools.invoke, files.read, files.write |

已进入支持取消的原生委托会随对应插件停用或权限策略版本变化而取消等待与可协作中断的工作，过期结果不会返回；已经提交或不可撤销的外部效果不保证被回滚，也不会因此自动重试。

SDK 其他 Port 枚举不是实际绑定能力。FILE_READ、FILE_WRITE、TERMINAL、SYNC 必须绑定宿主当前选定且就绪的唯一主工作区；插件不能切到其他主机。SKILL、SEARCH、MCP、HISTORY 和 MEMORY 不要求绑定工作区，仅限实际已开放工具及授权。对于工作区操作，路径限选定的目录，写入默认不覆盖已有文本文件，变更文件与前台命令需单独确认实际参数，终端调用最长10秒；此类外部命令并非仅在 JS 内隔离。SYNC 仅同步显式选择的包内资源，无自动执行。若原工具须走自身审批流程，则委托不会绕过它。不要用这一机制批量获取账号信息或绕开权限；请参考现有工具定义的参数，不要猜测名字或参数。

## 4. 权限、版本和生命周期

默认标准权限模式；开发者模式不是无限授权。当前已知键：
`script.run`、`storage.own`、`chat.current`、`chat.history`、`files.read`、`files.write`、`network`、`shell`、`model.invoke`、`tools.invoke`、`memory`、`notify`、`background`、`ui.extend`、`ui.replace`、`request.modify`、`response.modify`、`hook.install`、`settings.modify`、`service.publish`。其中 ui.replace、request.modify、response.modify、hook.install、settings.modify、service.publish 仅开发者模式可用；仅声明这些键不产生 API。默认 script.run、storage.own 不需要逐项审批，其他默认询问；全局及单项策略仍可拒绝。普通 LOAD 模型工具的调用另有宿主审批。

安装仅登记数据和运行工厂。启用时验证依赖/版本并一次性发布注册；停用先撤注册、取消运行、依赖逆序清理。插件安装、更新与回滚走同一原生包管理器。新的版本须使用同 ID、新 version、相同来源。锁定版本不能更新；保存一个上一版本，升级/回滚后停用涉及插件及依赖者，由用户重新确认开启。每次执行按具体插件ID和清单/脚本/资源摘要验证身份，变更内容不沿用旧代码授权。回滚回到原摘要时由该摘要既有策略决定，不自动复制新授权。普通备份只保留核验过的当前/上一包与来源，恢复后全局暂停且不会从普通 ZIP 恢复权限。真实用户数据需按应用原有备份流程操作。

## 5. 安装来源与市场发布格式（说明，不代为发布）

- 本地 ZIP 可离线安装。公开 GitHub Release 下载接受 `owner/repo` 或 `owner/repo/releases/tag/<tag>`。Release 必须只有一个 ZIP 资产并有 GitHub 提供的 SHA-256 digest；不从任意源码仓库自动执行。完整性校验不等于作者身份认证。
- 原生市场仓库根 `index.json` 格式 schema=1，plugins 是列表，每项含完整 manifest（与包内一致）、tag、sha256（64 位小写 hex）、author 和 changes。包与索引内容、API及 origin 由宿主核对；更换来源不会卸载原安装。缓存可浏览；已安装插件的市场升级只接受同来源、未锁定且有最新索引、兼容、更高版本的条目。示例发布包的缩略结构如下，实际 hash 必须由生成的 ZIP 计算：
```json
{"schema":1,"plugins":[{"manifest":{"id":"example.greeting","name":"Greeting","version":"1.0.0","category":"TOOL","api":1,"permissions":["script.run"],"contributions":[{"key":"main","kind":"CHAT_TOOL","invocation":"LOAD","description":"Greet the supplied name"}],"description":"Offline greeting"},"tag":"greeting-1.0.0","sha256":"<实际ZIP的SHA-256>","author":"Your name","changes":"Initial release"}]}
```
- SHA-256 可用 Python 标准库或系统工具计算；不要把上述占位符上传索引。本阶段仅提供开发者格式、模板和示例，不创立或改动正式市场，不上传安装包，不发布正式版。
- DSH/Codex/Claude Code 格式转换为静态子集，不属于原生 SDK/市场格式，见 [第13阶段](phase13.md)。执行型第三方插件、动态 hooks、MCP/LSP、agents 与任意第三方代码不被静默当成可运行包。

## 6. 验证与故障排查

1. 执行 `python3 -m unittest discover -s tests -v`。命令只检查本地工具与仓库约定，不执行未受信任的插件。
2. 用 SDK 工具从模板或示例生成新 ZIP，使用原生安装预览。先测试安装默认停用、启用后能力、输入输出、取消权限、停用/卸载及更高版本回滚，避免在真实聊天或账号上首次测试。
3. CI 将 SDK 模板和两个离线示例通过同一公开命令接口打包到 Android instrumentation 专用资源，不混入正式 APK。真实 Android 用例通过原生读包/安装、授权及隔离 VM 的路径运行示例。完整构建与设备门禁通过才算阶段完成；Python 打包成功并不代表设备验收。
4. 出现插件错误，先核对已启用、当前模式、清单与 ABI、权限、版本/来源、包内脚本名及输入类型。如果是运行故障，检查大小、超时、同步函数合同；不要通过扩权或更改系统账户消除异常。恢复或更新后请检查全局暂停及停用状态。

源码对应见 `modules/plugin-api/.../PluginApi.kt`、`modules/plugin-core/.../PluginRegistry.kt`、`modules/plugin-runtime/.../Permissions.kt` / `ScriptRuntime.kt` / `NativeBridge.kt`、`modules/host/.../PluginPackage.kt` / `PluginLibrary.kt` / `ChatExtensions.kt` / `TurnDispatch.kt` / `Marketplace.kt`。需要新增宿主能力必须另行实现并验证，不能通过文档或声明绕过宿主生命周期及安全边界。
