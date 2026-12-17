#!/usr/bin/env node
/**
 * Installs the worklog skill for the current user and writes the local CLI config.
 *
 * Repo/dev mode (frontend on Vite, backend started manually):
 *   node scripts/install-worklog-skill.mjs [--url http://127.0.0.1:8787] [--token-file path]
 *                                          [--dest ~/.claude/skills/worklog] [--config ~/.worklog/config.json]
 *
 * Installer mode (bundled JRE + Node, managed local service):
 *   node scripts/install-worklog-skill.mjs --install-dir <dir> [--data-root ~/.worklog]
 *                                          [--dest ~/.claude/skills/worklog] [--config ~/.worklog/config.json]
 *
 * The same file is shipped as <install_dir>/tools/install-skill.mjs; in that copy the skill
 * source defaults to <install_dir>/skill/worklog.
 */
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(here, '..');
const repoSkillSource = path.join(repoRoot, '.claude', 'skills', 'worklog');

function fail(message) {
  console.error(message);
  process.exit(1);
}

function parseArgs(argv) {
  const flags = {};
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (!arg.startsWith('--')) continue;
    const next = argv[i + 1];
    if (next !== undefined && !next.startsWith('--')) {
      flags[arg.slice(2)] = next;
      i += 1;
    } else {
      flags[arg.slice(2)] = true;
    }
  }
  return flags;
}

function expandHome(value) {
  if (value.startsWith('~/') || value.startsWith('~\\')) {
    return path.join(os.homedir(), value.slice(2));
  }
  return value;
}

function toPosix(value) {
  return String(value).replace(/\\/g, '/');
}

function shellQuote(value) {
  return `'${String(value).replace(/'/g, "'\\''")}'`;
}

function readConfigFile(file) {
  try {
    if (!fs.existsSync(file)) return {};
    const parsed = JSON.parse(fs.readFileSync(file, 'utf8'));
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {};
  } catch {
    return {};
  }
}

function writeConfigAtomic(file, config) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  const tmp = `${file}.tmp-${process.pid}`;
  fs.writeFileSync(tmp, `${JSON.stringify(config, null, 2)}\n`, 'utf8');
  fs.renameSync(tmp, file);
}

function isInside(parent, child) {
  const relative = path.relative(path.resolve(parent), path.resolve(child));
  return relative === '' || (!relative.startsWith('..') && !path.isAbsolute(relative));
}

function pathExists(file) {
  try {
    return fs.statSync(file).isFile();
  } catch {
    return false;
  }
}

// Node 24's fs.cpSync silently copies nothing when the destination contains non-ASCII
// characters (for example a Chinese install path), so copy recursively file by file.
function copyDirRecursive(source, dest) {
  fs.mkdirSync(dest, { recursive: true });
  for (const entry of fs.readdirSync(source, { withFileTypes: true })) {
    const from = path.join(source, entry.name);
    const to = path.join(dest, entry.name);
    if (entry.isDirectory()) {
      copyDirRecursive(from, to);
    } else if (entry.isFile()) {
      fs.copyFileSync(from, to);
    }
  }
}

function copySkill(source, dest) {
  if (!pathExists(path.join(source, 'SKILL.md'))) {
    fail(`找不到 skill 源文件：${source}`);
  }
  if (isInside(source, dest) || isInside(dest, source)) {
    fail(`skill 源目录和安装目录不能重叠：${source} -> ${dest}`);
  }
  fs.mkdirSync(path.dirname(dest), { recursive: true });
  fs.rmSync(dest, { recursive: true, force: true });
  copyDirRecursive(source, dest);
  try {
    fs.chmodSync(path.join(dest, 'scripts', 'worklog.mjs'), 0o755);
  } catch {
    // chmod is a no-op on some Windows filesystems.
  }
}

/**
 * Git Bash wrapper. Managed mode pins the bundled node.exe and falls back to node from PATH
 * (which lets the CLI report a moved install); repo mode always uses node from PATH.
 * Paths are single-quoted so spaces, Chinese and parentheses are safe; LF endings only.
 */
function writeWrapper(dest, { nodePath, cliPath, installDir }) {
  const lines = ['#!/bin/sh'];
  if (installDir) {
    const cli = shellQuote(toPosix(cliPath));
    lines.push(`# worklog-managed: ${toPosix(installDir)}`);
    lines.push(`NODE=${shellQuote(toPosix(nodePath))}`);
    lines.push(`CLI=${cli}`);
    lines.push('if [ -x "$NODE" ]; then');
    lines.push('  exec "$NODE" "$CLI" "$@"');
    lines.push('fi');
    lines.push('if command -v node >/dev/null 2>&1; then');
    lines.push('  exec node "$CLI" "$@"');
    lines.push('fi');
    lines.push("echo '找不到记工安装文件（安装目录可能已移动）。请到新的安装目录运行“修复ClaudeCode集成.cmd”，或重新运行安装包。' >&2");
    lines.push('exit 127');
  } else {
    lines.push('# worklog-repo');
    lines.push(`exec node ${shellQuote(toPosix(cliPath))} "$@"`);
  }
  const wrapper = path.join(dest, 'scripts', 'worklog');
  fs.writeFileSync(wrapper, `${lines.join('\n')}\n`, 'utf8');
  try {
    fs.chmodSync(wrapper, 0o755);
  } catch {
    // chmod is a no-op on some Windows filesystems.
  }
  return wrapper;
}

function checkPort(value) {
  if (!/^\d{1,5}$/.test(value)) return false;
  const port = Number(value);
  return port >= 1 && port <= 65535;
}

function existingPortOfUrl(baseUrl) {
  try {
    const url = new URL(baseUrl);
    if (url.port) return url.port;
    return url.protocol === 'https:' ? '443' : '80';
  } catch {
    return '';
  }
}

function readPortFromEnvFile(file) {
  try {
    for (const rawLine of fs.readFileSync(file, 'utf8').replace(/^﻿/, '').split(/\r?\n/)) {
      const line = rawLine.trim();
      if (!line || line.startsWith('#')) continue;
      const eq = line.indexOf('=');
      if (eq <= 0 || line.slice(0, eq).trim() !== 'WORKLOG_PORT') continue;
      return line.slice(eq + 1).trim();
    }
  } catch {
    // Fall through to the default below.
  }
  return '';
}

const flags = parseArgs(process.argv.slice(2));
const installerMode = flags['install-dir'] !== undefined;
const dest = path.resolve(
  expandHome(typeof flags.dest === 'string' ? flags.dest : path.join(os.homedir(), '.claude', 'skills', 'worklog')),
);
const configPath = path.resolve(
  expandHome(typeof flags.config === 'string' ? flags.config : path.join(os.homedir(), '.worklog', 'config.json')),
);

if (installerMode) {
  if (typeof flags['install-dir'] !== 'string' || !flags['install-dir'].trim()) {
    fail('用法：install-worklog-skill.mjs --install-dir <安装目录> [--data-root <数据目录>]');
  }
  const installDir = path.resolve(expandHome(flags['install-dir']));
  const source =
    typeof flags.source === 'string'
      ? path.resolve(expandHome(flags.source))
      : path.join(installDir, 'skill', 'worklog');
  const dataRoot = path.resolve(
    expandHome(
      typeof flags['data-root'] === 'string'
        ? flags['data-root']
        : flags.config
          ? path.dirname(configPath)
          : path.join(os.homedir(), '.worklog'),
    ),
  );

  const required = [
    [path.join(installDir, 'worklog.jar'), 'worklog.jar'],
    [path.join(installDir, 'runtime', 'node', 'node.exe'), 'runtime/node/node.exe'],
    [path.join(installDir, 'config', 'worklog.env.example'), 'config/worklog.env.example'],
    [path.join(source, 'SKILL.md'), toPosix(path.relative(installDir, path.join(source, 'SKILL.md'))) || 'skill/worklog/SKILL.md'],
  ];
  const missing = required.filter(([file]) => !pathExists(file)).map(([, label]) => label);
  if (missing.length > 0) {
    fail(`安装目录不完整：${installDir}\n缺少：${missing.join('、')}\n请重新运行安装包。`);
  }

  copySkill(source, dest);

  // User data lives outside the program directory so upgrades and uninstalls keep it.
  const dataDir = path.join(dataRoot, 'data');
  const backupDir = path.join(dataDir, 'backups');
  const reportDir = path.join(dataRoot, 'reports');
  fs.mkdirSync(dataDir, { recursive: true });
  fs.mkdirSync(backupDir, { recursive: true });
  fs.mkdirSync(reportDir, { recursive: true });

  const envFile = path.join(dataRoot, 'worklog.env');
  const envExample = path.join(installDir, 'config', 'worklog.env.example');
  let envCreated = false;
  if (!fs.existsSync(envFile)) {
    fs.copyFileSync(envExample, envFile);
    envCreated = true;
  }
  const envPort = readPortFromEnvFile(envFile) || '8787';
  if (!checkPort(envPort)) {
    fail(`worklog.env 里的 WORKLOG_PORT 不是有效端口：${envPort}\n请修正 ${envFile} 后重新运行“修复 Claude Code 集成”。`);
  }

  const tokenFile = path.join(dataDir, 'agent-token');
  const existing = readConfigFile(configPath);
  const existingBase = typeof existing.base_url === 'string' ? existing.base_url.replace(/\/+$/, '') : '';
  // Keep a customized host (for example localhost) when it already targets the env port.
  const baseUrl = existingBase && existingPortOfUrl(existingBase) === envPort
    ? existingBase
    : `http://127.0.0.1:${envPort}`;
  const config = {
    ...existing,
    base_url: baseUrl,
    token_file: toPosix(tokenFile),
    service: {
      install_dir: toPosix(installDir),
      data_root: toPosix(dataRoot),
    },
  };
  writeConfigAtomic(configPath, config);

  const wrapper = writeWrapper(dest, {
    nodePath: path.join(installDir, 'runtime', 'node', 'node.exe'),
    cliPath: path.join(dest, 'scripts', 'worklog.mjs'),
    installDir,
  });

  console.log(`已安装 Claude Code skill：${dest}`);
  console.log(`已生成启动包装脚本：${wrapper}`);
  console.log(`已写入配置：${configPath}`);
  console.log(`  程序目录：${installDir}`);
  console.log(`  数据目录：${dataRoot}`);
  console.log(`  服务地址：${baseUrl}`);
  console.log(`  数据库配置：${envFile}${envCreated ? '（首次创建，当前为默认 root/1234/worklog）' : '（保留已有配置，未覆盖）'}`);
  if (fs.existsSync(tokenFile)) {
    console.log('数据目录已有 token；服务未启动时 Claude Code 会自动启动本机服务。');
  } else {
    console.log('token 将在服务首次启动时自动生成。');
  }
  console.log('如果 Claude Code 正在运行，请重开一个会话后再输入 /worklog。');
} else {
  const source = repoSkillSource;
  const baseUrl = (typeof flags.url === 'string' ? flags.url : 'http://127.0.0.1:8787').replace(/\/+$/, '');
  const tokenFile = path.resolve(
    typeof flags['token-file'] === 'string'
      ? expandHome(flags['token-file'])
      : path.join(repoRoot, 'backend', 'data', 'agent-token'),
  );

  copySkill(source, dest);
  const wrapper = writeWrapper(dest, {
    cliPath: path.join(dest, 'scripts', 'worklog.mjs'),
  });

  const config = {
    ...readConfigFile(configPath),
    base_url: baseUrl,
    token_file: toPosix(tokenFile),
  };
  // Repo mode is unmanaged: the backend is started by hand, never by the CLI.
  delete config.service;
  writeConfigAtomic(configPath, config);

  console.log(`已安装 skill：${dest}`);
  console.log(`已生成启动包装脚本：${wrapper}`);
  console.log(`已写入配置（开发模式，未配置托管服务）：${configPath}`);
  console.log(`  后端地址：${config.base_url}`);
  console.log(`  token 文件：${config.token_file}`);
  if (fs.existsSync(tokenFile)) {
    console.log('token 文件已存在，可直接在 Claude Code 中输入 /worklog。');
  } else {
    console.log('token 文件尚未生成：请先启动一次 Java 后端（backend/run.cmd 或 backend/run.sh），它会自动生成；之后无需重装 skill。');
  }
  console.log('CLI 检查："$HOME/.claude/skills/worklog/scripts/worklog" status');
}
