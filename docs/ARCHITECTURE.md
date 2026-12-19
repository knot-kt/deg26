# 26° · 廿六度 (`deg26`) 架构与部署说明

本文档说明 **26°（`deg26`）** 如何在 **[Knot](https://github.com/knot-kt/knot)** 全栈基础设施轮子之上组织客户端、服务端与隐形智能调度底座。

---

## 1. 分层架构总览

```text
┌────────────────────────────────────────────────────────────────────┐
│                       androidApp / deg26-shared                    │
│  Compose (Material 3 Expressive) ← ViewModel (UDF) ← Repository   │
│         ▲                                              │           │
│   Navigation 3 / Adaptive              Offline-First SQLite + Ktor │
└────────────────────────────────────────────────────────┼───────────┘
                                           HTTP REST + WebSocket
┌────────────────────────────────────────────────────────▼───────────┐
│                            deg26-server                            │
│  Ktor Routing + WebSocket Hub + KnotAuthService (JdbcSessionStore) │
│  CampusStore (InMemory / JDBC H2 & PostgreSQL) + MediaStoragePort  │
│  knot-substrate-koog Outbox Worker (PII Scrub → Koog / Fallback)   │
└────────────────────────────────────────────────────────────────────┘
```

### 客户端职责（`deg26-shared` + `androidApp`）
- **Single-Activity + Compose UI**：通过 `KnotTheme`、`KnotAdaptiveScaffold` 与 `KnotTopBar` 落地 Material 3 Expressive 与动态取色，完整处理 Android 16 Edge-to-Edge（`statusBarsPadding`、`navigationBarsPadding`、`imePadding`）与 `OnBackPressedCallback` 系统返回拦截。
- **Offline-First 单一可信数据源**：以 `androidx.sqlite:sqlite-bundled` 缓存动态、会话、消息、提醒、草稿与偏好设置；写操作先落本地并写入 Outbox（携带 `clientMutationId` 幂等键），联网时同步并由服务端增量校正。
- **硬件级会话存储**：Android 端使用 `KeystoreClientSessionVault`（Android Keystore AES-GCM）加密保存 Bearer Token。

### 服务端职责（`deg26-server`）
- **认证与持久会话**：复用 `KnotAuthService`，在配置 JDBC 数据库时自动启用 `JdbcSessionStore`，确保进程重启后已签发的 Bearer Token 与 WebSocket 重连保持有效。
- **双模存储与 SQL 迁移**：通过 `CampusSqlMigrations` 管理 V1–V4 增量表结构，兼容 PostgreSQL 与 H2（`MODE=PostgreSQL`）。
- **隐形智能调度底座**：发帖与举报在事务提交后进入 Outbox，由 `knot-substrate-koog` 异步调度：
  1. **动态主题/校区归一化**；
  2. **失物招领线索撮合**：自动匹配近期相关失物/拾物动态，并通过 WebSocket 推送单条 `SIGNAL_DISCOVERY` 深链提醒；
  3. **隐私防泄漏提醒 & 举报分流**：调用模型前强制执行 PII 脱敏，未配置 API Key 时无缝执行确定性规则兜底。

---

## 2. 服务端环境变量配置

| 环境变量 | 说明 | 默认值 |
| :--- | :--- | :--- |
| `DEG26_HOST` | 监听地址 | `0.0.0.0` |
| `DEG26_PORT` | 监听端口 | `8080` |
| `DEG26_DATABASE_URL` | JDBC 连接串（支持 PostgreSQL / H2 文件库；为空则使用内存模式） | 空（内存模式） |
| `DEG26_DATABASE_USER` | 数据库用户名 | `sa` |
| `DEG26_DATABASE_PASSWORD` | 数据库密码 | 空 |
| `DEG26_MEDIA_DIR` | 媒体文件本地落盘目录（为空则使用内存存储） | 空 |
| `DEG26_ADMIN_EMAIL` | 管理员直登邮箱（配合密码校验 `DIRECT_ACCOUNT` 登录） | 空 |
| `DEG26_ADMIN_PASSWORD` | 管理员直登密码（仅通过环境变量注入，不进入代码库） | 空 |
| `KNOT_DEEPSEEK_API_KEY` / `DEEPSEEK_API_KEY` | DeepSeek API Key（可选，不配置时自动降级为确定性兜底） | 空 |

---

## 3. 打包与自托管部署

```bash
# 打包服务端可执行分发目录
./gradlew :deg26-server:installDist

# 运行入口位于
deg26-server/build/install/deg26-server/bin/deg26-server
```

生产环境建议将 `deg26-server` 监听在 `127.0.0.1`，由 Caddy / Nginx 反向代理 HTTP 与 `/realtime` WebSocket 通道，并通过 `systemd` 与受保护的 `.env`（权限 `600`）管理环境变量与进程守护。
