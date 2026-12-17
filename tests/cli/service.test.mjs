import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {
  classifyHint,
  deriveServicePaths,
  ensureService,
  missingInstallFiles,
  probeHealth,
  readLogTail,
  readPidFile,
  serviceStatus,
  stopService,
  writePidFile,
} from '../../.claude/skills/worklog/scripts/lib/service.mjs';

const BASE = 'http://127.0.0.1:8787';
const READY = { kind: 'ready', status: 200, data: { app: 'worklog-agent' } };
const REFUSED = { kind: 'refused', code: 'ECONNREFUSED' };

function setupService(t, { envPort = '8787', createFiles = true } = {}) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'worklog svc-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const installDir = path.join(root, '程序 目录');
  const dataRoot = path.join(root, '用户 数据');
  const service = { installDir, dataRoot };
  const paths = deriveServicePaths(service);
  fs.mkdirSync(paths.dataDir, { recursive: true });
  if (createFiles) {
    fs.mkdirSync(path.dirname(paths.java), { recursive: true });
    fs.writeFileSync(paths.jar, 'jar');
    fs.writeFileSync(paths.java, 'java');
    fs.writeFileSync(
      paths.envFile,
      `WORKLOG_PORT=${envPort}\r\nWORKLOG_DB_HOST=127.0.0.1\r\nWORKLOG_DB_PORT=3306\r\nWORKLOG_DB_NAME=worklog\r\nWORKLOG_DB_USER=root\r\nWORKLOG_DB_PASSWORD=1234\r\nWORKLOG_MYSQLDUMP=mysqldump\r\nWORKLOG_TZ=\r\n`,
    );
  }
  return { root, installDir, dataRoot, service, paths };
}

function seqProbe(...results) {
  let index = 0;
  const fn = async () => {
    const result = results[Math.min(index, results.length - 1)];
    index += 1;
    return result;
  };
  fn.calls = () => index;
  return fn;
}

function fakeClock(start = 1000) {
  let now = start;
  return {
    nowFn: () => now,
    sleepFn: async (ms) => {
      now += ms;
    },
  };
}

test('deriveServicePaths and missingInstallFiles derive both program and data paths', (t) => {
  const { service, paths } = setupService(t, { createFiles: false });
  assert.equal(paths.jar, path.join(service.installDir, 'worklog.jar'));
  assert.equal(paths.java, path.join(service.installDir, 'runtime', 'jre', 'bin', 'java.exe'));
  assert.equal(paths.envFile, path.join(service.dataRoot, 'worklog.env'));
  assert.equal(paths.tokenFile, path.join(service.dataRoot, 'data', 'agent-token'));
  assert.equal(paths.logFile, path.join(service.dataRoot, 'data', 'worklog.log'));
  assert.equal(paths.pidFile, path.join(service.dataRoot, 'data', 'worklog.pid'));
  assert.equal(paths.reportDir, path.join(service.dataRoot, 'reports'));
  const missing = missingInstallFiles(paths);
  assert.deepEqual(missing, ['worklog.jar', 'runtime/jre/bin/java.exe', paths.envFile]);
  fs.mkdirSync(paths.installDir, { recursive: true });
  fs.writeFileSync(paths.jar, 'jar');
  fs.mkdirSync(path.dirname(paths.java), { recursive: true });
  fs.writeFileSync(paths.java, 'java');
  fs.writeFileSync(paths.envFile, 'WORKLOG_PORT=8787\r\n');
  assert.deepEqual(missingInstallFiles(paths), []);
});

test('probeHealth: ready, refused, timeout and foreign responses', async () => {
  let requested = null;
  const ready = await probeHealth(BASE, {
    fetchImpl: async (url) => {
      requested = url;
      return { ok: true, status: 200, json: async () => ({ app: 'worklog-agent', today: '2026-12-17' }) };
    },
  });
  assert.equal(requested, `${BASE}/api/status`);
  assert.equal(ready.kind, 'ready');

  const refused = await probeHealth(BASE, {
    fetchImpl: async () => {
      throw Object.assign(new TypeError('fetch failed'), { cause: { code: 'ECONNREFUSED' } });
    },
  });
  assert.equal(refused.kind, 'refused');

  const timeout = await probeHealth(BASE, {
    fetchImpl: async () => {
      const error = new Error('timed out');
      error.name = 'TimeoutError';
      throw error;
    },
  });
  assert.equal(timeout.kind, 'unreachable');
  assert.equal(timeout.timeout, true);

  const foreign200 = await probeHealth(BASE, {
    fetchImpl: async () => ({ ok: true, status: 200, json: async () => ({ service: 'other' }) }),
  });
  assert.deepEqual({ kind: foreign200.kind, status: foreign200.status }, { kind: 'foreign', status: 200 });

  const nonJson = await probeHealth(BASE, {
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      json: async () => {
        throw new Error('not json');
      },
    }),
  });
  assert.equal(nonJson.kind, 'foreign');

  const error500 = await probeHealth(BASE, {
    fetchImpl: async () => ({ ok: false, status: 500, json: async () => ({ app: 'worklog-agent' }) }),
  });
  assert.equal(error500.kind, 'foreign');
  assert.equal(error500.status, 500);
});

test('ensureService: unmanaged mode never probes or starts', async () => {
  let probed = false;
  const result = await ensureService({
    baseUrl: BASE,
    service: null,
    probeFn: async () => {
      probed = true;
      return REFUSED;
    },
  });
  assert.deepEqual(result, { state: 'unmanaged', url: BASE });
  assert.equal(probed, false);
});

test('ensureService: stale install or missing env file fails without probing', async (t) => {
  const { service, paths } = setupService(t, { createFiles: false });
  const probe = seqProbe(REFUSED);
  const stale = await ensureService({ baseUrl: BASE, service, probeFn: probe });
  assert.equal(stale.state, 'failed');
  assert.equal(stale.code, 'stale_service');
  assert.match(stale.hint, /修复 Claude Code 集成/);
  assert.equal(probe.calls(), 0);

  fs.mkdirSync(paths.installDir, { recursive: true });
  fs.writeFileSync(paths.jar, 'jar');
  fs.mkdirSync(path.dirname(paths.java), { recursive: true });
  fs.writeFileSync(paths.java, 'java');
  const noEnv = await ensureService({ baseUrl: BASE, service, probeFn: probe });
  assert.equal(noEnv.code, 'stale_service');
  assert.equal(probe.calls(), 0);
});

test('ensureService: worklog.env port must match base_url', async (t) => {
  const { service } = setupService(t, { envPort: '9000' });
  let started = false;
  const probe = seqProbe(REFUSED);
  const result = await ensureService({
    baseUrl: BASE,
    service,
    probeFn: probe,
    starterFn: async () => {
      started = true;
    },
  });
  assert.equal(result.state, 'failed');
  assert.equal(result.code, 'port_mismatch');
  assert.match(result.hint, /9000/);
  assert.equal(probe.calls(), 0);
  assert.equal(started, false);
});

test('ensureService: already running is idempotent and does not spawn', async (t) => {
  const { service, paths } = setupService(t);
  writePidFile(paths, { pid: 4321 });
  let started = false;
  const result = await ensureService({
    baseUrl: BASE,
    service,
    probeFn: seqProbe(READY),
    starterFn: async () => {
      started = true;
    },
    isAliveFn: () => true,
  });
  assert.deepEqual(result, { state: 'already_running', url: BASE, pid: 4321 });
  assert.equal(started, false);
});

test('ensureService: foreign 200 without app marker is not started', async (t) => {
  const { service } = setupService(t);
  let started = false;
  const result = await ensureService({
    baseUrl: BASE,
    service,
    probeFn: seqProbe({ kind: 'foreign', status: 200, data: { ok: true } }),
    starterFn: async () => {
      started = true;
    },
  });
  assert.equal(result.state, 'failed');
  assert.equal(result.code, 'foreign_service');
  assert.match(result.hint, /不是记工服务/);
  assert.equal(started, false);
});

test('ensureService: foreign non-200 is reported as port conflict', async (t) => {
  const { service } = setupService(t);
  const result = await ensureService({
    baseUrl: BASE,
    service,
    probeFn: seqProbe({ kind: 'foreign', status: 404, data: null }),
    starterFn: async () => {
      throw new Error('must not start');
    },
  });
  assert.equal(result.state, 'failed');
  assert.equal(result.code, 'port_conflict');
  assert.match(result.hint, /HTTP 404/);
});

test('ensureService: timeout/unreachable never spawns a second process', async (t) => {
  const { service } = setupService(t);
  let started = false;
  const timeout = await ensureService({
    baseUrl: BASE,
    service,
    probeFn: seqProbe({ kind: 'unreachable', timeout: true }),
    starterFn: async () => {
      started = true;
    },
  });
  assert.equal(timeout.state, 'failed');
  assert.equal(timeout.code, 'unreachable');
  assert.match(timeout.hint, /没有响应/);
  assert.equal(started, false);

  const other = await ensureService({
    baseUrl: BASE,
    service,
    probeFn: seqProbe({ kind: 'unreachable', timeout: false }),
    starterFn: async () => {
      started = true;
    },
  });
  assert.equal(other.code, 'unreachable');
  assert.equal(started, false);
});

test('ensureService: refused -> starts once, waits for ready and returns Java pid', async (t) => {
  const { service, paths } = setupService(t);
  const { nowFn, sleepFn } = fakeClock();
  let starterCalls = 0;
  const result = await ensureService({
    baseUrl: BASE,
    service,
    waitMs: 500,
    pollMs: 10,
    probeFn: seqProbe(REFUSED, REFUSED, READY),
    starterFn: async (starterPaths) => {
      starterCalls += 1;
      assert.equal(starterPaths.jar, paths.jar);
      writePidFile(starterPaths, { pid: 5555 });
    },
    isAliveFn: () => true,
    nowFn,
    sleepFn,
  });
  assert.equal(starterCalls, 1);
  assert.deepEqual(result, { state: 'started', url: BASE, pid: 5555 });
});

test('ensureService: starter throwing yields spawn_failed with log tail', async (t) => {
  const { service, paths } = setupService(t);
  fs.writeFileSync(paths.bootLogFile, 'boom line\n', 'utf8');
  const result = await ensureService({
    baseUrl: BASE,
    service,
    probeFn: seqProbe(REFUSED),
    starterFn: async () => {
      throw new Error('spawn EACCES');
    },
  });
  assert.equal(result.state, 'failed');
  assert.equal(result.code, 'spawn_failed');
  assert.match(result.hint, /spawn EACCES/);
  assert.match(result.log_tail, /boom line/);
});

test('ensureService: Java exits early -> exited with classified MySQL hint', async (t) => {
  const { service, paths } = setupService(t);
  fs.writeFileSync(paths.logFile, 'java.sql.SQLException: Access denied for user \'root\'@\'localhost\'\n', 'utf8');
  const { nowFn, sleepFn } = fakeClock();
  const result = await ensureService({
    baseUrl: BASE,
    service,
    waitMs: 500,
    pollMs: 10,
    probeFn: seqProbe(REFUSED),
    starterFn: async (starterPaths) => {
      writePidFile(starterPaths, { pid: 6666 });
    },
    isAliveFn: () => false,
    nowFn,
    sleepFn,
  });
  assert.equal(result.state, 'failed');
  assert.equal(result.code, 'exited');
  assert.match(result.hint, /用户名或密码/);
  assert.match(result.log_tail, /Access denied/);
});

test('ensureService: no pid appears within grace -> no_pid with log hint', async (t) => {
  const { service, paths } = setupService(t);
  fs.writeFileSync(
    paths.bootLogFile,
    'Caused by: java.net.ConnectException: Connection refused (Connection refused)\n',
    'utf8',
  );
  const { nowFn, sleepFn } = fakeClock();
  const result = await ensureService({
    baseUrl: BASE,
    service,
    waitMs: 500,
    pollMs: 10,
    pidGraceMs: 15,
    probeFn: seqProbe(REFUSED),
    starterFn: async () => {},
    isAliveFn: () => true,
    nowFn,
    sleepFn,
  });
  assert.equal(result.state, 'failed');
  assert.equal(result.code, 'no_pid');
  assert.match(result.hint, /连接不上 MySQL/);
  assert.match(result.log_tail, /Connection refused/);
});

test('ensureService: alive but never ready -> timeout with log hint', async (t) => {
  const { service, paths } = setupService(t);
  fs.writeFileSync(paths.logFile, 'Web server failed to start. Port 8787 was already in use.\n', 'utf8');
  const { nowFn, sleepFn } = fakeClock();
  const result = await ensureService({
    baseUrl: BASE,
    service,
    waitMs: 30,
    pollMs: 10,
    probeFn: seqProbe(REFUSED),
    starterFn: async (starterPaths) => {
      writePidFile(starterPaths, { pid: 7777 });
    },
    isAliveFn: () => true,
    nowFn,
    sleepFn,
  });
  assert.equal(result.state, 'failed');
  assert.equal(result.code, 'timeout');
  assert.match(result.hint, /端口被其他程序占用/);
});

test('classifyHint covers the documented startup failures', () => {
  assert.match(classifyHint('Access denied for user'), /用户名或密码/);
  assert.match(classifyHint('Communications link failure'), /连接不上 MySQL/);
  assert.match(classifyHint('Connection refused'), /连接不上 MySQL/);
  assert.match(classifyHint('Address already in use'), /端口被其他程序占用/);
  assert.match(classifyHint('Unknown database worklog'), /数据库不存在/);
  assert.match(classifyHint('UnsupportedClassVersionError'), /Java 运行时/);
  assert.match(classifyHint('something else'), /服务启动失败/);
  assert.match(classifyHint(''), /服务启动失败/);
});

test('readLogTail: prefers logFile, falls back to boot log, caps lines and bytes', (t) => {
  const { paths } = setupService(t);
  const lines = Array.from({ length: 30 }, (_, i) => `log-line-${i + 1}`);
  fs.writeFileSync(paths.logFile, `${lines.join('\n')}\n`, 'utf8');
  const tail = readLogTail(paths, 15).split('\n');
  assert.equal(tail.length, 15);
  assert.equal(tail[0], 'log-line-16');
  assert.equal(tail[14], 'log-line-30');

  fs.rmSync(paths.logFile);
  fs.writeFileSync(paths.bootLogFile, 'boot-a\nboot-b\n', 'utf8');
  assert.equal(readLogTail(paths, 15), 'boot-a\nboot-b');
  assert.equal(readLogTail({ logFile: path.join(paths.dataDir, 'nope.log'), bootLogFile: path.join(paths.dataDir, 'nope2.log') }), '');
});

test('serviceStatus: running/stopped/degraded/port_conflict/stale across managed and repo modes', async (t) => {
  const { service, paths } = setupService(t);
  writePidFile(paths, { pid: 8888 });
  const alive = () => true;
  assert.deepEqual(
    await serviceStatus({ baseUrl: BASE, service, probeFn: seqProbe(READY), isAliveFn: alive }),
    { state: 'running', url: BASE, managed: true, pid: 8888 },
  );
  assert.deepEqual(await serviceStatus({ baseUrl: BASE, service, probeFn: seqProbe(REFUSED) }), {
    state: 'stopped',
    url: BASE,
    managed: true,
  });
  assert.equal(
    (await serviceStatus({ baseUrl: BASE, service, probeFn: seqProbe({ kind: 'foreign', status: 200 }) })).state,
    'degraded',
  );
  assert.equal(
    (await serviceStatus({ baseUrl: BASE, service, probeFn: seqProbe({ kind: 'foreign', status: 404 }) })).state,
    'port_conflict',
  );
  assert.equal(
    (await serviceStatus({ baseUrl: BASE, service: null, probeFn: seqProbe(READY) })).managed,
    false,
  );
  assert.equal(
    (await serviceStatus({ baseUrl: BASE, service: null, probeFn: seqProbe(REFUSED) })).state,
    'stopped',
  );

  const stale = await serviceStatus({
    baseUrl: BASE,
    service: { installDir: path.join(paths.installDir, 'gone'), dataRoot: paths.dataRoot },
    probeFn: seqProbe(READY),
  });
  assert.equal(stale.state, 'stale_service');
  assert.match(stale.hint, /重新运行安装包/);
});

test('stopService: unmanaged mode is a no-op', async () => {
  const result = await stopService({ service: null });
  assert.equal(result.state, 'not_running');
  assert.equal(result.code, 'unmanaged');
});

test('stopService: missing/dead/foreign pid file is cleaned without killing', async (t) => {
  const { service, paths } = setupService(t);
  let killed = [];
  const killFn = (pid) => killed.push(pid);

  assert.equal((await stopService({ service, killFn })).state, 'not_running');

  writePidFile(paths, { pid: 111 });
  const dead = await stopService({ service, killFn, isAliveFn: () => false });
  assert.equal(dead.state, 'not_running');
  assert.equal(fs.existsSync(paths.pidFile), false);
  assert.deepEqual(killed, []);

  writePidFile(paths, { pid: 222 });
  const foreign = await stopService({
    service,
    killFn,
    isAliveFn: () => true,
    verifyFn: () => '"C:\\Program Files\\nodejs\\node.exe" server.js',
  });
  assert.equal(foreign.state, 'not_running');
  assert.match(foreign.detail, /不是记工服务/);
  assert.equal(fs.existsSync(paths.pidFile), false);
  assert.deepEqual(killed, []);
});

test('stopService: refuses to kill when process identity cannot be verified', async (t) => {
  const { service, paths } = setupService(t);
  writePidFile(paths, { pid: 333 });
  let killed = [];
  const result = await stopService({
    service,
    killFn: (pid) => killed.push(pid),
    isAliveFn: () => true,
    verifyFn: () => {
      throw new Error('powershell missing');
    },
  });
  assert.equal(result.state, 'failed');
  assert.equal(result.code, 'cannot_verify');
  assert.equal(fs.existsSync(paths.pidFile), true);
  assert.deepEqual(killed, []);
});

test('stopService: verified worklog.jar process is killed and pid file removed', async (t) => {
  const { service, paths } = setupService(t);
  writePidFile(paths, { pid: 444 });
  let alive = true;
  const killed = [];
  const { nowFn, sleepFn } = fakeClock();
  const result = await stopService({
    service,
    isAliveFn: () => alive,
    verifyFn: (pid) => `"C:\\Apps\\worklog\\runtime\\jre\\bin\\java.exe" -jar C:\\Apps\\worklog\\worklog.jar`,
    killFn: (pid) => {
      killed.push(pid);
      alive = false;
    },
    sleepFn,
    nowFn,
  });
  assert.deepEqual(killed, [444]);
  assert.deepEqual(result, { state: 'stopped', pid: 444 });
  assert.equal(fs.existsSync(paths.pidFile), false);
  assert.equal(readPidFile(paths), null);
});

test('stopService: process that ignores kill ends as still_running and keeps pid file', async (t) => {
  const { service, paths } = setupService(t);
  writePidFile(paths, { pid: 555 });
  const killed = [];
  const { nowFn, sleepFn } = fakeClock();
  const result = await stopService({
    service,
    isAliveFn: () => true,
    verifyFn: () => 'java -jar worklog.jar',
    killFn: (pid) => killed.push(pid),
    sleepFn,
    nowFn,
    stopTimeoutMs: 300,
  });
  assert.deepEqual(killed, [555]);
  assert.equal(result.state, 'failed');
  assert.equal(result.code, 'still_running');
  assert.equal(fs.existsSync(paths.pidFile), true);
});
