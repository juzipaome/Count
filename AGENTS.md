# Count 工程协作与开发规范

若本地存在 `docs/INDEX.md`，请先阅读该目录了解当前进度并**按任务按需查阅**对应专题文档（如 `docs/LOCAL_AGENTS.md`、`docs/ANDROID_UI.md`、`docs/ANDROID_MOTION.md` 等），**不要在启动时将全部本地文档加载进上下文**。

> 本文档为 Count 公开仓库的统一开发规范，涵盖架构边界、构建校验、财务与数据库安全、Miuix `0.9.5-rc08` UI 规范及动画协作规范。开始任何改动前请先通读核心铁律与对应模块约束。

---

## 0. 核心铁律

1. **禁止材料降级与视觉混用**
   - 应用 UI 统一基于 Jetpack Compose + Miuix `0.9.5-rc08`（`miuix-ui`、`miuix-glass`、`miuix-preference`、`miuix-icons-symbol`、`miuix-nav`）。
   - 严禁将 Material3 作为应用主要视觉体系或跨页混用，不得删除 Miuix 运行所需传递依赖；`app/src/main` 必须保持零 `androidx.compose.material(3)?` 视觉导入。
2. **严守财务精度与数据库安全**
   - 人民币单币种整数分（`Long`）存储，金额列保持 `INTEGER` `typeof` 守卫。
   - 余额、净额与预算计算统一使用 [ExactBalance](app/src/main/java/dev/count/ledger/core/ExactBalance.kt) / [Money](app/src/main/java/dev/count/ledger/core/Money.kt)（`Math.addExact` / `subtractExact` / `negateExact`）。
   - 所有财务写入必须走数据库事务，UI 层不得直接修改账户余额。
   - Room Schema 升级必须提供显式 `Migration`，同步维护 [app/schemas/](app/schemas/)、各版本规范 SQL 与空预置库（[app/src/main/assets/db/](app/src/main/assets/db/)），禁止破坏性迁移或迁移失败清库；调整实体/DAO/SQL 后必须执行 `python tools/create_seed.py --check`。
3. **严守已定产品规则与隐私边界**
   - 当前仅支持 `ASSET` 资产账户；业务账单、账户流水与到账分配三者独立。
   - 退款与商品返利按实际抵扣；报销/AA 开放期间不计入首页/日历/统计的已确定支出与正式预算，界面单列展示「待结算」（底层算法与字段仍称临时净额 `temporaryNetMinor`；报销全额覆盖时自动结束，删改回退至 `OPEN`；AA 始终手动结束），全部结束且无异常后确定正式支出与预算并归原消费期间（未确定不等于 `0`）。
   - 账户余额按 `live` 流水与 `occurred_at >= opening_at` 逐笔累计；期初前补录采用方案 A（确认前移期初及新余额后与业务同事务保存），历史纠错超额采用方案 B（允许原地修改、真实到账不截断并统一标记异常）。
   - 默认软删除（`is_deleted` / `deleted_at` / `link_state`），正常查询统一排除已删除记录；回收站恢复按 `receipt_id` 预检全部合法 `SUSPENDED` / `CONFLICT` 候选，超容量时存活候选置 `CONFLICT`、仍删除候选保持 `SUSPENDED`，不按先后抢占或覆盖 `ACTIVE`；永久清除仅由用户主动触发。
   - 应用仅因可选 AI 与可选 WebDAV 备份声明 `INTERNET` 和 `ACCESS_NETWORK_STATE`，两者默认均关闭。AI 默认关闭，用户主动启用后才可向自配的 HTTPS 服务发送任务所需字段，禁止跟随重定向，测试连接仅发送合成文本；WebDAV 默认关闭，公网地址强制 HTTPS、仅局域网与 Tailscale 私网地址允许 HTTP，禁止跨源重定向或降级。所有密钥与凭据均由本机 Keystore 加密托管，不得写入日志或备份。
   - 禁止通知监听。自动记账保持七平台受限无障碍白名单采集与本地解析。Release 下「本地识别诊断（临时）」默认关闭，仅在内存保留最近 15 条已脱敏记录，关闭或重启即清空，不写磁盘、不进备份。禁止向模型发送诊断记录、原始页面数据或截图。
   - 周期记账支持固定收支和双账户转账，只在本地执行，不发起实际支付。到期前只展示规则和下次日期，到期默认生成草稿，仅用户逐条明确开启的规则可自动入账。异常转核对，漏期列全后由用户批量补记或跳过，恢复后不得静默补写。不得扩大 AI 写账或联网权限。

---

## 1. 工程基线与目录地图

- **包名与版本**：正式包名 `dev.count.ledger`（显示名 `Count 记账` / `Count`）；`debug` 构建自动追加 `.debug` 后缀与 `-debug.<MMdd.HHmm>` 版本后缀（`Count Dev`）实现同机双版本共存，未提交改动下的本地 Release 构建自动追加 `-dev.<MMdd.HHmm>` 便于区分测试包。当前基线 `0.10.12-schema16` / `versionCode 52` / Room Schema `16`。
- **工具链**：`minSdk 30`、`targetSdk 36`、`compileSdk 37.2`、JVM 21、Kotlin `2.4.21`、Compose BOM `2026.09.00`、AGP `9.4.1`、Gradle `9.7.1`。
- **源码结构**（[app/src/main/java/dev/count/ledger/](app/src/main/java/dev/count/ledger/)）：
  - `core/`：整数分金额与防溢出运算（`Money.kt`、`ExactBalance.kt`、`BillLocationSource.kt`）。
  - `data/`：Room 实体/DAO/数据库、业务仓库（`FoundationRepository.kt`、`LedgerRepository.kt`、`BudgetRepository.kt`、`StatisticsRepository.kt`、`MemoryRuleRepository.kt`、`RecognitionRepository.kt`、`RecognitionIdentityHelpers.kt`）、搜索/标签与农历（`TransactionSearch.kt`、`ChannelTagResolver.kt`、`BuiltInCategoryLexicon.kt`、`ChineseLunarCalendar.kt`、`DailyLedgerSummary.kt`）。
  - `automation/`：七平台受限无障碍采集与解析、账号匹配、小米超级岛 / Android 16 实时通知、悬浮窗与内存态临时诊断（`AutomationDebugLog.kt`）。
  - `backup/`：ZIP/AES-256-GCM 备份加解密、KeyStore 托管、SAF 轮转、Schema 校验与原子切换恢复（`BackupManager.kt`、`SafBackupStorage.kt`、`BackupSchemaVerifier.kt`、`DatabaseSwapper.kt`），以及可选 WebDAV 云备份（`WebDavBackupManager.kt`、`WebDavClient.kt`、`WebDavConfig.kt`、`WebDavLocalPrefs.kt`）。
  - `ai/`：可选 AI 服务配置、KeyStore 隔离加密、收支/转账草稿辅助、历史整理加密任务库与 HTTPS 请求边界（`AiConfig.kt`、`AiDraft.kt`、`AiService.kt`、`ReviewStore.kt`）。
  - `spreadsheet/`：零依赖纯 Kotlin `.xlsx`/CSV 导出与 Count/微信/支付宝统一表格导入规划与提交。
  - `ui/`：`CountTheme.kt`、`CountUiDefaults.kt`、`CountMotion.kt`、`CountGlass.kt`、`CountRoutes.kt`、`TopLayer.kt`、`FoundationViewModel.kt` 及各业务页面（`LedgerApp.kt`、`LedgerEditorsAndTrash.kt`、`ExpenseEditor.kt`、`ReceiptEditor.kt`、`RecordingFormComponents.kt`、`WebDavBackupScreen.kt`、`RecurringPage.kt`、`AiAnswerFormat.kt`、AI 设置/历史整理/分类优化/统计对话页等）。
- **辅助目录**：[app/schemas/](app/schemas/)（Room 导出 Schema，当前版本 16）、[app/src/main/assets/db/](app/src/main/assets/db/)（规范 SQL 与预置库）、[app/src/main/resources/icons/](app/src/main/resources/icons/)（1,586 枚内置离线图标与 `ICON_LICENSES.txt`）、[screenshots/](screenshots/)（应用图标与界面预览）、[app/proguard-rules.pro](app/proguard-rules.pro)（Release R8 保护规则）、[tools/](tools/)（`create_seed.py`、`build_icon_pack.py`）。

---

## 2. 构建与校验命令

在配置好 JDK 21、Android SDK（`local.properties` 设置 `sdk.dir`）与 Python 3 后于仓库根目录执行：

```powershell
# Debug 构建与 Lint
.\gradlew.bat :app:assembleDebug :app:lintDebug

# JVM 单元测试
.\gradlew.bat :app:testDebugUnitTest

# Release 构建（开启 R8 混淆与资源压缩；未配置 keystore.properties 或环境变量时自动回退 debug 签名）
.\gradlew.bat :app:assembleRelease

# Room Schema / SQL / 空预置库一致性校验
python tools/create_seed.py --check
```

```powershell
# 检查应用主源码是否误引入 Material / Material3 视觉导入（期望 0 命中）
rg -n '^\s*import\s+androidx\.compose\.material(3)?\.' app/src/main
```

---

## 3. UI 与组件规范（Miuix `0.9.5-rc08`）

1. **官方示例优先复用**
   - UI、导航、手势与动画优先核对 Miuix `0.9.5-rc08` 源码与官方示例 APP（如 `AppContent.kt`、`MainPage.kt`、`GlassPage.kt`），能直接移植的完整场景接法优先复用并保留来源及版权说明。
   - 只有确认固定版本 API 与示例均无覆盖时，才以 Compose Foundation 在现有主题容器下做最小补充，不得绕过成熟 Miuix 组件自绘整套控件。
   - 统一复用 [CountTheme.kt](app/src/main/java/dev/count/ledger/ui/CountTheme.kt)、[CountUiDefaults.kt](app/src/main/java/dev/count/ledger/ui/CountUiDefaults.kt) 与 [CountMotion.kt](app/src/main/java/dev/count/ledger/ui/CountMotion.kt)，禁止逐页重建密度和配色规范。
2. **页面外壳与弹层分工**
   - 根页各自持有带 `progressiveBlur = true` 的 `GlassTopAppBar` 与 `MiuixScrollBehavior`；二级页使用同一玻璃顶栏的紧凑模式；底部主导航使用 `GlassNavigationBar`（仅首页/账户/统计三项，首页 `trailingAction` 显示记账按钮，统计页仅在用户启用 AI 后显示分析按钮，账户页无圆球）。
   - 路由统一由 `miuix-nav` `NavDisplay` + 类型化 `@Serializable CountRoute` 管理。
   - **动作菜单**统一使用 `GlassIconButton` + `glassPopupAnchor` + `GlassIconDropdownMenu`（借助 `TopLayer` 提升至全屏）；**表单选择**（账户类型、左右分栏两级分类选择器、图标网格、年月日 `NumberPicker` 滚轮、`LinkedExpensePicker`）统一使用 `GlassBottomSheet`；**确认提示**使用 `GlassDialog` / `GlassDialogButton`；**方向分段**使用 `GlassTabRow`；**搜索栏**统一复用 `CountSearchBar`（`SearchBar` / `InputField`）。不得为图省事用底部面板替代锚定动作菜单，也不得用普通 `TabRow` 替代双项 `GlassTabRow`。
3. **布局密度与信息层级**
   - 当前密度基线：页面左右边距 `12dp`（`PagePadding`）、卡片正文水平内边距 `16dp`（`CardInset`）、卡片组间距 `16dp`（`SectionSpacing`）、`BasicComponent` 保持原生 `56dp` 最小行高不强行截断、编辑字段间距 `12dp`、前置图标底座 `36dp`（图形/眼睛 `20dp`）、顶栏多动作间距 `8dp`。
   - 已含页面边距的分组标题使用 SectionTitle，与正文同为 28dp 起点。账户名称与余额优先同行，空间不足时余额换行靠右。
   - 账户页按类型使用连续分组卡片（组标题与小计同行、小加号新增、纯眼睛仅控制账户余额可见性、小箭头折叠、预设模板收口在账户类型选择内部，内置 73 组预设含 20 组平台账户）。开启金额隐藏时立即移除具体账户/分账户逐笔/预检明文数值与无障碍语义（总金额与确认汇总显示星号），并禁用余额调整保存。
   - 首页保留唯一预算+月度概览卡（支持在设置中控制首页预算显示开关，无激活预算时自动隐藏），其余支出/收入/转账/返还/预算/统计与导入预检金额正常显示；面向用户的关联列表与提示统一展示可读摘要，不向用户暴露内部 `#ID`。

---

## 4. 动画与安全区规范

1. **保留原生交互反馈与过渡**
   - 保留 `Button`、`IconButton`、`BasicComponent` 的 `MiuixIndication`、`DialogMotion.Glass`、`SheetMotion.Glass` 与 `GlassNavigationBar` / `GlassTabRow` 原生动画，禁止外层叠放重复波纹、缩放或引入第三方动画库。
   - 根标签页沿用官方 `AppPager` / `MainPagerState` 的 `CrossAxis` 接法（`pagerGestureOverride`、`PagerGestureNestedScrollConnection`、`PagerNavigationSpringSpec`、`springAnimateToPage`）。
   - 二级路由默认使用 `NavTransitions.MiuixDefault`（含 `NavDisplayEffects` 圆角与预测性返回），仅已确认的卡片/列表/记账展开入口使用 `NavTransitions.Expansion` + `Modifier.navTransitionSource(...)`。
   - 补充动画集中维护在 [CountMotion.kt](app/src/main/java/dev/count/ledger/ui/CountMotion.kt)（页面 300ms/250ms、`DecelerateEasing(1.5)`、分组 `GroupEnter`/`GroupExit`、`animateItem` 配合稳定列表 key 与 `rememberSaveable`）。
2. **安全区、键盘避让与状态独立性**
   - 共享 `GlassBottomSheet` 内容宿主应用 `navigationBarsPadding`，外层负责 IME 避让；表单保存文字按钮放置于 `Scaffold` 悬浮槽位，滚动视口末尾保留足够留白确保最后字段可完整滚至按钮上方。
   - 动画仅用于视觉呈现：保存、返回、金额隐藏（无淡出延迟）与数据校验不得依赖动画完成回调；保留系统 `MotionDurationScale`，缩放为 `0` 时直接到达终态；`minSdk 30` 保持不变，Android 13+ 使用玻璃着色器，低版本使用库内实色回退。

---

## 5. 变更交付前自检

- [ ] 核对同场景 Miuix `0.9.5-rc08` 官方示例接法，未混用 Material/Material3（`app/src/main` 零命中）。
- [ ] 检查深浅主题对比度、卡片外沿/正文起点对齐、顶栏与系统导航栏安全区、键盘弹起后的保存区与列表滚动。
- [ ] 检查锚定菜单坐标、外部点击/系统返回/选中关闭与重开；检查表单面板搜索、取消与状态保留；检查金额隐藏对列表/明细/无障碍语义的即时清除。
- [ ] 确认未破坏 [app/proguard-rules.pro](app/proguard-rules.pro) 中的 Room、序列化路由（`CountRoute`）、Miuix 与系统入口保留规则，离线 Debug/Release 构建、Lint 与 `python tools/create_seed.py --check` 全部通过。
