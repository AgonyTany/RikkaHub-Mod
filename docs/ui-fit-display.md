# 界面适配 · 优先显示设置

基于固定上游 d5ff9163 / 开发候选 5e0b524 的原生入口「设置 → 偏好设置 → 界面偏好设置」。保持导航、Material Expressive 主题、原有设置字段、颜色模式及字号滑杆含义；不将仅用于聊天字体的 fontSizeRatio 叠加到整个应用界面。

## 三个已查明的原版显示问题

1. 自定义字体标本此前使用当前活动字体；选择默认、衬线或等宽后，自定义选项的示例不再反映已导入文件。独立记住已导入字体标本，并继续使用原生四组选项。
2. 删除未启用的自定义字体此前无条件重置当前选择到 DEFAULT。仅删除正在使用的 CUSTOM 时退回默认；其他有效字体保持不变。
3. 原生连接式四按钮在260dp窄屏、增大系统字体或较长语言标签下，多个选项存在被压成单行省略的风险。按真实语言字形测量宽度，仅不够时分两列或单列；保持原生连接式按钮、选择语义与可换行标签。普通宽屏仍保留一行。

第5项测试仅将原聊天字号预览的 Surface/Markdown 和 style copy 抽出内部组件，保留字号/行高乘以原 ratio、字体、主题、padding 及原 slider 0.5–2.0 范围。锁定 BetterText v0.1.8 的原 Markdown 视图并无 Compose GetTextLayoutResult，因此验证原 style 数值、真实 Markdown 布局高度和非空像素变化，并直接核对普通设置标签的 Compose TextLayoutResult 字号不被聊天设置缩放。不借修改原生第三方渲染库制造测试接口。

## Android 模拟器门

在真正的 app GitHub Debug 变体中只运行 `DisplayFontUiTest`：

- narrowChineseFontChoicesRemainReadable：260dp、1.5×、中文浅色；文字真实布局无溢出、省略及父裁切，选项仍可点。
- enlargedEnglishFontChoicesRemainReadable：260dp、2×、英文深色，同样核验。
- wideLandscapeFontChoicesKeepNativeSingleRow：620dp宽布局、1×，英文深色，仍为单行原生连接式选项。
- importedFontSampleTracksImportedFileNotCurrentChoice：实际使用 APK 内置测试字体文件切换与删除，独立标本更新，非活动选择不重置。
- chatFontPreviewRatioDoesNotResizeSettings：0.5/1/2×实际预览比值、布局与无误全局变化。

保留原有29个设备用例、五项性能诊断及新增扩展布局3项；统一37个必检设备用例按模块及完整类/方法身份逐一核验，全部实际通过才放行。仅通过 AndroidX 测试存储及 AGP additional test output（在测试应用卸载前自动回收）取得前三个测试生成的三张合成字体选择区域PNG（无聊天、账户、凭据、APK）作为可验证CI证据，校验固定文件名、PNG真实压缩流与扫描行、宽高、字节数和SHA-256，并与测试生成原始PNG时记录的逐项日志匹配；三张解码像素必须各不相同。按 Android Bitmap 8-bit RGB/RGBA 非交错输出限定解压资源，不把 CRC 正确的坏图当作有效证据。需实际下载观察截图后才可声称相应视觉通过。

本门测试的是实际组件和 Android Compose 运行时中的强制尺寸/字体/语言合成场景；不是完整设置页在实体手机上的人工巡视，亦不宣称所有屏幕已实机验收。实际用户GT7和Android15设备、新旧数据迁移、输入法、系统真实文件选择器仍需要受控试装和实机操作，不能删原机数据做测试。
