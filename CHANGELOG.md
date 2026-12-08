# Changelog

本文档记录 **Count 个人记账 Android APP** 的版本演进与工程优化历程。

## [Unreleased]

---

## [0.10.6-schema10] (versionCode 46) — 2026-12-09

### 修复与优化
- **支付宝碰一下与自动记账去重 / 已入账补全**：
  - 解析器区分「含秒时间」与「仅分钟时间」精度（`observedTimeHasSeconds`），禁止对不含秒的分钟级时间构造 `EXACT_TIME_AMOUNT` 强去重键（含回收站恢复重绑守卫）；支付宝历史账单支出页优先提取商户简称，避免与支付成功页商户名不一致。
  - 支持无单号 `PAYMENT_SUCCESS` 卡片在打开对应同平台历史账单详情页后按严格时间窗、规范化商户、渠道不冲突、原价/实付金额一致条件回溯绑定交易单号与精确时间；已确认入账（`STATE_SAVED`）的自动记账单在满足原单号唯一命中或严格回溯窗口、且账户期初时间边界与手工编辑保护均安全时，可原子补全单号、精确时间与更完整商户名，不修改金额与账户流水。
  - 双向隔离 `PAYMENT_SUCCESS` 与 `HISTORY_DETAIL` 的 20 秒短窗弱匹配兜底；增强 `EXACT_TIME_AMOUNT` 同平台精确秒去重的商户兼容性校验（兼容微信转账/红包/群收款/二维码收付款跨页称谓差异，隔离不同收款方与不同商户）与支付渠道冲突校验。
  - 新增类似小星记账的 ±1 分钟近时间核对提示：若本账本同类型、同金额在 ±60 秒内已有入账记录且商户/渠道无明显冲突，保留草稿并展示核对提示，避免静默误吞正常连续收付款（如微信群收款/连续转账）。
- **自动记账设置页多选交互**：自动记账平台多选改用 Miuix `GlassDropdownPopup` 锚定玻璃下拉菜单，顶部单行稳定展示已启用平台数量，消除窄屏折行抖动。

---

## [0.10.5-schema10] (versionCode 45) — 2026-12-08

### 按年统计与周期选择
- 新增按年统计全流程：统计页顶栏右上角提供 `月` / `年` 独立游标切换，支持展示全年支出/收入分类构成、逐月柱状/折线趋势（1–12 月）与收支结余曲线；二级统计详情页统一使用 `PeriodSwitcherBar` 周期滚轮（顶部新增 `全年` 项，支持按单月与全年互切并动态更新顶栏标题）。
- 12 个月趋势视图采用固定 12 个月均摊计算，1 月环比对照上年 12 月基线；横轴自适应标注 `1月`、`4月`、`7月`、`10月`、`12月` 五个刻度并与绘图区左右边界精确对齐、大字号下自动避让防溢出；年度明细列表采用 50 条增量分页加载且批量全选严格作用在当前已加载切片；年度分类支出同步提供 12 个月趋势曲线、4×3 月度网格及小类联动筛选。

### 首页预算与独立关于页
- 首页概览支持当月无激活预算时自动隐藏预算区块，并在设置中新增「首页显示预算」开关控制。
- 设置页收口「关于」入口至独立 `AboutScreen` 页面，集中展示自适应图标品牌头图、版本与构建信息（点击一键复制）、开源仓库与 Apache-2.0 协议链接，以及「开源组件与致谢」与「隐私与离线边界」玻璃弹层。

### 账户预设与离线图标包
- 新增「平台账户」（`PLATFORM`）预设模板（淘宝、拼多多、京东、美团、抖音、小红书、快手、哔哩哔哩、饿了么、大众点评、闲鱼、滴滴出行、携程、Apple 账户、Steam、PlayStation、网易云音乐、校园卡、公交地铁卡、ETC，共 20 项），并扩充储蓄卡（`BANK` 10 → 36 项）与电子钱包（`WALLET` 10 → 17 项）预设至 73 项。
- 扩充离线矢量图标包至 1,586 枚（含 74 枚 `brand:*` 品牌图标）：接入 `Lawnicons`（Apache-2.0）并支持描边矢量路径，将「多多钱包 / 拼多多」升级为拼多多交织结品牌图标、「云闪付」升级为银联三卡标，补充京东、滴滴出行、携程、`simple-icons@16.40.0` 及 `icongo/bank-logos` 新增银行徽标（同步修复上海银行镂空、宁波银行前景与江苏银行路径去重）。

### 账单日历
- 修复 `CalendarScreen.kt` 受 `HorizontalPager` 相邻离屏页影响在 4/5 周月份底部多出一行空白的问题，改为按滑动进度连续插值过渡高度并自然展开/收缩；同步修复快速连续点击上/下月按钮时分页卡在两页之间的竞态问题。

### 本地自动记账
- 修复支付宝碰一下支付结果页（`NResPage`）延迟加载立减优惠时首帧按原价提前入草稿的问题，增加延迟结算等待并在 5 秒窗内收到带立减金额的同单帧时自动以实付金额与优惠金额合并回修（保留人工已编辑字段保护）。

### 文档与预览
- 补充 `README.md` 与远端仓库矢量 Logo 及首页/记账/账户/统计界面预览截图，并精炼本地自动记账定位说明。

---

## [0.10.4-schema10] (versionCode 44) — 2026-12-08

### 品牌名称与自适应图标
- 应用正式显示名升级为 **`Count 记账`**（英文环境 **`Count`**），共存调试包（`.debug`）使用 **`Count Dev`**，并同步更新首页顶栏、设置关于页、无障碍服务名称与系统资源配置。
- 桌面图标重构为标准 Android 自适应图标（`mipmap-anydpi-v26` + `background` / `foreground` / `monochrome`），采用对称圆角玻璃账页与居中大号 `¥`（前景几何严格收在 `66dp` 安全圆内，适配圆形/HyperOS/方圆形蒙版零裁切）；`Count Dev` 使用深岩灰与琥珀玻璃配色并在单色主题层顶部加入缺口以清晰区分。
- 同步更新悬浮弹窗、小米超级岛、焦点/Live Update 实时通知小图标（`ic_ledger` / `ic_ledger_stat`）及设置「关于」品牌展示与通知主题强调色。

### 工程文档
- 在公开仓库补充脱敏版 [AGENTS.md](AGENTS.md)（浓缩核心铁律、Miuix `0.9.5-rc04` UI 与动画安全区规范、目录地图与构建校验命令）。

---

## [0.10.3-schema10] (versionCode 43) — 2026-12-08

### 构建与发布
- 仓库转为公开并发布首个 GitHub Release（`v0.10.3-schema10` / `versionCode 43`），补充根目录 `Apache-2.0` [LICENSE](LICENSE)。
- 新增 `release` 正式构建配置：开启 R8 代码混淆与资源压缩（`isMinifyEnabled = true`、`isShrinkResources = true`），补充 [proguard-rules.pro](app/proguard-rules.pro) 保护 Room 实体/视图/DAO、`kotlinx.serialization` 导航路由（`CountRoute`）、Miuix 组件及系统入口组件。
- 支持从本机 `keystore.properties` 或环境变量（`ANDROID_KEYSTORE_PATH` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`）读取正式签名密钥，未配置时回退至调试签名以便本地验证。
- `debug` 构建启用 `applicationIdSuffix = ".debug"` 与 `versionNameSuffix = "-debug"`，支持调试包与日常正式包同机共存。
- 通过 `BuildConfig.BUILD_TIME` 与 `BuildConfig.SOURCE_REVISION` 注入构建时间与 Git 短哈希，并在「设置 → 关于」展示构建信息。

### 自动记账与文档
- 正式版「设置 → 自动记账」新增默认关闭的 **「本地识别诊断（临时）」** 开关：仅在手动开启期间于内存保留最近 15 条已脱敏识别事件，关闭开关或重启应用后自动清空，不写磁盘、不进备份、不联网；支持 **「复制最近诊断日志」**（已屏蔽卡尾号与手机号）与 **「仅复制页面类名与结构」**（不含页面文字内容）两种反馈模式。
- 在根目录及远端 `README.md` 补充 **开源组件与致谢**（说明 [Miuix](https://github.com/compose-miuix-ui/miuix) 与内置矢量图标库的开源许可信息）。

### 代码结构与仓库整理
- 按职责拆分体积较大的核心源码文件（保持包名与公开接口不变）：
  - `ExpenseEditor.kt` 拆出 `ReceiptEditor.kt`（返还/报销/AA 表单）与 `RecordingFormComponents.kt`（共享表单底座、分类快捷网格、标签选择器、时间选择器等）。
  - `LedgerApp.kt` 拆出 `LedgerEditorsAndTrash.kt`（回收站页面、账户与分类编辑页、共享选择组件）。
  - `BackupManager.kt` 拆出 `SafBackupStorage.kt`（SAF 存储抽象与快照模型）与 `BackupSchemaVerifier.kt`（Schema 规范比对与 SQL 规范化校验）。
  - `RecognitionRepository.kt` 拆出 `RecognitionIdentityHelpers.kt`（跨平台关联证据与退款/交易身份角色比对）。
- 整理本地工作区与远端仓库结构：远端仅保留软件主体源码、资源、Schema 与构建工具（扁平化至根目录），精简忽略规则与文档索引。

---

## [0.10.2-schema10] (versionCode 42) — U9 Miuix 导航与组件展开动效

- **导航容器迁移**：接入 `top.yukonga.miuix.kmp:miuix-nav-android:0.9.5-rc04` 与 `kotlin.plugin.serialization`，使用类型化 `@Serializable CountRoute : NavKey`、`rememberNavBackStack` 与 `NavDisplay`（含 `NavDisplayEffects` 圆角与预测性返回），JVM 目标升级至 21。
- **组件展开动效**：为首页记账、预算概览、收支日历、待处理入口、全应用账单行、账户列表行及统计卡片/分类排行接入 `NavTransitions.Expansion` 与 `Modifier.navTransitionSource(...)`。
- **细节修复**：修复全账单搜索金额匹配（`TransactionSearch`）与抖音历史退款详情识别。

## [0.10.1-schema10] (versionCode 41) — U1–U8 UI 视觉层级优化

- **Miuix `0.9.5-rc04` 升级与规范对齐**：统一 `12dp` 页面外边距与 `8dp` 顶栏按钮间距，顶栏开启 `progressiveBlur = true` 原生渐进模糊，底栏使用 `GlassNavigationBar`。
- **设置与主题体系**：设置页迁移为右上角齿轮入口并采用 `miuix-preference`（`ArrowPreference` / `SwitchPreference` / `GlassDropdownPreference`）；接入 6 种浅/深色及动态取色（Monet）模式。
- **交互与表单重排**：删除/停用改为 Snackbar 撤销；重排记账页、账单详情页与账单日历（支持左右滑切月与农历预加载）。

## [0.10.0-schema10] (versionCode 40) — P9.1 / P9.2 / P9.4（Schema 10）

- **Schema 10 显式迁移**：新增 `classification_rule` 与 `category_account_preference`，保留 Schema ≤ 9 备份旧版 AAD 与升级兼容。
- **本地记忆学习库（P9.1）**：自动记账确认与编辑时增量学习商户/关键词分类、备注与小类常用资产账户，支持手动锁定（`MANUAL`）与分页面增删改查。
- **轻量化交易渠道标签（P9.2）**：自动记账入账按识别来源与跨平台合并自动绑定标准渠道标签（微信、支付宝、美团、淘宝、抖音、拼多多），表单内提供轻量化多选标签。
- **优惠金额采集（P9.4）**：多平台解析器提取立减/优惠金额写入 `discount_minor`，记账/编辑页「更多信息」支持手动补充优惠金额。

## [0.9.0-schema9] (versionCode 39) — P8 & P9.3 数据主权与搜索

- **本地加密备份与安全恢复（P8.1）**：Schema 9 新增 `backup_metadata`、`transaction_tag` 与定位字段；支持 ZIP / 分块 AES-256-GCM 备份、Android Keystore 托管自动备份 7 份轮转、隔离校验与事务原子切换恢复。
- **XLSX 导出与统一表格导入（P8.2）**：零依赖纯 Kotlin 编解码多 Sheet `.xlsx` 导出，支持 Count 标准模板、微信与支付宝账单统一预检导入与双向强去重。
- **收支账单地点（P8.3a）**：支持单次系统定位、历史 10 个地点快选、手动填写与清除。
- **离线矢量图标与分栏分类器（P8.3b）**：内置 1,542 枚透明单色矢量图标（`ph:*` 与剥离白底的 `brand:*`），落地左右分栏两级分类选择器与全量图标选择器，修复首页预算计划自然日进度竖线。
- **全局搜索与组合筛选（P9.3）**：支持关键词（含金额、商户、分类、商品、地点、标签）、时间范围、交易类型、账户、分类、金额区间及标签组合筛选。

## [0.8.0-schema8] (versionCode 38) — P6 / P7 本地自动记账与实时通知

- **六平台无障碍识别（P6）**：Schema 8 新增 `recognition_task` 与 `recognition_identity`，支持微信、支付宝、美团、淘宝、抖音、拼多多受限白名单页面采集与本地解析，不申请 `INTERNET` 与通知监听权限。
- **实时通知与悬浮窗（P7）**：支持小米超级岛 / Android 16 Live Update 实时通知、悬浮窗底部快捷入账、45 秒跨平台证据合并与 20 秒短窗防重。

## [0.1.0–0.7.0] (Schema 1–7) — 账务内核与基础体验

- **P1–P5**：Room Schema 1–7 显式迁移、人民币整数分 `Exact` 防溢出运算、期初前补录方案 A、历史纠错方案 B、软删除回收站与按来源容量恢复预检、一对多/多对多退款/返利/报销/AA 关联分配、总预算与分类预算、月度统计与分类占比环形图、首页概览与「不计入收支 / 不计入预算」独立开关。
