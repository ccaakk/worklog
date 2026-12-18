import { useCallback, useEffect, useMemo, useState } from 'react';
import { api } from '../api';
import {
  Icon,
  Modal,
  ProgressDisplay,
  Spinner,
  StatusPill,
  useToast,
} from '../components/ui';
import {
  cx,
  errorMessage,
  eventChangeLabels,
  fullDate,
  localDateTime,
  progressText,
  shortDate,
  STATUS_HINT,
  STATUS_LABEL,
  STATUS_ORDER,
  weekday,
} from '../lib';
import type {
  Item,
  ItemDetail,
  ItemStatus,
  MergePreview,
  ProgressBasis,
  StaleItem,
  TimelineEvent,
} from '../types';

type StatusFilter = 'all' | ItemStatus | 'stale';

const LIST_PAGE_SIZE = 100;

export function ItemsPage() {
  const [items, setItems] = useState<Item[]>([]);
  const [stale, setStale] = useState<StaleItem[]>([]);
  const [categories, setCategories] = useState<string[]>([]);
  const [today, setToday] = useState('');
  const [loading, setLoading] = useState(true);
  const [filter, setFilter] = useState<StatusFilter>('in_progress');
  const [category, setCategory] = useState('all');
  const [search, setSearch] = useState('');
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [detail, setDetail] = useState<ItemDetail | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [visibleCount, setVisibleCount] = useState(LIST_PAGE_SIZE);
  const [newOpen, setNewOpen] = useState(false);
  const notify = useToast();

  const loadList = useCallback(async (preferId?: string) => {
    const data = await api.items();
    setItems(data.items);
    setCategories(data.categories);
    setToday(data.today);
    api
      .stale()
      .then((result) => setStale(result.items))
      .catch(() => {
        // The stale view is an extra filter; keep the main list usable if it fails.
      });
    if (preferId) setSelectedId(preferId);
    return data.items;
  }, []);

  useEffect(() => {
    loadList()
      .then((list) => {
        if (list.length > 0) setSelectedId((current) => current ?? list[0]!.id);
      })
      .catch((error) => notify(errorMessage(error), 'error'))
      .finally(() => setLoading(false));
  }, [loadList, notify]);

  const staleMap = useMemo(() => new Map(stale.map((entry) => [entry.id, entry])), [stale]);

  const filtered = useMemo(() => {
    const query = search.trim().toLowerCase();
    return items.filter((item) => {
      if (filter === 'stale') {
        if (!staleMap.has(item.id)) return false;
      } else if (filter !== 'all' && item.status !== filter) {
        return false;
      }
      if (category !== 'all' && item.category !== category) return false;
      if (
        query &&
        !`${item.title} ${item.category ?? ''} ${STATUS_LABEL[item.status]}`.toLowerCase().includes(query)
      )
        return false;
      return true;
    });
  }, [items, filter, category, search, staleMap]);

  useEffect(() => {
    setVisibleCount(LIST_PAGE_SIZE);
  }, [filter, category, search]);

  useEffect(() => {
    if (filtered.length === 0) {
      setSelectedId(null);
      setDetail(null);
      return;
    }
    if (!selectedId || !filtered.some((item) => item.id === selectedId)) {
      setSelectedId(filtered[0]!.id);
    }
  }, [filtered, selectedId]);

  useEffect(() => {
    if (!selectedId) {
      setDetail(null);
      return;
    }
    let cancelled = false;
    setDetailLoading(true);
    api
      .item(selectedId)
      .then((data) => {
        if (!cancelled) setDetail(data);
      })
      .catch((error) => {
        if (!cancelled) notify(errorMessage(error), 'error');
      })
      .finally(() => {
        if (!cancelled) setDetailLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [selectedId, notify]);

  const counts = useMemo(() => {
    const result: Record<string, number> = { all: items.length };
    for (const value of STATUS_ORDER) {
      result[value] = items.filter((item) => item.status === value).length;
    }
    return result;
  }, [items]);

  const onUpdated = async (next: ItemDetail) => {
    setDetail(next);
    try {
      await loadList(next.item.id);
    } catch (error) {
      notify(errorMessage(error), 'error');
    }
  };

  return (
    <div className="page items-page">
      <header className="page-heading split-heading">
        <div>
          <p className="eyebrow">事项</p>
          <h1>所有正在做、做过的事</h1>
          <p className="lede">每次进展都按日期留在时间线上。记错了就补一条更正，历史不会被抹掉。</p>
        </div>
        <button className="btn btn-primary" type="button" onClick={() => setNewOpen(true)}>
          <Icon name="plus" size={17} /> 新建事项
        </button>
      </header>

      <div className="items-toolbar">
        <div className="filter-chips" role="tablist" aria-label="按状态筛选">
          <button
            type="button"
            className={cx('filter-chip', filter === 'all' && 'is-active')}
            onClick={() => setFilter('all')}
          >
            全部 <span>{counts.all ?? 0}</span>
          </button>
          {STATUS_ORDER.map((value) => (
            <button
              key={value}
              type="button"
              className={cx('filter-chip', `chip-${value}`, filter === value && 'is-active')}
              onClick={() => setFilter(value)}
            >
              {STATUS_LABEL[value]} <span>{counts[value] ?? 0}</span>
            </button>
          ))}
          {stale.length > 0 ? (
            <button
              type="button"
              className={cx('filter-chip', 'chip-stale', filter === 'stale' && 'is-active')}
              onClick={() => setFilter('stale')}
            >
              好久没动 <span>{stale.length}</span>
            </button>
          ) : null}
        </div>
        <div className="toolbar-right">
          <div className="search-box">
            <input
              value={search}
              onChange={(event) => setSearch(event.target.value)}
              placeholder="找事项…"
              aria-label="搜索事项"
            />
          </div>
          <select
            className="category-select"
            value={category}
            onChange={(event) => setCategory(event.target.value)}
            aria-label="按项目筛选"
          >
            <option value="all">所有项目</option>
            {categories.map((value) => (
              <option key={value} value={value}>
                {value}
              </option>
            ))}
          </select>
        </div>
      </div>

      {loading ? (
        <div className="empty-card">
          <Spinner label="正在整理事项" />
        </div>
      ) : items.length === 0 ? (
        <div className="empty-card empty-first">
          <span className="empty-glyph">事</span>
          <h3>还没有事项</h3>
          <p>可以从“记一笔”开始，也可以直接新建一件正在做的事。</p>
          <button className="btn btn-primary" type="button" onClick={() => setNewOpen(true)}>
            <Icon name="plus" size={17} /> 新建第一件事
          </button>
        </div>
      ) : (
        <div className="items-layout">
          <section className="item-list" aria-label="事项列表">
            {filtered.length === 0 ? (
              <div className="empty-card">
                <p>这个筛选下没有事项。</p>
                <button
                  className="btn btn-ghost btn-sm"
                  type="button"
                  onClick={() => {
                    setFilter('all');
                    setCategory('all');
                    setSearch('');
                  }}
                >
                  清除筛选
                </button>
              </div>
            ) : (
              <>
                {filtered.slice(0, visibleCount).map((item) => (
                  <button
                    key={item.id}
                    type="button"
                    className={cx('item-row', selectedId === item.id && 'is-selected')}
                    onClick={() => setSelectedId(item.id)}
                  >
                    <div className="item-row-top">
                      <StatusPill status={item.status} small />
                      {item.category ? <span className="item-category">{item.category}</span> : null}
                    </div>
                    <h3>{item.title}</h3>
                    <ProgressDisplay
                      progress={item.progress}
                      basis={item.progress_basis}
                      status={item.status}
                      compact
                    />
                    {filter === 'stale' && staleMap.get(item.id) ? (
                      <p className="stale-hint">
                        闲置 {staleMap.get(item.id)!.days_idle} 天
                        {staleMap.get(item.id)!.last_summary
                          ? ` · 最近进展：${staleMap.get(item.id)!.last_summary}`
                          : ''}
                      </p>
                    ) : null}
                  </button>
                ))}
                {filtered.length > visibleCount ? (
                  <button
                    className="btn btn-ghost btn-sm"
                    type="button"
                    onClick={() => setVisibleCount((count) => count + LIST_PAGE_SIZE)}
                  >
                    显示更多（剩余 {filtered.length - visibleCount} 条）
                  </button>
                ) : null}
              </>
            )}
          </section>

          <section className="item-detail" aria-live="polite">
            {detailLoading && !detail ? (
              <div className="empty-card">
                <Spinner label="打开时间线" />
              </div>
            ) : detail ? (
              <ItemDetailPanel
                key={detail.item.id}
                detail={detail}
                allItems={items}
                categories={categories}
                today={today}
                onUpdated={onUpdated}
                onDetailChange={(next) => setDetail(next)}
                onMerged={async (targetId) => {
                  await loadList(targetId);
                }}
              />
            ) : (
              <div className="detail-placeholder">
                <span>从左边选一件事，查看它的来龙去脉。</span>
              </div>
            )}
          </section>
        </div>
      )}

      <NewItemModal
        open={newOpen}
        onClose={() => setNewOpen(false)}
        categories={categories}
        today={today}
        onCreated={async (item) => {
          setNewOpen(false);
          setFilter('all');
          setCategory('all');
          setSearch('');
          await loadList(item.id);
          setSelectedId(item.id);
          notify('事项已建立。');
        }}
      />
    </div>
  );
}

function ItemDetailPanel({
  detail,
  allItems,
  categories,
  today,
  onUpdated,
  onDetailChange,
  onMerged,
}: {
  detail: ItemDetail;
  allItems: Item[];
  categories: string[];
  today: string;
  onUpdated: (next: ItemDetail) => Promise<void>;
  onDetailChange: (next: ItemDetail) => void;
  onMerged: (targetId: string) => Promise<void>;
}) {
  const item = detail.item;
  const notify = useToast();
  const [title, setTitle] = useState(item.title);
  const [category, setCategory] = useState(item.category ?? '');
  const [detailText, setDetailText] = useState(item.detail ?? '');
  const [status, setStatus] = useState<ItemStatus>(item.status);
  const [progress, setProgress] = useState(item.progress === null ? '' : String(item.progress));
  const [basis, setBasis] = useState<ProgressBasis | null>(item.progress_basis);
  const [occurredOn, setOccurredOn] = useState(today);
  const [summary, setSummary] = useState('');
  const [saving, setSaving] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);
  const [reopenOpen, setReopenOpen] = useState(false);
  const [mergeOpen, setMergeOpen] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);

  const loadEarlier = async () => {
    if (detail.events.length === 0 || loadingMore) return;
    const oldest = detail.events[detail.events.length - 1]!;
    setLoadingMore(true);
    try {
      const more = await api.item(detail.item.id, oldest.id);
      const seen = new Set(detail.events.map((event) => event.id));
      onDetailChange({
        ...detail,
        events: [...detail.events, ...more.events.filter((event) => !seen.has(event.id))],
        total: more.total,
        has_more: more.has_more,
      });
    } catch (error) {
      notify(errorMessage(error), 'error');
    } finally {
      setLoadingMore(false);
    }
  };

  useEffect(() => {
    setTitle(item.title);
    setCategory(item.category ?? '');
    setDetailText(item.detail ?? '');
    setStatus(item.status);
    setProgress(item.progress === null ? '' : String(item.progress));
    setBasis(item.progress_basis);
    setOccurredOn(today);
    setSummary('');
    setFormError(null);
  }, [item.id, item.updated_at, item.title, item.category, item.detail, item.status, item.progress, item.progress_basis, today]);

  const save = async () => {
    const cleanTitle = title.trim();
    if (!cleanTitle) {
      setFormError('事项名称不能为空。');
      return;
    }
    const input: Record<string, unknown> = {};
    if (cleanTitle !== item.title) input.title = cleanTitle;
    const cleanCategory = category.trim() || null;
    if (cleanCategory !== item.category) input.category = cleanCategory;
    const cleanDetail = detailText.trim() || null;
    if (cleanDetail !== (item.detail ?? null)) input.detail = cleanDetail;
    if (status !== item.status) input.status = status;

    const progressTrim = progress.trim();
    let value: number | null = null;
    if (progressTrim !== '') {
      value = Number(progressTrim);
      if (!Number.isInteger(value) || value < 0 || value > 100) {
        setFormError('进度要填 0 到 100 的整数，或者留空表示未评估。');
        return;
      }
    }
    if (value !== item.progress) {
      input.progress = value;
      if (value !== null) input.progress_basis = basis ?? 'stated';
    } else if (value !== null && basis !== item.progress_basis) {
      input.progress_basis = basis ?? 'stated';
    }

    const cleanSummary = summary.trim();
    if (cleanSummary) input.summary = cleanSummary;
    if (Object.keys(input).length === 0 && !cleanSummary) {
      setFormError('还没有任何改动。补一句进展，或改一下状态、进度再保存。');
      return;
    }
    input.occurred_on = occurredOn || today;
    setSaving(true);
    setFormError(null);
    try {
      const next = await api.patchItem(item.id, input);
      await onUpdated(next);
      setSummary('');
      setOccurredOn(today);
      notify(cleanSummary ? '已记入时间线。' : '更正已记入时间线。');
    } catch (error) {
      setFormError(errorMessage(error));
    } finally {
      setSaving(false);
    }
  };

  const reopen = async () => {
    setSaving(true);
    try {
      const next = await api.reopenItem(item.id, today);
      setReopenOpen(false);
      await onUpdated(next);
      notify('已重新打开，进度恢复到完成前的数值。');
    } catch (error) {
      notify(errorMessage(error), 'error');
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="detail-card">
      <header className="detail-head">
        <div className="detail-cat-row">
          {item.category ? <span className="detail-category">{item.category}</span> : <span className="detail-category muted">未分类</span>}
          <span className="detail-since">自 {fullDate(formatIsoDate(item.created_at))}</span>
        </div>
        <h2>{item.title}</h2>
        <div className="detail-state-row">
          <StatusPill status={item.status} />
          <span className="detail-progress-label">{progressText(item.progress, item.progress_basis)}</span>
          {item.progress_basis === 'confirmed_estimate' ? <span className="estimate-tag">估算不会变成明确值</span> : null}
        </div>
        <div className="detail-actions">
          {item.status === 'done' ? (
            <button className="btn btn-outline btn-sm" type="button" onClick={() => setReopenOpen(true)}>
              <Icon name="undo" size={15} /> 重新打开
            </button>
          ) : null}
          <button className="btn btn-ghost btn-sm" type="button" onClick={() => setMergeOpen(true)}>
            <Icon name="merge" size={15} /> 合并重复事项
          </button>
        </div>
      </header>

      {item.detail ? (
        <section className="item-detail">
          <h3>需求说明</h3>
          <p>{item.detail}</p>
        </section>
      ) : null}

      <details className="edit-panel" open>
        <summary>
          <span>记一笔进展，或更正记录</span>
          <Icon name="chevron" size={17} />
        </summary>
        <div className="edit-body">
          <div className="field-grid">
            <div className="field field-wide">
              <label htmlFor="edit-title">事项名称</label>
              <input id="edit-title" value={title} onChange={(e) => setTitle(e.target.value)} maxLength={120} />
            </div>
            <div className="field">
              <label htmlFor="edit-category">项目 / 分类</label>
              <input
                id="edit-category"
                value={category}
                onChange={(e) => setCategory(e.target.value)}
                list="category-options"
                maxLength={40}
                placeholder="可不填"
              />
              <datalist id="category-options">
                {categories.map((value) => (
                  <option key={value} value={value} />
                ))}
              </datalist>
            </div>
            <div className="field">
              <label htmlFor="edit-status">状态</label>
              <select id="edit-status" value={status} onChange={(e) => setStatus(e.target.value as ItemStatus)}>
                {(Object.keys(STATUS_LABEL) as ItemStatus[]).map((value) => (
                  <option key={value} value={value}>
                    {STATUS_LABEL[value]}
                  </option>
                ))}
              </select>
              <span className="field-hint">{STATUS_HINT[status]}</span>
            </div>
            <div className="field">
              <label htmlFor="edit-progress">进度 %</label>
              <input
                id="edit-progress"
                type="number"
                min={0}
                max={100}
                step={1}
                value={progress}
                placeholder="未评估"
                onChange={(e) => {
                  const next = e.target.value;
                  setProgress(next);
                  if (next.trim() === '') setBasis(null);
                  else if (progress.trim() === '') setBasis('stated');
                }}
              />
            </div>
            {progress.trim() !== '' ? (
              <div className="field">
                <label htmlFor="edit-basis">这个数字</label>
                <select
                  id="edit-basis"
                  value={basis ?? 'stated'}
                  onChange={(e) => setBasis(e.target.value as ProgressBasis)}
                >
                  <option value="stated">是我明确说的</option>
                  <option value="confirmed_estimate">是估算，我已确认</option>
                </select>
              </div>
            ) : null}
            <div className="field">
              <label htmlFor="edit-date">事情发生在</label>
              <input
                id="edit-date"
                type="date"
                value={occurredOn}
                max={today}
                onChange={(e) => setOccurredOn(e.target.value)}
              />
              <span className="field-hint">补记到过去，会回到对应那周 / 那月的报告</span>
            </div>
            <div className="field field-wide">
              <label htmlFor="edit-detail">需求说明</label>
              <textarea
                id="edit-detail"
                rows={3}
                value={detailText}
                onChange={(e) => setDetailText(e.target.value)}
                placeholder="这个需求要做什么、为什么、做到什么算完成、下一步。越精简越好，建议 200 字以内。"
                maxLength={2000}
              />
            </div>
            <div className="field field-wide">
              <label htmlFor="edit-summary">这条进展发生了什么</label>
              <textarea
                id="edit-summary"
                rows={2}
                value={summary}
                onChange={(e) => setSummary(e.target.value)}
                placeholder="例如：异常分支补完，和测试确认了三个场景。不填则只改上面的字段。"
                maxLength={500}
              />
            </div>
          </div>
          {formError ? <p className="form-error">{formError}</p> : null}
          <div className="edit-actions">
            <span className="field-hint">
              只有状态、进度变化或写了进展，才算这一天有推进；单纯改名、改分类、改需求说明不算。
            </span>
            <button className="btn btn-primary" type="button" onClick={() => void save()} disabled={saving}>
              {saving ? <Spinner label="写入中" /> : '记入时间线'}
            </button>
          </div>
        </div>
      </details>

      <section className="timeline-section">
        <div className="timeline-head">
          <h3>时间线</h3>
          <span>{detail.total} 条记录 · 最新的在上面</span>
        </div>
        <ol className="timeline">
          {detail.events.map((event) => (
            <TimelineRow key={event.id} event={event} />
          ))}
        </ol>
        {detail.has_more ? (
          <button
            className="btn btn-ghost btn-sm"
            type="button"
            onClick={() => void loadEarlier()}
            disabled={loadingMore}
          >
            {loadingMore
              ? '正在加载...'
              : `加载更早（剩余 ${Math.max(detail.total - detail.events.length, 0)} 条）`}
          </button>
        ) : null}
      </section>

      <Modal
        open={reopenOpen}
        onClose={() => setReopenOpen(false)}
        title="重新打开这件事？"
        footer={
          <>
            <button className="btn btn-ghost" type="button" onClick={() => setReopenOpen(false)}>
              取消
            </button>
            <button className="btn btn-primary" type="button" onClick={() => void reopen()} disabled={saving}>
              重新打开
            </button>
          </>
        }
      >
        <p>
          它会回到“推进中”，进度恢复到完成前的数值，而不是停在 100%。今天会多一条状态记录；过去已定稿的报告不会改变，只会在下次查看时提示可以出修订版。
        </p>
      </Modal>

      <MergeModal
        open={mergeOpen}
        onClose={() => setMergeOpen(false)}
        source={item}
        candidates={allItems.filter((candidate) => candidate.id !== item.id)}
        onDone={async (targetId) => {
          setMergeOpen(false);
          await onMerged(targetId);
          notify('已合并，旧事项的历史都保留在目标事项里。');
        }}
      />
    </div>
  );
}

function formatIsoDate(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso.slice(0, 10);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

function TimelineRow({ event }: { event: TimelineEvent }) {
  const labels = eventChangeLabels(event);
  const shownLabels = event.kind === 'create'
    ? labels.filter((label) => !label.startsWith('名称 →') && !label.startsWith('分类 →'))
    : labels;
  return (
    <li className={cx('timeline-row', !event.activity && event.kind !== 'merge' && 'is-correction')}>
      <div className="timeline-marker" aria-hidden>
        <span />
      </div>
      <div className="timeline-body">
        <div className="timeline-meta">
          <span className="timeline-date">
            {shortDate(event.occurred_on)} {weekday(event.occurred_on)}
          </span>
          {event.kind === 'create' ? <span className="event-tag">建立事项</span> : null}
          {event.kind === 'merge' ? <span className="event-tag tag-merge">合并</span> : null}
          {event.actor === 'agent' ? <span className="event-tag tag-agent">确认后入账</span> : null}
          {event.restored_from_merge ? <span className="event-tag">合并前历史</span> : null}
          {!event.activity && event.kind === 'update' ? (
            <span className="event-tag tag-quiet">仅更正 · 不算本期推进</span>
          ) : null}
        </div>
        {event.summary ? <p className="timeline-summary">{event.summary}</p> : null}
        {shownLabels.length > 0 ? (
          <div className="event-changes">
            {shownLabels.map((label) => (
              <span key={label}>{label}</span>
            ))}
          </div>
        ) : null}
        {event.evidence ? (
          <div className="timeline-evidence">
            <span>依据原话</span>
            <q>{event.evidence}</q>
          </div>
        ) : null}
        <span className="timeline-recorded">于 {localDateTime(event.recorded_at)} 确认写入</span>
      </div>
    </li>
  );
}

function MergeModal({
  open,
  onClose,
  source,
  candidates,
  onDone,
}: {
  open: boolean;
  onClose: () => void;
  source: Item;
  candidates: Item[];
  onDone: (targetId: string) => Promise<void>;
}) {
  const [targetId, setTargetId] = useState('');
  const [preview, setPreview] = useState<MergePreview | null>(null);
  const [loading, setLoading] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const notify = useToast();

  useEffect(() => {
    if (!open) return;
    setTargetId(candidates[0]?.id ?? '');
    setPreview(null);
    setError(null);
  }, [open, candidates]);

  useEffect(() => {
    if (!open || !targetId) {
      setPreview(null);
      return;
    }
    let cancelled = false;
    setLoading(true);
    setError(null);
    api
      .mergePreview(source.id, targetId)
      .then((data) => {
        if (!cancelled) setPreview(data.preview);
      })
      .catch((err) => {
        if (!cancelled) setError(errorMessage(err));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [open, source.id, targetId]);

  const merge = async () => {
    if (!targetId || !preview) return;
    setBusy(true);
    try {
      await api.mergeItem(source.id, targetId);
      await onDone(targetId);
    } catch (err) {
      notify(errorMessage(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      open={open}
      onClose={onClose}
      title="把重复事项合并到一起"
      footer={
        <>
          <button className="btn btn-ghost" type="button" onClick={onClose}>
            取消
          </button>
          <button
            className="btn btn-primary"
            type="button"
            onClick={() => void merge()}
            disabled={!preview || loading || busy || candidates.length === 0}
          >
            {busy ? <Spinner label="合并中" /> : '确认合并'}
          </button>
        </>
      }
    >
      <p className="modal-lede">
        「{source.title}」会并入另一件事，不再单独出现在事项列表和报告里。两边的时间线都会保留，之后也能从历史里看到来源。
      </p>
      {candidates.length === 0 ? (
        <p className="form-error">现在没有其他事项可以合并。</p>
      ) : (
        <>
          <div className="field">
            <label htmlFor="merge-target">并入哪一件事</label>
            <select id="merge-target" value={targetId} onChange={(e) => setTargetId(e.target.value)}>
              {candidates.map((candidate) => (
                <option key={candidate.id} value={candidate.id}>
                  {candidate.title}（{STATUS_LABEL[candidate.status]}）
                </option>
              ))}
            </select>
          </div>
          {loading ? <Spinner label="计算合并后的结果" /> : null}
          {error ? <p className="form-error">{error}</p> : null}
          {preview ? (
            <div className="merge-preview">
              <div className="merge-preview-title">合并后的当前状态</div>
              <dl>
                <div>
                  <dt>名称</dt>
                  <dd>{preview.resulting.title}</dd>
                </div>
                <div>
                  <dt>状态</dt>
                  <dd>
                    <StatusPill status={preview.resulting.status} small />
                  </dd>
                </div>
                <div>
                  <dt>进度</dt>
                  <dd>{progressText(preview.resulting.progress, preview.resulting.progress_basis)}</dd>
                </div>
                <div>
                  <dt>带入历史</dt>
                  <dd>{preview.moved_events} 条记录</dd>
                </div>
              </dl>
              <p className="field-hint">
                合并后的状态按两边历史里日期最新的进展还原。合并本身不算本期有推进。
              </p>
            </div>
          ) : null}
        </>
      )}
    </Modal>
  );
}

function NewItemModal({
  open,
  onClose,
  categories,
  today,
  onCreated,
}: {
  open: boolean;
  onClose: () => void;
  categories: string[];
  today: string;
  onCreated: (item: Item) => Promise<void>;
}) {
  const [title, setTitle] = useState('');
  const [category, setCategory] = useState('');
  const [detailText, setDetailText] = useState('');
  const [status, setStatus] = useState<ItemStatus>('in_progress');
  const [progress, setProgress] = useState('');
  const [basis, setBasis] = useState<ProgressBasis>('stated');
  const [occurredOn, setOccurredOn] = useState(today);
  const [summary, setSummary] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!open) return;
    setTitle('');
    setCategory('');
    setDetailText('');
    setStatus('in_progress');
    setProgress('');
    setBasis('stated');
    setOccurredOn(today);
    setSummary('');
    setError(null);
  }, [open, today]);

  const create = async () => {
    if (!title.trim()) {
      setError('先给这件事起个名字。');
      return;
    }
    let progressValue: number | null = null;
    if (progress.trim() !== '') {
      progressValue = Number(progress);
      if (!Number.isInteger(progressValue) || progressValue < 0 || progressValue > 100) {
        setError('进度要填 0 到 100 的整数，或者留空。');
        return;
      }
    }
    setBusy(true);
    setError(null);
    try {
      const { item } = await api.createItem({
        title: title.trim(),
        category: category.trim() || null,
        detail: detailText.trim() || null,
        status,
        progress: progressValue,
        progress_basis: progressValue === null ? null : basis,
        occurred_on: occurredOn || today,
        summary: summary.trim(),
      });
      await onCreated(item);
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      open={open}
      onClose={onClose}
      title="新建一件事"
      wide
      footer={
        <>
          <button className="btn btn-ghost" type="button" onClick={onClose}>
            取消
          </button>
          <button className="btn btn-primary" type="button" onClick={() => void create()} disabled={busy}>
            {busy ? <Spinner label="建立中" /> : '建立事项'}
          </button>
        </>
      }
    >
      <div className="field-grid">
        <div className="field field-wide">
          <label htmlFor="new-title">事项名称</label>
          <input
            id="new-title"
            value={title}
            onChange={(e) => setTitle(e.target.value)}
            placeholder="例如：登录接口联调"
            maxLength={120}
            autoFocus
          />
        </div>
        <div className="field">
          <label htmlFor="new-category">项目 / 分类</label>
          <input
            id="new-category"
            value={category}
            onChange={(e) => setCategory(e.target.value)}
            list="new-category-options"
            placeholder="可不填"
            maxLength={40}
          />
          <datalist id="new-category-options">
            {categories.map((value) => (
              <option key={value} value={value} />
            ))}
          </datalist>
        </div>
        <div className="field">
          <label htmlFor="new-status">状态</label>
          <select id="new-status" value={status} onChange={(e) => setStatus(e.target.value as ItemStatus)}>
            {(Object.keys(STATUS_LABEL) as ItemStatus[]).map((value) => (
              <option key={value} value={value}>
                {STATUS_LABEL[value]}
              </option>
            ))}
          </select>
          <span className="field-hint">{STATUS_HINT[status]}</span>
        </div>
        <div className="field">
          <label htmlFor="new-progress">进度 %</label>
          <input
            id="new-progress"
            type="number"
            min={0}
            max={100}
            value={progress}
            onChange={(e) => setProgress(e.target.value)}
            placeholder="未评估"
          />
        </div>
        {progress.trim() !== '' ? (
          <div className="field">
            <label htmlFor="new-basis">这个数字</label>
            <select id="new-basis" value={basis} onChange={(e) => setBasis(e.target.value as ProgressBasis)}>
              <option value="stated">是我明确说的</option>
              <option value="confirmed_estimate">是估算，我已确认</option>
            </select>
          </div>
        ) : null}
        <div className="field">
          <label htmlFor="new-date">从哪天开始 / 事情发生在</label>
          <input id="new-date" type="date" value={occurredOn} max={today} onChange={(e) => setOccurredOn(e.target.value)} />
        </div>
        <div className="field field-wide">
          <label htmlFor="new-detail">需求说明</label>
          <textarea
            id="new-detail"
            rows={3}
            value={detailText}
            onChange={(e) => setDetailText(e.target.value)}
            placeholder="可不填。要做什么、为什么、做到什么算完成、下一步；越精简越好，建议 200 字以内。"
            maxLength={2000}
          />
        </div>
        <div className="field field-wide">
          <label htmlFor="new-summary">备注</label>
          <textarea
            id="new-summary"
            rows={2}
            value={summary}
            onChange={(e) => setSummary(e.target.value)}
            placeholder="可不填"
            maxLength={500}
          />
        </div>
      </div>
      {error ? <p className="form-error">{error}</p> : null}
      <p className="field-hint">
        手动填入的数字视为你明确给出的；如果是估计值，请选“估算，我已确认”，报告里会分开统计。
      </p>
    </Modal>
  );
}
