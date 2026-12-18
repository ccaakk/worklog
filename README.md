# 记工（worklog-agent）

把随口说的工作原话记下来，交给 Claude Code 整理成「事项 + 进展建议」，你确认后才入账；周报、月报和进度由程序按已确认的记录算出来。

- **后端**：Java 21 + Spring Boot 3.5 + Maven Wrapper，本机 REST API，只监听 `127.0.0.1:8787`；发布构建（`-Pdist`）会把编译好的前端一起打进 jar
- **数据库**：内嵌 SQLite 单文件库（`sqlite-jdbc`，默认 `data/worklog.db`，首次启动自动建库建表，无需安装任何数据库服务）
- **前端**：独立的 React 19 + Vite 8 + TypeScript 项目（`frontend/`）；开发时前后端分离，安装版由 jar 在同源根路径托管
- **整理 agent**：Claude Code 的 `worklog` skill + 命令行，只调用受 token 保护的 `/api/agent/**`，不直接改库、不直接改事项
- **分发**：`scripts/build-installer.mjs` 用 Inno Setup 6 打成 `release/Worklog-Setup-1.0.0.exe`，内置精简 JRE、便携 Node 和 skill，安装时可选目录，接收者无需安装任何数据库

网站和 Java 服务都**不调用任何模型**。聊天里出的只是建议；确认后服务端才追加事件，事项当前状态由历史事件还原。

## 目录

```text
worklog-agent/
  backend/                         Spring Boot 服务
    src/main/java/com/worklog/     config / domain / web
    src/test/java/com/worklog/     JUnit 5 + MockMvc 测试
    src/main/resources/application.yml
    data/agent-token               代理接口 Bearer token（首次启动生成，勿外传）
    data/worklog.db                内嵌 SQLite 数据库（首次启动自动创建）
    data/backups/                  备份/导出临时目录
    data/legacy/worklog.db         原型阶段的 SQLite 留档（只读）
    reports/                       定稿报告 Markdown
    run.cmd / run.sh               启动脚本（自动寻找 JDK 21）
  frontend/                        React 前端
    src/ · index.html · vite.config.ts
  .claude/skills/worklog/          skill 源文件（SKILL.md + scripts/worklog.mjs + references/）
    scripts/lib/                   envfile / config / service（CLI 服务管理与配置）
    references/entity-resolution.md  事项指认规则（按 search 的 verdict 分支）
  scripts/
    install-worklog-skill.mjs      安装用户级 skill、包装脚本并写 CLI 配置（仓库模式 / 安装器模式）
    build-installer.mjs            构建 Windows 安装包（前端 + jar + jlink + Node + Inno Setup）
  packaging/                       安装包材料（Inno 脚本、中文 isl、launcher、批处理、说明、许可）
  tests/cli/                       CLI / 服务管理 / 安装注册的 node:test 测试
  release/                         安装包构建产物（已 gitignore）
```

## 启动

前置：JDK 21、Node.js 20+（需含 `fetch`）。数据库已内嵌（SQLite 单文件，首次启动自动创建 `data/worklog.db`），无需安装。

1. **启动后端**（任选其一，都要在 `backend/` 目录下运行，默认数据目录和报告目录是相对路径）：

   ```bash
   # Git Bash
   cd backend
   ./run.sh
   ```

   ```bat
   :: Windows cmd
   backend\run.cmd
   ```

   也可以手工启动：

   ```bash
   cd backend
   JAVA_HOME=/c/Users/admin/.jdks/ms-21.0.12.1 ./mvnw spring-boot:run
   # 或者已打包时
   JAVA_HOME=/c/Users/admin/.jdks/ms-21.0.12.1 ./mvnw -DskipTests package
   "/c/Users/admin/.jdks/ms-21.0.12.1/bin/java" -jar target/worklog-backend-1.0.0.jar
   ```

   启动后访问 `http://127.0.0.1:8787/api/status` 应返回 JSON；首次启动会自动创建 `backend/data/worklog.db`（库表）和 `backend/data/agent-token`。`run.cmd` / `run.sh` 会优先使用本机已有的 `%USERPROFILE%\.jdks\ms-21.0.12.1`（存在时，即使系统 `JAVA_HOME` 指向 Java 8）；不同机器请把 `JAVA_HOME` 设为 JDK 21 目录，或给 `run.cmd` 设置 `WORKLOG_JAVA_HOME`。

2. **启动前端**：

   ```bash
   cd frontend
   npm install
   npm run dev
   ```

   打开 `http://127.0.0.1:5173`。Vite 的开发服务器（以及 `npm run preview`）会把 `/api` 代理到 `http://127.0.0.1:8787`；默认后端构建不托管静态文件、不开放 CORS。要换后端地址可设 `WORKLOG_API_URL` 后再启动前端。

   也可以让后端单服务托管同源页面（与安装包内相同，仅 `-Pdist` 构建会复制 `frontend/dist` 到 jar 的静态资源目录）：

   ```bash
   cd frontend && npm ci && npm run build && cd ../backend
   JAVA_HOME=/c/Users/admin/.jdks/ms-21.0.12.1 ./mvnw -q -DskipTests clean package -Pdist
   JAVA_HOME=/c/Users/admin/.jdks/ms-21.0.12.1 ./mvnw -q -DskipTests package   # 之后改回默认构建
   "/c/Users/admin/.jdks/ms-21.0.12.1/bin/java" -jar target/worklog-backend-1.0.0.jar
   ```

   访问 `http://127.0.0.1:8787`。注意 `clean` 会清掉 `target/classes/static`；要回到前后端分离开发，重新执行一次不带 `-Pdist` 的 `package` 或 `spring-boot:run` 即可。

   前端构建与本地预览：

   ```bash
   cd frontend
   npm run build      # tsc --noEmit && vite build，产物在 frontend/dist
   npm run preview    # 127.0.0.1:5173，同样代理 /api
   ```

## 安装并使用 Claude Code skill

仓库开发模式（服务由你手动启动，CLI 不会自动拉起）：

```bash
node scripts/install-worklog-skill.mjs
```

脚本会：

- 把 `.claude/skills/worklog/`（含 `scripts/lib/`）复制到用户级目录 `~/.claude/skills/worklog/`（Windows：`C:\Users\<你>\.claude\skills\worklog\`），任意项目里都能用 `/worklog`；
- 生成 Git Bash 包装脚本 `~/.claude/skills/worklog/scripts/worklog`（仓库模式内容为 `exec node ...`，使用 PATH 里的 Node）；
- 写入 `~/.worklog/config.json`，指向 `http://127.0.0.1:8787` 和本项目的 `backend/data/agent-token`（绝对路径），并移除 `service` 字段（开发模式不托管服务）。

项目移动目录后重新运行一次安装脚本即可。可选参数：`--url`、`--token-file`、`--dest`、`--config`。

安装版模式下（由安装包自动调用，也可手工重装修复）：

```bash
node scripts/install-worklog-skill.mjs --install-dir "D:\Apps\worklog" [--data-root "$HOME/.worklog"]
```

- 从 `<install_dir>\skill\worklog` 复制 skill，包装脚本写死 `<install_dir>\runtime\node\node.exe` 的绝对路径；
- 首次从 `<install_dir>\config\worklog.env.example` 复制为 `<data_root>\worklog.env`（已有则保留），创建 `data\`、`reports\`；
- 写入 `service.install_dir`、`service.data_root`、`token_file` 和与 `WORKLOG_PORT` 一致的 `base_url`；保留 `config.json` 里的其他字段。

无论哪种模式，`/worklog` 流程开始时都会先执行 `service ensure`：安装版会按需启动随包内置的 Java 服务（已在运行则不重复启动），仓库模式返回 `unmanaged`，需要手动运行 `backend/run.cmd` 或 `backend/run.sh`。

然后在 Claude Code 里直接说，或输入斜杠命令：

```text
/worklog 整理收件箱
/worklog 今天把支付回调的签名校验补完了，进度 60%，还剩退款通知要接
/worklog 本周做了什么
/worklog 把这两条合并
/worklog 定稿本周周报
```

工作方式：

1. **网页「记一笔」**只保存原话进收件箱，不整理、不调用模型；待整理数量显示在侧栏和记录列表。
2. **CC 出建议**：保存原话 → 搜已有事项 → 提交待确认建议（`proposed_by=claude-code`）。建议不写事项。
3. **确认才入账**：CC 在对话里展示「动哪件事、改前改后、日期、逐字依据、是否估算」，等用户下一条明确回复后才调用确认。也可以回到网页在建议卡上逐项确认/修改/丢弃；网页确认记为 `confirmed_via=web`，CC 里确认记为 `claude-code`。同一条建议只能处理一次。
4. **规则**：用户明确说的百分比才标 `stated`；CC 估计的进度必须标「估算」，确认后仍是 `confirmed_estimate`；100% 不等于完成；没提进度就留空；未来计划请到网页「事项」页手工新建为「计划中」。
5. **报告**：`/worklog 本周做了什么` 和网页「报告」页都读取服务端按确认事件还原的预览。定稿后冻结为版本（v1、v2…）并写入 `backend/reports/` Markdown；之后再补记只会生成修订版，不改旧版。
6. **定时提醒**：网页「提醒」页或 Claude Code 里说“明天下午 3 点提醒我给王工回电话”都能新建提醒（支持不重复 / 每天 / 每周某天 / 每月某号）。到点时本机服务在桌面右下角弹系统通知（网页没开也会提醒）；网页开着时右下角还会出现提醒卡片，可以“知道了 / 10 分钟后 / 1 小时后 / 停止重复”。服务没运行期间错过的提醒，下次启动只补响一次。

CLI 也可单独调用。优先用安装时生成的包装脚本（Git Bash；仓库模式没有包装脚本时用 `node` 直接跑 `.mjs`）：

```bash
wl() { local b="$HOME/.claude/skills/worklog/scripts"; if [ -x "$b/worklog" ]; then "$b/worklog" "$@"; else node "$b/worklog.mjs" "$@"; fi; }
wl service ensure
wl status
wl inbox --limit 30
wl search --stdin <<'JSON'
{"q":"支付 回调","limit":12}
JSON
wl search-notes --stdin <<'JSON'
{"q":"支付回调","limit":20}
JSON
wl stale --days 14
wl stale --days 14 --as-of 2026-12-17
wl notes --start 2026-12-15 --end 2026-12-16
wl ignore-note <note-id>
wl save-note --stdin <<'JSON'
{"text":"今天把支付回调的签名校验补完了，进度 60%"}
JSON
wl submit-proposal <note-id> --stdin <<'JSON'
{"summary":"...","changes":[{"kind":"create","target_item_id":null,"occurred_on":"2026-12-17","title":"...","category":"后端","status":"in_progress","progress":60,"progress_basis":"stated","summary":"...","evidence":"进度 60%"}]}
JSON
wl confirm <proposal-id> --all
wl report-preview --preset this_week
wl items --as-of 2026-12-21
wl report-skills
wl import-report-skill weekly --file draft-report-skill.md
wl remind --stdin <<'JSON'
{"text":"给王工回电话","remind_at":"2026-12-19T15:00:00+08:00"}
JSON
wl reminders
wl done-reminder <reminder-id>
wl cancel-reminder <reminder-id>
```

中文一律用 UTF-8 的标准输入（heredoc）或 `--file` 传入，避免 Windows 命令行代码页问题。完整命令：`wl help`。

`service` 子命令：

- `service ensure [--wait 45000]`：先探测 `GET <base_url>/api/status`（要求 `app === "worklog-agent"`）；只有连接被拒绝（`ECONNREFUSED`）才用内置 JRE 拉起托管服务并轮询到就绪；返回 `already_running | started | unmanaged | failed`，失败带 `hint`、`log_tail`。200 但无标记、超时、端口被占都不会启动第二个进程。启动期间用 `<data_dir>/worklog.start.lock` 串行化并发 `ensure`；若 pid 文件指向存活的 `worklog.jar` 进程（仍在启动中），只等它就绪，不再删除 pid 文件或拉起第二个 JVM。
- `service status`：`running | stopped | degraded | port_conflict | stale_service`。
- `service stop`：按 `<data_root>/data/worklog.pid` 找到进程，用 PowerShell `Get-CimInstance Win32_Process` 确认命令行含 `worklog.jar` 后才终止并清理 pid 文件；pid 文件缺失或过期时，按命令行匹配本安装目录的 `worklog.jar` 兜底查找并停止仍在运行的实例。
- 托管模式下普通命令若首次请求立即 `ECONNREFUSED`，会自动 `ensure`、重读 token 并重试一次；超时等不确定错误不自动重试（避免 `confirm`/`submit-proposal` 等重复入账）。

## Windows 安装包（分发给他人）

构建机要求：Node.js 20+（x64）、JDK 21（`WORKLOG_JDK_HOME`、`JAVA_HOME` 或 `%USERPROFILE%\.jdks\ms-21.0.12.1`）、Inno Setup 6（`WORKLOG_ISCC`、PATH 或默认安装目录；本机未装时可用 `winget install --id JRSoftware.InnoSetup -e` 或官方安装包）。接收者不需要 Java、Node、Maven 或任何数据库。

```bash
node scripts/build-installer.mjs
```

脚本依次：`frontend` 里 `npm ci` + `npm run build`；用 JDK 21 执行 `backend\mvnw -q clean package -Pdist`（测试也会跑，`worklog.jar` 内嵌 `static/` 前端）；复制 jar 到全新的 `release/app`；用 `jlink` 生成 `runtime/jre`；复制当前 `node.exe`（可用 `WORKLOG_NODE_EXE` 指定）；按白名单复制 `skill/worklog`、`tools/launcher.mjs`、`tools/install-skill.mjs`、`config/worklog.env.example`、批处理启动器、`licenses/` 和 `README.md`；扫描 `release/app`（禁止 `agent-token`、日志、pid、`.db`、开发 token、`node_modules`、旧数据、源码和多余顶层条目）；最后用 `ISCC.exe` 编译出 `release/Worklog-Setup-1.0.0.exe`。

安装包内容与安装行为：

- 每用户安装（`PrivilegesRequired=lowest`，无需管理员），向导里可选目录（默认 `%LOCALAPPDATA%\Programs\worklog`），支持空格和中文路径；脚本与中文语言文件在 `packaging/installer/`。
- 安装时把 `<install_dir>`、`<data_root>` 写入 `~/.worklog/config.json` 的 `service` 字段，生成 `~/.claude/skills/worklog/scripts/worklog` 包装脚本（固定使用内置 `node.exe`）。**jar 位置由安装器记录，不靠猜。**
- 快捷方式：开始菜单“记工”“配置记工端口”“停止记工”“修复 Claude Code 集成”，可选桌面“记工”。
- 用户数据默认在 `%USERPROFILE%\.worklog\`：`config.json`、`worklog.env`、`data\worklog.db`（内嵌 SQLite 数据库）、`data\agent-token`、`data\worklog.log`、`data\worklog-boot.log`、`data\worklog.pid`、`data\backups\`、`reports\`。程序目录与数据目录分离。
- 再次运行安装包（同目录）升级：`PrepareToInstall` 先用旧目录的 `launcher.mjs stop --no-pause` 停服务（安装器隐藏运行时也带控制台，不能让 launcher 等回车），Inno 覆盖文件后重新注册；不覆盖 `worklog.env`，不删除数据。卸载前 `launcher.mjs uninstall` 会停服务、只移除本安装目录注册的 skill 与 `config.json` 中的记工字段（没有其他字段则删除文件），保留 `worklog.env`、`data\`、`reports\`；安装程序自己记录的文件会删除，可能留下几个空目录，可手工删除。移动安装目录后，到新目录运行 `修复ClaudeCode集成.cmd`（开始菜单快捷方式仍指向旧目录）或重新运行安装包重新指向；包装脚本找不到内置 `node.exe` 时会尝试系统 `node` 让 CLI 报 `stale_service`，没有系统 `node` 时直接提示到新目录运行修复脚本。
- `packaging/tools/launcher.mjs` 命令：`install | start | stop | configure | repair | uninstall`。`configure` 交互修改记工网页端口；先停服务，原子写 `worklog.env`（并清掉旧安装遗留的 `WORKLOG_DB_*`/`WORKLOG_MYSQLDUMP` 键），端口变化时同步 `base_url`，再按新配置 `ensure` 并给出失败原因。批处理文件保持 ASCII + CRLF，所有中文提示在 Node 里输出。
- 分发边界：jar 是编译产物，前端是构建产物，skill/CLI 是可读文本（Claude Code 必须能读）；不包含开发源码仓库、测试、开发数据或开发 token。安装包未签名，首次运行可能触发 SmartScreen“未知发布者”，需在说明里告知用户。
- 计入了安装包的许可说明：`packaging/licenses/`（Node、React 许可全文与第三方组件清单；JDK 完整 legal 随 jlink 运行时位于 `runtime/jre/legal/`）。

安装包面向接收者的使用说明在 `packaging/README.md`（会复制到安装目录作为 `README.md`）。

## 接口与信任边界

- **浏览器接口 `/api/...`**：保存原话；原话全文检索 `GET /api/notes/search?q=`；忽略/恢复收件箱原话 `POST /api/notes/{id}/ignore|unignore`；建议的确认/丢弃；事项手动新建、补记、重开、合并预览/合并；搁置清单 `GET /api/stale?days=14`（只读聚合）；报告预览/定稿/下载；报告 skill 列表与导入 `GET /api/report-skills`、`POST /api/report-skills/{daily|weekly|monthly}`；提醒列表/待弹卡片 `GET /api/reminders?all=1`、`GET /api/reminders/due`，新建 `POST /api/reminders`，处理 `POST /api/reminders/{id}/ack|snooze|done|cancel`；数据库备份与 JSON 导出。**没有**「让服务端自己整理」的接口，也没有重试整理接口。
- **代理接口 `/api/agent/...`**：保存原话（支持 `client_request_id` 幂等）、列收件箱/待确认、按日期列原话 `GET /api/agent/notes?start=&end=`（`captured_on` 左闭右开、跨度 ≤62 天、默认排除已忽略，支持 `after_id` 游标与 `include_ignored`）、搜候选、看时间线、原话全文检索 `GET /api/agent/notes/search?q=`、忽略/恢复原话 `POST /api/agent/notes/{id}/ignore|unignore`、搁置清单 `GET /api/agent/stale?days=14`（可选 `as_of=YYYY-MM-DD` 按历史回放算闲置）、全部事项状态快照 `GET /api/agent/items?as_of=YYYY-MM-DD`（只读；按账本重放到该日期之前（不含）的状态，不传为当前，含 `first_seen_on`/`done_on`，供周报 skill 列未完成/计划中事项）、报告 skill 列表与导入 `GET /api/agent/report-skills`、`POST /api/agent/report-skills/{daily|weekly|monthly}`、提醒 `GET/POST /api/agent/reminders` 与 `/api/agent/reminders/{id}/ack|snooze|done|cancel`、提交/确认/丢弃建议、合并预览/合并、报告预览/定稿。全部要 `Authorization: Bearer <token>`（token 来自 `backend/data/agent-token`；安装版在 `<data_root>/data/agent-token`；常量时间比较）。**不提供直接改事项字段、改状态或删事项的代理入口。**
- **定时提醒**：提醒单独存在 `reminders` 表，新建/处理提醒不写原话、不动事项账本（`source` 只记录来自 `web` 还是 `agent` 用于页面标签）。`remind_at` 是下一次触发的 UTC 时间；`time_of_day` 是创建时按配置时区取的本地 `HH:mm`，重复规则（每天 / 每周某天 1=周一…7=周日 / 每月某号，超出当月天数按月末）按它计算下一次；一次性提醒时间已过去会被拒绝，重复提醒的请求时间已过去会自动顺延到下一次。后端每 5 秒轮询到期提醒，标记 `fired_for_at` 后用 `java.awt.SystemTray` 托盘气泡弹系统通知（启动时在 `WorklogApplication.main` 里设置 `java.awt.headless=false`，无托盘/无桌面会话时自动跳过，不影响服务）；网页每 5 秒轮询 `GET /api/reminders/due` 在右下角显示持久卡片，服务停机期间错过的重复提醒只响一次并跳到未来的下一次。`snooze` 只写 `snooze_until`、不改 `remind_at`，所以“稍后提醒”不会打乱重复计划。`GET /api/status` 额外返回 `now`（本地时间带偏移 ISO，供 CC 推算提醒时间）。
- **报告 skill 导入**：日报 / 周报 / 月报各对应一个固定名称的 Claude Code skill——`worklog-daily-report`、`worklog-weekly-report`、`worklog-monthly-report`，写入 `<skills-dir>/<固定名>/SKILL.md`（默认 `~/.claude/skills`，可用 `WORKLOG_SKILLS_DIR` 改）。导入内容必须有 `---` 包起来的 frontmatter 和非空 `description`（≤ 64KB）；服务端会把 `name:` 统一成固定名并覆盖同一个 `SKILL.md`（只覆盖这个文件，不删目录里的其他文件），所以同一类重复导入不会生成新 skill。未导入时接口返回每类的默认骨架 `default_content`。网页「报告」页底部可直接编辑/上传 md 导入，Claude Code 里则由 `/worklog` 设计好 md 后调用 `wl import-report-skill` 保存。
- **本机访问限制**：服务只绑定 `127.0.0.1`；`HostHeaderFilter` 只接受 `127.0.0.1`、`localhost`、`[::1]`（不限端口，兼容 Vite 代理），其余 Host 一律 403，防止 DNS rebinding。`GET /api/status` 返回 `"app":"worklog-agent"`，供 CLI 确认端口上跑的是本服务而不是别的程序。
- 报告指纹兼容旧版 Node 实现：相同已经确认的事实、周期和时区算出相同指纹；旧的已定稿报告不会被误判为过期。报告预览的 `completed/active` 项在原有字段之外附带 `detail / first_seen_on / done_on / last_active_on`，`preview.categories` 提供按分类的同口径 `metrics`（这些增量字段不参与指纹）；旧定稿 payload 缺少这些字段时仍可正常反序列化。

## 数据、备份与恢复

- **SQLite 单文件库**：默认 `data/worklog.db`（开发模式 `backend/data/worklog.db`，安装版 `%USERPROFILE%\.worklog\data\worklog.db`），WAL 模式 + `foreign_keys=on` + 10s `busy_timeout`。表：`notes / proposals / proposal_changes / items / item_events / item_aliases / item_names / reports / reminders`。`notes` 有可空的 `ignored_at`（收件箱「忽略」后不再出现在待整理里，原话保留）；`notes_fts` 是 `notes.raw_text` 的 FTS5 外部内容虚表（trigram 分词，触发器与 `notes` 同步，启动时 `rebuild` 一次），不参与 JSON 导出。`reminders` 存提醒的文本、下次触发 `remind_at`（UTC）、重复规则（`repeat_kind` / `repeat_weekday` / `repeat_day` / 本地 `time_of_day`）、状态（`pending / done / cancelled`）、已弹出的是哪一次（`fired_for_at`）、是否待确认（`acknowledged_at`）和稍后提醒时间（`snooze_until`）；两种备份都包含它。事件表 `item_events` 只追加；事项表和报告投影由事件重放/生成。建表与增量升级在 `DatabaseSchema` 启动时幂等执行（旧库启动时会自动补建 `reminders` 表）。
- **网页侧栏下载**：
  - 「数据库备份」→ `GET /api/backup/database`，服务端用 `VACUUM INTO` 生成一致性快照，下载 `worklog-<时间>.sqlite`；
  - 「导出全部 JSON」→ `GET /api/backup/json`，按表导出可读 JSON。
- **恢复**：先停止服务，把备份文件覆盖回 `worklog.db`（同时删除同目录的 `worklog.db-wal`、`worklog.db-shm`），再重新启动。
- **报告文件**：开发模式在 `backend/reports/<weekly|monthly>/<期间>.md`；安装版在 `%USERPROFILE%\.worklog\reports\<weekly|monthly>\<期间>.md`。修订版带 `-v2` 等后缀，数据库同时存相对路径、内容、指纹和 Markdown。
- **报告 skill 文件**：导入的日报/周报/月报 skill 写到 `~/.claude/skills/worklog-{daily,weekly,monthly}-report/SKILL.md`（可通过 `WORKLOG_SKILLS_DIR` 改），不属于记工数据目录，卸载记工时不会删除它们，可手工删除。
- **安装版数据目录**：`%USERPROFILE%\.worklog\` 下另有 `config.json`（CLI/launcher 指针）、`worklog.env`（端口与运行配置）、`data\worklog.log`、`data\worklog-boot.log`、`data\worklog.pid`、`data\backups\`。CLI 启动 Java 时会注入绝对路径 `WORKLOG_DATA_DIR`、`WORKLOG_REPORT_DIR`、`WORKLOG_BACKUP_DIR`，`WORKLOG_DB_PATH` 默认取 `${WORKLOG_DATA_DIR}/worklog.db`，因此不依赖工作目录。

## 测试

```bash
cd backend
JAVA_HOME=/c/Users/admin/.jdks/ms-21.0.12.1 ./mvnw test
```

测试使用独立的 SQLite 文件 `backend/target/test-data/worklog.db`（`backend/src/test/resources/application.yml`），不需要安装任何数据库；每个用例前清空表，不会动 `backend/data/worklog.db` 里的数据。测试配置里 `worklog.reminders.enabled: false` 关闭提醒调度线程和托盘通知，提醒触发用显式时刻直接调服务验证。共 108 个用例，覆盖：账本重放、合并、建议校验/部分确认/幂等、事项名称规范化/历史名称与指认 `verdict`、查询流程、原话全文检索（FTS 中文短语、短词 LIKE 回退、通配符转义、鉴权与 limit）、按日期列原话（左闭右开、时间正序、游标分页、默认排除已忽略、区间校验/游标校验/鉴权）、旧库升级（补 `ignored_at` 列并重建 FTS 索引及触发器同步、补建 `reminders` 表）、搁置清单（闲置天数/排序/非活动事件排除/状态排除、`as_of` 历史回放与校验）、事项快照（`as_of` 左闭右开、之后新建不出现、合并来源隐藏、未分类排最后、`first_seen_on`/`done_on`、日期校验与鉴权）、收件箱忽略与恢复（计数/冲突/鉴权）、报告 skill 导入（固定名称统一/覆盖更新/默认骨架/内容校验/鉴权）、定时提醒（输入校验与时区换算、一次性/每天/每周/每月触发与顺延、每月 31 日按月末截断、停机错过只响一次并跳到未来、稍后提醒不改重复计划且跨月不跳期、ack/done/cancel 状态与冲突、网页/代理接口与鉴权、`status.now`、备份导出包含 reminders）、时间线游标分页、报告的周期边界/完成定义/排除项/平均口径/合并去重/定稿与修订/指纹冲突、报告项的 `detail`/日期字段、分类汇总口径一致、旧 payload 兼容、token 鉴权、status 的 `app` 标记、Host 头过滤、代理无直接事项写入口、网页/CC 确认渠道、备份导出。

CLI、服务管理与安装注册测试（Node 20+，使用临时目录和假探针，不需要启动后端）：

```bash
node --test tests/cli/*.test.mjs
```

覆盖：env 文件解析/原子写入、配置解析、`probeHealth`、`service ensure` 状态机（已运行不重复启动、仅 `ECONNREFUSED` 启动、200 无标记/超时/端口冲突不启动、端口不一致、缺程序文件、提前退出、无 pid、超时）、`service stop` 的身份校验、skill 注册（仓库/安装器模式、中文与单引号路径的包装脚本、保留自定义 `base_url`/`data_root`/未知字段）、launcher 的 `install/repair/start/stop/configure/uninstall`。前端：`cd frontend && npm run build`。安装包本身按下面的“Windows 安装包”流程做静默安装冒烟。

## 配置项（环境变量）

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `WORKLOG_PORT` | `8787` | 后端端口（始终绑定 `127.0.0.1`） |
| `WORKLOG_TZ` | 系统时区 | 计算「今天」、周/月周期用的时区 |
| `WORKLOG_DATA_DIR` | `./data` | 相对后端工作目录 |
| `WORKLOG_DB_PATH` | `${WORKLOG_DATA_DIR}/worklog.db` | SQLite 数据库文件路径 |
| `WORKLOG_REPORT_DIR` | `./reports` | 定稿 Markdown 目录 |
| `WORKLOG_BACKUP_DIR` | `./data/backups` | 备份/导出临时目录 |
| `WORKLOG_TOKEN_FILE` | `backend/data/agent-token` | 代理 token 文件 |
| `WORKLOG_SKILLS_DIR` | `${user.home}/.claude/skills` | 报告 skill 的固定名目录写入位置（`worklog-daily-report` 等） |
| `WORKLOG_API_URL` | `http://127.0.0.1:8787` | 仅前端 Vite 代理读取 |

CLI 另外支持 `WORKLOG_CONFIG`（默认 `~/.worklog/config.json`）、`WORKLOG_AGENT_URL`、`WORKLOG_TOKEN_FILE`、`WORKLOG_TOKEN`。

托盘通知需要非 headless 的 AWT：Spring Boot 在读取 `application.yml` 之前就会把 `java.awt.headless` 置为 `true`，所以由 `WorklogApplication.main` 在启动前设置 `java.awt.headless=false`（`application.yml` 里的 `spring.main.headless: false` 仅作说明保留），轮询间隔在 `ReminderScheduler`（5 秒）；`worklog.reminders.enabled` 仅用于测试配置关闭调度器与托盘（默认开启，不需要手工设置）。Windows 通知受系统“通知/专注助手”设置影响，标题可能显示为 Java 程序；通知发不出去时不影响提醒落库和网页卡片。

安装版把这些配置写在 `<data_root>\worklog.env`（`KEY=VALUE`，值取第一个 `=` 后的全部内容并 trim，不支持引号或变量展开）：`WORKLOG_PORT`、`WORKLOG_TZ`。`_run` 启动 Java 时会移除继承的 `WORKLOG_*`/`LOGGING_*` 环境变量，只用 env 文件、`install_dir`/`data_root` 推导出的绝对目录和 `LOGGING_FILE_NAME`，避免终端里的同名环境变量污染托管服务。`config.json` 的 `service.install_dir` / `service.data_root` 指向实际目录，`base_url` 的端口必须与 `WORKLOG_PORT` 一致，否则 `ensure` 直接报 `port_mismatch` 并提示修复/重新配置。

## 统计口径（摘要）

- 事项按事情发生日期 `occurred_on` 归入周期；周按周一至周日、半开区间 `[开始, 结束)`，月按自然月；后来补记到期内日期仍进入该周期。
- 完成 = 周期结束时状态为 `done`，且最近一次进入 `done` 在本期内；周期结束后重开不影响已过去的周期；进度 100% 不等于完成。
- 完成率 = 本期完成事项数 ÷（本期完成事项数 + 期末仍为推进中/受阻且本期有实质活动的事项数）；分母为 0 记为「不适用」。
- 排除项：计划中、本期放弃、期末推进中/受阻但本期只有改名/改分类/合并等非活动记录。合并会合并历史，不重复计数。
- 平均进度分开给：只看 `stated` 明确值的平均，以及把已确认估算也计入的平均，并给出有进度值/明确/估算的条数。
- 完整口径文案随每次预览和报告一起返回（`rule_notes`）。
