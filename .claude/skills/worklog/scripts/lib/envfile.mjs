// Minimal KEY=VALUE env file helpers. No quoting, exports, or variable expansion:
// the value is everything after the first "=", trimmed. Node owns all parsing.
import fs from 'node:fs';

const KEY = /^[A-Za-z_][A-Za-z0-9_]*$/;

export const ENV_KEYS = [
  'WORKLOG_PORT',
  'WORKLOG_DB_HOST',
  'WORKLOG_DB_PORT',
  'WORKLOG_DB_NAME',
  'WORKLOG_DB_USER',
  'WORKLOG_DB_PASSWORD',
  'WORKLOG_MYSQLDUMP',
  'WORKLOG_TZ',
];

export const ENV_DEFAULTS = {
  WORKLOG_PORT: '8787',
  WORKLOG_DB_HOST: '127.0.0.1',
  WORKLOG_DB_PORT: '3306',
  WORKLOG_DB_NAME: 'worklog',
  WORKLOG_DB_USER: 'root',
  WORKLOG_DB_PASSWORD: '1234',
  WORKLOG_MYSQLDUMP: 'mysqldump',
  WORKLOG_TZ: '',
};

export function parseEnvFile(text) {
  const result = {};
  const source = String(text ?? '').replace(/^﻿/, '');
  for (const rawLine of source.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const eq = line.indexOf('=');
    if (eq <= 0) continue;
    const key = line.slice(0, eq).trim();
    if (!KEY.test(key)) continue;
    result[key] = line.slice(eq + 1).trim();
  }
  return result;
}

export function readEnvFile(filePath) {
  try {
    return parseEnvFile(fs.readFileSync(filePath, 'utf8'));
  } catch {
    return {};
  }
}

export function renderEnvFile(values) {
  const keys = [...ENV_KEYS, ...Object.keys(values).filter((key) => KEY.test(key) && !ENV_KEYS.includes(key))];
  const lines = [
    '# 记工（worklog）数据库与端口配置。',
    '# 格式：KEY=VALUE；值不要加引号，也不支持变量展开。修改后重新运行“配置记工数据库”或重启服务。',
  ];
  for (const key of keys) {
    if (!(key in values)) continue;
    lines.push(`${key}=${values[key] ?? ''}`);
  }
  return `${lines.join('\r\n')}\r\n`;
}

export function writeEnvFileAtomic(filePath, values) {
  fs.mkdirSync(pathDirname(filePath), { recursive: true });
  const tmp = `${filePath}.tmp-${process.pid}`;
  fs.writeFileSync(tmp, renderEnvFile(values), 'utf8');
  fs.renameSync(tmp, filePath);
}

function pathDirname(filePath) {
  const index = Math.max(filePath.lastIndexOf('/'), filePath.lastIndexOf('\\'));
  return index > 0 ? filePath.slice(0, index) : '.';
}
