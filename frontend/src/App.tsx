import { useEffect, useState } from 'react';
import { api } from './api';
import { ReminderPopups } from './components/ReminderPopups';
import { Icon, Spinner, ToastProvider } from './components/ui';
import type { IconName } from './components/ui';
import { cx, errorMessage } from './lib';
import { CapturePage } from './pages/CapturePage';
import { ItemsPage } from './pages/ItemsPage';
import { RemindersPage } from './pages/RemindersPage';
import { ReportsPage } from './pages/ReportsPage';
import { TemplatesPage } from './pages/TemplatesPage';
import type { StatusInfo } from './types';

type Tab = 'capture' | 'items' | 'reports' | 'templates' | 'reminders';

const TABS: Array<{ value: Tab; label: string; icon: IconName; hint: string }> = [
  { value: 'capture', label: '记一笔', icon: 'pen', hint: '把刚发生的事说出来' },
  { value: 'items', label: '事项', icon: 'list', hint: '看进展，补记录' },
  { value: 'reports', label: '报告', icon: 'chart', hint: '周报、月报和依据' },
  { value: 'templates', label: '自定义模板', icon: 'spark', hint: '日报周报月报的 skill 模板' },
  { value: 'reminders', label: '提醒', icon: 'bell', hint: '到点提醒，别错过' },
];

function tabFromHash(): Tab {
  const value = window.location.hash.replace('#', '');
  return value === 'items' ||
    value === 'reports' ||
    value === 'templates' ||
    value === 'reminders'
    ? value
    : 'capture';
}

export default function App() {
  const [tab, setTab] = useState<Tab>(tabFromHash);
  const [status, setStatus] = useState<StatusInfo | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reloadKey, setReloadKey] = useState(0);

  useEffect(() => {
    const onHash = () => setTab(tabFromHash());
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  }, []);

  useEffect(() => {
    let cancelled = false;
    setError(null);
    api
      .status()
      .then((info) => {
        if (!cancelled) setStatus(info);
      })
      .catch((err) => {
        if (!cancelled) setError(errorMessage(err));
      });
    return () => {
      cancelled = true;
    };
  }, [reloadKey]);

  useEffect(() => {
    const timer = window.setInterval(() => {
      api
        .status()
        .then((info) => setStatus(info))
        .catch(() => {
          // Keep the last known status; page-level actions report connection errors.
        });
    }, 4000);
    return () => window.clearInterval(timer);
  }, []);

  const navigate = (next: Tab) => {
    if (next === tab) return;
    window.location.hash = next;
    window.scrollTo({ top: 0, behavior: 'smooth' });
  };

  return (
    <ToastProvider>
      <div className="app-shell">
        <aside className="sidebar">
          <a className="brand" href="#capture" aria-label="记工首页">
            <span className="brand-mark">记</span>
            <span className="brand-copy">
              <strong>记工</strong>
              <small>做过的事，自己会算清楚</small>
            </span>
          </a>

          <nav className="side-nav" aria-label="主导航">
            {TABS.map((item) => (
              <button
                key={item.value}
                type="button"
                className={cx('nav-item', tab === item.value && 'is-active')}
                onClick={() => navigate(item.value)}
                aria-current={tab === item.value ? 'page' : undefined}
              >
                <span className="nav-icon">
                  <Icon name={item.icon} size={19} />
                </span>
                <span className="nav-copy">
                  <strong>{item.label}</strong>
                  <small>{item.hint}</small>
                </span>
              </button>
            ))}
          </nav>

          <div className="sidebar-spacer" />

          {status ? (
            <div className="side-agent">
              <span className={cx('agent-light', status.pending_notes === 0 ? 'is-on' : 'is-off')} />
              <div>
                <strong>整理交给 Claude Code</strong>
                <small>
                  {status.pending_notes > 0
                    ? `${status.pending_notes} 条原话待整理 · 在 CC 里输入 /worklog`
                    : status.pending_proposals > 0
                      ? `${status.pending_proposals} 条建议待确认`
                      : '在 CC 里输入 /worklog 即可整理'}
                </small>
              </div>
            </div>
          ) : null}

          <div className="side-data">
            <span className="side-data-title">你的记录</span>
            <div className="side-data-actions">
              <a href="/api/backup/database" title="下载可恢复的数据库备份">
                <Icon name="database" size={15} /> 备份数据库
              </a>
              <a href="/api/backup/json" title="下载一份可读的完整导出">
                <Icon name="download" size={15} /> 导出全部 JSON
              </a>
            </div>
          </div>

          <p className="side-privacy">
            <Icon name="lock" size={14} />
            数据保存在本机数据文件。整理由 Claude Code 完成，建议经你确认才会入账。
          </p>
        </aside>

        <main className="main">
          {error ? (
            <div className="boot-state">
              <span className="empty-glyph">记</span>
              <h1>连不上本机服务</h1>
              <p>{error}</p>
              <button className="btn btn-primary" type="button" onClick={() => setReloadKey((k) => k + 1)}>
                再试一次
              </button>
            </div>
          ) : !status ? (
            <div className="boot-state">
              <Spinner label="正在打开记录本" />
            </div>
          ) : tab === 'items' ? (
            <ItemsPage key="items" />
          ) : tab === 'reports' ? (
            <ReportsPage key="reports" status={status} />
          ) : tab === 'templates' ? (
            <TemplatesPage key="templates" />
          ) : tab === 'reminders' ? (
            <RemindersPage key="reminders" />
          ) : (
            <CapturePage key="capture" status={status} onNavigate={navigate} />
          )}
        </main>

        <nav className="mobile-nav" aria-label="移动端导航">
          {TABS.map((item) => (
            <button
              key={item.value}
              type="button"
              className={cx('mobile-nav-item', tab === item.value && 'is-active')}
              onClick={() => navigate(item.value)}
            >
              <Icon name={item.icon} size={20} />
              <span>{item.label}</span>
            </button>
          ))}
        </nav>
      </div>
      <ReminderPopups />
    </ToastProvider>
  );
}
