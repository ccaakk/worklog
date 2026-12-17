import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const SCRIPT = path.resolve(fileURLToPath(new URL('../../scripts/install-worklog-skill.mjs', import.meta.url)));
const SKILL_SRC = path.resolve(fileURLToPath(new URL('../../.claude/skills/worklog', import.meta.url)));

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
  // fs.cpSync silently skips non-ASCII destinations on Node 24; the test fixtures use one.
  fs.mkdirSync(dest, { recursive: true });
  for (const entry of fs.readdirSync(source, { withFileTypes: true })) {
    const from = path.join(source, entry.name);
    const to = path.join(dest, entry.name);
    if (entry.isDirectory()) copyDir(from, to);
    else if (entry.isFile()) fs.copyFileSync(from, to);
  }
}

function shellQuote(value) {
  return `'${String(value).replace(/'/g, "'\\''")}'`;
}

function tempRoot(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'worklog install-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  return root;
}

function fakeInstall(t, root, { realNode = false } = {}) {
  const installDir = path.join(root, '安装 目录', 'worklog');
  fs.mkdirSync(path.join(installDir, 'config'), { recursive: true });
  fs.mkdirSync(path.join(installDir, 'runtime', 'node'), { recursive: true });
  fs.writeFileSync(path.join(installDir, 'worklog.jar'), 'jar');
  const nodeExe = path.join(installDir, 'runtime', 'node', 'node.exe');
  if (realNode) {
    try {
      fs.linkSync(process.execPath, nodeExe);
    } catch {
      fs.copyFileSync(process.execPath, nodeExe);
    }
  } else {
    fs.writeFileSync(nodeExe, 'node');
  }
  fs.writeFileSync(path.join(installDir, 'config', 'worklog.env.example'), ENV_EXAMPLE, 'utf8');
  copyDir(SKILL_SRC, path.join(installDir, 'skill', 'worklog'));
  return { installDir, nodeExe };
}

function runInstall(args) {
  const result = spawnSync(process.execPath, [SCRIPT, ...args], { encoding: 'utf8' });
  return { status: result.status, stdout: result.stdout, stderr: result.stderr };
}

test('installer mode: registers skill, wrapper, config and user data; executes wrapper with quoted path', (t) => {
  const root = tempRoot(t);
  const { installDir, nodeExe } = fakeInstall(t, root, { realNode: true });
  const dataRoot = path.join(root, '用户 数据');
  const dest = path.join(root, 'claude dir', "o'brien", 'worklog');
  const configPath = path.join(dataRoot, 'config.json');
  fs.mkdirSync(dataRoot, { recursive: true });
  fs.writeFileSync(
    configPath,
    JSON.stringify({ custom_note: 'keep me', base_url: 'http://127.0.0.1:8787', service: { install_dir: 'C:/old', data_root: 'C:/olddata' } }),
    'utf8',
  );

  const result = runInstall([
    '--install-dir',
    installDir,
    '--data-root',
    dataRoot,
    '--dest',
    dest,
    '--config',
    configPath,
  ]);
  assert.equal(result.status, 0, result.stderr + result.stdout);

  // Skill copied.
  assert.ok(fs.existsSync(path.join(dest, 'SKILL.md')));
  assert.ok(fs.existsSync(path.join(dest, 'scripts', 'worklog.mjs')));
  assert.ok(fs.existsSync(path.join(dest, 'scripts', 'lib', 'service.mjs')));

  // Wrapper pins bundled node.exe, falls back to node from PATH, and warns when the install moved.
  const wrapperPath = path.join(dest, 'scripts', 'worklog');
  const wrapper = fs.readFileSync(wrapperPath, 'utf8');
  assert.ok(!wrapper.includes('\r'));
  const lines = wrapper.split('\n');
  assert.equal(lines[0], '#!/bin/sh');
  assert.equal(lines[1], `# worklog-managed: ${installDir.replace(/\\/g, '/')}`);
  const cliQuoted = shellQuote(path.join(dest, 'scripts', 'worklog.mjs').replace(/\\/g, '/'));
  assert.equal(lines[2], `NODE=${shellQuote(nodeExe.replace(/\\/g, '/'))}`);
  assert.equal(lines[3], `CLI=${cliQuoted}`);
  assert.deepEqual(lines.slice(4, 12), [
    'if [ -x "$NODE" ]; then',
    '  exec "$NODE" "$CLI" "$@"',
    'fi',
    'if command -v node >/dev/null 2>&1; then',
    '  exec node "$CLI" "$@"',
    'fi',
    "echo '找不到记工安装文件（安装目录可能已移动）。请到新的安装目录运行“修复ClaudeCode集成.cmd”，或重新运行安装包。' >&2",
    'exit 127',
  ]);
  assert.equal(lines[12], '');

  // Config keeps unknown keys, writes posix paths and the service block.
  const config = JSON.parse(fs.readFileSync(configPath, 'utf8'));
  assert.equal(config.custom_note, 'keep me');
  assert.equal(config.base_url, 'http://127.0.0.1:8787');
  assert.equal(config.token_file, `${dataRoot.replace(/\\/g, '/')}/data/agent-token`);
  assert.deepEqual(config.service, {
    install_dir: installDir.replace(/\\/g, '/'),
    data_root: dataRoot.replace(/\\/g, '/'),
  });

  // User data directories and env file.
  assert.ok(fs.statSync(path.join(dataRoot, 'data')).isDirectory());
  assert.ok(fs.statSync(path.join(dataRoot, 'data', 'backups')).isDirectory());
  assert.ok(fs.statSync(path.join(dataRoot, 'reports')).isDirectory());
  assert.equal(fs.readFileSync(path.join(dataRoot, 'worklog.env'), 'utf8'), ENV_EXAMPLE);
  assert.ok(!fs.existsSync(path.join(dataRoot, 'data', 'agent-token')), 'installer must not pre-seed a token');

  // The generated wrapper really runs through Git Bash even with spaces and an apostrophe.
  const shCheck = spawnSync('sh', ['-c', 'exit 0']);
  if (!shCheck.error) {
    const run = spawnSync('sh', [wrapperPath, 'help'], { encoding: 'utf8' });
    assert.equal(run.status, 0, run.stderr);
    assert.match(run.stdout, /service ensure/);
  }
});

test('installer mode: reinstall preserves env and matching custom base_url, fixes stale port, updates service pointer', (t) => {
  const root = tempRoot(t);
  const { installDir } = fakeInstall(t, root);
  const dataRoot = path.join(root, 'data-root');
  const dest = path.join(root, 'claude', 'worklog');
  const configPath = path.join(dataRoot, 'config.json');
  const baseArgs = ['--install-dir', installDir, '--data-root', dataRoot, '--dest', dest, '--config', configPath];

  assert.equal(runInstall(baseArgs).status, 0);

  // User edits connection settings through the configure launcher.
  const envFile = path.join(dataRoot, 'worklog.env');
  const customEnv = 'WORKLOG_PORT=9123\r\nWORKLOG_DB_HOST=db.local\r\nWORKLOG_DB_PASSWORD=p@ss\r\n';
  fs.writeFileSync(envFile, customEnv, 'utf8');
  fs.writeFileSync(
    configPath,
    JSON.stringify({
      base_url: 'http://localhost:9123',
      token_file: `${dataRoot.replace(/\\/g, '/')}/data/agent-token`,
      service: { install_dir: 'C:/gone', data_root: 'C:/gone' },
      extra: 1,
    }),
    'utf8',
  );

  let result = runInstall(baseArgs);
  assert.equal(result.status, 0, result.stderr);
  assert.equal(fs.readFileSync(envFile, 'utf8'), customEnv, 'existing worklog.env must not be overwritten');
  let config = JSON.parse(fs.readFileSync(configPath, 'utf8'));
  assert.equal(config.base_url, 'http://localhost:9123', 'matching host/port should be preserved');
  assert.equal(config.extra, 1);
  assert.deepEqual(config.service, {
    install_dir: installDir.replace(/\\/g, '/'),
    data_root: dataRoot.replace(/\\/g, '/'),
  });

  // A stale base_url from another port is corrected to match worklog.env.
  config.base_url = 'http://127.0.0.1:8787';
  fs.writeFileSync(configPath, JSON.stringify(config), 'utf8');
  result = runInstall(baseArgs);
  assert.equal(result.status, 0, result.stderr);
  config = JSON.parse(fs.readFileSync(configPath, 'utf8'));
  assert.equal(config.base_url, 'http://127.0.0.1:9123');
  assert.equal(config.token_file, `${dataRoot.replace(/\\/g, '/')}/data/agent-token`);
});

test('installer mode: missing program files fails clearly and writes nothing', (t) => {
  const root = tempRoot(t);
  const { installDir } = fakeInstall(t, root);
  fs.rmSync(path.join(installDir, 'worklog.jar'));
  const dataRoot = path.join(root, 'data-root');
  const dest = path.join(root, 'claude', 'worklog');
  const configPath = path.join(dataRoot, 'config.json');
  const result = runInstall([
    '--install-dir',
    installDir,
    '--data-root',
    dataRoot,
    '--dest',
    dest,
    '--config',
    configPath,
  ]);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /worklog\.jar/);
  assert.match(result.stderr, /重新运行安装包/);
  assert.equal(fs.existsSync(dest), false);
  assert.equal(fs.existsSync(configPath), false);
});

test('installer mode: invalid WORKLOG_PORT in env is rejected before writing config', (t) => {
  const root = tempRoot(t);
  const { installDir } = fakeInstall(t, root);
  const dataRoot = path.join(root, 'data-root');
  const dest = path.join(root, 'claude', 'worklog');
  const configPath = path.join(dataRoot, 'config.json');
  fs.mkdirSync(dataRoot, { recursive: true });
  fs.writeFileSync(path.join(dataRoot, 'worklog.env'), 'WORKLOG_PORT=notaport\r\n', 'utf8');
  const result = runInstall([
    '--install-dir',
    installDir,
    '--data-root',
    dataRoot,
    '--dest',
    dest,
    '--config',
    configPath,
  ]);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /WORKLOG_PORT/);
  assert.equal(fs.existsSync(configPath), false);
});

test('repo mode: wrapper uses node from PATH, config removes service, unknown keys kept', (t) => {
  const root = tempRoot(t);
  const dest = path.join(root, 'claude dir', "o'brien", 'worklog');
  const configPath = path.join(root, 'cfg', 'config.json');
  fs.mkdirSync(path.dirname(configPath), { recursive: true });
  fs.writeFileSync(
    configPath,
    JSON.stringify({ base_url: 'http://127.0.0.1:8787', keep: 'yes', service: { install_dir: 'C:/old', data_root: 'C:/old' } }),
    'utf8',
  );
  const tokenFile = path.join(root, 'token dir', 'agent-token');

  const result = runInstall([
    '--dest',
    dest,
    '--config',
    configPath,
    '--url',
    'http://127.0.0.1:9000/',
    '--token-file',
    tokenFile,
  ]);
  assert.equal(result.status, 0, result.stderr + result.stdout);

  const wrapper = fs.readFileSync(path.join(dest, 'scripts', 'worklog'), 'utf8');
  assert.equal(
    wrapper,
    `#!/bin/sh\n# worklog-repo\nexec node ${shellQuote(path.join(dest, 'scripts', 'worklog.mjs').replace(/\\/g, '/'))} "$@"\n`,
  );
  const config = JSON.parse(fs.readFileSync(configPath, 'utf8'));
  assert.deepEqual(config, {
    base_url: 'http://127.0.0.1:9000',
    keep: 'yes',
    token_file: tokenFile.replace(/\\/g, '/'),
  });
  assert.equal('service' in config, false);

  const shCheck = spawnSync('sh', ['-c', 'exit 0']);
  if (!shCheck.error) {
    const run = spawnSync('sh', [path.join(dest, 'scripts', 'worklog'), 'help'], { encoding: 'utf8' });
    assert.equal(run.status, 0, run.stderr);
    assert.match(run.stdout, /service ensure/);
  }
});

test('refuses to install onto the skill source directory itself', (t) => {
  const root = tempRoot(t);
  const configPath = path.join(root, 'config.json');
  const result = runInstall(['--dest', SKILL_SRC, '--config', configPath]);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /不能重叠/);
  assert.ok(fs.existsSync(path.join(SKILL_SRC, 'SKILL.md')));
});
