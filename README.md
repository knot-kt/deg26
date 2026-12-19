# 26° · 廿六度 (`deg26`)

> 26°C 是最舒适、毫无压迫感的温度。  
> **26° · 廿六度** 是基于 **[Knot](https://github.com/knot-kt/knot)** 全栈基础设施框架构建的首个旗舰产品——一款面向在校大学生的**极简、低压力、半匿名校园社交 Android 应用**。

---

## 1. 产品定位与核心特性

- **半匿名安全边界**：手机号与邮箱仅用于账号鉴权与本地 Android Keystore（AES-GCM）会话加密，真实身份对社区内所有其他用户彻底隐藏；支持随时切换「匿名同学」发布动态与评论。
- **开箱即用的多模式认证**：
  - 内置体验账号一键直登（管理员与双端联调体验账号），支持免配置直连自建 Ktor 服务端，并在断网环境下支持本地 SQLite 种子数据离线体验；
  - 同时提供标准「手机/邮箱 + 验证码（`OTP_CODE`）」与「账号口令直登（`DIRECT_ACCOUNT`）」，可通过 `OtpVerifierPort` 零侵入对接外部短信或邮件服务。
- **Google 现代原生 Android 架构（Material 3 Expressive）**：
  - 单 Activity + Jetpack Compose + Material 3 Expressive + Material You 系统壁纸动态取色（正交浅色/深色模式）；
  - 基于 `NavigationSuiteScaffold` 与 Jetpack Navigation 3 实现手机单栏 / 平板双栏自适应布局，完整适配 Android 16 Edge-to-Edge（状态栏、手势条、软键盘 IME 与系统返回导航）；
  - 严格单向数据流（`Compose Screen` ← `Lifecycle ViewModel` ← `Offline-First Repository` ← `androidx.sqlite:sqlite-bundled + Ktor`）。
- **完整社交与安全闭环**：
  - **广场**：推荐 / 关注 / 最新三栏、6 类校园话题（失物、结构化闲置、求助、吐槽、活动、学习）、游标分页、搜索、本地草稿箱、举报与拉黑过滤；
  - **消息与 20 人小群**：Ktor WebSocket 实时单聊与小群、同意制私信请求匣（防骚扰）、服务端硬限 20 人邀请制小群、文本/图片/语音消息与幂等送达回执；
  - **提醒中心**：置顶校园公告、互动通知与后台线索匹配提醒，支持类型安全深链直达原帖或会话。
- **隐形智能基座（Invisible AI Substrate）**：
  - 前端零 AI 悬浮球、零对话弹窗侵入；
  - 服务端基于 `knot-substrate-koog` 事务型 Outbox 异步调度 **JetBrains Koog + DeepSeek API**（调用前强制执行 PII 隐私脱敏，未配置 API Key 时自动降级为确定性规则引擎），静默完成动态主题/校区归一化、失物招领线索撮合推送、发帖隐私防泄漏提示与举报分流。

---

## 2. 模块结构

```text
deg26/
├── deg26-contracts/   # 校园领域契约（动态、闲置、私信请求、20人小群、深链提醒）
├── deg26-shared/      # 跨平台客户端核心（Bundled SQLite 离线库 + Repository + ViewModel + M3 Expressive UI）
├── deg26-server/      # Ktor 服务端（H2/PostgreSQL 迁移 + 双模 Store + JdbcSessionStore + WebSocket + Koog 策略节点）
├── androidApp/        # Android 原生宿主壳（Edge-to-Edge、Keystore、系统返回拦截、相册/相机/录音适配、26° 动态主题图标）
├── docs/              # 架构与部署说明（ARCHITECTURE.md）
└── scripts/           # 本地服务端启动与真机性能采集脚本
```

当同级目录存在 `../knot` 时，`settings.gradle.kts` 自动通过 `includeBuild("../knot")` 联动 `Knot` 底层轮子模块（`knot-contracts`、`knot-auth`、`knot-sync-db`、`knot-realtime`、`knot-media`、`knot-substrate-koog`、`knot-design-m3`）。

---

## 3. 快速构建与运行

```bash
export JAVA_HOME="/opt/homebrew/opt/openjdk@21"
export ANDROID_HOME="$HOME/Library/Android/sdk"

# 1. 运行全量测试、Android Lint 并构建 Debug APK
./gradlew check :androidApp:assembleDebug

# 2. 启动本地 Ktor 服务端（可选配置 DEEPSEEK_API_KEY 开启在线模型推理）
./scripts/start-local-server.sh

# 3. 指向指定服务端地址构建 APK
./gradlew :androidApp:assembleDebug -Pdeg26BaseUrl=http://127.0.0.1:8080
```

详细架构设计、服务端环境变量与部署指南请参阅 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。
