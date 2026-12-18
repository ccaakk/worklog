import { useCallback, useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { api, ApiError } from '../api';
import { Modal, Icon, Spinner, useToast } from '../components/ui';
import {
  cx,
  errorMessage,
  localDateTime,
  progressText,
  shortDate,
  STATUS_LABEL,
  weekday,
} from '../lib';
import type {
  Item,
  ItemStatus,
  Note,
  NoteSearchHit,
  ProgressBasis,
  Proposal,
  ProposedChange,
  StatusInfo,
} from '../types';

interface PageProps {
  status: StatusInfo;
  onNavigate: (tab: 'capture' | 'items' | 'reports') => void;
}

interface Draft {
  accept: boolean;
  target: string;
  occurred_on: string;
  title: string;
  category: string;
  detail: string;
  status: ItemStatus;
  progress: string;
  basis: ProgressBasis | null;
}

function draftFrom(change: ProposedChange): Draft {
  return {
    accept: true,
    target: change.target_item_id ?? '',
    occurred_on: change.occurred_on,
    title: change.title ?? '',
    category: change.category ?? '',
    detail: change.detail ?? '',
    status: change.status ?? 'in_progress',
    progress: change.progress === null ? '' : String(change.progress),
    basis: change.progress === null ? null : (change.progress_basis ?? 'confirmed_estimate'),
  };
}

export function CapturePage({ status, onNavigate }: PageProps) {
  const [notes, setNotes] = useState<Note[]>([]);
  const [items, setItems] = useState<Item[]>([]);
  const [text, setText] = useState('');
  const [loading, setLoading] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [noteQuery, setNoteQuery] = useState('');
  const [hits, setHits] = useState<NoteSearchHit[] | null>(null);
  const [searching, setSearching] = useState(false);
  const [searchError, setSearchError] = useState<string | null>(null);
  const textareaRef = useRef<HTMLTextAreaElement>(null);
  const notify = useToast();

  const refreshNotes = useCallback(async () => {
    try {
      const data = await api.notes();
      setNotes(data.notes);
      setLoadError(null);
    } catch (error) {
      setLoadError(errorMessage(error));
    }
  }, []);

  const refreshItems = useCallback(async () => {
    try {
      setItems((await api.items()).items);
    } catch {
      // Items only power labels and retargeting; notes remain usable.
    }
  }, []);

  useEffect(() => {
    Promise.all([refreshNotes(), refreshItems()]).finally(() => setLoading(false));
  }, [refreshNotes, refreshItems]);

  useEffect(() => {
    const query = noteQuery.trim();
    if (!query) {
      setHits(null);
      setSearchError(null);
      setSearching(false);
      return;
    }
    setSearching(true);
    const handle = window.setTimeout(() => {
      api
        .searchNotes(query)
        .then((data) => {
          setHits(data.notes);
          setSearchError(null);
        })
        .catch((error) => {
          setSearchError(errorMessage(error));
          setHits(null);
        })
        .finally(() => setSearching(false));
    }, 250);
    return () => window.clearTimeout(handle);
  }, [noteQuery]);

  const submit = async () => {
    const value = text.trim();
    if (!value || submitting) return;
    setSubmitting(true);
    try {
      const { note } = await api.submitNote(value);
      setNotes((current) => [note, ...current.filter((item) => item.id !== note.id)]);
      setText('');
      textareaRef.current?.focus();
    } catch (error) {
      notify(errorMessage(error), 'error');
    } finally {
      setSubmitting(false);
    }
  };

  const onChanged = async () => {
    await Promise.all([refreshNotes(), refreshItems()]);
  };

  const pendingCount = notes.filter((note) => note.proposal?.status === 'pending').length;
  const inboxCount = notes.filter(
    (note) =>
      !note.ignored_at &&
      (!note.proposal ||
        note.proposal.status === 'organizing' ||
        note.proposal.status === 'discarded' ||
        note.proposal.status === 'failed'),
  ).length;

  return (
    <div className="page capture-page">
      <header className="page-heading capture-heading">
        <div>
          <p className="eyebrow">记一笔</p>
          <h1>
            今天做了什么，
            <br />
            说给自己听就行。
          </h1>
          <p className="lede">
            原话先进入收件箱。到 Claude Code 里运行 <code>/worklog</code>{' '}
            理成事项和进展建议；要不要入账，仍由你确认。
          </p>
        </div>
      </header>

      <div className="capture-layout">
        <div className="capture-main">
          <section className="composer-card">
            <div className="composer-label">
              <span className="composer-mark">
                <Icon name="spark" size={16} />
              </span>
              和工作有关的事，随口说
            </div>
            <textarea
              ref={textareaRef}
              value={text}
              onChange={(event) => setText(event.target.value.slice(0, 8000))}
              onKeyDown={(event) => {
                if ((event.metaKey || event.ctrlKey) && event.key === 'Enter') {
                  event.preventDefault();
                  void submit();
                }
              }}
              rows={4}
              placeholder="例如：今天把登录接口联调得差不多了，大概七成，明天还要补一下异常分支。"
              disabled={submitting}
              aria-label="记录工作原话"
            />
            <div className="composer-foot">
              <span className="composer-hint">
                {text.length > 0 ? `${text.length} / 8000 字` : 'Ctrl / ⌘ + Enter 提交'}
              </span>
              <button
                className="btn btn-primary btn-lg"
                type="button"
                disabled={!text.trim() || submitting}
                onClick={() => void submit()}
              >
                {submitting ? <Spinner label="保存中" /> : '先记下'}
                {!submitting ? <Icon name="pen" size={17} /> : null}
              </button>
            </div>
          </section>

          {loadError ? (
            <div className="notice notice-error">
              <Icon name="info" />
              <span>{loadError}</span>
              <button className="btn btn-ghost btn-sm" type="button" onClick={() => void refreshNotes()}>
                再试一次
              </button>
            </div>
          ) : null}

          <div className="feed-heading">
            <h2>最近记录</h2>
            <div className="search-box note-search">
              <input
                value={noteQuery}
                onChange={(event) => setNoteQuery(event.target.value)}
                placeholder="在全部原话里找…"
                aria-label="搜索原话"
              />
            </div>
            <div className="feed-counts">
              {inboxCount > 0 ? <span className="pending-count">待整理 {inboxCount}</span> : null}
              {pendingCount > 0 ? <span className="pending-count">待确认 {pendingCount}</span> : null}
            </div>
          </div>

          {noteQuery.trim() ? (
            searching ? (
              <div className="empty-card">
                <Spinner label="正在翻原话" />
              </div>
            ) : searchError ? (
              <div className="notice notice-error">
                <Icon name="info" />
                <span>{searchError}</span>
              </div>
            ) : hits && hits.length === 0 ? (
              <div className="empty-card">
                <h3>没找到提过这件事的原话</h3>
                <p>换个更短的关键词试试，两个字也可以。</p>
              </div>
            ) : (
              <div className="note-feed">
                {(hits ?? []).map((hit) => (
                  <SearchHitCard key={hit.id} hit={hit} query={noteQuery} />
                ))}
              </div>
            )
          ) : loading ? (
            <div className="empty-card">
              <Spinner label="正在翻记录本" />
            </div>
          ) : notes.length === 0 ? (
            <div className="empty-card empty-first">
              <span className="empty-glyph">记</span>
              <h3>还没有记录</h3>
              <p>写下第一件刚做完的事。哪怕只有半句，也比彻底忘掉强。</p>
            </div>
          ) : (
            <div className="note-feed">
              {notes.map((note) => (
                <NoteCard
                  key={note.id}
                  note={note}
                  items={items}
                  today={status.today}
                  onChanged={onChanged}
                  onNavigate={onNavigate}
                />
              ))}
            </div>
          )}
        </div>

        <aside className="capture-aside">
          <section className="aside-card agent-card">
            <div className="aside-title">
              <span className="agent-light is-on" />
              整理交给 Claude Code
            </div>
            <p className="aside-strong">
              {status.pending_proposals > 0
                ? `有 ${status.pending_proposals} 条建议待你确认`
                : status.pending_notes > 0
                  ? `${status.pending_notes} 条原话待整理`
                  : '没有待整理的原话'}
            </p>
            <p className="aside-note">
              在 Claude Code 对话里输入下面的指令。CC 会读取收件箱、查已有事项，再给出待确认的建议。
            </p>
            <div className="inbox-command">
              <code>/worklog 整理收件箱</code>
            </div>
            <p className="aside-muted">
              确认可以在 CC 对话里完成，也可以回到本页的建议卡逐项确认。CC 不会直接改事项。
            </p>
          </section>

          <section className="aside-card">
            <div className="aside-title">这本账的三条规矩</div>
            <ol className="rule-list">
              <li>
                <strong>原话不会丢</strong>
                <span>建议被丢掉或暂时没整理，原话仍留在收件箱，可以以后再整理。</span>
              </li>
              <li>
                <strong>估算永远是估算</strong>
                <span>你可以确认它，但它不会因此变成“你明确说的”。</span>
              </li>
              <li>
                <strong>报告只算确认过的事</strong>
                <span>周报月报由程序从记录里算，不靠对话里的自由发挥。</span>
              </li>
            </ol>
          </section>

          <section className="aside-card aside-quiet">
            <div className="aside-row">
              <Icon name="lock" size={16} />
              <span>数据只存在本机数据文件</span>
            </div>
            <div className="aside-row">
              <span className="mini-date-mark">{shortDate(status.today)}</span>
              <span>
                {weekday(status.today)} · {status.timezone}
              </span>
            </div>
          </section>
        </aside>
      </div>
    </div>
  );
}

function highlightSnippet(text: string, query: string): ReactNode {
  const needle = query.trim().toLowerCase();
  if (!needle) return text;
  const lower = text.toLowerCase();
  const parts: ReactNode[] = [];
  let from = 0;
  let index = lower.indexOf(needle, from);
  let key = 0;
  while (index >= 0) {
    if (index > from) parts.push(text.slice(from, index));
    parts.push(<mark key={key++}>{text.slice(index, index + needle.length)}</mark>);
    from = index + needle.length;
    index = lower.indexOf(needle, from);
  }
  if (from < text.length) parts.push(text.slice(from));
  return parts;
}

function SearchHitCard({ hit, query }: { hit: NoteSearchHit; query: string }) {
  return (
    <article className="note-card">
      <header className="note-head">
        <div className="date-stamp">
          <span className="date-day">{hit.captured_on.slice(8, 10)}</span>
          <span className="date-month">
            {Number(hit.captured_on.slice(5, 7))}月 · {weekday(hit.captured_on)}
          </span>
        </div>
        <div className="note-meta">
          <span>原话 · {localDateTime(hit.captured_at)} 记下</span>
        </div>
      </header>
      <blockquote className="raw-note">{highlightSnippet(hit.snippet, query)}</blockquote>
    </article>
  );
}

function NoteCard({
  note,
  items,
  today,
  onChanged,
  onNavigate,
}: {
  note: Note;
  items: Item[];
  today: string;
  onChanged: () => Promise<void>;
  onNavigate: PageProps['onNavigate'];
}) {
  const proposal = note.proposal;
  const ignored = Boolean(note.ignored_at);
  const canIgnore = !proposal || proposal.status === 'discarded' || proposal.status === 'failed';
  const notify = useToast();
  const [busy, setBusy] = useState(false);

  const toggleIgnored = async () => {
    if (busy) return;
    setBusy(true);
    try {
      if (ignored) {
        await api.unignoreNote(note.id);
        notify('已恢复到收件箱。', 'info');
      } else {
        await api.ignoreNote(note.id);
        notify('已忽略这条原话，原话仍然保留。', 'info');
      }
      await onChanged();
    } catch (error) {
      notify(errorMessage(error), 'error');
    } finally {
      setBusy(false);
    }
  };

  return (
    <article className={cx('note-card', ignored && 'is-ignored')}>
      <header className="note-head">
        <div className="date-stamp">
          <span className="date-day">{note.captured_on.slice(8, 10)}</span>
          <span className="date-month">
            {Number(note.captured_on.slice(5, 7))}月 · {weekday(note.captured_on)}
          </span>
        </div>
        <div className="note-meta">
          {ignored ? <span className="ignored-tag">已忽略</span> : null}
          <span>原话 · {localDateTime(note.captured_at)} 记下</span>
          {ignored ? (
            <button className="btn btn-ghost btn-sm" type="button" disabled={busy} onClick={() => void toggleIgnored()}>
              恢复到收件箱
            </button>
          ) : canIgnore ? (
            <button className="btn btn-ghost btn-sm" type="button" disabled={busy} onClick={() => void toggleIgnored()}>
              忽略
            </button>
          ) : null}
        </div>
      </header>
      <blockquote className="raw-note">{note.raw_text}</blockquote>

      {!proposal || proposal.status === 'organizing' ? (
        <div className="inbox-waiting">
          <span className="inbox-tag">待整理</span>
          <div>
            <p>原话已进入收件箱，还没有生成建议。</p>
            <p className="inbox-hint">
              到 Claude Code 里运行 <code>/worklog 整理收件箱</code>。建议出来之前，不会改动任何事项。
            </p>
            <button className="btn btn-ghost btn-sm" type="button" onClick={() => onNavigate('items')}>
              也可以去事项页手动记录
            </button>
          </div>
        </div>
      ) : proposal.status === 'failed' ? (
        <div className="inbox-waiting is-failed">
          <span className="inbox-tag">未整理</span>
          <div>
            <p>{proposal.error ?? '上次整理没有完成，原话仍然保留。'}</p>
            <p className="inbox-hint">
              在 Claude Code 里再次运行 <code>/worklog 整理收件箱</code> 即可重新处理。
            </p>
            <button className="btn btn-ghost btn-sm" type="button" onClick={() => onNavigate('items')}>
              去事项页手动记录
            </button>
          </div>
        </div>
      ) : proposal.status === 'pending' ? (
        <ProposalEditor key={proposal.id} proposal={proposal} items={items} today={today} onChanged={onChanged} />
      ) : (
        <ProposalResult proposal={proposal} items={items} />
      )}
    </article>
  );
}

function ProposalResult({ proposal, items }: { proposal: Proposal; items: Item[] }) {
  if (proposal.status === 'discarded') {
    return (
      <div className="proposal-closed">
        <span className="closed-tag">建议已丢弃</span>
        原话仍然保留，没有写入任何事项。需要时可以在 Claude Code 里重新整理。
      </div>
    );
  }
  const accepted = proposal.changes.filter((change) => change.decision === 'accepted');
  return (
    <div className="proposal-result">
      <div className="result-head">
        <span className="result-check">
          <Icon name="check" size={15} />
        </span>
        <span>{proposal.status === 'partially_applied' ? '已确认（部分采纳）' : '已记入'}</span>
        <span className="result-channel">
          {proposal.confirmed_via === 'claude-code' ? '在 Claude Code 对话中确认' : '在网页确认'}
        </span>
        {proposal.summary ? <p>{proposal.summary}</p> : null}
      </div>
      {accepted.length === 0 ? (
        <p className="result-quiet">这条只是原话，没有改动事项。</p>
      ) : (
        <ul className="result-list">
          {accepted.map((change) => {
            const target = items.find((item) => item.id === change.target_item_id);
            return (
              <li key={change.id}>
                <span className="mini-badge">{change.kind === 'create' ? '新事项' : '更新'}</span>
                <div>
                  <strong>{change.kind === 'create' ? change.title : (target?.title ?? change.title ?? '已有事项')}</strong>
                  {change.summary ? <span>{change.summary}</span> : null}
                  {change.detail ? <span className="result-detail">需求说明：{change.detail}</span> : null}
                </div>
                {change.progress !== null ? (
                  <span className="result-progress">{progressText(change.progress, change.progress_basis)}</span>
                ) : null}
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );
}

function ProposalEditor({
  proposal,
  items,
  today,
  onChanged,
}: {
  proposal: Proposal;
  items: Item[];
  today: string;
  onChanged: () => Promise<void>;
}) {
  const [drafts, setDrafts] = useState<Record<string, Draft>>(() =>
    Object.fromEntries(proposal.changes.map((change) => [change.id, draftFrom(change)])),
  );
  const [busy, setBusy] = useState(false);
  const [discardOpen, setDiscardOpen] = useState(false);
  const notify = useToast();

  const selected = proposal.changes.filter((change) => drafts[change.id]?.accept).length;

  const update = (id: string, patch: Partial<Draft>) => {
    setDrafts((current) => {
      const existing = current[id];
      if (!existing) return current;
      return { ...current, [id]: { ...existing, ...patch } };
    });
  };

  const confirm = async () => {
    if (selected === 0 || busy) return;
    const payload: Array<Record<string, unknown>> = [];
    for (const change of proposal.changes) {
      const draft = drafts[change.id];
      if (!draft) continue;
      if (!draft.accept) {
        payload.push({ id: change.id, accept: false });
        continue;
      }
      const item: Record<string, unknown> = { id: change.id, accept: true };
      const proposed = new Set(change.fields);
      if (change.kind === 'update') item.target_item_id = draft.target || null;
      item.occurred_on = draft.occurred_on;
      if (change.kind === 'create' || proposed.has('title')) item.title = draft.title;
      if (change.kind === 'create' || proposed.has('category')) item.category = draft.category.trim() || null;
      if (change.kind === 'create' || proposed.has('detail')) item.detail = draft.detail.trim() || null;
      if (change.kind === 'create' || proposed.has('status')) item.status = draft.status;
      if (change.kind === 'create' || proposed.has('progress')) {
        const trimmed = draft.progress.trim();
        if (trimmed === '') {
          item.progress = null;
          item.progress_basis = null;
        } else {
          const value = Number(trimmed);
          if (!Number.isInteger(value) || value < 0 || value > 100) {
            notify('进度要填 0 到 100 的整数，或者留空表示未评估。', 'error');
            return;
          }
          item.progress = value;
          item.progress_basis = draft.basis ?? 'stated';
        }
      }
      payload.push(item);
    }
    setBusy(true);
    try {
      await api.confirmProposal(proposal.id, payload);
      notify(selected === proposal.changes.length ? '已确认，记入了时间线。' : '已确认所选内容，其余建议已忽略。');
      await onChanged();
    } catch (error) {
      if (error instanceof ApiError && error.status === 409) {
        notify('这条建议已经处理过，列表已刷新。', 'info');
        await onChanged();
      } else {
        notify(errorMessage(error), 'error');
      }
    } finally {
      setBusy(false);
    }
  };

  const discard = async () => {
    setBusy(true);
    try {
      await api.discardProposal(proposal.id);
      setDiscardOpen(false);
      notify('建议已丢弃，原话仍然保留。', 'info');
      await onChanged();
    } catch (error) {
      notify(errorMessage(error), 'error');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="proposal-editor">
      <div className="proposal-banner">
        <div>
          <span className="suggestion-tag">
            <Icon name="spark" size={14} />{' '}
            {proposal.proposed_by === 'claude-code' ? 'Claude Code 建议' : '整理建议'} · 待你确认
          </span>
          <p className="proposal-summary">
            {proposal.summary ?? '整理出了下面这些改动，确认前不会写入'}
          </p>
        </div>
        <span className="suggestion-meta">
          {proposal.changes.length} 项 · 第 {proposal.attempt} 次提出
        </span>
      </div>

      <div className="change-stack">
        {proposal.changes.map((change) => {
          const draft = drafts[change.id];
          if (!draft) return null;
          const proposed = new Set(change.fields);
          const isCreate = change.kind === 'create';
          const target = items.find(
            (item) => item.id === (isCreate ? change.target_item_id : draft.target),
          );
          const showTitle = isCreate || proposed.has('title');
          const showCategory = isCreate || proposed.has('category');
          const showDetail = isCreate || proposed.has('detail');
          const showStatus = isCreate || proposed.has('status');
          const showProgress = isCreate || proposed.has('progress');
          const progressKnown = draft.progress.trim() !== '';
          return (
            <div key={change.id} className={cx('change-card', !draft.accept && 'is-skipped')}>
              <div className="change-top">
                <label className="check-control">
                  <input
                    type="checkbox"
                    checked={draft.accept}
                    onChange={(event) => update(change.id, { accept: event.target.checked })}
                  />
                  <span className="check-box">
                    <Icon name="check" size={13} />
                  </span>
                  <span className="change-kind">{isCreate ? '新事项' : '更新已有事项'}</span>
                </label>
                <span className={draft.accept ? 'will-write' : 'will-skip'}>
                  {draft.accept ? '确认后记入' : '这次不记'}
                </span>
              </div>

              {change.summary ? <p className="change-summary">{change.summary}</p> : null}

              {!isCreate ? (
                <div className="field">
                  <label htmlFor={`target-${change.id}`}>记到哪个事项</label>
                  <select
                    id={`target-${change.id}`}
                    value={draft.target}
                    onChange={(event) => update(change.id, { target: event.target.value })}
                    disabled={!draft.accept}
                  >
                    {items.map((item) => (
                      <option key={item.id} value={item.id}>
                        {item.title}（{STATUS_LABEL[item.status]}
                        {item.progress === null ? '' : ` · ${item.progress}%`}）
                      </option>
                    ))}
                  </select>
                  {target ? (
                    <span className="field-hint">
                      现在：{STATUS_LABEL[target.status]} · {progressText(target.progress, target.progress_basis)}
                    </span>
                  ) : null}
                </div>
              ) : null}

              <div className="field-grid">
                {showTitle ? (
                  <div className="field field-wide">
                    <label htmlFor={`title-${change.id}`}>事项名称</label>
                    <input
                      id={`title-${change.id}`}
                      value={draft.title}
                      onChange={(event) => update(change.id, { title: event.target.value })}
                      disabled={!draft.accept}
                      maxLength={120}
                    />
                  </div>
                ) : null}
                {showCategory ? (
                  <div className="field">
                    <label htmlFor={`category-${change.id}`}>项目 / 分类</label>
                    <input
                      id={`category-${change.id}`}
                      value={draft.category}
                      onChange={(event) => update(change.id, { category: event.target.value })}
                      disabled={!draft.accept}
                      placeholder="可不填"
                      maxLength={40}
                    />
                  </div>
                ) : null}
                {showDetail ? (
                  <div className="field field-wide">
                    <label htmlFor={`detail-${change.id}`}>需求说明</label>
                    <textarea
                      id={`detail-${change.id}`}
                      rows={3}
                      value={draft.detail}
                      onChange={(event) => update(change.id, { detail: event.target.value })}
                      disabled={!draft.accept}
                      placeholder="这个需求要做什么、为什么、做到什么算完成、下一步；建议 200 字以内"
                      maxLength={2000}
                    />
                  </div>
                ) : null}
                {showStatus ? (
                  <div className="field">
                    <label htmlFor={`status-${change.id}`}>状态</label>
                    <select
                      id={`status-${change.id}`}
                      value={draft.status}
                      onChange={(event) =>
                        update(change.id, { status: event.target.value as ItemStatus })
                      }
                      disabled={!draft.accept}
                    >
                      {(Object.keys(STATUS_LABEL) as ItemStatus[]).map((value) => (
                        <option key={value} value={value}>
                          {STATUS_LABEL[value]}
                        </option>
                      ))}
                    </select>
                  </div>
                ) : null}
                {showProgress ? (
                  <>
                    <div className="field">
                      <label htmlFor={`progress-${change.id}`}>进度 %</label>
                      <input
                        id={`progress-${change.id}`}
                        type="number"
                        min={0}
                        max={100}
                        step={1}
                        inputMode="numeric"
                        placeholder="未评估"
                        value={draft.progress}
                        onChange={(event) => {
                          const value = event.target.value;
                          update(change.id, {
                            progress: value,
                            basis:
                              value.trim() === ''
                                ? null
                                : draft.progress.trim() === ''
                                  ? 'stated'
                                  : (draft.basis ?? 'stated'),
                          });
                        }}
                        disabled={!draft.accept}
                      />
                    </div>
                    {progressKnown ? (
                      <div className="field">
                        <label htmlFor={`basis-${change.id}`}>这个数字</label>
                        <select
                          id={`basis-${change.id}`}
                          value={draft.basis ?? 'stated'}
                          onChange={(event) =>
                            update(change.id, {
                              basis: event.target.value as ProgressBasis,
                            })
                          }
                          disabled={!draft.accept}
                        >
                          <option value="stated">是我明确说的</option>
                          <option value="confirmed_estimate">是估算，我已确认</option>
                        </select>
                      </div>
                    ) : null}
                  </>
                ) : null}
                <div className="field">
                  <label htmlFor={`date-${change.id}`}>事情发生在</label>
                  <input
                    id={`date-${change.id}`}
                    type="date"
                    value={draft.occurred_on}
                    max={today}
                    onChange={(event) => update(change.id, { occurred_on: event.target.value })}
                    disabled={!draft.accept}
                  />
                </div>
              </div>

              {!isCreate && !showStatus && !showProgress ? (
                <p className="change-note">只补一条进展记录，不改状态和进度。</p>
              ) : null}

              <div className="evidence">
                <span>原话依据</span>
                <q>{change.evidence}</q>
              </div>
            </div>
          );
        })}
      </div>

      <div className="proposal-actions">
        <span className="selection-count">
          {selected === 0 ? '没有选中任何改动' : `已选 ${selected} / ${proposal.changes.length} 项`}
        </span>
        <div className="button-row">
          <button
            className="btn btn-ghost"
            type="button"
            onClick={() => setDiscardOpen(true)}
            disabled={busy}
          >
            全部丢弃
          </button>
          <button
            className="btn btn-primary"
            type="button"
            onClick={() => void confirm()}
            disabled={selected === 0 || busy}
          >
            {busy ? <Spinner label="写入中" /> : `确认所选（${selected}）`}
            {!busy ? <Icon name="check" size={16} /> : null}
          </button>
        </div>
      </div>

      <Modal
        open={discardOpen}
        onClose={() => setDiscardOpen(false)}
        title="丢弃这次整理建议？"
        footer={
          <>
            <button className="btn btn-ghost" type="button" onClick={() => setDiscardOpen(false)}>
              留着再看看
            </button>
            <button className="btn btn-danger" type="button" onClick={() => void discard()} disabled={busy}>
              丢弃建议
            </button>
          </>
        }
      >
        <p>
          这次建议里的新事项、进度和状态都不会写入。你的<strong>原话仍然保留</strong>
          ，以后还能在记录里看到，只是不会再进报告。
        </p>
      </Modal>
    </div>
  );
}
