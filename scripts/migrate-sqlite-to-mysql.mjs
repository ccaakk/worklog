#!/usr/bin/env node
// One-time migration of the earlier SQLite prototype database into local MySQL.
// Usage (from the project root): node scripts/migrate-sqlite-to-mysql.mjs [--sqlite backend/data/legacy/worklog.db] [--replace]
import { DatabaseSync } from 'node:sqlite';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';

const args = process.argv.slice(2);
function arg(name, fallback) {
  const index = args.indexOf(name);
  return index >= 0 && args[index + 1] ? args[index + 1] : fallback;
}
const sqlitePath = arg('--sqlite', process.env.WORKLOG_SQLITE || 'backend/data/legacy/worklog.db');
const replace = args.includes('--replace');
const dbName = process.env.WORKLOG_DB_NAME || 'worklog';
const dbHost = process.env.WORKLOG_DB_HOST || '127.0.0.1';
const dbPort = process.env.WORKLOG_DB_PORT || '3306';
const dbUser = process.env.WORKLOG_DB_USER || 'root';
const dbPassword = process.env.WORKLOG_DB_PASSWORD || '1234';

if (!fs.existsSync(sqlitePath)) {
  console.error(`找不到 SQLite 数据库：${sqlitePath}`);
  process.exit(1);
}

const sqlite = new DatabaseSync(sqlitePath, { readOnly: true });
const tables = [
  ['notes', ['id', 'raw_text', 'captured_at', 'captured_on', 'client_request_id'], { client_request_id: null }],
  ['proposals', ['id', 'note_id', 'attempt', 'status', 'summary', 'error', 'model', 'proposed_by', 'confirmed_via', 'created_at', 'decided_at'], { proposed_by: 'embedded', confirmed_via: null }],
  ['proposal_changes', ['id', 'proposal_id', 'position', 'change_json', 'decision'], {}],
  ['items', ['id', 'title', 'category', 'status', 'progress', 'progress_basis', 'created_at', 'updated_at', 'merged_into'], {}],
  ['item_events', ['id', 'item_id', 'occurred_on', 'recorded_at', 'kind', 'activity', 'patch_json', 'before_json', 'summary', 'evidence', 'note_id', 'proposal_id', 'actor'], {}],
  ['item_aliases', ['alias_id', 'item_id'], {}],
  ['reports', ['id', 'kind', 'period_start', 'period_end', 'version', 'generated_at', 'finalized_at', 'fingerprint', 'payload_json', 'markdown', 'file_path'], {}],
];

function literal(value) {
  if (value === null || value === undefined) return 'NULL';
  if (typeof value === 'number' || typeof value === 'bigint') return String(value);
  const text = String(value)
    .replace(/\\/g, '\\\\')
    .replace(/'/g, "''")
    .replace(/\0/g, '\\0')
    .replace(/\n/g, '\\n')
    .replace(/\r/g, '\\r');
  return `'${text}'`;
}

const lines = ['SET NAMES utf8mb4;', 'SET FOREIGN_KEY_CHECKS=0;'];
if (replace) {
  for (const [table] of [...tables].reverse()) lines.push(`TRUNCATE TABLE \`${table}\`;`);
}
let total = 0;
for (const [table, columns, defaults] of tables) {
  const existing = new Set(sqlite.prepare(`PRAGMA table_info(${table})`).all().map((column) => column.name));
  const rows = sqlite.prepare(`SELECT * FROM ${table}`).all();
  for (const row of rows) {
    const values = columns.map((column) => {
      if (existing.has(column)) return literal(row[column]);
      if (column in defaults) return literal(defaults[column]);
      return 'NULL';
    });
    lines.push(`INSERT INTO \`${table}\` (${columns.map((column) => `\`${column}\``).join(', ')}) VALUES (${values.join(', ')});`);
    total += 1;
  }
}
lines.push('SET FOREIGN_KEY_CHECKS=1;');
const sql = lines.join('\n') + '\n';

const result = spawnSync(
  'mysql',
  ['-h', dbHost, '-P', String(dbPort), '-u', dbUser, '--default-character-set=utf8mb4', dbName],
  { input: sql, encoding: 'utf8', env: { ...process.env, MYSQL_PWD: dbPassword }, maxBuffer: 64 * 1024 * 1024 },
);
if (result.status !== 0) {
  console.error(result.stderr || result.stdout || 'mysql 导入失败');
  process.exit(result.status ?? 1);
}
console.log(`已从 ${sqlitePath} 导入 ${total} 行到 MySQL 数据库 ${dbName}${replace ? '（已清空原表）' : ''}。`);
