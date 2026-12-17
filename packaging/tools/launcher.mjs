#!/usr/bin/env node
/**
 * Launcher for the installed Worklog app (lives at <install_dir>/tools/launcher.mjs).
 * Commands: install, start, stop, configure, repair, uninstall.
 * All Chinese UI text lives here (Node); the .cmd files are ASCII wrappers.
 */
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import {
  configFilePath,
  expandHome,
  loadConfig,
  saveConfig,
  toPosixPath,
} from '../skill/worklog/scripts/lib/config.mjs';
import {
  ENV_DEFAULTS,
  parseEnvFile,
  readEnvFile,
  writeEnvFileAtomic,
} from '../skill/worklog/scripts/lib/envfile.mjs';
import {
  deriveServicePaths,
  ensureService,
  stopService,
} from '../skill/worklog/scripts/lib/service.mjs';

const ownInstallDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

function out(line = '') {
  process.stdout.write(`${line}\n`);
}

function err(line) {
  process.stderr.write(`${line}\n`);
}

function messageOf(error) {
  return error instanceof Error ? error.message : String(error);
}

function samePath(a, b) {
  const left = path.resolve(a);
  const right = path.resolve(b);
  return process.platform === 'win32' ? left.toLowerCase() === right.toLowerCase() : left === right;
}

function skillDestPath() {
  return process.env.WORKLOG_SKILL_DEST
    ? path.resolve(expandHome(process.env.WORKLOG_SKILL_DEST))
    : path.join(os.homedir(), '.claude', 'skills', 'worklog');
}

function parseArgs(argv) {
  const positional = [];
  const flags = {};
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg.startsWith('--')) {
      const name = arg.slice(2);
      const next = argv[i + 1];
      if (next !== undefined && !next.startsWith('--')) {
        flags[name] = next;
        i += 1;
      } else {
        flags[name] = true;
      }
    } else {
      positional.push(arg);
    }
  }
  return { command: positional[0], positional, flags };
}

function baseUrlOf(config) {
  const value = typeof config.base_url === 'string' && config.base_url.trim() ? config.base_url.trim() : 'http://127.0.0.1:8787';
  return value.replace(/\/+$/, '');
}

function dataRootOf(config) {
  const raw = config?.service?.data_root;
  if (typeof raw === 'string' && raw.trim()) return path.resolve(expandHome(raw));
  return path.join(os.homedir(), '.worklog');
}

function registration() {
  const config = loadConfig();
  const raw = config.service;
  const dataRoot = dataRootOf(config);
  const baseUrl = baseUrlOf(config);
  if (!raw || typeof raw !== 'object' || typeof raw.install_dir !== 'string' || !raw.install_dir.trim()) {
    return { ok: false, code: 'unregistered', config, dataRoot, baseUrl };
  }
  const registeredDir = path.resolve(expandHome(raw.install_dir));
  if (!samePath(registeredDir, ownInstallDir)) {
    return { ok: false, code: 'moved', registeredDir, config, dataRoot, baseUrl };
  }
  return {
    ok: true,
    config,
    dataRoot,
    baseUrl,
    service: { installDir: ownInstallDir, dataRoot },
  };
}

function registrationProblem(reg) {
  if (reg.code === 'moved') {
    return (
      `配置记录的安装目录是：${reg.registeredDir}\n` +
      `但当前程序位于：${ownInstallDir}\n` +
      '请从开始菜单运行“修复 Claude Code 集成”，或运行当前目录下的“修复ClaudeCode集成.cmd”。'
    );
  }
  return '还没有完成安装注册。请重新运行安装包，或从开始菜单运行“修复 Claude Code 集成”。';
}

function runInstallScript(targetInstallDir, dataRoot) {
  const script = path.join(ownInstallDir, 'tools', 'install-skill.mjs');
  if (!fs.existsSync(script)) {
    err(`找不到安装脚本：${script}`);
    return 1;
  }
  const args = [script, '--install-dir', targetInstallDir];
  if (dataRoot) args.push('--data-root', dataRoot);
  if (process.env.WORKLOG_SKILL_DEST) args.push('--dest', process.env.WORKLOG_SKILL_DEST);
  if (process.env.WORKLOG_CONFIG) args.push('--config', process.env.WORKLOG_CONFIG);
  const result = spawnSync(process.execPath, args, { stdio: 'inherit', cwd: ownInstallDir });
  if (result.error) {
    err(`无法运行安装脚本：${result.error.message}`);
    return 1;
  }
  return result.status ?? 1;
}

function openBrowser(url) {
  if (process.env.WORKLOG_NO_BROWSER === '1') {
    out(`请在浏览器打开：${url}`);
    return;
  }
  if (process.platform !== 'win32') {
    out(`请在浏览器打开：${url}`);
    return;
  }
  try {
    const child = spawn('cmd', ['/c', 'start', '', url], { detached: true, stdio: 'ignore', windowsHide: true });
    child.on('error', () => out(`请在浏览器打开：${url}`));
    child.unref();
  } catch {
    out(`请在浏览器打开：${url}`);
  }
}

function printFailure(result) {
  err(result.hint || `操作失败（${result.code || result.state || 'unknown'}）。`);
  if (result.log_tail) err(`日志尾部：\n${result.log_tail}`);
}

async function commandInstall(flags) {
  const target =
    typeof flags['install-dir'] === 'string' && flags['install-dir'].trim()
      ? path.resolve(expandHome(flags['install-dir']))
      : ownInstallDir;
  const dataRoot =
    typeof flags['data-root'] === 'string' && flags['data-root'].trim()
      ? path.resolve(expandHome(flags['data-root']))
      : null;
  return runInstallScript(target, dataRoot);
}

async function commandRepair() {
  const config = loadConfig();
  const existingRoot =
    typeof config.service?.data_root === 'string' && config.service.data_root.trim()
      ? path.resolve(expandHome(config.service.data_root))
      : null;
  return runInstallScript(ownInstallDir, existingRoot);
}

async function commandStart(flags, positional) {
  const reg = registration();
  if (!reg.ok) {
    err(registrationProblem(reg));
    return 1;
  }
  let result;
  try {
    result = await ensureService({ baseUrl: reg.baseUrl, service: reg.service });
  } catch (error) {
    err(`检查本机服务时出错：${messageOf(error)}`);
    return 1;
  }
  if (result.state === 'failed') {
    printFailure(result);
    return 1;
  }
  out(`${result.state === 'started' ? '记工已启动' : '记工已经在运行'}：${result.url}`);
  if (flags['no-open'] || positional.includes('--no-open')) {
    out('（未自动打开浏览器）');
  } else {
    openBrowser(result.url);
  }
  return 0;
}

function pauseAllowed(flags) {
  // Inno Setup runs launchers hidden with a console attached, so stdin/stdout still look like a
  // TTY; the installer passes --no-pause so upgrades and uninstalls never wait for Enter.
  if (flags?.['no-pause'] || process.env.WORKLOG_NO_PAUSE === '1') return false;
  return Boolean(process.stdin.isTTY && process.stdout.isTTY);
}

async function pauseIfInteractive(flags) {
  if (!pauseAllowed(flags)) return;
  const pause = new Prompter();
  try {
    await pause.ask('按回车键关闭此窗口...');
  } finally {
    pause.close();
  }
}

async function commandStop(flags) {
  const config = loadConfig();
  const dataRoot = dataRootOf(config);
  let result;
  try {
    result = await stopService({ service: { installDir: ownInstallDir, dataRoot } });
  } catch (error) {
    err(`停止记工服务时出错：${messageOf(error)}`);
    return 1;
  }
  if (result.state === 'stopped') {
    out(`已停止记工服务（PID ${result.pid}）。`);
    await pauseIfInteractive(flags);
    return 0;
  }
  if (result.state === 'not_running') {
    out(result.detail || '记工服务没有在运行。');
    await pauseIfInteractive(flags);
    return 0;
  }
  printFailure(result);
  if (!flags?.['no-pause'] && process.env.WORKLOG_NO_PAUSE !== '1') await pauseIfInteractive(flags);
  return 1;
}

class Prompter {
  constructor() {
    this.interactive = Boolean(process.stdin.isTTY && process.stdout.isTTY);
    this.closed = false;
    this.rl = readline.createInterface({
      input: process.stdin,
      output: process.stdout,
      terminal: this.interactive,
    });
    this.lines = this.rl[Symbol.asyncIterator]();
    this.rl.on('SIGINT', () => {
      process.stdout.write('\n');
      this.rl.close();
      process.exit(130);
    });
  }

  async ask(prompt) {
    process.stdout.write(prompt);
    const { value, done } = await this.lines.next();
    if (done) {
      process.stdout.write('\n');
      throw new Error('输入已结束，已取消。');
    }
    return String(value ?? '').trim();
  }

  close() {
    if (!this.closed) {
      this.closed = true;
      this.rl.close();
    }
  }
}

function validatePort(value) {
  if (!/^\d{1,5}$/.test(value)) return '端口必须是 1-65535 的数字。';
  const port = Number(value);
  if (port < 1 || port > 65535) return '端口必须在 1-65535 之间。';
  return '';
}

function validateNonEmpty(label) {
  return (value) => (String(value || '').trim() ? '' : `${label}不能为空。`);
}

function validateDbName(value) {
  if (!String(value || '').trim()) return '数据库名不能为空。';
  if (!/^[A-Za-z0-9_]+$/.test(value)) return '数据库名只能包含字母、数字和下划线。';
  return '';
}

function isLoopbackHost(host) {
  const normalized = String(host || '').trim().toLowerCase();
  return normalized === '127.0.0.1' || normalized === 'localhost' || normalized === '::1' || normalized === '[::1]';
}

async function askValue(prompter, label, current, validate) {
  for (;;) {
    const hint = current === '' ? '' : ` [${current}]`;
    const raw = await prompter.ask(`${label}${hint}: `);
    const value = raw === '' ? current : raw;
    const problem = validate ? validate(value) : '';
    if (!problem) return value;
    out(`  ${problem}`);
  }
}

function findMysqldump(current) {
  if (current && current !== 'mysqldump') return current;
  const found = [];
  for (const base of ['C:\\Program Files\\MySQL', 'C:\\Program Files (x86)\\MySQL']) {
    try {
      for (const entry of fs.readdirSync(base, { withFileTypes: true })) {
        if (!entry.isDirectory() || !/^MySQL Server 8/i.test(entry.name)) continue;
        const candidate = path.join(base, entry.name, 'bin', 'mysqldump.exe');
        if (fs.existsSync(candidate)) found.push(candidate);
      }
    } catch {
      // Directory missing or not readable: keep looking elsewhere.
    }
  }
  found.sort().reverse();
  return found[0] || current || 'mysqldump';
}

function portOfUrl(url) {
  try {
    const parsed = new URL(url);
    if (parsed.port) return parsed.port;
    return parsed.protocol === 'https:' ? '443' : '80';
  } catch {
    return '';
  }
}

async function commandConfigure() {
  const reg = registration();
  if (!reg.ok) {
    err(registrationProblem(reg));
    return 1;
  }
  const { dataRoot, baseUrl } = reg;
  const paths = deriveServicePaths({ installDir: ownInstallDir, dataRoot });
  const exampleValues = readEnvFile(paths.envExample);
  let currentValues = readEnvFile(paths.envFile);
  if (Object.keys(currentValues).length === 0) {
    currentValues = { ...ENV_DEFAULTS, ...exampleValues };
  }

  const values = {
    port: String(currentValues.WORKLOG_PORT ?? ENV_DEFAULTS.WORKLOG_PORT).trim() || ENV_DEFAULTS.WORKLOG_PORT,
    dbHost: String(currentValues.WORKLOG_DB_HOST ?? ENV_DEFAULTS.WORKLOG_DB_HOST).trim() || ENV_DEFAULTS.WORKLOG_DB_HOST,
    dbPort: String(currentValues.WORKLOG_DB_PORT ?? ENV_DEFAULTS.WORKLOG_DB_PORT).trim() || ENV_DEFAULTS.WORKLOG_DB_PORT,
    dbName: String(currentValues.WORKLOG_DB_NAME ?? ENV_DEFAULTS.WORKLOG_DB_NAME).trim() || ENV_DEFAULTS.WORKLOG_DB_NAME,
    dbUser: String(currentValues.WORKLOG_DB_USER ?? ENV_DEFAULTS.WORKLOG_DB_USER).trim() || ENV_DEFAULTS.WORKLOG_DB_USER,
    dbPassword: String(currentValues.WORKLOG_DB_PASSWORD ?? ENV_DEFAULTS.WORKLOG_DB_PASSWORD),
    mysqldump: String(currentValues.WORKLOG_MYSQLDUMP ?? '').trim() || findMysqldump(''),
    timezone: String(currentValues.WORKLOG_TZ ?? ''),
  };
  const suggestedDump = findMysqldump(values.mysqldump);

  const interactive = Boolean(process.stdin.isTTY && process.stdout.isTTY);
  const prompter = new Prompter();
  try {
    out('配置记工数据库（直接回车保留方括号里的当前值）');
    out(`配置文件：${paths.envFile}`);
    out('提示：密码会以明文显示在屏幕上。');
    out('');

    values.dbHost = await askValue(prompter, 'MySQL 地址', values.dbHost, validateNonEmpty('MySQL 地址'));
    values.dbPort = await askValue(prompter, 'MySQL 端口', values.dbPort, validatePort);
    values.dbName = await askValue(prompter, '数据库名', values.dbName, validateDbName);
    values.dbUser = await askValue(prompter, 'MySQL 用户', values.dbUser, validateNonEmpty('MySQL 用户'));
    const passwordRaw = await prompter.ask(
      `MySQL 密码（回车保留当前值${values.dbPassword ? '' : '，当前为空'}；输入 - 设为空密码）: `,
    );
    if (passwordRaw === '-') values.dbPassword = '';
    else if (passwordRaw !== '') values.dbPassword = passwordRaw;
    values.mysqldump = await askValue(
      prompter,
      'mysqldump 路径（备份用）',
      suggestedDump,
      validateNonEmpty('mysqldump 路径'),
    );
    values.port = await askValue(prompter, '记工网页端口', values.port, (value) => {
      const problem = validatePort(value);
      if (problem) return problem;
      if (isLoopbackHost(values.dbHost) && value === values.dbPort) {
        return `记工网页端口不能和本机 MySQL 端口（${values.dbPort}）相同。`;
      }
      return '';
    });
  } catch (error) {
    err(messageOf(error));
    return 1;
  } finally {
    prompter.close();
  }

  let stopNote = '';
  try {
    const stopped = await stopService({ service: { installDir: ownInstallDir, dataRoot } });
    if (stopped.state === 'failed') {
      printFailure(stopped);
      err('配置未修改。');
      return 1;
    }
    if (stopped.state === 'stopped') stopNote = `已先停止正在运行的记工服务（PID ${stopped.pid}）。`;
  } catch (error) {
    err(`停止记工服务时出错，配置未修改：${messageOf(error)}`);
    return 1;
  }

  // Preserve unknown env keys and the existing timezone; overwrite only the prompted ones.
  const nextValues = {
    ...currentValues,
    WORKLOG_PORT: values.port,
    WORKLOG_DB_HOST: values.dbHost,
    WORKLOG_DB_PORT: values.dbPort,
    WORKLOG_DB_NAME: values.dbName,
    WORKLOG_DB_USER: values.dbUser,
    WORKLOG_DB_PASSWORD: values.dbPassword,
    WORKLOG_MYSQLDUMP: values.mysqldump,
    WORKLOG_TZ: values.timezone,
  };
  writeEnvFileAtomic(paths.envFile, nextValues);

  const newBaseUrl = portOfUrl(baseUrl) === values.port ? baseUrl : `http://127.0.0.1:${values.port}`;
  const config = loadConfig();
  config.base_url = newBaseUrl;
  config.token_file = toPosixPath(paths.tokenFile);
  config.service = {
    install_dir: toPosixPath(ownInstallDir),
    data_root: toPosixPath(dataRoot),
  };
  saveConfig(config);

  out('');
  if (stopNote) out(stopNote);
  out(`配置已保存：${paths.envFile}`);
  out(`  MySQL：${values.dbUser}@${values.dbHost}:${values.dbPort}/${values.dbName}`);
  out(`  记工地址：${newBaseUrl}`);
  out('');
  out('正在按新配置启动服务并检查连接...');
  let result;
  try {
    result = await ensureService({
      baseUrl: newBaseUrl,
      service: { installDir: ownInstallDir, dataRoot },
    });
  } catch (error) {
    err(`检查本机服务时出错：${messageOf(error)}`);
    return 1;
  }
  if (result.state === 'failed') {
    printFailure(result);
    err('配置已保存，但服务没有启动成功。修正上面的问题后可重新运行“配置记工数据库”。');
    return 1;
  }
  out(`服务已就绪：${result.url}`);
  out('完成。可在 Claude Code 中输入 /worklog，或打开“记工”使用网页。');

  if (interactive) {
    await pauseIfInteractive();
  }
  return 0;
}

async function commandUninstall() {
  const configFile = configFilePath();
  const original = loadConfig(configFile);
  const rawService = original.service;
  const dataRoot =
    rawService && typeof rawService.data_root === 'string' && rawService.data_root.trim()
      ? path.resolve(expandHome(rawService.data_root))
      : path.join(os.homedir(), '.worklog');
  const registeredDir =
    rawService && typeof rawService.install_dir === 'string' && rawService.install_dir.trim()
      ? path.resolve(expandHome(rawService.install_dir))
      : '';
  const registeredMatches = Boolean(registeredDir) && samePath(registeredDir, ownInstallDir);

  let stopLine = '记工服务没有在运行。';
  try {
    const stopped = await stopService({ service: { installDir: ownInstallDir, dataRoot } });
    if (stopped.state === 'stopped') stopLine = `已停止记工服务（PID ${stopped.pid}）。`;
    else if (stopped.state === 'failed') stopLine = `停止记工服务时遇到问题：${stopped.hint}`;
  } catch (error) {
    stopLine = `停止记工服务时出错：${messageOf(error)}`;
  }

  const skillDest = skillDestPath();
  let removedSkill = false;
  const wrapperFile = path.join(skillDest, 'scripts', 'worklog');
  let wrapperText = '';
  try {
    wrapperText = fs.readFileSync(wrapperFile, 'utf8');
  } catch {
    wrapperText = '';
  }
  const ownMarker = `# worklog-managed: ${toPosixPath(ownInstallDir)}`;
  const markerOwned =
    wrapperText.includes(ownMarker) ||
    (registeredMatches && wrapperText.includes('# worklog-managed:'));
  const partialOwned =
    wrapperText === '' && registeredMatches && fs.existsSync(path.join(skillDest, 'SKILL.md'));
  if ((markerOwned || partialOwned) && fs.existsSync(skillDest)) {
    try {
      fs.rmSync(skillDest, { recursive: true, force: true });
      removedSkill = !fs.existsSync(skillDest);
    } catch {
      removedSkill = false;
    }
  }

  let removedConfig = false;
  const latest = loadConfig(configFile);
  const latestDir =
    latest.service && typeof latest.service.install_dir === 'string' && latest.service.install_dir.trim()
      ? path.resolve(expandHome(latest.service.install_dir))
      : '';
  if (latestDir && samePath(latestDir, ownInstallDir)) {
    delete latest.service;
    delete latest.base_url;
    delete latest.token_file;
    if (Object.keys(latest).length === 0) {
      fs.rmSync(configFile, { force: true });
      removedConfig = true;
    } else {
      saveConfig(latest, configFile);
      removedConfig = true;
    }
  }

  out(stopLine);
  out(removedSkill ? `已移除 Claude Code skill：${skillDest}` : `未移除 skill 目录（未安装或由其他安装目录管理）：${skillDest}`);
  out(removedConfig ? `已清理配置：${configFile}` : `未修改配置（不属于当前安装目录）：${configFile}`);
  out(`用户数据已保留：${dataRoot}`);
  return 0;
}

const help = `用法：launcher.mjs <install|start|stop|configure|repair|uninstall> [选项]

  install [--install-dir <安装目录>] [--data-root <数据目录>]  注册 Claude Code skill 与配置
  start [--no-open]                                          启动本机服务并打开网页
  stop [--no-pause]                                          停止本机服务
  configure                                                  交互配置 MySQL 与端口
  repair                                                     修复 Claude Code skill 与配置指针
  uninstall                                                  停止服务并移除 skill/config（保留用户数据）
`;

const { command, positional, flags } = parseArgs(process.argv.slice(2));

async function main() {
  switch (command) {
    case 'install':
      return commandInstall(flags);
    case 'start':
      return commandStart(flags, positional);
    case 'stop':
      return commandStop(flags);
    case 'configure':
      return commandConfigure();
    case 'repair':
      return commandRepair();
    case 'uninstall':
      return commandUninstall();
    case 'help':
    case undefined:
      process.stdout.write(help);
      return command ? 0 : 2;
    default:
      err(`未知命令：${command}`);
      process.stderr.write(help);
      return 2;
  }
}

main()
  .then((code) => {
    process.exitCode = code ?? 1;
  })
  .catch((error) => {
    err(messageOf(error));
    process.exitCode = 1;
  });
