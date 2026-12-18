# 记工（Worklog）使用说明

记工把你随口记下的工作原话整理成可核对的事项和进度，并按固定口径生成本周/本月做了什么、完成率和平均进度。Claude Code 负责理解你的话并给出“待确认建议”，你在 Claude Code 里或网页上确认后才真正入账。

## 安装前准备

- Windows 10/11 x64。
- 不需要安装任何数据库：数据保存在本机数据文件里（首次启动自动创建）。
- 不需要安装 Java 或 Node.js：安装包里已带精简运行时。
- 需要使用 Claude Code（并已安装 Claude Code CLI）来用 `/worklog`；只用网页也可以手工记录和确认。

## 安装

1. 双击 `Worklog-Setup-<版本>.exe`。
2. 在向导里选择安装目录（默认是当前用户的 `%LOCALAPPDATA%\Programs\worklog`，不需要管理员权限）。目录可以包含空格和中文。
3. 按向导完成安装。安装程序会：
   - 把程序文件复制到你选的目录；
   - 把 Claude Code skill 安装到 `~/.claude/skills/worklog`，并把启动脚本里的路径写死为你的安装目录；
   - 生成用户数据目录 `%USERPROFILE%\.worklog\`（与程序目录分开，升级/卸载不会丢数据）；
   - 创建开始菜单快捷方式：“记工”“停止记工”“配置记工端口”“修复 Claude Code 集成”，以及可选的桌面“记工”。
4. 如果 Windows 提示“无法验证发布者”（本安装包未做商业代码签名），选择“更多信息 → 仍要运行”。

安装完成后，**重新打开一个 Claude Code 会话**，在任意目录输入 `/worklog` 即可。

## 日常使用

- **开始菜单 → 记工**：启动本机服务并打开 `http://127.0.0.1:8787` 网页。
- **Claude Code 里输入 `/worklog`**：例如 `/worklog 今天把登录接口联调做完了 70%，明天补用例`、`/worklog 整理收件箱`、`/worklog 这周做了什么`、`/worklog 明天下午 3 点提醒我给王工回电话`。如果服务没在运行，skill 会自动启动它，不需要另开窗口。
- **定时提醒**：到点时后台服务会在桌面右下角弹系统通知（网页没开也会提醒，前提是服务在运行）；网页开着时右下角还会出现提醒卡片，可以点“知道了 / 10 分钟后 / 1 小时后 / 停止重复”。网页的“提醒”页可以新增、完成或删除提醒，也支持每天 / 每周某天 / 每月某号重复。
- 记工的规则：原话先保存；所有改动先出“待确认建议”；通常**下一条回复**里明确说“确认/按这个记”才会入账；用户明确说的百分比记为明确进度，Claude Code 估算的进度会标“估算”并需要你确认；100% 不等于完成。
- **停止记工**：关闭后台 Java 服务。下次用“记工”或 `/worklog` 时会自动再启动。
- **配置记工端口**：交互修改记工网页端口；保存前会先停服务，保存后自动按新配置启动并验证。
- **修复 Claude Code 集成**：重新安装/刷新 `~/.claude/skills/worklog`、启动脚本和 `~/.worklog/config.json` 里的路径指针。移动了安装目录、或 Claude Code 找不到 `/worklog` 时使用；如果已经移动过目录，开始菜单快捷方式还指向旧位置，请到新的安装目录双击 `修复ClaudeCode集成.cmd`。

## 数据放在哪里

用户数据在 `%USERPROFILE%\.worklog\`：

- `config.json`：Claude Code skill 用的地址、token 路径和安装目录指针；
- `worklog.env`：端口与运行配置（首次安装从模板复制，升级不会覆盖）；
- `data/worklog.db`：全部业务数据（内嵌 SQLite 单文件数据库，另有同名的 `-wal`/`-shm` 临时文件）；
- `data/agent-token`：本机代理接口令牌，首次启动服务时自动生成，请勿分享；
- `data/worklog.log`、`data/worklog-boot.log`：运行日志；
- `data/worklog.pid`：后台服务进程号；
- `data/backups/`：备份/导出临时目录；
- `reports/`：已定稿的周报/月报 Markdown。

**备份与恢复**：网页右上角可下载“数据库备份”（`.sqlite` 单文件快照）或 JSON 导出；恢复时先“停止记工”，把备份文件覆盖回 `data/worklog.db`（同时删除 `worklog.db-wal`、`worklog.db-shm`），再重新启动即可。

服务只监听 `127.0.0.1`，不接受其他机器连接；代理接口需要 `data/agent-token` 才能访问。

## 升级、卸载与移动

- **升级**：关闭正在使用的网页/CLI，运行新版安装包并选同一个安装目录（或按向导默认）。安装程序会先停掉旧服务再覆盖程序文件；`worklog.env`、`data/`、`reports/` 均保留。升级后重新打开 Claude Code 会话。
- **卸载**：Windows“设置 → 应用”里卸载“记工”。会停止服务、移除程序目录、移除 Claude Code skill 和 `config.json` 中的记工配置；**保留** `%USERPROFILE%\.worklog\worklog.env`、`data\` 和 `reports\`。确认不再需要时可手工删除整个 `%USERPROFILE%\.worklog\`。
- **移动安装目录**：不要直接剪切。先卸载（保留数据），再重新安装到新目录；或如果只是重命名了目录，到新目录双击 `修复ClaudeCode集成.cmd`（开始菜单快捷方式仍指向旧目录，移动后请用新目录里的脚本）。未修复前，Claude Code 会提示安装文件不完整或安装目录已变化；如果系统里没有 Node，包装脚本会直接提示到新目录运行修复脚本。

## 常见问题

| 现象 | 处理 |
| --- | --- |
| 提示无法打开或写入数据文件 | 检查 `%USERPROFILE%\.worklog\data\` 的写入权限和磁盘空间，确认 `worklog.db` 没有被其他程序占用。 |
| 提示端口被占用 / 不是记工服务 | 关闭占用端口的程序，或运行“配置记工端口”换一个“记工网页端口”。 |
| `/worklog` 没反应或提示找不到 skill | 运行“修复 Claude Code 集成”，然后重开 Claude Code 会话。 |
| 启动失败 | 窗口里会给出原因和日志尾部；完整日志在 `%USERPROFILE%\.worklog\data\worklog.log` 和 `worklog-boot.log`。 |
| 网页打不开 | 先点开始菜单“记工”，确认窗口提示已启动；再访问 `http://127.0.0.1:8787`。 |

## 给构建者

安装包由仓库里的 `node scripts/build-installer.mjs` 生成（需要 JDK 21 与 Inno Setup 6），产物为 `release/Worklog-Setup-<版本>.exe`。安装包内已带：
`worklog.jar`（内置编译后的前端）、`runtime/jre`、`runtime/node/node.exe`、`skill/worklog`、`tools/launcher.mjs`、`tools/install-skill.mjs`、`config/worklog.env.example`、中文批处理启动器、`licenses/` 和本说明。
