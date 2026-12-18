#!/usr/bin/env node
/**
 * Worklog agent CLI. Talks only to the token-protected local HTTP API.
 * It never opens the browser, touches the database, or combines proposal and confirmation.
 * In installer mode it may start the local managed service on demand.
 */
import fs from 'node:fs';
import crypto from 'node:crypto';
import { loadConfig, resolveSettings as resolveBaseSettings } from './lib/config.mjs';
import {
  connectionErrorCode,
  deriveServicePaths,
  ensureService,
  runManagedService,
  serviceStatus,
  stopService,
} from './lib/service.mjs';

class CliError extends Error {
  constructor(message, status = 0) {
    super(message);
    this.status = status;
    this.transport = false;
    this.connectionRefused = false;
  }
}

function resolveSettings() {
  return resolveBaseSettings(loadConfig());
}

function readToken(settings) {
  let token = process.env.WORKLOG_TOKEN || '';
  if (!token) {
    try {
      token = fs.readFileSync(settings.tokenFile, 'utf8').trim();
    } catch {
      token = '';
    }
  }
  return token;
}

function requireToken(settings) {
  const token = readToken(settings);
  if (!token) {
    if (settings.service) {
      throw new CliError(
        `读不到代理 token：${settings.tokenFile}。本机服务可能还没有完成首次启动，请稍后重试；若仍失败，请查看 ${settings.service.dataRoot}\\data\\worklog.log。`,
      );
    }
    throw new CliError(
      `读不到代理 token：${settings.tokenFile}。请先启动 Java 后端并运行安装脚本，或用 WORKLOG_TOKEN_FILE 指定 token 文件。`,
    );
  }
  if (token.length < 16) {
    throw new CliError('代理 token 无效。请检查 ~/.worklog/config.json 或 WORKLOG_TOKEN_FILE。');
  }
  return token;
}

function serviceFailureMessage(result) {
  const lines = [
    result.hint ||
      `本机服务没有就绪（${result.code || result.state || 'unknown'}）。请运行“配置记工端口”检查端口设置，或查看数据文件是否可写。`,
  ];
  if (result.log_tail) {
    lines.push(`日志尾部：\n${result.log_tail}`);
  }
  return lines.join('\n');
}

function serviceFailure(result) {
  return new CliError(serviceFailureMessage(result));
}

async function ensureManaged(settings, waitMs = 45000) {
  try {
    return await ensureService({ baseUrl: settings.baseUrl, service: settings.service, waitMs });
  } catch (error) {
    return {
      state: 'failed',
      code: 'ensure_error',
      url: settings.baseUrl,
      hint: `检查本机服务时出错：${error instanceof Error ? error.message : String(error)}`,
    };
  }
}

async function sendRequest(settings, token, method, route, body) {
  let response;
  try {
    response = await fetch(settings.baseUrl + route, {
      method,
      headers: {
        Authorization: `Bearer ${token}`,
        ...(body !== undefined ? { 'Content-Type': 'application/json; charset=utf-8' } : {}),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: AbortSignal.timeout(20000),
    });
  } catch (error) {
    const wrapped = new CliError(
      `连不上本机 worklog 服务（${settings.baseUrl}）：${error instanceof Error ? error.message : String(error)}`,
    );
    wrapped.transport = true;
    wrapped.connectionRefused = connectionErrorCode(error) === 'ECONNREFUSED';
    throw wrapped;
  }
  const text = await response.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = text;
  }
  if (!response.ok) {
    const message =
      data && typeof data === 'object' && typeof data.error === 'string'
        ? data.error
        : `请求失败（HTTP ${response.status}）`;
    throw new CliError(message, response.status);
  }
  return data;
}

async function request(method, route, body) {
  let settings = resolveSettings();
  const managed = Boolean(settings.service);

  // First run (or a cleaned data dir): no token yet, so the service must be started first.
  if (managed && !readToken(settings)) {
    const ensured = await ensureManaged(settings);
    if (ensured.state === 'failed') throw serviceFailure(ensured);
    settings = resolveSettings();
  }

  const token = requireToken(settings);
  try {
    return await sendRequest(settings, token, method, route, body);
  } catch (error) {
    if (!(error instanceof CliError) || !error.transport) throw error;
    if (!managed) {
      throw new CliError(
        `${error.message}。请确认 Java 后端已启动。`,
        error.status,
      );
    }
    if (!error.connectionRefused) {
      throw new CliError(
        `${error.message}。服务没有响应，本次不自动重启；请稍后重试，或查看 ${settings.service.dataRoot}\\data\\worklog.log。`,
      );
    }

    // Only an immediate connection refusal is safe to start-and-retry once.
    const ensured = await ensureManaged(settings);
    if (ensured.state === 'failed') throw serviceFailure(ensured);
    settings = resolveSettings();
    const freshToken = requireToken(settings);
    try {
      return await sendRequest(settings, freshToken, method, route, body);
    } catch (retryError) {
      if (retryError instanceof CliError && retryError.transport) {
        throw new CliError(
          `${retryError.message}。服务刚启动但仍未响应，请稍后重试；若持续失败，请运行“配置记工数据库”检查设置。`,
        );
      }
      throw retryError;
    }
  }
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
  return { positional, flags };
}

function readJsonBody(flags, label = 'JSON 请求体') {
  try {
    if (typeof flags.file === 'string') {
      return JSON.parse(fs.readFileSync(flags.file, 'utf8'));
    }
    if (flags.stdin) {
      const raw = fs.readFileSync(0, 'utf8');
      if (!raw.trim()) throw new Error('empty stdin');
      return JSON.parse(raw);
    }
  } catch (error) {
    throw new CliError(`无法读取${label}：${error instanceof Error ? error.message : String(error)}`);
  }
  throw new CliError(`需要通过 --stdin（heredoc）或 --file 提供${label}`);
}

function enc(value) {
  return encodeURIComponent(value);
}

function parseWait(value) {
  if (value === undefined || value === true) return 45000;
  const wait = Number(value);
  if (!Number.isFinite(wait) || wait < 1000) {
    throw new CliError('--wait 需要不小于 1000 的毫秒数', 2);
  }
  return Math.min(wait, 120000);
}

const help = `worklog CLI（只访问本机代理接口）

  service ensure [--wait 45000]（安装版：启动本机服务；开发版返回 unmanaged）
  service status
  service stop
  status（获取服务状态与今天日期）
  inbox [--limit 30]
  pending [--limit 30]
  note <note-id>
  notes --start YYYY-MM-DD --end YYYY-MM-DD [--limit 100] [--after <note-id>] [--include-ignored]（按日期列出原话；结束日不含）
  save-note --stdin <<'JSON'  JSON: {"text":"原话","client_request_id":"可选"}
  search --stdin <<'JSON'     JSON: {"q":"关键词","limit":12}
  search-notes --stdin <<'JSON'  JSON: {"q":"关键词","limit":20}（原话全文检索）
  stale [--days 14] [--limit 20] [--as-of YYYY-MM-DD]（搁置清单：很久没推进的事项；--as-of 取该日期之前（不含）的状态）
  items [--as-of YYYY-MM-DD]（全部未合并事项；--as-of 取该日期之前（不含）的期末状态，不传为当前）
  ignore-note <note-id>
  unignore-note <note-id>
  timeline <item-id> [--limit 100] [--before <event-id>]
  brief <item-id> [--limit 50]（需求提示卡：事项+说明+最近事件+来源原话）
  submit-proposal <note-id> --stdin <<'JSON'  JSON: {"summary":"...","changes":[...]}
  proposal <proposal-id>
  confirm <proposal-id> --all
  confirm <proposal-id> --stdin <<'JSON'      JSON: {"changes":[{"id":"...","accept":true,...}]}
  discard <proposal-id>
  merge-preview <source-id> <target-id>
  merge <source-id> <target-id> [--date YYYY-MM-DD]
  report-preview [--preset this_week|last_week|this_month|last_month|custom] [--start YYYY-MM-DD --end YYYY-MM-DD]
  report-finalize --stdin <<'JSON'  JSON: {"preset":"this_week","start":"...","end":"...","expected_fingerprint":"..."}
  report-skills（查看日报/周报/月报报告 skill 的导入状态与默认骨架）
  import-report-skill <daily|weekly|monthly> --file <md 文件>（或用 --stdin 传 {"content":"..."}）
  remind --stdin <<'JSON'        JSON: {"text":"提醒内容","remind_at":"2026-12-19T15:00:00+08:00","repeat_kind":"none|daily|weekly|monthly","repeat_weekday":1..7,"repeat_day":1..31}
  reminders [--all]（待提醒列表；--all 含已完成/已取消）
  done-reminder <reminder-id>（完成/结束提醒）
  cancel-reminder <reminder-id>（取消提醒）
`;

async function main() {
  const { positional, flags } = parseArgs(process.argv.slice(2));
  const command = positional[0];
  if (!command || command === 'help' || flags.help) {
    process.stdout.write(help);
    return;
  }

  switch (command) {
    case 'service': {
      const action = positional[1];
      const settings = resolveSettings();
      if (action === 'ensure') {
        const waitMs = parseWait(flags.wait);
        const result = await ensureService({
          baseUrl: settings.baseUrl,
          service: settings.service,
          waitMs,
        });
        process.stdout.write(JSON.stringify(result) + '\n');
        return;
      }
      if (action === 'status') {
        const result = await serviceStatus({
          baseUrl: settings.baseUrl,
          service: settings.service,
        });
        process.stdout.write(JSON.stringify(result) + '\n');
        return;
      }
      if (action === 'stop') {
        const result = await stopService({ service: settings.service });
        process.stdout.write(JSON.stringify(result) + '\n');
        return;
      }
      if (action === '_run') {
        if (!settings.service) {
          throw new CliError('service _run 只能在安装版托管模式下使用', 2);
        }
        try {
          runManagedService({ baseUrl: settings.baseUrl, service: settings.service });
        } catch (error) {
          try {
            const paths = deriveServicePaths(settings.service);
            fs.mkdirSync(paths.dataDir, { recursive: true });
            fs.appendFileSync(
              paths.bootLogFile,
              `\n[service _run] ${error instanceof Error ? error.stack || error.message : String(error)}\n`,
              'utf8',
            );
          } catch {
            // Nothing else to report to; this process has no terminal.
          }
          process.exitCode = 1;
        }
        return;
      }
      throw new CliError('用法：service ensure|status|stop', 2);
    }
    case 'status': {
      process.stdout.write(JSON.stringify(await request('GET', '/api/status')) + '\n');
      return;
    }
    case 'inbox': {
      const limit = flags.limit ? `?limit=${enc(String(flags.limit))}` : '';
      process.stdout.write(JSON.stringify(await request('GET', `/api/agent/inbox${limit}`)) + '\n');
      return;
    }
    case 'pending': {
      const limit = flags.limit ? `?limit=${enc(String(flags.limit))}` : '';
      process.stdout.write(JSON.stringify(await request('GET', `/api/agent/pending-proposals${limit}`)) + '\n');
      return;
    }
    case 'note': {
      const id = positional[1];
      if (!id) throw new CliError('用法：note <note-id>', 2);
      process.stdout.write(JSON.stringify(await request('GET', `/api/agent/notes/${enc(id)}`)) + '\n');
      return;
    }
    case 'notes': {
      if (typeof flags.start !== 'string' || typeof flags.end !== 'string') {
        throw new CliError('用法：notes --start YYYY-MM-DD --end YYYY-MM-DD [--limit 100] [--after <note-id>] [--include-ignored]', 2);
      }
      const params = new URLSearchParams({ start: flags.start, end: flags.end });
      if (typeof flags.limit === 'string') params.set('limit', flags.limit);
      if (typeof flags.after === 'string') params.set('after_id', flags.after);
      if (flags['include-ignored'] === true || flags['include-ignored'] === '1'
        || flags['include-ignored'] === 'true') {
        params.set('include_ignored', '1');
      }
      process.stdout.write(JSON.stringify(await request('GET', `/api/agent/notes?${params}`)) + '\n');
      return;
    }
    case 'save-note': {
      const body = readJsonBody(flags, '原话 JSON');
      if (typeof body.text !== 'string') throw new CliError('原话 JSON 需要 text 字段', 2);
      const payload = {
        text: body.text,
        client_request_id: body.client_request_id || crypto.randomUUID(),
      };
      process.stdout.write(JSON.stringify(await request('POST', '/api/agent/notes', payload)) + '\n');
      return;
    }
    case 'search': {
      let q = typeof flags.query === 'string' ? flags.query : '';
      let limit = flags.limit;
      if (flags.stdin || typeof flags.file === 'string') {
        const body = readJsonBody(flags, '检索 JSON');
        q = typeof body.q === 'string' ? body.q : q;
        limit = body.limit ?? limit;
      }
      if (!q) throw new CliError('search 需要 q 或 --query', 2);
      const params = new URLSearchParams({ q });
      if (limit) params.set('limit', String(limit));
      process.stdout.write(JSON.stringify(await request('GET', `/api/agent/items/search?${params}`)) + '\n');
      return;
    }
    case 'search-notes': {
      let q = typeof flags.query === 'string' ? flags.query : '';
      let limit = flags.limit;
      if (flags.stdin || typeof flags.file === 'string') {
        const body = readJsonBody(flags, '检索 JSON');
        q = typeof body.q === 'string' ? body.q : q;
        limit = body.limit ?? limit;
      }
      if (!q) throw new CliError('search-notes 需要 q 或 --query', 2);
      const params = new URLSearchParams({ q });
      if (limit) params.set('limit', String(limit));
      process.stdout.write(JSON.stringify(await request('GET', `/api/agent/notes/search?${params}`)) + '\n');
      return;
    }
    case 'stale': {
      const params = new URLSearchParams();
      if (flags.days) params.set('days', String(flags.days));
      if (flags.limit) params.set('limit', String(flags.limit));
      if (typeof flags['as-of'] === 'string') {
        params.set('as_of', flags['as-of']);
      } else if (flags['as-of'] !== undefined) {
        throw new CliError('用法：stale [--days 14] [--limit 20] [--as-of YYYY-MM-DD]', 2);
      }
      const query = params.toString();
      process.stdout.write(
        JSON.stringify(await request('GET', `/api/agent/stale${query ? `?${query}` : ''}`)) + '\n',
      );
      return;
    }
    case 'items': {
      const params = new URLSearchParams();
      if (typeof flags['as-of'] === 'string') {
        params.set('as_of', flags['as-of']);
      } else if (flags['as-of'] !== undefined) {
        throw new CliError('用法：items [--as-of YYYY-MM-DD]', 2);
      }
      const query = params.toString();
      process.stdout.write(
        JSON.stringify(await request('GET', `/api/agent/items${query ? `?${query}` : ''}`)) + '\n',
      );
      return;
    }
    case 'ignore-note': {
      const id = positional[1];
      if (!id) throw new CliError('用法：ignore-note <note-id>', 2);
      process.stdout.write(
        JSON.stringify(await request('POST', `/api/agent/notes/${enc(id)}/ignore`, {})) + '\n',
      );
      return;
    }
    case 'unignore-note': {
      const id = positional[1];
      if (!id) throw new CliError('用法：unignore-note <note-id>', 2);
      process.stdout.write(
        JSON.stringify(await request('POST', `/api/agent/notes/${enc(id)}/unignore`, {})) + '\n',
      );
      return;
    }
    case 'timeline': {
      const id = positional[1];
      if (!id) throw new CliError('用法：timeline <item-id> [--limit n] [--before <event-id>]', 2);
      const params = new URLSearchParams();
      if (flags.limit) params.set('limit', String(flags.limit));
      if (flags.before) params.set('before_id', String(flags.before));
      const query = params.toString();
      process.stdout.write(
        JSON.stringify(await request('GET', `/api/agent/items/${enc(id)}${query ? `?${query}` : ''}`)) + '\n',
      );
      return;
    }
    case 'brief': {
      const id = positional[1];
      if (!id) throw new CliError('用法：brief <item-id> [--limit 50]', 2);
      const requested = flags.limit ? Number(flags.limit) : 50;
      const pageSize = Number.isFinite(requested) && requested >= 1 ? Math.min(Math.floor(requested), 200) : 50;
      const timeline = await request('GET', `/api/agent/items/${enc(id)}?limit=${pageSize}`);
      const events = Array.isArray(timeline.events) ? timeline.events : [];
      const noteIds = [];
      const seen = new Set();
      const addNote = (noteId) => {
        if (typeof noteId === 'string' && noteId && !seen.has(noteId) && noteIds.length < 6) {
          seen.add(noteId);
          noteIds.push(noteId);
        }
      };
      const createEvent = events.find((event) => event.kind === 'create');
      if (createEvent) addNote(createEvent.note_id);
      for (const event of events) addNote(event.note_id);
      const sourceNotes = [];
      for (const noteId of noteIds) {
        try {
          const data = await request('GET', `/api/agent/notes/${enc(noteId)}`);
          const note = data && data.note;
          if (!note) continue;
          const raw = typeof note.raw_text === 'string' ? note.raw_text : '';
          const cut = raw.length > 2000;
          sourceNotes.push({
            id: note.id ?? noteId,
            captured_on: note.captured_on ?? null,
            raw_text: cut ? raw.slice(0, 2000) : raw,
            raw_text_truncated: cut,
          });
        } catch {
          // A missing note must not break the brief.
        }
      }
      process.stdout.write(
        JSON.stringify({
          item: timeline.item,
          events,
          total: timeline.total,
          has_more: timeline.has_more,
          source_notes: sourceNotes,
        }) + '\n',
      );
      return;
    }
    case 'submit-proposal': {
      const noteId = positional[1];
      if (!noteId) throw new CliError('用法：submit-proposal <note-id> --stdin', 2);
      const body = readJsonBody(flags, '建议 JSON');
      if (!body || !Array.isArray(body.changes)) throw new CliError('建议 JSON 需要 changes 数组', 2);
      process.stdout.write(
        JSON.stringify(await request('POST', `/api/agent/notes/${enc(noteId)}/proposals`, body)) + '\n',
      );
      return;
    }
    case 'proposal': {
      const id = positional[1];
      if (!id) throw new CliError('用法：proposal <proposal-id>', 2);
      process.stdout.write(JSON.stringify(await request('GET', `/api/agent/proposals/${enc(id)}`)) + '\n');
      return;
    }
    case 'confirm': {
      const id = positional[1];
      if (!id) throw new CliError('用法：confirm <proposal-id> --all 或 --stdin', 2);
      let body;
      if (flags.all) {
        const current = await request('GET', `/api/agent/proposals/${enc(id)}`);
        if (!current.proposal || current.proposal.status !== 'pending') {
          throw new CliError(
            `这条建议现在不是待确认状态（${current.proposal?.status ?? '不存在'}），请重新查看。`,
            409,
          );
        }
        body = {
          changes: current.proposal.changes.map((change) => ({ id: change.id, accept: true })),
        };
      } else {
        body = readJsonBody(flags, '确认 JSON');
        if (Array.isArray(body)) body = { changes: body };
        if (!body || !Array.isArray(body.changes)) throw new CliError('确认 JSON 需要 changes 数组', 2);
      }
      process.stdout.write(
        JSON.stringify(await request('POST', `/api/agent/proposals/${enc(id)}/confirm`, body)) + '\n',
      );
      return;
    }
    case 'discard': {
      const id = positional[1];
      if (!id) throw new CliError('用法：discard <proposal-id>', 2);
      process.stdout.write(
        JSON.stringify(await request('POST', `/api/agent/proposals/${enc(id)}/discard`, {})) + '\n',
      );
      return;
    }
    case 'merge-preview': {
      const source = positional[1];
      const target = positional[2];
      if (!source || !target) throw new CliError('用法：merge-preview <source-id> <target-id>', 2);
      process.stdout.write(
        JSON.stringify(
          await request('POST', `/api/agent/items/${enc(source)}/merge-preview`, { into_item_id: target }),
        ) + '\n',
      );
      return;
    }
    case 'merge': {
      const source = positional[1];
      const target = positional[2];
      if (!source || !target) throw new CliError('用法：merge <source-id> <target-id> [--date YYYY-MM-DD]', 2);
      const body = { into_item_id: target };
      if (typeof flags.date === 'string') body.occurred_on = flags.date;
      process.stdout.write(
        JSON.stringify(await request('POST', `/api/agent/items/${enc(source)}/merge`, body)) + '\n',
      );
      return;
    }
    case 'report-preview': {
      const params = new URLSearchParams();
      params.set('preset', typeof flags.preset === 'string' ? flags.preset : 'this_week');
      if (typeof flags.start === 'string') params.set('start', flags.start);
      if (typeof flags.end === 'string') params.set('end', flags.end);
      process.stdout.write(
        JSON.stringify(await request('GET', `/api/agent/reports/preview?${params}`)) + '\n',
      );
      return;
    }
    case 'report-finalize': {
      let body;
      if (flags.stdin || typeof flags.file === 'string') {
        body = readJsonBody(flags, '定稿 JSON');
      } else {
        body = {
          preset: typeof flags.preset === 'string' ? flags.preset : 'this_week',
          expected_fingerprint: flags['expected-fingerprint'],
        };
        if (typeof flags.start === 'string') body.start = flags.start;
        if (typeof flags.end === 'string') body.end = flags.end;
      }
      if (!body || !body.expected_fingerprint) {
        throw new CliError('定稿需要 expected_fingerprint；请先调用 report-preview 并带它的 fingerprint。', 2);
      }
      process.stdout.write(
        JSON.stringify(await request('POST', '/api/agent/reports/finalize', body)) + '\n',
      );
      return;
    }
    case 'report-skills': {
      process.stdout.write(JSON.stringify(await request('GET', '/api/agent/report-skills')) + '\n');
      return;
    }
    case 'import-report-skill': {
      const kind = positional[1];
      if (!kind) throw new CliError('用法：import-report-skill <daily|weekly|monthly> --file <md 文件>', 2);
      let content;
      if (typeof flags.file === 'string') {
        try {
          content = fs.readFileSync(flags.file, 'utf8');
        } catch (error) {
          throw new CliError(`无法读取 md 文件：${error instanceof Error ? error.message : String(error)}`, 2);
        }
      } else if (flags.stdin) {
        const body = readJsonBody(flags, '导入 JSON');
        content = typeof body.content === 'string' ? body.content : '';
      }
      if (typeof content !== 'string' || !content.trim()) {
        throw new CliError('import-report-skill 需要 --file <md 文件> 或 --stdin 传 {"content":"..."}', 2);
      }
      process.stdout.write(
        JSON.stringify(await request('POST', `/api/agent/report-skills/${enc(kind)}`, { content })) + '\n',
      );
      return;
    }
    case 'remind': {
      const body = readJsonBody(flags, '提醒 JSON');
      const text = typeof body.text === 'string' ? body.text.trim() : '';
      const remindAt = typeof body.remind_at === 'string' ? body.remind_at.trim() : '';
      if (!text || !remindAt) {
        throw new CliError('remind 需要 JSON 里的 text 和 remind_at（如 2026-12-19T15:00:00+08:00）', 2);
      }
      const payload = { text, remind_at: remindAt };
      if (typeof body.repeat_kind === 'string' && body.repeat_kind.trim()) {
        payload.repeat_kind = body.repeat_kind.trim();
      }
      if (body.repeat_weekday != null) payload.repeat_weekday = body.repeat_weekday;
      if (body.repeat_day != null) payload.repeat_day = body.repeat_day;
      process.stdout.write(JSON.stringify(await request('POST', '/api/agent/reminders', payload)) + '\n');
      return;
    }
    case 'reminders': {
      const all = flags.all === true || flags.all === '1' || flags.all === 'true';
      process.stdout.write(
        JSON.stringify(await request('GET', `/api/agent/reminders${all ? '?all=1' : ''}`)) + '\n',
      );
      return;
    }
    case 'done-reminder':
    case 'cancel-reminder': {
      const id = positional[1];
      if (!id) throw new CliError(`用法：${command} <reminder-id>`, 2);
      const action = command === 'done-reminder' ? 'done' : 'cancel';
      process.stdout.write(
        JSON.stringify(await request('POST', `/api/agent/reminders/${enc(id)}/${action}`, {})) + '\n',
      );
      return;
    }
    default:
      throw new CliError(`未知命令：${command}。运行 worklog.mjs help 查看用法。`, 2);
  }
}

main().catch((error) => {
  const message = error instanceof Error ? error.message : String(error);
  process.stderr.write(JSON.stringify({ error: message }) + '\n');
  process.exit(error instanceof CliError && error.status === 2 ? 2 : 1);
});
