import { useCallback, useEffect, useMemo, useState } from 'react';
import { api } from '../api';
import { Icon, ProgressDisplay, Spinner, StatusPill, useToast } from '../components/ui';
import {
  addDays,
  basisLabel,
  cx,
  errorMessage,
  formatPercent,
  fullDate,
  localDateTime,
  progressText,
  shortDate,
  STATUS_LABEL,
} from '../lib';
import type {
  PreviewResponse,
  Preset,
  ReportItem,
  ReportPayload,
  StatusInfo,
} from '../types';
import { ReportSkillsPanel } from './ReportSkillsPanel';

const PRESETS: Array<{ value: Preset; label: string }> = [
  { value: 'this_week', label: '本周' },
  { value: 'last_week', label: '上周' },
  { value: 'this_month', label: '本月' },
  { value: 'last_month', label: '上月' },
  { value: 'custom', label: '自定义' },
];

const REASON_LABEL: Record<string, { title: string; hint: string }> = {
  planned: { title: '计划中，尚未开工', hint: '还没有实际工作记录' },
  dropped: { title: '本期放弃', hint: '已决定不做' },
  no_activity: {
    title: '持续在办，本期没有记录',
    hint: '周期结束时仍在推进或受阻，但本期没有确认过进展、状态或工作记录',
  },
};

export function ReportsPage({ status }: { status: StatusInfo }) {
  const [preset, setPreset] = useState<Preset>('this_week');
  const [customStart, setCustomStart] = useState(addDays(status.today, -6));
  const [customEnd, setCustomEnd] = useState(status.today);
  const [customApplied, setCustomApplied] = useState({
    start: addDays(status.today, -6),
    end: status.today,
  });
  const [customError, setCustomError] = useState<string | null>(null);
  const [data, setData] = useState<PreviewResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [finalizing, setFinalizing] = useState(false);
  const notify = useToast();

  const query = useMemo(() => {
    if (preset === 'custom') {
      return `preset=custom&start=${encodeURIComponent(customApplied.start)}&end=${encodeURIComponent(
        addDays(customApplied.end, 1),
      )}`;
    }
    return `preset=${preset}`;
  }, [preset, customApplied]);

  const fetchPreview = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const result = await api.preview(query);
      setData(result);
    } catch (err) {
      setData(null);
      setError(errorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [query]);

  useEffect(() => {
    void fetchPreview();
  }, [fetchPreview]);

  const applyCustom = () => {
    if (!customStart || !customEnd) {
      setCustomError('请选择开始和结束日期。');
      return;
    }
    if (customStart > customEnd) {
      setCustomError('开始日期不能晚于结束日期。');
      return;
    }
    if (customEnd > status.today) {
      setCustomError('结束日期不能晚于今天。');
      return;
    }
    setCustomError(null);
    setCustomApplied({ start: customStart, end: customEnd });
    if (preset === 'custom' && customStart === customApplied.start && customEnd === customApplied.end) {
      void fetchPreview();
    }
  };

  const finalize = async () => {
    if (!data || finalizing) return;
    setFinalizing(true);
    try {
      const period = data.period;
      const { report } = await api.finalize({
        preset: period.preset,
        ...(period.kind === 'custom' ? { start: period.start, end: period.end } : {}),
        expected_fingerprint: data.preview.fingerprint,
      });
      notify(`v${report.version} 已定稿，Markdown 已保存到 reports 目录。`);
      downloadReport(report.id);
      await fetchPreview();
    } catch (err) {
      notify(errorMessage(err), 'error');
      await fetchPreview();
    } finally {
      setFinalizing(false);
    }
  };

  return (
    <div className="page reports-page">
      <header className="page-heading split-heading">
        <div>
          <p className="eyebrow">报告</p>
          <h1>周报月报，从记录里长出来</h1>
          <p className="lede">
            这里没有代写数字。完成率、平均进度和每一条依据，都由程序按已确认的记录算出来。
          </p>
        </div>
      </header>

      <section className="report-controls">
        <div className="preset-tabs" role="tablist" aria-label="报告周期">
          {PRESETS.map((item) => (
            <button
              key={item.value}
              type="button"
              role="tab"
              aria-selected={preset === item.value}
              className={cx('preset-tab', preset === item.value && 'is-active')}
              onClick={() => setPreset(item.value)}
            >
              {item.label}
            </button>
          ))}
        </div>
        {preset === 'custom' ? (
          <div className="custom-range">
            <label>
              <span>从</span>
              <input
                type="date"
                value={customStart}
                max={status.today}
                onChange={(e) => setCustomStart(e.target.value)}
              />
            </label>
            <span className="range-dash">至</span>
            <label>
              <span>到（含当天）</span>
              <input
                type="date"
                value={customEnd}
                max={status.today}
                onChange={(e) => setCustomEnd(e.target.value)}
              />
            </label>
            <button className="btn btn-dark btn-sm" type="button" onClick={applyCustom}>
              查看这段时间
            </button>
            {customError ? <span className="range-error">{customError}</span> : null}
          </div>
        ) : null}
      </section>

      {loading ? (
        <div className="report-loading">
          <Spinner label="正在对账，稍等" />
          <div className="skeleton-row">
            <span />
            <span />
            <span />
            <span />
          </div>
        </div>
      ) : error || !data ? (
        <div className="notice notice-error">
          <Icon name="info" />
          <span>{error ?? '没有拿到报告数据。'}</span>
          <button className="btn btn-ghost btn-sm" type="button" onClick={() => void fetchPreview()}>
            再试一次
          </button>
        </div>
      ) : (
        <ReportBody
          data={data}
          finalizing={finalizing}
          onFinalize={() => void finalize()}
        />
      )}

      <ReportSkillsPanel />
    </div>
  );
}

function downloadReport(id: string) {
  const anchor = document.createElement('a');
  anchor.href = `/api/reports/${id}/markdown`;
  anchor.rel = 'noopener';
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
}

function ReportBody({
  data,
  finalizing,
  onFinalize,
}: {
  data: PreviewResponse;
  finalizing: boolean;
  onFinalize: () => void;
}) {
  const { preview, period, current, versions } = data;
  const m = preview.metrics;
  const endInclusive = addDays(preview.period_end, -1);
  const latest = versions.find((version) => version.is_latest);
  const nextVersion = (current.latest_version ?? 0) + 1;

  return (
    <>
      <section className="report-hero">
        <div className="report-period">
          <div>
            <span className="report-kind">
              {preview.kind === 'weekly' ? '周报' : preview.kind === 'monthly' ? '月报' : '阶段报告'}
            </span>
            <h2>{preview.period_label}</h2>
          </div>
          <div className="period-bounds">
            <span>
              {fullDate(preview.period_start)} — {fullDate(endInclusive)}
            </span>
            <span>按事情发生日期 · {preview.timezone}</span>
          </div>
        </div>

        <div className="metrics-grid">
          <div className="metric-card rate-card">
            <div className="rate-ring" style={{ ['--rate' as string]: `${(m.completion_rate ?? 0) * 360}deg` }}>
              <div className="rate-center">
                <strong>{formatPercent(m.completion_rate)}</strong>
                <span>{m.completion_rate === null ? '没有可算的事项' : '完成率'}</span>
              </div>
            </div>
            <div className="rate-copy">
              <span className="metric-kicker">本期有推进的事项</span>
              <p>
                <strong>{m.completed}</strong> 件完成，<strong>{m.active}</strong> 件仍在推进或受阻
              </p>
              <span className="metric-sub">
                {m.completion_rate === null
                  ? '本期还没有进入计算的事项，所以不显示 0%。'
                  : `完成率 = ${m.completed} ÷（${m.completed} + ${m.active}）`}
              </span>
            </div>
          </div>

          <div className="metric-card metric-complete">
            <span className="metric-kicker">本期完成</span>
            <strong className="metric-number">{m.completed}</strong>
            <span className="metric-sub">完成发生在期内，且期末仍是已完成</span>
          </div>

          <div className="metric-card metric-active">
            <span className="metric-kicker">推进中 / 受阻</span>
            <strong className="metric-number">{m.active}</strong>
            <span className="metric-sub">期末仍开着，且本期有确认过的记录</span>
          </div>

          <div className="metric-card metric-progress">
            <span className="metric-kicker">在办事项的进度</span>
            <div className="avg-row">
              <span>明确值平均</span>
              <strong>{m.avg_stated === null ? '—' : `${m.avg_stated}%`}</strong>
              <small>
                {m.stated_progress}/{m.active} 项有明确值
              </small>
            </div>
            <div className="avg-row avg-secondary">
              <span>计入已确认估算</span>
              <strong>{m.avg_with_estimates === null ? '—' : `${m.avg_with_estimates}%`}</strong>
              <small>
                {m.known_progress}/{m.active} 项有值 · {m.estimated_progress} 项是估算
              </small>
            </div>
          </div>
        </div>

        <div
          className={cx(
            'final-bar',
            current.has_final && current.same_as_latest && 'final-ok',
            current.has_final && current.stale && 'final-stale',
          )}
        >
          <div className="final-copy">
            {!current.has_final ? (
              <>
                <strong>还只是预览</strong>
                <span>定稿会把这版的事实和数字冻结，并写出一份 Markdown。之后再补记，会提示生成修订版，不改旧版。</span>
              </>
            ) : current.same_as_latest ? (
              <>
                <strong>
                  <Icon name="check" size={16} /> 已定稿 v{current.latest_version}
                </strong>
                <span>
                  当前记录与定稿完全一致，定稿于 {latest ? localDateTime(latest.finalized_at) : ''}。
                </span>
              </>
            ) : (
              <>
                <strong>
                  <Icon name="info" size={16} /> 定稿后有新修正
                </strong>
                <span>
                  v{current.latest_version} 仍原样保留。当前记录算出的结果已经不同，可以生成 v{nextVersion} 修订版。
                </span>
              </>
            )}
          </div>
          <div className="final-actions">
            {latest ? (
              <a className="btn btn-outline btn-sm" href={`/api/reports/${latest.id}/markdown`}>
                <Icon name="download" size={15} /> 下载 v{latest.version}
              </a>
            ) : null}
            {!current.has_final || current.stale ? (
              <button className="btn btn-primary" type="button" onClick={onFinalize} disabled={finalizing}>
                {finalizing ? (
                  <Spinner label="正在冻结" />
                ) : (
                  <>
                    {current.stale ? `生成修订版 v${nextVersion} 并导出` : '定稿并导出 Markdown'}
                    <Icon name="download" size={16} />
                  </>
                )}
              </button>
            ) : null}
          </div>
        </div>
      </section>

      <div className="report-grid">
        <div className="report-main">
          <ReportSection
            title="本期完成"
            count={preview.completed.length}
            empty="本期还没有完成的事项。"
            items={preview.completed}
            tone="done"
          />
          <ReportSection
            title="本期推进中 / 受阻"
            count={preview.active.length}
            empty="本期没有仍在推进或受阻且有记录的事项。"
            items={preview.active}
            tone="active"
          />
        </div>

        <aside className="report-side">
          <section className="report-card excluded-card">
            <div className="card-heading">
              <h3>不计入完成率</h3>
              <span className="count-badge">{preview.excluded.length}</span>
            </div>
            <p className="card-hint">它们单独列出，但不进入分子或分母。</p>
            {preview.excluded.length === 0 ? (
              <p className="quiet-line">没有需要排除的事项。</p>
            ) : (
              (Object.keys(REASON_LABEL) as Array<keyof typeof REASON_LABEL>).map((reason) => {
                const list = preview.excluded.filter((item) => item.reason === reason);
                if (list.length === 0) return null;
                const meta = REASON_LABEL[reason]!;
                return (
                  <div key={reason} className={cx('excluded-group', `reason-${reason}`)}>
                    <div className="excluded-title">
                      <strong>{meta.title}</strong>
                      <span>{meta.hint}</span>
                    </div>
                    <ul>
                      {list.map((item) => (
                        <li key={item.item_id}>{item.title}</li>
                      ))}
                    </ul>
                  </div>
                );
              })
            )}
          </section>

          <section className="report-card versions-card">
            <div className="card-heading">
              <h3>定稿记录</h3>
              <span className="count-badge">{versions.length}</span>
            </div>
            {versions.length === 0 ? (
              <p className="quiet-line">这份报告还没有定稿版本。</p>
            ) : (
              <ul className="version-list">
                {versions.map((version) => {
                  const state = version.is_latest
                    ? version.same_as_current
                      ? '与当前一致'
                      : '有新修正'
                    : '已被替代';
                  return (
                    <li key={version.id}>
                      <div>
                        <strong>v{version.version}</strong>
                        <span>{localDateTime(version.finalized_at)}</span>
                        <span className={cx('version-state', !version.is_latest && 'superseded', version.is_latest && !version.same_as_current && 'stale')}>
                          {state}
                        </span>
                      </div>
                      <a
                        className="icon-btn"
                        href={`/api/reports/${version.id}/markdown`}
                        title={`下载 v${version.version}`}
                        aria-label={`下载 v${version.version}`}
                      >
                        <Icon name="download" size={17} />
                      </a>
                    </li>
                  );
                })}
              </ul>
            )}
            <p className="card-hint">每一版都冻结在本机数据文件里，Markdown 只是导出的副本。</p>
          </section>
        </aside>
      </div>

      <details className="audit-card">
        <summary>
          <span>
            <Icon name="info" size={17} /> 这一版是怎么算出来的
          </span>
          <Icon name="chevron" size={17} />
        </summary>
        <div className="audit-body">
          <div className="audit-grid">
            <div>
              <h4>进入分子的记录 · 本期完成</h4>
              {preview.completed.length === 0 ? (
                <p className="quiet-line">无</p>
              ) : (
                <ul>
                  {preview.completed.map((item) => (
                    <li key={item.item_id}>
                      <strong>{item.title}</strong>
                      {item.events[0] ? ` · 完成记录于 ${shortDate(lastDoneDate(item))}` : ''}
                    </li>
                  ))}
                </ul>
              )}
            </div>
            <div>
              <h4>进入分母的在办记录 · 本期有进展</h4>
              {preview.active.length === 0 ? (
                <p className="quiet-line">无</p>
              ) : (
                <ul>
                  {preview.active.map((item) => (
                    <li key={item.item_id}>
                      <strong>{item.title}</strong> · {STATUS_LABEL[item.status]} ·{' '}
                      {basisLabel(item.progress_basis)}
                      {item.progress === null ? '' : ` ${item.progress}%`}
                    </li>
                  ))}
                </ul>
              )}
            </div>
            <div>
              <h4>不计入的事项</h4>
              {preview.excluded.length === 0 ? (
                <p className="quiet-line">无</p>
              ) : (
                <ul>
                  {preview.excluded.map((item) => (
                    <li key={item.item_id}>
                      <strong>{item.title}</strong> · {REASON_LABEL[item.reason]?.title ?? item.reason}
                    </li>
                  ))}
                </ul>
              )}
            </div>
          </div>
          <div className="rule-block">
            <h4>固定口径</h4>
            <ol>
              {preview.rule_notes.map((note) => (
                <li key={note}>{note}</li>
              ))}
            </ol>
          </div>
          <p className="fingerprint-line">
            事实指纹 <code>{preview.fingerprint.slice(0, 16)}</code> · 同一组事实永远算出同一结果；指纹变化才需要修订。
          </p>
        </div>
      </details>

      <p className="report-footnote">
        <Icon name="lock" size={15} /> 报告全部在本机生成。整理建议由 Claude Code 提出，也必须经你确认才会成为事实。
      </p>
    </>
  );
}

function lastDoneDate(item: ReportItem): string {
  const withDone = [...item.events].reverse().find((event) => event.changes.some((change) => change.includes('状态 → 完成')));
  return withDone?.occurred_on ?? item.events.at(-1)?.occurred_on ?? '';
}

function ReportSection({
  title,
  count,
  empty,
  items,
  tone,
}: {
  title: string;
  count: number;
  empty: string;
  items: ReportItem[];
  tone: 'done' | 'active';
}) {
  return (
    <section className={cx('report-card report-section', `section-${tone}`)}>
      <div className="card-heading">
        <h3>{title}</h3>
        <span className="count-badge">{count}</span>
      </div>
      {items.length === 0 ? (
        <p className="quiet-line section-empty">{empty}</p>
      ) : (
        <div className="report-items">
          {items.map((item) => (
            <article key={item.item_id} className="report-item">
              <header className="report-item-head">
                <div>
                  <h4>{item.title}</h4>
                  <div className="report-item-meta">
                    {item.category ? <span>{item.category}</span> : <span className="muted">未分类</span>}
                    <StatusPill status={item.status} small />
                    {item.progress_basis ? (
                      <span className={cx('basis-tag', item.progress_basis === 'confirmed_estimate' && 'basis-estimate')}>
                        {basisLabel(item.progress_basis)}
                      </span>
                    ) : null}
                  </div>
                </div>
                <div className="report-item-progress">
                  <ProgressDisplay progress={item.progress} basis={item.progress_basis} status={item.status} compact />
                </div>
              </header>
              <ul className="report-events">
                {item.events.map((event) => (
                  <li key={event.id}>
                    <time>{shortDate(event.occurred_on)}</time>
                    <div>
                      {event.summary ? <p>{event.summary}</p> : null}
                      {event.changes.length > 0 ? (
                        <div className="event-changes">
                          {event.changes.map((change) => (
                            <span key={change}>{change}</span>
                          ))}
                        </div>
                      ) : null}
                      {event.evidence ? (
                        <div className="timeline-evidence">
                          <span>原话</span>
                          <q>{event.evidence}</q>
                        </div>
                      ) : null}
                    </div>
                  </li>
                ))}
              </ul>
            </article>
          ))}
        </div>
      )}
    </section>
  );
}
