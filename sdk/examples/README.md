# SDK 示例插件（离线纯文本）

两个目录都可通过 SDK 打包工具生成原生插件 ZIP。目录外的本文不参与打包。使用仓库根目录下的标准工具：

```bash
python3 tools/plugin_sdk.py pack sdk/examples/text-count text-count.zip
python3 tools/plugin_sdk.py pack sdk/examples/text-format text-format.zip
```

生成的 ZIP 通过应用「插件管理 → 安装 → 本地 ZIP」手动确认安装；安装完成后默认停用。示例不内置到生产应用，不进行联网、调用模型、访问文件、执行外部命令或发送账号数据。

| 示例 | ID | 调用模式 | 必需权限 | 处理行为 |
| --- | --- | --- | --- | --- |
| [Text Count](text-count/) | `example.sdk.text-count` | `LOAD` | `script.run` | 统计 Unicode 码点数与非空白码点数（不是用户可见字素数）。 |
| [Text Format](text-format/) | `example.sdk.text-format` | `DIRECT` | `script.run`、`chat.current` | 按行去除首尾空白、剔除空行并编号，识别 CRLF、LF 和 CR。 |

## 使用示例

先在插件管理页启用刚刚安装的插件。聊天中实际从 `#` 候选列表选择相应插件（仅手打相同名字不会形成标签），并在输入框另外输入要处理的文本。选择方式受当前会话模式约束。

- `LOAD` 进入聊天工具执行路径；真实调用要经过原工具审批，不是候选出现时就执行。
- `DIRECT` 在用户主动选择后的新一轮生成准备阶段处理文本，默认还需要本次 `chat.current` 授权；权限被拒绝时不会执行。结果注入当前任务上下文，聊天回复由应用原有生成流程处理。示例脚本本身不调用模型。

脚本接收 JSON 对象，要求 `input` 字符串，单次最多 4096 个 UTF-16 码元，返回可序列化的 JSON 字符串（脚本内部返回普通 JavaScript 字符串，由宿主序列化）。

Text Count 输入：

```json
{"input":"山 🌿\nA"}
```

期望字符串：`Code points: 5; Non-whitespace: 3`。

Text Format 输入：

```json
{"input":"  山间\r\n\n 地方 \r第三项 "}
```

期望字符串内容：

```text
1. 山间
2. 地方
3. 第三项
```

拒绝了权限、停用了插件或卸载插件后，调用不可继续。无效输入会由示例拒绝。不要用 SDK 示例作为通用聊天历史访问器或执行器。

## 验证范围

`SdkExampleTest` 使用 SDK 打包生成的 ZIP，经 Android 原生 `PluginLibrary` 安装、权限引擎、隔离 JavaScript 进程及聊天调度执行，覆盖默认停用、有效结果、拒绝授权和失效代次；测试用 ZIP 仅放入 Android instrumentation 测试 assets。
