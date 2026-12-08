# Count 个人记账 Android APP

离线优先的个人记账 Android 应用（开发包名 `dev.count.ledger`，人民币单币种，当前版本 `0.10.2-schema10` / `versionCode 42` / Room Schema 10）。

## 核心功能

- **资产账户与余额管理**：支持资产账户新增、编辑、排序、自定义图标（内置 1,542 枚离线矢量图标）、期初日期/金额、启停、分组折叠、金额隐藏与逐笔 Exact 余额追踪。
- **两级分类与快捷选择**：支持收入/支出两级分类管理与分栏选择、常用/固定分类四列快捷入口及分类使用次数记忆。
- **记一笔与双向关联分配**：支持支出、收入、转账、返还（退款、商品返利、报销到账、AA 回款）及余额调整；支持一笔支出并发标记待报销/待 AA，以及返还与原消费的一对多/多对多关联分配、部分结算、收支地点与交易渠道标签。
- **本地自动记账与记忆学习**：支持微信、支付宝、美团、淘宝、抖音、拼多多六平台受限无障碍本地识别，支持商户/关键词分类与账户本地记忆学习、优惠金额采集、悬浮窗快捷入账与小米超级岛 / Android 16 实时通知联动。
- **预算计划、日历与统计分析**：支持总额/分类预算与月度/自定义周期进度、账单日历与全局搜索筛选；统计页提供月度收支指标、分类支出占比环形图与明细及月度消费趋势。
- **数据主权与备份导出**：支持本地 ZIP/AES-256-GCM 加密备份与原子恢复（含打开应用每日自动备份轮换）、多 Sheet XLSX 导出与 Count/微信/支付宝表格导入，以及回收站软删除与安全恢复。

## 技术栈

- **语言与架构**：Kotlin 2.4.21、ViewModel + StateFlow、Repository
- **UI 与导航**：Jetpack Compose（BOM 2026.09.00）、Miuix `0.9.5-rc04`（OS4 Glass + Preference + Symbol Icons + `miuix-nav` 类型化路由与组件展开动效）
- **数据存储**：Room（Schema 1–10 及逐版本显式 SQL 迁移）、整数分精确金额（`ExactBalance` / `Money`）
- **构建配置**：minSdk 30 / targetSdk 36 / compileSdk 37.2、AGP 9.4.1、Gradle 9.7.1、JVM 21

## 目录结构

- [app/](app/)：Android 应用源码、资源、内置离线矢量图标包、Room Schema（1–10）及数据库显式迁移与预置库
- [gradle/](gradle/)、[build.gradle.kts](build.gradle.kts)、[settings.gradle.kts](settings.gradle.kts)、[gradle.properties](gradle.properties)、[gradlew](gradlew)：Gradle 构建配置与 Wrapper
- [tools/](tools/)：`create_seed.py`（SQL/预置库校验与生成）及 `build_icon_pack.py`（离线矢量图标包构建脚本）

## 快速构建

在本地配置 JDK 21、Android SDK（`local.properties` 中设置 `sdk.dir`）后执行：

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
python tools/create_seed.py --check
```
