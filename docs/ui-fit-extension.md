# 新增扩展界面适配验收

业务参照：已完成第15阶段验收的 `8fb5faf199ee6e7f1793d5c0f915945554454414`；本次修改基线 `5e0b524a0966da90f887d782fef643cb23b8e7fd` 的业务源码一致，固定官方上游 `d5ff9163dd2302e65faeb55017dc01646a066298`。本次只修正插件扩展界面布局，不修改设置→显示的全局字体/密度机制、原版网络报错、插件运行/权限/候选身份与调用。

| 新增 UI | 原码核验与可构造缺陷 | 修正 |
| --- | --- | --- |
| `#` / `$` 补全候选 | `90-inline.patch` 将原生两行主标题缩为一行，兼容技能的来源拼在标题尾部。长名称、大字体及正常窄屏可遮掉身份来源。合法原生插件允许同名称：选中键不同，但原列表无 ID 或来源信息，短名也可完全同样。 | 普通补全继续走原版标题两行与detail；新增 mention 单独使用原生行间距、字体、色彩、可换行的身份字段。工具显示名称+ID；兼容技能显示名称+family/来源包。原 Mention.key/name、搜索、排序、插入、SDK技能正文及执行规则不变。 |
| 插件安装 BottomSheet | 旧安装标题与三条选择固定纵向排列，没有垂直滚动，小高度和放大字体时底部入口可能跳出窗口。 | 保留市场、本地 ZIP、GitHub 顺序和原回调；仅让安装选项自身在受限短高度有滚动。 |
| 二级扩展插件空态 | 旧空插件页复用原生非滚动空态；96dp图标、上下64dp间距和原按钮，在小高度的pager内放大文字时可挤压管理入口。 | 保留原生空态的图标、背景形状、字体及按钮视觉，仅新增插件专属可滚动空态。其它原生 Skills/Prompt 等保持。 |

## 真实 Android 回归（由 CI 执行）

`ExtensionFitTest.narrowLargeFontCandidatesRemainDistinctAndSelectable`：Android Compose 260×220dp 的合成窄屏，1.8倍字号，合法的同名插件与同名兼容技能的不同来源 fixture；核验真实文本布局未发生视觉溢出或省略，滚动选择各自唯一身份，深浅主题实际像素采样。

`ExtensionFitTest.shortInstallSheetAllowsAllChoicesWithLargeFont`：320×160dp 的短高度合成窗口，2倍字号，真实原生安装选项呈现支持滚动，所有入口均能滚动到达并触发各自回调。

`ExtensionFitTest.shortEmptyPluginPanelKeepsManagementReachable`：320×154dp 的矮屏合成窗口，2倍字号，真实插件空态支持滚动到管理按钮并触发。截图在内存采集并核验有效像素尺寸，不把截图存在、视图可达或语义测试等同于设计全量视觉评审。

当前 Dot 云端没有可用 Android SDK/KVM，因此源码结构及身份区分缺陷构造与设备实跑结果严格区分；新测试须纳入真实 Android 模拟器 CI 门禁。合成窗口用于验证短可用空间（例如横屏、IME或小弹层），不等同所有设备分辨率/系统方向的真实覆盖。若CI测试失败要按真实结果返工，而不是降低标准或擅自调整原生页面。既有第15阶段 Manager 260dp/1.5倍、ModeSelectors、暗色行内图标像素、市场批量、备份及权限/恢复测试保留。

### 候选真实设备回归返工（候选基线 `3e027a7d2c66bbec6eac4d1633ebf357e9bc3410`）

真实 CI [52962382717 / device 163978214126](https://github.com/AgonyTany/RikkaHub-Mod/actions/runs/52962382717/job/163978214126) 中，窄屏候选第一项标题布局 619×368px（4行、可见尺寸相同、无溢出/省略），随后 `detail` 的 `hasVisualOverflow` 断言失败（`ExtensionFitTest.kt:43`）；短安装选择和插件空态均通过。失败发生在先前父裁切尺寸检查之前，不能据此声称真实字形被裁掉。

固定官方 BOM `2026.12.00` 对应 Compose foundation/ui-text `1.13.1`。其正式源 JAR 中 `TextStringSimpleNode.applySemantics()` 调用 `ParagraphLayoutCache.slowCreateTextLayoutResultOrNull()`，后者重用实际按自然宽度测量的 `layoutSize`，但用之前约束的最大宽度重建 `MultiParagraph`；`MultiParagraph.width` 等于 `constraints.maxWidth`，`TextLayoutResult.didOverflowWidth` 则直接比较 `size.width < multiParagraph.width`。短明细的自然宽度小于可用列宽时因此会报告横向溢出，即使所有字形均已容纳。这个机制也解释了同一行占满列宽的长标题通过，而短明细失败。真实失败日志未输出该明细宽高，需下一轮设备实测确认。

候选标题和明细明确占满原有 `weight(1f)` 列宽，二者仍按原字体、颜色、间距自然换行并起始对齐，不改变窗宽/字号、候选名称/来源、稳定键、查询或选择。原设备断言全部保留；新增逐行左右上下边界、最后逻辑字符结束位置的检查，并在断言前记录测量值、实际可见尺寸、段落尺寸、约束和各行边界，确保真溢出和父裁切仍能被发现。这是基于精确依赖源的最小修正，必须以下一次 Android CI 核验，不能将本地源码预检视为设备通过。
