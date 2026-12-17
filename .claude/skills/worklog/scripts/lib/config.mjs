// CLI configuration at ~/.worklog/config.json (override with WORKLOG_CONFIG).
// Unknown keys are preserved by saveConfig so installers can add fields safely.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

export function configFilePath() {
  return process.env.WORKLOG_CONFIG || path.join(os.homedir(), '.worklog', 'config.json');
}

export function expandHome(value) {
  if (typeof value !== 'string') return value;
  if (value.startsWith('~/') || value.startsWith('~\\')) {
    return path.join(os.homedir(), value.slice(2));
  }
  return value;
}

export function toPosixPath(value) {
  return String(value).replace(/\\/g, '/');
}

export function loadConfig(file = configFilePath()) {
  try {
    if (!fs.existsSync(file)) return {};
    const parsed = JSON.parse(fs.readFileSync(file, 'utf8'));
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {};
  } catch {
    return {};
  }
}

export function saveConfig(config, file = configFilePath()) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  const tmp = `${file}.tmp-${process.pid}`;
  fs.writeFileSync(tmp, `${JSON.stringify(config, null, 2)}\n`, 'utf8');
  fs.renameSync(tmp, file);
}

export function defaultBaseUrl() {
  return 'http://127.0.0.1:8787';
}

/**
 * Resolve base URL, auth file and the managed service block (or null in repo/dev mode).
 */
export function resolveSettings(config = loadConfig()) {
  const baseUrl = (
    process.env.WORKLOG_AGENT_URL ||
    config.base_url ||
    defaultBaseUrl()
  ).replace(/\/+$/, '');

  let service = null;
  const raw = config.service;
  if (raw && typeof raw === 'object' && typeof raw.install_dir === 'string' && raw.install_dir.trim()) {
    const dataRoot =
      typeof raw.data_root === 'string' && raw.data_root.trim()
        ? path.resolve(expandHome(raw.data_root))
        : path.join(os.homedir(), '.worklog');
    service = {
      installDir: path.resolve(expandHome(raw.install_dir)),
      dataRoot,
    };
  }

  const tokenFile = process.env.WORKLOG_TOKEN_FILE
    ? path.resolve(expandHome(process.env.WORKLOG_TOKEN_FILE))
    : config.token_file
      ? path.resolve(expandHome(config.token_file))
      : service
        ? path.join(service.dataRoot, 'data', 'agent-token')
        : path.join(os.homedir(), '.worklog', 'agent-token');

  return { baseUrl, tokenFile, service, config };
}

export function portOfUrl(baseUrl) {
  const url = new URL(baseUrl);
  if (url.port) return url.port;
  return url.protocol === 'https:' ? '443' : '80';
}
