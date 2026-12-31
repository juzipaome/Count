<div align="center">

<img src="screenshots/logo.svg" width="96" height="96" alt="Count 记账 Logo" />

# Count 记账

**离线优先 · 本地自动记账 · Miuix Glass 原生体验的个人记账 Android 应用**

[![Version](https://img.shields.io/badge/Version-0.10.12--schema16-245EDB?style=flat-square)](CHANGELOG.md)
[![Room Schema](https://img.shields.io/badge/Room%20Schema-16-3482FF?style=flat-square)](app/schemas/)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](gradle/libs.versions.toml)
[![Miuix](https://img.shields.io/badge/Miuix-0.9.5--rc06-0F9D58?style=flat-square)](https://github.com/compose-miuix-ui/miuix)
[![Android](https://img.shields.io/badge/Android-11%2B%20(API%2030%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)](app/build.gradle.kts)
[![Privacy](https://img.shields.io/badge/Privacy-Offline%20First-00897B?style=flat-square)](#隐私与网络)
[![License](https://img.shields.io/badge/License-Apache--2.0-blue?style=flat-square)](LICENSE)

[界面预览](#界面预览) · [核心功能](#核心功能) · [技术栈](#技术栈) · [目录结构](#目录结构) · [快速构建](#快速构建) · [隐私与网络](#隐私与网络) · [识别排查](#识别漏抓排查release-版) · [开源致谢](#开源组件与致谢)

</div>

---

离线优先的个人记账 Android 应用（正式包名 `dev.count.ledger` / 显示名 `Count 记账`，Debug 包名 `dev.count.ledger.debug` / `Count Dev` 可同机共存；人民币单币种，当前基线 `0.10.12-schema16` / `versionCode 52` / Room Schema 16）。

## 界面预览

<div align="center">

| 首页概览 | 记一笔 | 资产账户 | 统计分析 |
| :---: | :---: | :---: | :---: |
| <img src="screenshots/home.png" width="205" alt="首页概览" /> | <img src="screenshots/expense.png" width="205" alt="记一笔" /> | <img src="screenshots/accounts.png" width="205" alt="资产账户" /> | <img src="screenshots/statistics.png" width="205" alt="统计分析" /> |

</div>

## 核心功能

- **离线优先 · 隐私优先**：日常记账、预算、搜索、支付识别和习惯学习均在本地处理，应用不读取系统通知。
- **资产账户与 73 组预设**：支持资产账户新增、编辑、排序、**73 组**常用账户预设（含 **20 组**互联网平台账户）、自定义图标（内置 **1,586 枚**离线矢量图标，含 **74 枚** `brand:*` 品牌与银行图标）、期初日期/金额、启停、分组折叠、金额隐藏与逐笔 Exact 余额追踪。
- **两级分类与快捷选择**：支持收入/支出两级分类管理与分栏选择、常用/固定分类四列快捷入口及分类使用次数记忆。
- **记一笔与双向关联分配**：支持支出、收入、转账、返还（退款、商品返利、报销到账、AA 回款）及余额调整；支持一笔支出并发标记待报销/待 AA，以及返还与原消费的一对多/多对多关联分配、部分结算、收支地点与交易渠道标签。
- **本地自动记账与记忆学习**：支持微信、支付宝、美团、淘宝、抖音、拼多多、京东七平台受限无障碍本地识别，支持优惠金额采集、悬浮窗快捷入账与小米超级岛 / Android 16 实时通知联动。可在「设置 → 自动记账 → 记账习惯」固定偏好、查看近期学习依据或排除商户。确认本人内部转账且金额和两端账户可靠时可直接入账，信息不足时需核对。
- **可选 AI 助手（默认关闭）**：用户主动启用并自配 HTTPS 模型服务后，支持收支草稿与内部转账缺失端账户辅助、历史账单分批整理与预览撤销、本地分类体系优化以及基于统计范围的流式账单对话与月报/年报；所有写入均需用户单独确认。
- **周期记账**：每周或每月记录固定收支和账户间转账。到期默认生成草稿，可逐条开启自动入账。仅更新账本，不发起实际转账。
- **预算计划、日历与统计分析**：支持总额/分类预算与月度/自定义周期进度（支持首页未激活预算自动隐藏与开关显示）、账单日历与全局搜索筛选；统计页提供按月/按年收支指标、分类支出占比环形图与明细及 12 个月消费趋势。
- **数据主权与备份导出**：支持本地 ZIP 备份、可选 AES-256-GCM 加密和原子恢复（打开应用每日自动备份，保留最近 7 份）。仅可恢复当前数据库版本（Schema 16）的 Count 备份，已安装应用的本地账本仍可正常升级。另支持多 Sheet XLSX 导出与 Count/微信/支付宝表格导入，以及回收站软删除与安全恢复。

## 技术栈

| 维度 | 选型与基线 |
| --- | --- |
| **语言与架构** | Kotlin `2.4.21` · ViewModel + StateFlow · Repository + Room 事务 |
| **UI 与导航** | Jetpack Compose（BOM `2026.09.00`）· Miuix `0.9.5-rc08`（OS4 Glass + Preference + Symbol Icons + `miuix-nav` 类型化路由与展开动效） |
| **数据存储** | Room（Schema 1–16 及逐版本显式 SQL 迁移）· 整数分精确金额（`ExactBalance` / `Money`） |
| **构建配置** | `minSdk 30` · `targetSdk 36` · `compileSdk 37.2` · AGP `9.4.1` · Gradle `9.7.1` · JVM `21` |

## 目录结构

- [app/src/main/java/dev/count/ledger/](app/src/main/java/dev/count/ledger/)：
  - `core/`：精确金额与运算（`Money`、`ExactBalance`）及地点来源
  - `data/`：Room 实体/DAO/数据库、业务仓库、记忆学习与全局搜索
  - `automation/`：七平台无障碍本地解析、超级岛通知与悬浮窗快捷入账
  - `backup/`：ZIP/AES-256-GCM 备份加密、SAF 轮转与原子恢复
  - `ai/`：可选 AI 服务配置、KeyStore 隔离加密、收支/转账草稿辅助与 HTTPS 请求边界
  - `spreadsheet/`：纯 Kotlin `.xlsx`/CSV 导出与统一表格导入
  - `ui/`：Compose 页面、`miuix-nav` 路由与 Miuix Glass 组件封装
- [app/schemas/](app/schemas/) 与 [app/src/main/assets/db/](app/src/main/assets/db/)：Room Schema 1–16、逐版本 SQL 迁移及空预置库
- [app/src/main/resources/icons/](app/src/main/resources/icons/)：**1,586 枚**内置离线矢量图标包与上游授权清单
- [screenshots/](screenshots/)：应用图标矢量稿与 README 界面预览截图
- [tools/](tools/)：`create_seed.py`（SQL/预置库校验与生成）及 `build_icon_pack.py`（图标包构建脚本）
- [CHANGELOG.md](CHANGELOG.md)：版本演进与工程优化记录
- [AGENTS.md](AGENTS.md)：仓库开发协作规范（UI / 动画 / 账务 / 数据库与工程边界）
- [LICENSE](LICENSE)：Apache-2.0 开源许可协议

## 快速构建

在本地配置 JDK 21、Android SDK（`local.properties` 中设置 `sdk.dir`）后执行：

```powershell
# Debug 构建（包名 dev.count.ledger.debug，可与正式版共存）与 Lint
.\gradlew.bat :app:assembleDebug :app:lintDebug

# Release 正式打包（开启 R8 混淆与资源裁剪）
.\gradlew.bat :app:assembleRelease

# 校验 Room Schema 与预置库一致性
python tools/create_seed.py --check
```

Release 签名可通过本地 `keystore.properties`（`storeFile` / `storePassword` / `keyAlias` / `keyPassword`，已忽略）或环境变量 `ANDROID_KEYSTORE_PATH` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` 指定；未配置时自动回退至本地调试签名以便验证打包。

## 隐私与网络

应用在同一个 APK 中为可选 AI 声明 `INTERNET` 和 `ACCESS_NETWORK_STATE`。AI 默认关闭。用户主动启用后，应用仅连接自配的 HTTPS 模型服务，不跟随重定向。测试连接只发送合成文本。启用后，智能记账可自动发送当前任务需要的商户、商品、平台和候选分类。未匹配付款账户且存在付款提示时，可附带付款方式和候选账户名称。识别为本人账户划转后，账户辅助只查询尚未选中的转出或转入一端，可附带该端银行或钱包、尾四位和候选名称。两端本地已匹配时不请求模型。历史整理会先预览范围，确认后才分批发送经筛选的商户、商品、备注与分类信息，应用修改还需单独确认。调用费用由用户与服务商结算。

统计页及其详情页在启用 AI 后显示分析入口。打开对话不会自动请求模型。发送问题时附带当前范围的本地汇总、分类、可用的预算与趋势，以及至多三轮相关对话。勾选明细后，额外附带至多 20 笔交易的日期、金额、类别、商户、商品和重复商户汇总。请勿在问题或自定义名称中填写敏感信息。单独开启自动月报后，应用回到前台时可发送上月汇总，每月最多尝试一次。对话、自动月报和历史整理进度在本机加密保存，不进账本备份。

Count 无自建模型服务器，不上传无障碍原始页面、截图或本地识别诊断。API 密钥仅用于自配服务鉴权，不写入备份，恢复后 AI 保持关闭。

## 识别漏抓排查（Release 版）

自动记账默认不记录任何识别日志。若某个支付结果页或账单详情页未触发识别，可在 **「设置 → 自动记账 → 本地识别诊断（临时）」** 手动开启临时记录，复现该页面后点击 **「复制最近诊断日志」**（卡号/手机号已脱敏）或 **「仅复制页面类名与结构」**（不含页面文字），反馈完成后关闭开关即可立即清空内存记录。

## 开源组件与致谢

- **[Miuix](https://github.com/compose-miuix-ui/miuix)**（`Apache-2.0`）：本应用 UI 视觉与交互基于 Miuix 构建（包含 `miuix-ui`、`miuix-glass`、`miuix-preference`、`miuix-icons-symbol` 与 `miuix-nav`），部分页面组件与动效接法参考其官方示例工程。
- **Jetpack Compose / AndroidX / Room / Kotlinx Serialization**（`Apache-2.0`）：提供声明式 UI、本地数据库持久化与类型化路由序列化支持。
- **内置离线图标资源**（详见 [ICON_LICENSES.txt](app/src/main/resources/icons/ICON_LICENSES.txt)）：`@phosphor-icons/core`（MIT）、`icongo/bank-logos`（MIT）、`simple-icons`（CC0-1.0）、`remixicon`（Apache-2.0）与 `Lawnicons`（Apache-2.0）。

## 开源协议

本项目基于 [Apache License 2.0](LICENSE) 开源。
