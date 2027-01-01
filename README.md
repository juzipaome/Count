<div align="center">

<img src="screenshots/logo.svg" width="96" height="96" alt="Count 记账 Logo" />

# Count 记账

**离线优先 · 本地自动记账 · Miuix Glass 原生体验的个人记账 Android 应用**

[![Version](https://img.shields.io/badge/Version-0.10.12--schema16-245EDB?style=flat-square)](CHANGELOG.md)
[![Room Schema](https://img.shields.io/badge/Room%20Schema-16-3482FF?style=flat-square)](app/schemas/)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](build.gradle.kts)
[![Miuix](https://img.shields.io/badge/Miuix-0.9.5--rc08-0F9D58?style=flat-square)](https://github.com/compose-miuix-ui/miuix)
[![Android](https://img.shields.io/badge/Android-11%2B%20(API%2030%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)](app/build.gradle.kts)
[![Privacy](https://img.shields.io/badge/Privacy-Offline%20First-00897B?style=flat-square)](#隐私与网络)
[![License](https://img.shields.io/badge/License-Apache--2.0-blue?style=flat-square)](LICENSE)

[界面预览](#界面预览) · [核心功能](#核心功能) · [技术栈](#技术栈) · [目录结构](#目录结构) · [快速构建](#快速构建) · [隐私与网络](#隐私与网络) · [识别排查](#识别漏抓排查release-版) · [开源致谢](#开源组件与致谢)

</div>

---

离线优先的个人记账 Android 应用（正式包名 `dev.count.ledger` / 显示名 `Count 记账`，Debug 包名 `dev.count.ledger.debug` / `Count Dev` 可同机共存；人民币单币种，当前版本 `0.10.12-schema16` / `versionCode 52` / Room Schema `16`）。

## 界面预览

<div align="center">

| 首页概览 | 记一笔 | 资产账户 | 统计分析 |
| :---: | :---: | :---: | :---: |
| <img src="screenshots/home.png" width="205" alt="首页概览" /> | <img src="screenshots/expense.png" width="205" alt="记一笔" /> | <img src="screenshots/accounts.png" width="205" alt="资产账户" /> | <img src="screenshots/statistics.png" width="205" alt="统计分析" /> |

</div>

## 核心功能

- **离线优先 · 隐私优先**：日常记账、预算、搜索、支付识别、记账习惯与周期记账均在本地完成，不读取系统通知。
- **资产账户与预设模板**：支持资产账户新增、编辑、排序、启停、分组折叠、金额隐藏与逐笔 Exact 余额追踪；内置 **73 组**常用账户预设（银行卡、电子钱包与平台账户）及 **1,586 枚**离线矢量图标（含 **74 枚** `brand:*` 银行与品牌图标）。
- **两级分类与记账体验**：支持收入/支出两级分类管理与左右分栏选择、常用/固定分类快捷入口及记账键盘内联计算器；支持支出、收入、转账、返还（退款、商品返利、报销、AA）与余额调整；支持一笔支出并发标记待报销/待 AA（含人数均摊与报销比例预填）、返还与原消费一对多/多对多关联分配、一人份算账复制、收支地点与交易渠道标签。
- **本地自动记账与记账习惯**：支持微信、支付宝、美团、淘宝、抖音、拼多多、京东七平台受限无障碍本地识别，支持优惠金额采集、本人内部转账识别、悬浮窗快捷入账与小米超级岛 / Android 16 实时通知联动；「记账习惯」区分固定偏好与近期学习，支持排除与忘记商户。
- **周期记账**：支持每周或每月固定金额收支与双账户转账规则；到期默认生成待核对草稿，可逐条开启自动入账，漏期列全支持批量补记或跳过（仅记录本地账本，不发起实际支付）。
- **可选 AI 助手（默认关闭）**：接入用户自配 HTTPS 模型服务（DeepSeek、小米 MiMo 或兼容 OpenAI 接口），提供收支/转账草稿辅助（分类、新建二级分类建议、双端账户补全、独立金额核对、可疑商户提醒与备注整理）、历史账单分批整理（独立加密任务库支持断点续作与预览撤销）、本地分类体系优化，以及统计范围流式对话（Markdown 排版、原生数据图表、本机规则查账、对话改账预览撤销、月报/年报与可选自动月报）；所有账务写入均需用户确认。
- **预算、日历与统计分析**：支持总额/分类预算与月度/自定义周期进度（支持首页预算开关与无激活预算自动隐藏）、账单日历与全局组合搜索筛选；统计页支持按月/按年切换、分类占比环形图与 12 个月收支趋势。
- **数据备份与表格导入导出**：支持本地 ZIP 备份（可选 AES-256-GCM 加密、打开应用每日自动备份保留最近 7 份、原子恢复）与可选 WebDAV 云备份（支持坚果云、Nextcloud 与自定义服务器、可选加密、每日自动上传与远端保留轮转）；支持多 Sheet `.xlsx` 导出与 Count/微信/支付宝表格导入，以及回收站软删除与安全恢复。

## 技术栈

| 维度 | 选型与基线 |
| --- | --- |
| **语言与架构** | Kotlin `2.4.21` · ViewModel + StateFlow · Repository + Room 事务 |
| **UI 与导航** | Jetpack Compose（BOM `2026.09.00`）· Miuix `0.9.5-rc08`（OS4 Glass + Preference + Symbol Icons + `miuix-nav` 类型化路由与展开动效） |
| **数据存储与后台** | Room（Schema `16`）· 整数分精确金额（`ExactBalance` / `Money`）· WorkManager · OkHttp `4.12` |
| **构建配置** | `minSdk 30` · `targetSdk 36` · `compileSdk 37.2` · AGP `9.4.1` · Gradle `9.7.1` · JVM `21` |

## 目录结构

- [app/src/main/java/dev/count/ledger/](app/src/main/java/dev/count/ledger/)：
  - `core/`：精确金额与运算（`Money`、`ExactBalance`）及地点来源
  - `data/`：Room 实体/DAO/数据库、业务仓库、记忆学习与全局搜索
  - `automation/`：七平台无障碍本地解析、超级岛通知与悬浮窗快捷入账
  - `backup/`：本地 ZIP/AES-256-GCM 备份与原子恢复、WebDAV 云备份
  - `ai/`：可选 AI 服务配置、Keystore 加密、草稿辅助与历史整理加密任务库
  - `spreadsheet/`：纯 Kotlin `.xlsx`/CSV 导出与统一表格导入
  - `ui/`：Compose 页面、`miuix-nav` 路由与 Miuix Glass 组件封装
- [app/schemas/](app/schemas/) 与 [app/src/main/assets/db/](app/src/main/assets/db/)：Room 数据库 Schema（当前版本 `16`）与预置库
- [app/src/main/resources/icons/](app/src/main/resources/icons/)：**1,586 枚**内置离线矢量图标包与上游授权清单
- [screenshots/](screenshots/)：应用图标矢量稿与 README 界面预览截图
- [tools/](tools/)：`create_seed.py`（SQL/预置库校验与生成）及 `build_icon_pack.py`（图标包构建脚本）
- [CHANGELOG.md](CHANGELOG.md)：版本更新记录
- [AGENTS.md](AGENTS.md)：仓库开发协作规范（UI / 动画 / 账务 / 数据库与工程边界）
- [LICENSE](LICENSE)：Apache-2.0 开源许可协议

## 快速构建

在本地配置 JDK 21、Android SDK（`local.properties` 中设置 `sdk.dir`）后执行：

```powershell
# Debug 构建（包名 dev.count.ledger.debug，可与正式版共存）与 Lint
.\gradlew.bat :app:assembleDebug :app:lintDebug

# JVM 单元测试
.\gradlew.bat :app:testDebugUnitTest

# Release 正式打包（开启 R8 混淆与资源裁剪）
.\gradlew.bat :app:assembleRelease

# 校验 Room Schema 与预置库一致性
python tools/create_seed.py --check
```

Release 签名可通过本地 `keystore.properties`（`storeFile` / `storePassword` / `keyAlias` / `keyPassword`，已忽略）或环境变量 `ANDROID_KEYSTORE_PATH` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` 指定；未配置时自动回退至本地调试签名以便验证打包。

## 隐私与网络

应用仅因可选 AI 助手与可选 WebDAV 云备份声明 `INTERNET` 和 `ACCESS_NETWORK_STATE`，两者默认均关闭，未启用时不发起网络请求；应用不读取系统通知。

- **可选 AI 助手**：仅连接用户自配的 HTTPS 模型服务（禁止明文 HTTP 与重定向），测试连接仅发送合成文本。启用后按所开功能仅发送当前任务所需字段：收支/转账草稿辅助可发送商户、商品、脱敏备注、平台、候选分类/账户及必要的金额与行序候选；历史整理在确认范围后分批发送筛选字段，应用修改需单独确认；统计对话在发送问题时附带当前范围的汇总、分类、可用预算与趋势及至多三轮相关对话（勾选明细后额外附带至多 20 笔交易摘要与重复商户汇总）；单独开启自动月报后，应用回到前台时每月最多尝试一次发送上月汇总。应用不上传无障碍原始页面、截图、账户余额或本地识别诊断；API 密钥由本机 Keystore 加密存储且不进备份，恢复后保持关闭；对话、报告与历史整理进度在本机加密存储，不进账本备份。调用费用由用户与服务商结算。
- **可选 WebDAV 云备份**：仅连接用户自配的 WebDAV 服务器；公网地址强制 HTTPS，仅局域网与 Tailscale 私网地址允许 HTTP，禁止跨源重定向或协议降级。支持可选 AES-256-GCM 加密，未加密自动上传需明确确认且切换目标时撤销授权。服务器密码与加密口令均由本机 Keystore 加密托管，不写入日志或备份。

Count 无自建模型服务器，也不收集个人账本数据。

## 识别漏抓排查（Release 版）

自动记账默认不记录任何识别日志。若某个支付结果页或账单详情页未触发识别，可在 **「设置 → 自动记账 → 本地识别诊断（临时）」** 手动开启临时记录，复现该页面后点击 **「复制最近诊断日志」**（卡号/手机号已脱敏）或 **「仅复制页面类名与结构」**（不含页面文字），反馈完成后关闭开关即可立即清空内存记录。

## 开源组件与致谢

- **[Miuix](https://github.com/compose-miuix-ui/miuix)**（`Apache-2.0`）：本应用 UI 视觉与交互基于 Miuix 构建（包含 `miuix-ui`、`miuix-glass`、`miuix-preference`、`miuix-icons-symbol` 与 `miuix-nav`），部分页面组件与动效接法参考其官方示例工程。
- **Jetpack Compose / AndroidX / Room / WorkManager / Kotlinx Serialization**（`Apache-2.0`）：提供声明式 UI、本地数据库持久化、后台调度与类型化路由序列化支持。
- **[OkHttp](https://github.com/square/okhttp)**（`Apache-2.0`）：提供可选 WebDAV 云备份传输支持。
- **内置离线图标资源**（详见 [ICON_LICENSES.txt](app/src/main/resources/icons/ICON_LICENSES.txt)）：`@phosphor-icons/core`（MIT）、`icongo/bank-logos`（MIT）、`simple-icons`（CC0-1.0）、`remixicon`（Apache-2.0）与 `Lawnicons`（Apache-2.0）。

## 开源协议

本项目基于 [Apache License 2.0](LICENSE) 开源。
