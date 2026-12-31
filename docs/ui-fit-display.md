# 界面适配 · 优先显示设置

基于固定上游 d5ff9163 / 开发候选 5e0b524 的原生入口「设置 → 偏好设置 → 界面偏好设置」。保持导航、Material Expressive 主题、原有设置字段、颜色模式及字号滑杆含义；不将仅用于聊天字体的 fontSizeRatio 叠加到整个应用界面。

## 三个已查明的原版显示问题

1. 自定义字体标本此前使用当前活动字体；选择默认、衬线或等宽后，自定义选项的示例不再反映已导入文件。独立记住已导入字体标本，并继续使用原生四组选项。
2. 删除未启用的自定义字体此前无条件重置当前选择到 DEFAULT。仅删除正在使用的 CUSTOM 时退回默认；其他有效字体保持不变。
3. 原生连接式四按钮在260dp窄屏、增大系统字体或较长语言标签下，多个选项存在被压成单行省略的风险。按真实语言字形测量宽度，仅不够时分两列或单列；保持原生连接式按钮、选择语义与可换行标签。普通宽屏仍保留一行。

第5项测试仅将原聊天字号预览的 Surface/Markdown 和 style copy 抽出内部组件，保留字号/行高乘以原 ratio、字体、主题、padding 及原 slider 0.5–2.0 范围。锁定 BetterText v0.1.8 的原 Markdown 视图并无 Compose GetTextLayoutResult，因此验证原 style 数值、真实 Markdown 布局高度和非空像素变化，并直接核对普通设置标签的 Compose TextLayoutResult 字号不被聊天设置缩放。不借修改原生第三方渲染库制造测试接口。

## 固定 Compose 的真实设备测试修正

首轮 Android 模拟器 run 52962382717 / device 163978214126 已实际编译本组测试，但五个用例均在 `TextLayoutResult.hasVisualOverflow` 失败，包括宽屏的短样本 Aa 和未改动的普通 Chat Font Size 标签。未通过、未产出三张合格截图，不能宣称视觉验收成功。

固定 BOM 2026.12.00 的 AndroidX Compose foundation/ui-text 1.13.1 官方源码中，实际绘制的 `ParagraphLayoutCache.layoutText` 使用 `finalMaxWidth = ceil(maxIntrinsicWidth).coerceIn(minWidth, maxWidth)`；但简单 Text 的语义回调 `slowCreateTextLayoutResultOrNull` 用原父容器 max 约束重新构建 MultiParagraph，并保留实际收缩的 layoutSize。MultiParagraph 的 width 直接等于传入 maxWidth；TextLayoutResult 据此将实际已完整容纳、但没有占满父容器的短文字错误标记为宽度溢出。这不是把大字号或窄屏实际裁切视为正常。

修正只在测试中处理这种精确情形：实际语义节点未裁切尺寸与结果 size 一致，宽度恰为原字体内在宽度的向上取整，原 MultiParagraph 宽度恰为父约束上限，且原结果无高度溢出、无截断行、无省略、无丢字时，才使用原文本和已解析字体的同一 intrinsics、maxLines、overflow 在真实 measured size 重新计算。其余溢出保持原样拒绝。重算结果仍须通过无溢出/完整逻辑和可见文字/每行与字形边界及父裁切核验；全组日志保留原始与修正尺寸、约束、系统字号比例、文本字号及行边界。原生产 UI 源码、字体/字号、五项测试及三个合成截图名不变。第5项另有两种真实 Compose 故意裁切的负控制（宽度省略/高度裁切）必须被同一测试门拒绝；记录实际 Markdown 三个倍率的高度、暗色像素及设置字号。

源码证据为官方 Google Maven 1.13.1 sources.jar 的 `ParagraphLayoutCache.kt`（layoutWithConstraints/slowCreateTextLayoutResultOrNull）、`LayoutUtils.kt`（finalMaxWidth）、`MultiParagraph.kt`（width=constraints.maxWidth）、`TextLayoutResult.kt`（didOverflowWidth/Height）。修正后必须由新 CI 实际运行全部37个用例并查看三张真实合成截图；本地源级结论与重新组装检查不代表设备 Green。

## 真实截图审验后的整词布局修正

候选 389493280a9bf7677ddf19d94c8facf00e865d93 的 run 52967063951 / device 163993696809 已通过全部37项设备用例，实际 artifact 18331238725 三张 PNG 已下载、核对 SHA-256 并逐张目视。中文浅色 683×1470 和宽英文深色 1077×521 形态清晰；260dp 英文深色、2× 系统字号的 683×1470 图仍可见 Monosp/ace、Custo/m，虽旧测试无裁切和省略，仍不满足整词可读的视觉验收。真实 layout 日志表明英文自然宽分别为 Default 205px、Serif 135px、Monospace 324px、Custom 215px；旧两列内容区域根据选中权重仅有 180/213/246px，切换后 Monospace 为 0..6/6..9 两行、Custom 为 0..5/5..6 两行。三图未因此全部认定视觉合格。

原因是旧两列回退仅验证48dp触控目标，没有验证原字号下实际完整字宽。保留宽屏原四项连接式按钮；两列现在逐对使用真实已解析本地标签11sp与各字体“Aa”样本自然像素宽，计算该行原生1.3/1选择权重、实际像素间隔与双侧8dp padding，向下取整的按钮像素分配必须同时满足完整文字与48dp最小触控目标。仅有实际不足才退单列，不改变字号、不增加可用视口、不跨行强制挤词。中文实际1.5×的等宽字体181px在未选中底对213px可用时仍保持两列；如果选择造成该项真实不足才回退。单列用同一原生 Material3 ToggleButton 的独立对称形状，保留64dp最低高度、原容器色、双侧8dp、RadioButton选择语义和已有回调；连接式组件不改。原页面 LazyColumn 保证纵向可滚动。

现有三个截图测试增加所有原四种字号标签11sp的完整单行、可见文本终止、无溢出/父裁切的严格断言，明确核验中文2×2、窄英文4个独立纵向完整行、宽英文原1×4；中文截图完成后再实际选择自定义、核验每项完整单行并按实际占用保留两列或回退单列，再切回衬线恢复2×2。英文正常560dp高场景先验证并保存同名截图，随后在同一次 Compose setContent 的状态驱动真实240dp短视口中保留可滚动合成面板，实际滚动到并点击每个选项，逐项检查完整文本、原字号和选择状态。RikkaFit日志记录真实滚动范围和偏移，DisplayProof仍仅记录原三张PNG签收。新增生产变更仅限字体选项的行列/独立原生按钮，现有五项设备用例、截图名、聊天比例、字体内容/选择/删除、原主题及权限调用边界均保留。修正后必须再次完成37项设备用例、新图片取回及三张目视方为视觉通过；不能用旧37项绿灯代替此次实证。

## Android 模拟器门

在真正的 app GitHub Debug 变体中只运行 `DisplayFontUiTest`：

- narrowChineseFontChoicesRemainReadable：260dp、1.5×、中文浅色；当前默认及衬线选择均保留2×2完整标签、原字号、无溢出/省略/父裁切，选项仍可点。
- enlargedEnglishFontChoicesRemainReadable：260×560dp、2×、英文深色，四个独立纵向选项完整单行；同一用例另缩至240dp高验证逐项实际滚动可达、文字完整及选择。
- wideLandscapeFontChoicesKeepNativeSingleRow：620dp宽布局、1×，英文深色，仍为单行原生连接式选项。
- importedFontSampleTracksImportedFileNotCurrentChoice：实际使用 APK 内置测试字体文件切换与删除，独立标本更新，非活动选择不重置。
- chatFontPreviewRatioDoesNotResizeSettings：0.5/1/2×实际预览比值、布局与无误全局变化。

保留原有29个设备用例、五项性能诊断及新增扩展布局3项；统一37个必检设备用例按模块及完整类/方法身份逐一核验，全部实际通过才放行。仅通过 AndroidX 测试存储及 AGP additional test output（在测试应用卸载前自动回收）取得前三个测试生成的三张合成字体选择区域PNG（无聊天、账户、凭据、APK）作为可验证CI证据，校验固定文件名、PNG真实压缩流与扫描行、宽高、字节数和SHA-256，并与测试生成原始PNG时记录的逐项日志匹配；三张解码像素必须各不相同。按 Android Bitmap 8-bit RGB/RGBA 非交错输出限定解压资源，不把 CRC 正确的坏图当作有效证据。需实际下载观察截图后才可声称相应视觉通过。

本门测试的是实际组件和 Android Compose 运行时中的强制尺寸/字体/语言合成场景；不是完整设置页在实体手机上的人工巡视，亦不宣称所有屏幕已实机验收。实际用户GT7和Android15设备、新旧数据迁移、输入法、系统真实文件选择器仍需要受控试装和实机操作，不能删原机数据做测试。
