import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const REPO = path.resolve(fileURLToPath(new URL('../..', import.meta.url)));
const SKILL_SRC = path.join(REPO, '.claude', 'skills', 'worklog');
const LAUNCHER_SRC = path.join(REPO, 'packaging', 'tools', 'launcher.mjs');
const INSTALLER_SRC = path.join(REPO, 'scripts', 'install-worklog-skill.mjs');

const ENV_EXAMPLE = [
  '# 记工配置',
  'WORKLOG_PORT=8787',
  'WORKLOG_DB_HOST=127.0.0.1',
  'WORKLOG_DB_PORT=3306',
  'WORKLOG_DB_NAME=worklog',
  'WORKLOG_DB_USER=root',
  'WORKLOG_DB_PASSWORD=1234',
  'WORKLOG_MYSQLDUMP=mysqldump',
  'WORKLOG_TZ=',
  '',
].join('\r\n');

function copyDir(source, dest) {
  fs.mkdirSync(dest, { recursive: true });
  for (const entry of fs.readdirSync(source, { withFileTypes: true })) {
    const from = path.join(source, entry.name);
    const to = path.join(dest, entry.name);
    if (entry.isDirectory()) copyDir(from, to);
    else if (entry.isFile()) fs.copyFileSync(from, to);
  }
}

function tempRoot(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'worklog launcher-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  return root;
}

function parseEnv(file) {
  const result = {};
  for (const line of fs.readFileSync(file, 'utf8').split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#')) continue;
    const eq = trimmed.indexOf('=');
    if (eq > 0) result[trimmed.slice(0, eq)] = trimmed.slice(eq + 1);
  }
  return result;
}

function stageInstall(t) {
  const root = tempRoot(t);
  const installDir = path.join(root, '程序 目录', 'worklog');
  const dataRoot = path.join(root, '用户 数据');
  const skillDest = path.join(root, 'Claude skill 目录', 'worklog');
  const configPath = path.join(dataRoot, 'config.json');
  fs.mkdirSync(path.join(installDir, 'config'), { recursive: true });
  fs.mkdirSync(path.join(installDir, 'runtime', 'jre', 'bin'), { recursive: true });
  fs.mkdirSync(path.join(installDir, 'runtime', 'node'), { recursive: true });
  fs.mkdirSync(path.join(installDir, 'tools'), { recursive: true });
  fs.writeFileSync(path.join(installDir, 'worklog.jar'), 'jar');
  fs.writeFileSync(path.join(installDir, 'runtime', 'jre', 'bin', 'java.exe'), 'java');
  fs.writeFileSync(path.join(installDir, 'runtime', 'node', 'node.exe'), 'node');
  fs.writeFileSync(path.join(installDir, 'config', 'worklog.env.example'), ENV_EXAMPLE, 'utf8');
  copyDir(SKILL_SRC, path.join(installDir, 'skill', 'worklog'));
  fs.copyFileSync(LAUNCHER_SRC, path.join(installDir, 'tools', 'launcher.mjs'));
  fs.copyFileSync(INSTALLER_SRC, path.join(installDir, 'tools', 'install-skill.mjs'));
  return { root, installDir, dataRoot, skillDest, configPath };
}

function runLauncher(stage, args, { input, env = {} } = {}) {
  const result = spawnSync(process.execPath, [path.join(stage.installDir, 'tools', 'launcher.mjs'), ...args], {
    encoding: 'utf8',
    input,
    env: {
      ...process.env,
      WORKLOG_CONFIG: stage.configPath,
      WORKLOG_SKILL_DEST: stage.skillDest,
      WORKLOG_NO_BROWSER: '1',
      ...env,
    },
  });
  return { status: result.status, stdout: result.stdout, stderr: result.stderr };
}

async function startProbeServer(t) {
  const script = `
    const http = require('node:http');
    const server = http.createServer((req, res) => {
      if (req.url === '/api/status') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ app: 'worklog-agent', today: '2026-12-17' }));
      } else {
        res.statusCode = 404;
        res.end('{}');
      }
    });
    server.listen(0, '127.0.0.1', () => process.stdout.write(String(server.address().port) + '\\n'));
  `;
  const child = spawn(process.execPath, ['-e', script], { stdio: ['ignore', 'pipe', 'inherit'] });
  t.after(() => {
    try {
      child.kill();
    } catch {
      // Already gone.
    }
  });
  const port = await new Promise((resolve, reject) => {
    let buffer = '';
    child.stdout.on('data', (chunk) => {
      buffer += chunk.toString();
      const newline = buffer.indexOf('\n');
      if (newline >= 0) resolve(buffer.slice(0, newline).trim());
    });
    child.once('exit', () => reject(new Error('probe server exited early')));
  });
  return Number(port);
}

test('launcher install / repair: registers skill, wrapper, config and preserves custom data_root', (t) => {
  const stage = stageInstall(t);
  let result = runLauncher(stage, ['install']);
  assert.equal(result.status, 0, result.stderr + result.stdout);

  let config = JSON.parse(fs.readFileSync(stage.configPath, 'utf8'));
  assert.equal(config.base_url, 'http://127.0.0.1:8787');
  assert.deepEqual(config.service, {
    install_dir: stage.installDir.replace(/\\/g, '/'),
    data_root: stage.dataRoot.replace(/\\/g, '/'),
  });
  assert.ok(fs.existsSync(path.join(stage.skillDest, 'scripts', 'worklog')));
  assert.ok(fs.existsSync(path.join(stage.dataRoot, 'worklog.env')));

  // Simulate a custom data_root, then break the installed skill and run repair.
  const customRoot = path.join(stage.root, '自定义 数据');
  fs.mkdirSync(customRoot, { recursive: true });
  fs.copyFileSync(path.join(stage.dataRoot, 'worklog.env'), path.join(customRoot, 'worklog.env'));
  config.service.data_root = customRoot.replace(/\\/g, '/');
  fs.writeFileSync(stage.configPath, `${JSON.stringify(config, null, 2)}\n`, 'utf8');
  fs.rmSync(stage.skillDest, { recursive: true, force: true });

  result = runLauncher(stage, ['repair']);
  assert.equal(result.status, 0, result.stderr + result.stdout);
  config = JSON.parse(fs.readFileSync(stage.configPath, 'utf8'));
  assert.equal(config.service.data_root, customRoot.replace(/\\/g, '/'));
  assert.equal(config.service.install_dir, stage.installDir.replace(/\\/g, '/'));
  assert.ok(fs.existsSync(path.join(stage.skillDest, 'SKILL.md')));
  const wrapper = fs.readFileSync(path.join(stage.skillDest, 'scripts', 'worklog'), 'utf8');
  assert.match(wrapper, new RegExp(`# worklog-managed: ${stage.installDir.replace(/\\/g, '/').replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}`));
});

test('launcher start: unregistered and moved installs fail with repair guidance', (t) => {
  const stage = stageInstall(t);
  let result = runLauncher(stage, ['start']);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /还没有完成安装注册/);
  assert.match(result.stderr, /修复 Claude Code 集成/);

  assert.equal(runLauncher(stage, ['install']).status, 0);
  const movedDir = path.join(stage.root, '移动 后', 'worklog');
  fs.mkdirSync(path.dirname(movedDir), { recursive: true });
  fs.renameSync(stage.installDir, movedDir);
  const moved = { ...stage, installDir: movedDir };
  result = runLauncher(moved, ['start']);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /配置记录的安装目录是/);
  assert.match(result.stderr, /修复 Claude Code 集成/);
  assert.match(result.stderr, /修复ClaudeCode集成\.cmd/);
});

test('launcher configure: validates prompts, writes env/config atomically, keeps unknown keys, restarts check', async (t) => {
  const stage = stageInstall(t);
  assert.equal(runLauncher(stage, ['install']).status, 0);
  const envFile = path.join(stage.dataRoot, 'worklog.env');
  fs.writeFileSync(
    envFile,
    [
      'WORKLOG_PORT=8787',
      'WORKLOG_DB_HOST=127.0.0.1',
      'WORKLOG_DB_PORT=3306',
      'WORKLOG_DB_NAME=worklog',
      'WORKLOG_DB_USER=root',
      'WORKLOG_DB_PASSWORD=1234',
      'WORKLOG_MYSQLDUMP=C:/custom/mysqldump.exe',
      'WORKLOG_TZ=Asia/Shanghai',
      'CUSTOM_FLAG=keep',
      '',
    ].join('\r\n'),
    'utf8',
  );
  const port = await startProbeServer(t);
  const input = [
    '', // MySQL host -> keep 127.0.0.1
    'abc', // invalid db port -> re-prompt
    '3307', // valid new db port
    'worklog_demo', // db name
    'wl_user', // user
    's3cret=#1', // password
    '', // mysqldump -> keep
    '3307', // web port conflicts with local MySQL port -> re-prompt
    String(port), // valid web port
    '',
  ].join('\n');

  const result = runLauncher(stage, ['configure'], { input });
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.match(result.stdout, /端口必须是 1-65535 的数字/);
  assert.match(result.stdout, /不能和本机 MySQL 端口/);
  assert.match(result.stdout, /服务已就绪/);

  const env = parseEnv(envFile);
  assert.deepEqual(env, {
    WORKLOG_PORT: String(port),
    WORKLOG_DB_HOST: '127.0.0.1',
    WORKLOG_DB_PORT: '3307',
    WORKLOG_DB_NAME: 'worklog_demo',
    WORKLOG_DB_USER: 'wl_user',
    WORKLOG_DB_PASSWORD: 's3cret=#1',
    WORKLOG_MYSQLDUMP: 'C:/custom/mysqldump.exe',
    WORKLOG_TZ: 'Asia/Shanghai',
    CUSTOM_FLAG: 'keep',
  });

  const config = JSON.parse(fs.readFileSync(stage.configPath, 'utf8'));
  assert.equal(config.base_url, `http://127.0.0.1:${port}`);
  assert.equal(config.token_file, `${stage.dataRoot.replace(/\\/g, '/')}/data/agent-token`);
  assert.deepEqual(config.service, {
    install_dir: stage.installDir.replace(/\\/g, '/'),
    data_root: stage.dataRoot.replace(/\\/g, '/'),
  });

  // With the probe server up, start reports already running instead of spawning anything.
  const start = runLauncher(stage, ['start', '--no-open']);
  assert.equal(start.status, 0, start.stderr + start.stdout);
  assert.match(start.stdout, /记工已经在运行/);
  assert.match(start.stdout, new RegExp(String(port)));
});

test('launcher configure: empty password via dash and new web port kept on same host', async (t) => {
  const stage = stageInstall(t);
  assert.equal(runLauncher(stage, ['install']).status, 0);
  const port = await startProbeServer(t);
  const bytes = [
    'db.example', // host
    '3306',
    'worklog',
    'root',
    '-', // clear password
    '', // keep discovered/current mysqldump
    String(port),
    '',
  ].join('\n');
  const result = runLauncher(stage, ['configure'], { input: bytes });
  assert.equal(result.status, 0, result.stderr + result.stdout);
  const env = parseEnv(path.join(stage.dataRoot, 'worklog.env'));
  assert.equal(env.WORKLOG_DB_HOST, 'db.example');
  assert.equal(env.WORKLOG_DB_PASSWORD, '');
  assert.equal(env.WORKLOG_PORT, String(port));
  assert.ok(env.WORKLOG_MYSQLDUMP.length > 0);
});

test('launcher stop: reports not running without touching anything', (t) => {
  const stage = stageInstall(t);
  assert.equal(runLauncher(stage, ['install']).status, 0);
  const result = runLauncher(stage, ['stop']);
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.match(result.stdout, /没有在运行/);
});

test('launcher uninstall: removes own skill and config, keeps user data; preserves unrelated config keys', (t) => {
  const stage = stageInstall(t);
  assert.equal(runLauncher(stage, ['install']).status, 0);
  const envFile = path.join(stage.dataRoot, 'worklog.env');
  fs.writeFileSync(path.join(stage.dataRoot, 'data', 'agent-token'), 'x'.repeat(48), 'utf8');
  fs.writeFileSync(path.join(stage.dataRoot, 'data', 'backups', 'b.sql'), 'backup', 'utf8');
  fs.writeFileSync(path.join(stage.dataRoot, 'reports', 'weekly.md'), 'report', 'utf8');

  // Extra app-unrelated config key survives; everything else is removed.
  const config = JSON.parse(fs.readFileSync(stage.configPath, 'utf8'));
  config.unrelated = 'keep';
  fs.writeFileSync(stage.configPath, JSON.stringify(config), 'utf8');

  let result = runLauncher(stage, ['uninstall']);
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(fs.existsSync(stage.skillDest), false);
  assert.deepEqual(JSON.parse(fs.readFileSync(stage.configPath, 'utf8')), { unrelated: 'keep' });
  assert.ok(fs.existsSync(envFile));
  assert.equal(fs.readFileSync(envFile, 'utf8'), ENV_EXAMPLE);
  assert.ok(fs.existsSync(path.join(stage.dataRoot, 'data', 'agent-token')));
  assert.ok(fs.existsSync(path.join(stage.dataRoot, 'data', 'backups', 'b.sql')));
  assert.ok(fs.existsSync(path.join(stage.dataRoot, 'reports', 'weekly.md')));
  assert.match(result.stdout, /用户数据已保留/);

  // With only app-owned keys, uninstall deletes config.json entirely.
  const fresh = stageInstall(t);
  assert.equal(runLauncher(fresh, ['install']).status, 0);
  assert.ok(fs.existsSync(fresh.configPath));
  result = runLauncher(fresh, ['uninstall']);
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(fs.existsSync(fresh.configPath), false);
  assert.equal(fs.existsSync(fresh.skillDest), false);
  assert.ok(fs.existsSync(path.join(fresh.dataRoot, 'worklog.env')));
});

test('launcher uninstall: leaves skill and config alone when they belong to another install directory', (t) => {
  const stage = stageInstall(t);
  fs.mkdirSync(path.join(stage.skillDest, 'scripts'), { recursive: true });
  fs.mkdirSync(path.join(stage.dataRoot, 'data'), { recursive: true });
  fs.writeFileSync(path.join(stage.skillDest, 'SKILL.md'), 'foreign skill', 'utf8');
  fs.writeFileSync(
    path.join(stage.skillDest, 'scripts', 'worklog'),
    "#!/bin/sh\n# worklog-managed: C:/Other/worklog\nexec 'C:/Other/worklog/runtime/node/node.exe' 'C:/Other/worklog/scripts/worklog.mjs' \"$@\"\n",
    'utf8',
  );
  const foreignConfig = {
    base_url: 'http://127.0.0.1:8787',
    service: { install_dir: 'C:/Other/worklog', data_root: stage.dataRoot.replace(/\\/g, '/') },
  };
  fs.writeFileSync(stage.configPath, JSON.stringify(foreignConfig), 'utf8');

  const result = runLauncher(stage, ['uninstall']);
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(fs.readFileSync(path.join(stage.skillDest, 'SKILL.md'), 'utf8'), 'foreign skill');
  assert.deepEqual(JSON.parse(fs.readFileSync(stage.configPath, 'utf8')), foreignConfig);
  assert.match(result.stdout, /未移除 skill 目录/);
  assert.match(result.stdout, /未修改配置/);
});
