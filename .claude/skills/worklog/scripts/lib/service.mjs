// Managed local service: probe, start with bundled JRE, status, stop.
// All state lives under install_dir (program) and data_root (user data).
import fs from 'node:fs';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { portOfUrl } from './config.mjs';
import { readEnvFile } from './envfile.mjs';

export const APP_MARKER = 'worklog-agent';
export const DEFAULT_CLI_PATH = path.resolve(fileURLToPath(new URL('../worklog.mjs', import.meta.url)));

export function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

export function connectionErrorCode(error) {
  return error?.cause?.code || error?.code || null;
}

export function deriveServicePaths(service) {
  const installDir = path.resolve(service.installDir);
  const dataRoot = path.resolve(service.dataRoot);
  const dataDir = path.join(dataRoot, 'data');
  return {
    installDir,
    dataRoot,
    jar: path.join(installDir, 'worklog.jar'),
    java: path.join(installDir, 'runtime', 'jre', 'bin', 'java.exe'),
    node: path.join(installDir, 'runtime', 'node', 'node.exe'),
    envExample: path.join(installDir, 'config', 'worklog.env.example'),
    envFile: path.join(dataRoot, 'worklog.env'),
    dataDir,
    reportDir: path.join(dataRoot, 'reports'),
    backupDir: path.join(dataDir, 'backups'),
    tokenFile: path.join(dataDir, 'agent-token'),
    logFile: path.join(dataDir, 'worklog.log'),
    bootLogFile: path.join(dataDir, 'worklog-boot.log'),
    pidFile: path.join(dataDir, 'worklog.pid'),
  };
}

export function missingInstallFiles(paths) {
  const missing = [];
  if (!fs.existsSync(paths.jar)) missing.push('worklog.jar');
  if (!fs.existsSync(paths.java)) missing.push('runtime/jre/bin/java.exe');
  if (!fs.existsSync(paths.envFile)) missing.push(paths.envFile);
  return missing;
}

export function staleServiceResult(baseUrl, paths, missing) {
  return {
    state: 'failed',
    code: 'stale_service',
    url: baseUrl,
    hint:
      '安装文件不完整或安装目录已移动。请到新的安装目录运行“修复ClaudeCode集成.cmd”，' +
      '或从开始菜单运行“修复 Claude Code 集成”/重新运行安装包。' +
      `缺少：${missing.join('、')}`,
  };
}

export async function probeHealth(baseUrl, { timeoutMs = 1500, fetchImpl = fetch } = {}) {
  let response;
  try {
    response = await fetchImpl(`${baseUrl}/api/status`, {
      headers: { Accept: 'application/json' },
      signal: AbortSignal.timeout(timeoutMs),
    });
  } catch (error) {
    const code = connectionErrorCode(error);
    if (code === 'ECONNREFUSED') {
      return { kind: 'refused', code, message: error instanceof Error ? error.message : String(error) };
    }
    return {
      kind: 'unreachable',
      code,
      timeout: error?.name === 'TimeoutError' || error?.name === 'AbortError' || code === 'ABORT_ERR',
      message: error instanceof Error ? error.message : String(error),
    };
  }
  let data = null;
  try {
    data = await response.json();
  } catch {
    data = null;
  }
  if (response.ok && data && typeof data === 'object' && data.app === APP_MARKER) {
    return { kind: 'ready', status: response.status, data };
  }
  return { kind: 'foreign', status: response.status, data };
}

function readTailLines(file, maxBytes = 131072) {
  try {
    const stat = fs.statSync(file);
    const start = Math.max(0, stat.size - maxBytes);
    const length = stat.size - start;
    if (length <= 0) return [];
    const fd = fs.openSync(file, 'r');
    try {
      const buffer = Buffer.alloc(length);
      fs.readSync(fd, buffer, 0, length, start);
      return buffer.toString('utf8').split(/\r?\n/).filter((line) => line.length > 0);
    } finally {
      fs.closeSync(fd);
    }
  } catch {
    return [];
  }
}

export function readLogTail(paths, maxLines = 15) {
  const logLines = readTailLines(paths.logFile);
  const bootLines = readTailLines(paths.bootLogFile);
  const lines = logLines.length > 0 ? logLines : bootLines;
  return lines.slice(-maxLines).join('\n');
}

export function readAllLogs(paths) {
  return [...readTailLines(paths.logFile, 262144), ...readTailLines(paths.bootLogFile, 262144)].join('\n');
}

export function classifyHint(logText) {
  const text = String(logText || '');
  if (/sqlite|unable to open database file|attempt to write a readonly database|disk i\/o error/i.test(text)) {
    return '无法打开或写入本机数据文件。请检查数据目录（默认 %USERPROFILE%\\.worklog\\data）的权限、磁盘空间，或文件是否被其他程序占用。';
  }
  if (/port \d+ was already in use|address already in use|bindexception/i.test(text)) {
    return '端口被其他程序占用。请关闭占用端口的程序，或运行“配置记工端口”换一个端口。';
  }
  if (/需要 java 21|unsupportedclassversionerror|class file version/i.test(text)) {
    return '内置 Java 运行时与程序不匹配，请重新运行安装包。';
  }
  return '服务启动失败。请查看日志尾部，或运行“配置记工端口”检查端口设置。';
}

export function readPidFile(paths) {
  try {
    const parsed = JSON.parse(fs.readFileSync(paths.pidFile, 'utf8'));
    const pid = Number(parsed?.pid);
    return Number.isInteger(pid) && pid > 0 ? { ...parsed, pid } : null;
  } catch {
    return null;
  }
}

export function writePidFile(paths, info) {
  fs.mkdirSync(paths.dataDir, { recursive: true });
  fs.writeFileSync(paths.pidFile, `${JSON.stringify(info, null, 2)}\n`, 'utf8');
}

export function removePidFile(paths) {
  try {
    fs.rmSync(paths.pidFile, { force: true });
  } catch {
    // Best effort.
  }
}

export function isProcessAlive(pid) {
  try {
    process.kill(pid, 0);
    return true;
  } catch (error) {
    return error?.code === 'EPERM';
  }
}

export function defaultVerifyCommandLine(pid) {
  const script = `(Get-CimInstance Win32_Process -Filter "ProcessId = ${Number(pid)}").CommandLine`;
  const result = spawnSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script], {
    encoding: 'utf8',
    windowsHide: true,
    timeout: 10000,
  });
  if (result.error) throw result.error;
  if (result.status !== 0) return '';
  return (result.stdout || '').trim();
}

export function isWorklogCommandLine(commandLine) {
  return String(commandLine || '').toLowerCase().includes('worklog.jar');
}

/**
 * Find java processes running this install's worklog.jar (fallback when the pid file is missing
 * or stale). Matching happens inside PowerShell and only PIDs are printed, so non-ASCII install
 * paths survive the console codepage.
 */
export function findServicePids(paths) {
  if (process.platform !== 'win32') return [];
  const escapedJar = paths.jar.replace(/'/g, "''");
  const script =
    `$jar = '${escapedJar}'.Replace([char]92, '/').ToLower(); ` +
    "Get-CimInstance Win32_Process -Filter \"Name = 'java.exe'\" | " +
    "Where-Object { $_.CommandLine -and $_.CommandLine.Replace([char]92, '/').ToLower().Contains($jar) } | " +
    'ForEach-Object { $_.ProcessId }';
  const result = spawnSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script], {
    encoding: 'utf8',
    windowsHide: true,
    timeout: 10000,
  });
  if (result.error) throw result.error;
  if (result.status !== 0) return [];
  return String(result.stdout || '')
    .split(/\r?\n/)
    .map((line) => Number(line.trim()))
    .filter((pid) => Number.isInteger(pid) && pid > 0);
}

const START_LOCK_STALE_MS = 120000;

function startLockFile(paths) {
  return path.join(paths.dataDir, 'worklog.start.lock');
}

function tryAcquireStartLock(lockFile) {
  try {
    const fd = fs.openSync(lockFile, 'wx');
    try {
      fs.writeFileSync(fd, JSON.stringify({ pid: process.pid, started_at: new Date().toISOString() }));
    } finally {
      fs.closeSync(fd);
    }
    return true;
  } catch (error) {
    if (error?.code === 'EEXIST') return false;
    throw error;
  }
}

function releaseStartLock(lockFile) {
  try {
    fs.rmSync(lockFile, { force: true });
  } catch {
    // Best effort.
  }
}

function startLockIsStale(lockFile, isAliveFn) {
  try {
    const info = JSON.parse(fs.readFileSync(lockFile, 'utf8'));
    const holder = Number(info?.pid);
    if (!Number.isInteger(holder) || holder <= 0) return true;
    if (!isAliveFn(holder)) return true;
    return Date.now() - fs.statSync(lockFile).mtimeMs > START_LOCK_STALE_MS;
  } catch {
    return true;
  }
}

function cleanInheritedEnv(sourceEnv) {
  const clean = {};
  for (const [key, value] of Object.entries(sourceEnv)) {
    if (key.startsWith('WORKLOG_') || key.startsWith('LOGGING_')) continue;
    clean[key] = value;
  }
  return clean;
}

/**
 * Internal foreground step: parse the env file, derive paths, launch Java detached,
 * record the real Java PID and exit. Never logs to stdout; errors go to the boot log.
 */
export function runManagedService({ baseUrl, service, cliPath = DEFAULT_CLI_PATH }) {
  const paths = deriveServicePaths(service);
  const missing = missingInstallFiles(paths);
  if (missing.length > 0) {
    throw new Error(`stale service: missing ${missing.join(', ')}`);
  }
  const envFileValues = readEnvFile(paths.envFile);
  const port = portOfUrl(baseUrl);
  const envPort = String(envFileValues.WORKLOG_PORT ?? '').trim() || '8787';
  if (envPort !== port) {
    throw new Error(`端口配置不一致：config.json=${port}，worklog.env=${envPort}`);
  }
  const env = {
    ...cleanInheritedEnv(process.env),
    ...envFileValues,
    WORKLOG_PORT: port,
    WORKLOG_DATA_DIR: paths.dataDir,
    WORKLOG_REPORT_DIR: paths.reportDir,
    WORKLOG_BACKUP_DIR: paths.backupDir,
    WORKLOG_TOKEN_FILE: paths.tokenFile,
    LOGGING_FILE_NAME: paths.logFile,
  };
  fs.mkdirSync(paths.dataDir, { recursive: true });
  fs.mkdirSync(paths.reportDir, { recursive: true });
  fs.mkdirSync(paths.backupDir, { recursive: true });

  const fd = fs.openSync(paths.bootLogFile, 'a');
  let child;
  try {
    child = spawn(paths.java, ['-jar', paths.jar], {
      cwd: paths.installDir,
      env,
      detached: true,
      windowsHide: true,
      stdio: ['ignore', fd, fd],
    });
  } finally {
    fs.closeSync(fd);
  }
  if (!child || !child.pid) {
    throw new Error('无法启动 Java 进程');
  }
  const info = {
    pid: child.pid,
    jar: paths.jar,
    cli_path: cliPath,
    started_at: new Date().toISOString(),
  };
  writePidFile(paths, info);
  child.on('error', (error) => {
    try {
      fs.appendFileSync(paths.bootLogFile, `\n[service _run] Java spawn error: ${error.message}\n`, 'utf8');
    } catch {
      // Ignore logging failures.
    }
  });
  child.unref();
  return info;
}

function defaultStarter(paths, baseUrl, { cliPath = DEFAULT_CLI_PATH } = {}) {
  // `_run` re-reads the same config (WORKLOG_CONFIG is inherited) and writes the pid file.
  const child = spawn(process.execPath, [cliPath, 'service', '_run'], {
    detached: true,
    windowsHide: true,
    stdio: 'ignore',
    env: process.env,
  });
  child.unref();
  return child;
}

function failFromProbe(head, baseUrl) {
  const url = baseUrl;
  if (head.kind === 'foreign') {
    if (head.status === 200) {
      return {
        state: 'failed',
        code: 'foreign_service',
        url,
        hint: `端口 ${portOfUrl(baseUrl)} 已被另一个程序占用（它不是记工服务）。请关闭该程序，或运行“配置记工数据库”换一个端口。`,
      };
    }
    return {
      state: 'failed',
      code: 'port_conflict',
      url,
      hint: `端口 ${portOfUrl(baseUrl)} 上的服务返回 HTTP ${head.status}，没有正常提供记工接口。请关闭占用端口的程序，或运行“配置记工数据库”换端口。`,
    };
  }
  return {
    state: 'failed',
    code: 'unreachable',
    url,
    hint: head.timeout
      ? '本机 8787 端口上的服务没有响应（等待超时）。请检查是否有程序占用端口，或稍后重试。'
      : '连不上本机服务，也无法确认端口状态。请稍后重试，或运行“配置记工数据库”检查端口。',
  };
}

/**
 * Ensure the local service is running. Idempotent; only starts on ECONNREFUSED.
 */
export async function ensureService({
  baseUrl,
  service,
  waitMs = 45000,
  pollMs = 400,
  pidGraceMs = 8000,
  probeFn = probeHealth,
  starterFn = defaultStarter,
  readPidFn = readPidFile,
  isAliveFn = isProcessAlive,
  verifyFn = defaultVerifyCommandLine,
  sleepFn = sleep,
  logTailFn = readLogTail,
  removePidFn = removePidFile,
  nowFn = Date.now,
} = {}) {
  if (!service) {
    return { state: 'unmanaged', url: baseUrl };
  }
  const paths = deriveServicePaths(service);
  const missing = missingInstallFiles(paths);
  if (missing.length > 0) {
    return staleServiceResult(baseUrl, paths, missing);
  }
  const envFileValues = readEnvFile(paths.envFile);
  const port = portOfUrl(baseUrl);
  const envPort = String(envFileValues.WORKLOG_PORT ?? '').trim() || '8787';
  if (envPort !== port) {
    return {
      state: 'failed',
      code: 'port_mismatch',
      url: baseUrl,
      hint: `配置不一致：安装配置使用端口 ${port}，worklog.env 使用 ${envPort}。请运行“配置记工数据库”或从开始菜单运行“修复 Claude Code 集成”。`,
    };
  }

  const head = await probeFn(baseUrl);
  if (head.kind === 'ready') {
    return alreadyRunningResult(baseUrl, paths, readPidFn, isAliveFn);
  }
  if (head.kind !== 'refused') {
    return failFromProbe(head, baseUrl);
  }

  // Serialize concurrent starts (installer postinstall, desktop icon, CLI auto-ensure): whoever
  // holds the lock launches the JVM, the others wait for health instead of spawning a duplicate.
  const lockFile = startLockFile(paths);
  const lockDeadline = nowFn() + waitMs;
  let acquired = false;
  while (nowFn() < lockDeadline) {
    if (tryAcquireStartLock(lockFile)) {
      acquired = true;
      break;
    }
    if (startLockIsStale(lockFile, isAliveFn)) {
      releaseStartLock(lockFile);
      continue;
    }
    await sleepFn(pollMs);
    const probe = await probeFn(baseUrl);
    if (probe.kind === 'ready') {
      return alreadyRunningResult(baseUrl, paths, readPidFn, isAliveFn);
    }
    if (probe.kind !== 'refused' && probe.kind !== 'unreachable') {
      return failFromProbe(probe, baseUrl);
    }
  }
  if (!acquired) {
    const logTail = logTailFn(paths);
    return {
      state: 'failed',
      code: 'timeout',
      url: baseUrl,
      hint: classifyHint(readAllLogs(paths) || logTail),
      log_tail: logTail,
    };
  }

  try {
    // An instance started by a previous invocation may still be booting: its pid is alive and
    // belongs to worklog.jar, so wait for it instead of spawning a second JVM (which would lose
    // the port race and leave the pid file pointing at a dead process).
    const existing = readPidFn(paths);
    let bootingPid = null;
    if (existing?.pid) {
      if (isAliveFn(existing.pid)) {
        let verified = true;
        try {
          verified = isWorklogCommandLine(verifyFn(existing.pid));
        } catch {
          // Cannot verify identity: assume it is our booting instance rather than risk a duplicate.
          verified = true;
        }
        if (verified) bootingPid = existing.pid;
        else removePidFn(paths);
      } else {
        removePidFn(paths);
      }
    }
    if (bootingPid) {
      const probe = await pollUntilReady({ baseUrl, deadline: nowFn() + waitMs, pollMs, probeFn, sleepFn, nowFn });
      if (probe?.kind === 'ready') {
        return { state: 'already_running', url: baseUrl, pid: bootingPid };
      }
      if (probe) return failFromProbe(probe, baseUrl);
      const logTail = logTailFn(paths);
      return {
        state: 'failed',
        code: 'timeout',
        url: baseUrl,
        hint: classifyHint(readAllLogs(paths) || logTail),
        log_tail: logTail,
      };
    }

    try {
      await starterFn(paths, baseUrl);
    } catch (error) {
      const logTail = logTailFn(paths);
      return {
        state: 'failed',
        code: 'spawn_failed',
        url: baseUrl,
        hint: `无法启动本机服务进程：${error instanceof Error ? error.message : String(error)}`,
        log_tail: logTail,
      };
    }

    const startedAt = nowFn();
    const pidDeadline = startedAt + Math.min(pidGraceMs, waitMs);
    while (nowFn() - startedAt < waitMs) {
      await sleepFn(pollMs);
      const probe = await probeFn(baseUrl);
      if (probe.kind === 'ready') {
        const info = readPidFn(paths);
        return {
          state: 'started',
          url: baseUrl,
          pid: info && isAliveFn(info.pid) ? info.pid : null,
        };
      }
      const info = readPidFn(paths);
      if (info?.pid) {
        if (!isAliveFn(info.pid)) {
          await sleepFn(300);
          const logTail = logTailFn(paths);
          return {
            state: 'failed',
            code: 'exited',
            url: baseUrl,
            hint: classifyHint(readAllLogs(paths) || logTail),
            log_tail: logTail,
          };
        }
      } else if (nowFn() >= pidDeadline) {
        const logTail = logTailFn(paths);
        return {
          state: 'failed',
          code: 'no_pid',
          url: baseUrl,
          hint: classifyHint(readAllLogs(paths) || logTail),
          log_tail: logTail,
        };
      }
    }
    const logTail = logTailFn(paths);
    return {
      state: 'failed',
      code: 'timeout',
      url: baseUrl,
      hint: classifyHint(readAllLogs(paths) || logTail),
      log_tail: logTail,
    };
  } finally {
    releaseStartLock(lockFile);
  }
}

function alreadyRunningResult(baseUrl, paths, readPidFn, isAliveFn) {
  const info = readPidFn(paths);
  return {
    state: 'already_running',
    url: baseUrl,
    pid: info && isAliveFn(info.pid) ? info.pid : null,
  };
}

async function pollUntilReady({ baseUrl, deadline, pollMs, probeFn, sleepFn, nowFn }) {
  while (nowFn() < deadline) {
    await sleepFn(pollMs);
    const probe = await probeFn(baseUrl);
    if (probe.kind === 'ready') return probe;
    if (probe.kind !== 'refused' && probe.kind !== 'unreachable') return probe;
  }
  return null;
}

export async function serviceStatus({
  baseUrl,
  service,
  probeFn = probeHealth,
  readPidFn = readPidFile,
  isAliveFn = isProcessAlive,
} = {}) {
  let paths = null;
  if (service) {
    paths = deriveServicePaths(service);
    const missing = missingInstallFiles(paths);
    if (missing.length > 0) {
      return { state: 'stale_service', code: 'stale_service', url: baseUrl, managed: true, hint: staleServiceResult(baseUrl, paths, missing).hint };
    }
  }
  const head = await probeFn(baseUrl);
  if (head.kind === 'ready') {
    let pid = null;
    if (paths) {
      const info = readPidFn(paths);
      pid = info && isAliveFn(info.pid) ? info.pid : null;
    }
    return { state: 'running', url: baseUrl, managed: Boolean(service), pid };
  }
  if (head.kind === 'refused') {
    return { state: 'stopped', url: baseUrl, managed: Boolean(service) };
  }
  if (head.kind === 'foreign') {
    return {
      state: head.status === 200 ? 'degraded' : 'port_conflict',
      url: baseUrl,
      managed: Boolean(service),
      http_status: head.status,
    };
  }
  return { state: 'degraded', url: baseUrl, managed: Boolean(service), timeout: Boolean(head.timeout) };
}

export async function stopService({
  service,
  readPidFn = readPidFile,
  isAliveFn = isProcessAlive,
  verifyFn = defaultVerifyCommandLine,
  findPidsFn = findServicePids,
  killFn = (pid) => process.kill(pid),
  removePidFn = removePidFile,
  sleepFn = sleep,
  nowFn = Date.now,
  stopTimeoutMs = 5000,
} = {}) {
  if (!service) {
    return { state: 'not_running', code: 'unmanaged', detail: '当前是开发模式（未配置托管服务），没有可停止的托管进程。' };
  }
  const paths = deriveServicePaths(service);
  const targets = [];
  const addTarget = (pid) => {
    if (Number.isInteger(pid) && pid > 0 && !targets.includes(pid)) targets.push(pid);
  };

  let staleDetail = '';
  const info = readPidFn(paths);
  if (info?.pid) {
    if (!isAliveFn(info.pid)) {
      removePidFn(paths);
      staleDetail = `pid 文件已过期（进程 ${info.pid} 已退出），已清理。`;
    } else {
      let commandLine = '';
      try {
        commandLine = String(verifyFn(info.pid) || '');
      } catch (error) {
        return {
          state: 'failed',
          code: 'cannot_verify',
          hint: `无法确认进程 ${info.pid} 的身份，未终止它：${error instanceof Error ? error.message : String(error)}`,
        };
      }
      if (isWorklogCommandLine(commandLine)) {
        addTarget(info.pid);
      } else {
        removePidFn(paths);
        staleDetail = `pid 文件已过期（进程 ${info.pid} 不是记工服务），已清理。`;
      }
    }
  }

  // Fallback when the pid file is missing or stale (e.g. a concurrent start lost the port race
  // and overwrote it): look for java processes running this install's worklog.jar.
  let discovered = [];
  try {
    discovered = findPidsFn(paths) || [];
  } catch (error) {
    if (targets.length === 0) {
      return {
        state: 'failed',
        code: 'cannot_discover',
        hint: `无法查找记工服务进程：${error instanceof Error ? error.message : String(error)}`,
      };
    }
  }
  for (const pid of discovered) {
    const candidate = Number(pid);
    if (!Number.isInteger(candidate) || candidate <= 0 || targets.includes(candidate)) continue;
    let commandLine = '';
    try {
      commandLine = String(verifyFn(candidate) || '');
    } catch (error) {
      return {
        state: 'failed',
        code: 'cannot_verify',
        hint: `无法确认进程 ${candidate} 的身份，未终止它：${error instanceof Error ? error.message : String(error)}`,
      };
    }
    if (isWorklogCommandLine(commandLine)) addTarget(candidate);
  }

  if (targets.length === 0) {
    return staleDetail ? { state: 'not_running', detail: staleDetail } : { state: 'not_running' };
  }

  for (const pid of targets) {
    try {
      killFn(pid);
    } catch (error) {
      if (error?.code !== 'ESRCH') {
        return {
          state: 'failed',
          code: 'kill_failed',
          hint: `无法停止进程 ${pid}：${error instanceof Error ? error.message : String(error)}`,
        };
      }
    }
  }
  const deadline = nowFn() + stopTimeoutMs;
  while (nowFn() < deadline) {
    await sleepFn(150);
    if (targets.every((pid) => !isAliveFn(pid))) {
      removePidFn(paths);
      return { state: 'stopped', pid: targets[0] };
    }
  }
  return {
    state: 'failed',
    code: 'still_running',
    hint: `已请求停止进程 ${targets.join('、')}，但它仍在运行。请稍后重试或在任务管理器中结束它。`,
  };
}
