import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { ENV_DEFAULTS, parseEnvFile, readEnvFile, renderEnvFile, writeEnvFileAtomic } from '../../.claude/skills/worklog/scripts/lib/envfile.mjs';
import { loadConfig, portOfUrl, resolveSettings, saveConfig, toPosixPath } from '../../.claude/skills/worklog/scripts/lib/config.mjs';

function tempFile(t, name) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'worklog-lib-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return path.join(dir, name);
}

test('parseEnvFile: BOM, comments, blanks, first "=" split and trimming', () => {
  const text = '\uFEFF# comment\r\n\r\n WORKLOG_PORT = 8787 \r\nWORKLOG_DB_PASSWORD=a=b#c\r\nnot a pair\r\n1BAD=x\r\nEMPTY=\r\n';
  assert.deepEqual(parseEnvFile(text), {
    WORKLOG_PORT: '8787',
    WORKLOG_DB_PASSWORD: 'a=b#c',
    EMPTY: '',
  });
});

test('readEnvFile returns empty object when missing', (t) => {
  assert.deepEqual(readEnvFile(path.join(path.dirname(tempFile(t, 'x')), 'missing.env')), {});
});

test('renderEnvFile keeps header, known order and extra keys; writeEnvFileAtomic round-trips', (t) => {
  const file = tempFile(t, 'nested/worklog.env');
  const values = { ...ENV_DEFAULTS, WORKLOG_PORT: '9000', WORKLOG_DB_PASSWORD: ' p#ss=word ', EXTRA_FLAG: 'yes', 'bad key': 'no' };
  const rendered = renderEnvFile(values);
  assert.match(rendered, /^# 记工/);
  assert.match(rendered, /\r\n/);
  const keys = rendered.split('\r\n').filter((line) => line && !line.startsWith('#')).map((line) => line.split('=')[0]);
  assert.deepEqual(keys.slice(0, 8), [
    'WORKLOG_PORT',
    'WORKLOG_DB_HOST',
    'WORKLOG_DB_PORT',
    'WORKLOG_DB_NAME',
    'WORKLOG_DB_USER',
    'WORKLOG_DB_PASSWORD',
    'WORKLOG_MYSQLDUMP',
    'WORKLOG_TZ',
  ]);
  assert.ok(keys.includes('EXTRA_FLAG'));
  assert.ok(!keys.includes('bad key'));

  writeEnvFileAtomic(file, values);
  assert.deepEqual(readEnvFile(file), {
    ...ENV_DEFAULTS,
    WORKLOG_PORT: '9000',
    WORKLOG_DB_PASSWORD: 'p#ss=word',
    EXTRA_FLAG: 'yes',
  });
});

test('loadConfig/saveConfig merge is atomic and tolerates bad JSON', (t) => {
  const file = tempFile(t, 'config.json');
  assert.deepEqual(loadConfig(file), {});
  saveConfig({ base_url: 'http://127.0.0.1:9999', custom: 1 }, file);
  assert.deepEqual(loadConfig(file), { base_url: 'http://127.0.0.1:9999', custom: 1 });
  fs.writeFileSync(file, '{not json', 'utf8');
  assert.deepEqual(loadConfig(file), {});
});

test('resolveSettings: repo mode has no service and keeps env overrides', () => {
  const savedUrl = process.env.WORKLOG_AGENT_URL;
  const savedTokenFile = process.env.WORKLOG_TOKEN_FILE;
  delete process.env.WORKLOG_AGENT_URL;
  delete process.env.WORKLOG_TOKEN_FILE;
  try {
    const resolved = resolveSettings({ base_url: 'http://127.0.0.1:8787/', token_file: 'C:/data/agent-token' });
    assert.equal(resolved.baseUrl, 'http://127.0.0.1:8787');
    assert.equal(resolved.service, null);
    assert.equal(path.basename(resolved.tokenFile), 'agent-token');

    process.env.WORKLOG_AGENT_URL = 'http://127.0.0.1:9999/';
    process.env.WORKLOG_TOKEN_FILE = 'C:/other/token';
    const overridden = resolveSettings({ base_url: 'http://127.0.0.1:8787', token_file: 'C:/data/agent-token' });
    assert.equal(overridden.baseUrl, 'http://127.0.0.1:9999');
    assert.equal(overridden.tokenFile, path.resolve('C:/other/token'));
  } finally {
    if (savedUrl === undefined) delete process.env.WORKLOG_AGENT_URL;
    else process.env.WORKLOG_AGENT_URL = savedUrl;
    if (savedTokenFile === undefined) delete process.env.WORKLOG_TOKEN_FILE;
    else process.env.WORKLOG_TOKEN_FILE = savedTokenFile;
  }
});

test('resolveSettings: installer mode derives token from data_root and resolves paths', () => {
  const savedUrl = process.env.WORKLOG_AGENT_URL;
  const savedTokenFile = process.env.WORKLOG_TOKEN_FILE;
  delete process.env.WORKLOG_AGENT_URL;
  delete process.env.WORKLOG_TOKEN_FILE;
  try {
    const root = fs.mkdtempSync(path.join(os.tmpdir(), 'worklog 配置-'));
    const installDir = path.join(root, '程序 目录');
    const dataRoot = path.join(root, '用户 数据');
    const resolved = resolveSettings({
      base_url: 'http://127.0.0.1:8787',
      service: { install_dir: toPosixPath(installDir), data_root: toPosixPath(dataRoot) },
    });
    assert.deepEqual(resolved.service, {
      installDir: path.resolve(installDir),
      dataRoot: path.resolve(dataRoot),
    });
    assert.equal(resolved.tokenFile, path.join(path.resolve(dataRoot), 'data', 'agent-token'));
    assert.notEqual(resolved.service, null);
    assert.equal(portOfUrl(resolved.baseUrl), '8787');
    assert.equal(portOfUrl('http://127.0.0.1'), '80');
    fs.rmSync(root, { recursive: true, force: true });
  } finally {
    if (savedUrl === undefined) delete process.env.WORKLOG_AGENT_URL;
    else process.env.WORKLOG_AGENT_URL = savedUrl;
    if (savedTokenFile === undefined) delete process.env.WORKLOG_TOKEN_FILE;
    else process.env.WORKLOG_TOKEN_FILE = savedTokenFile;
  }
});

test('resolveSettings: installer mode without data_root falls back to ~/.worklog and honors token_file', () => {
  const savedUrl = process.env.WORKLOG_AGENT_URL;
  const savedTokenFile = process.env.WORKLOG_TOKEN_FILE;
  delete process.env.WORKLOG_AGENT_URL;
  delete process.env.WORKLOG_TOKEN_FILE;
  try {
    const resolved = resolveSettings({
      base_url: 'http://127.0.0.1:8787',
      service: { install_dir: 'C:/Apps/worklog' },
    });
    assert.equal(resolved.service.dataRoot, path.join(os.homedir(), '.worklog'));
    assert.equal(resolved.tokenFile, path.join(os.homedir(), '.worklog', 'data', 'agent-token'));

    const withToken = resolveSettings({
      token_file: 'C:/tokens/agent-token',
      service: { install_dir: 'C:/Apps/worklog', data_root: 'C:/Data/worklog' },
    });
    assert.equal(withToken.tokenFile, path.resolve('C:/tokens/agent-token'));
  } finally {
    if (savedUrl === undefined) delete process.env.WORKLOG_AGENT_URL;
    else process.env.WORKLOG_AGENT_URL = savedUrl;
    if (savedTokenFile === undefined) delete process.env.WORKLOG_TOKEN_FILE;
    else process.env.WORKLOG_TOKEN_FILE = savedTokenFile;
  }
});
