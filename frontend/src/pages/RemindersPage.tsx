import { useCallback, useEffect, useMemo, useState } from 'react';
import { api } from '../api';
import { Icon, Modal, Spinner, useToast } from '../components/ui';
import {
  cx,
  dayOfMonthFromInput,
  errorMessage,
  localInputToIso,
  nextRoundHourInput,
  reminderWhenLabel,
  repeatLabel,
  WEEKDAY_LABELS,
  weekdayFromInput,
} from '../lib';
import type { Reminder, ReminderRepeatKind } from '../types';

const REPEAT_OPTIONS: Array<{ value: ReminderRepeatKind; label: string }> = [
  { value: 'none', label: '不重复' },
  { value: 'daily', label: '每天' },
  { value: 'weekly', label: '每周' },
  { value: 'monthly', label: '每月' },
];

const MAX_TEXT = 500;

export function RemindersPage() {
  const [reminders, setReminders] = useState<Reminder[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [showHistory, setShowHistory] = useState(false);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [formOpen, setFormOpen] = useState(false);
  const [saving, setSaving] = useState(false);
  const [text, setText] = useState('');
  const [when, setWhen] = useState(() => nextRoundHourInput());
  const [repeatKind, setRepeatKind] = useState<ReminderRepeatKind>('none');
  const [weekday, setWeekday] = useState(() => weekdayFromInput(nextRoundHourInput()));
  const [day, setDay] = useState(() => dayOfMonthFromInput(nextRoundHourInput()));
  const [formError, setFormError] = useState<string | null>(null);
  const notify = useToast();

  const load = useCallback(async () => {
    try {
      const data = await api.reminders(true);
      setReminders(data.reminders);
      setLoadError(null);
    } catch (error) {
      setLoadError(errorMessage(error));
    }
  }, []);

  useEffect(() => {
    load().finally(() => setLoading(false));
  }, [load]);

  useEffect(() => {
    const timer = window.setInterval(() => {
      void load();
    }, 15000);
    const onFocus = () => {
      void load();
    };
    window.addEventListener('focus', onFocus);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener('focus', onFocus);
    };
  }, [load]);

  const pending = useMemo(() => reminders.filter((r) => r.status === 'pending'), [reminders]);
  const history = useMemo(
    () =>
      reminders
        .filter((r) => r.status !== 'pending')
        .sort((a, b) => b.updated_at.localeCompare(a.updated_at)),
    [reminders],
  );
  const list = showHistory ? history : pending;

  const openForm = () => {
    const initial = nextRoundHourInput();
    setText('');
    setWhen(initial);
    setRepeatKind('none');
    setWeekday(weekdayFromInput(initial));
    setDay(dayOfMonthFromInput(initial));
    setFormError(null);
    setFormOpen(true);
  };

  const onWhenChange = (value: string) => {
    setWhen(value);
    if (repeatKind === 'weekly') setWeekday(weekdayFromInput(value));
    if (repeatKind === 'monthly') setDay(dayOfMonthFromInput(value));
  };

  const onRepeatChange = (value: ReminderRepeatKind) => {
    setRepeatKind(value);
    if (value === 'weekly') setWeekday(weekdayFromInput(when));
    if (value === 'monthly') setDay(dayOfMonthFromInput(when));
  };

  const submit = async () => {
    if (saving) return;
    if (!text.trim()) {
      setFormError('提醒内容不能为空。');
      return;
    }
    const iso = localInputToIso(when);
    if (!iso) {
      setFormError('请选择提醒时间。');
      return;
    }
    setSaving(true);
    setFormError(null);
    try {
      const payload: Record<string, unknown> = {
        text: text.trim(),
        remind_at: iso,
        repeat_kind: repeatKind,
      };
      if (repeatKind === 'weekly') payload.repeat_weekday = weekday;
      if (repeatKind === 'monthly') payload.repeat_day = day;
      const result = await api.createReminder(payload);
      notify(`已添加提醒：${reminderWhenLabel(result.reminder.remind_at)}`);
      setFormOpen(false);
      setShowHistory(false);
      await load();
    } catch (error) {
      setFormError(errorMessage(error));
    } finally {
      setSaving(false);
    }
  };

  const act = async (id: string, action: 'done' | 'cancel') => {
    if (busyId) return;
    setBusyId(id);
    try {
      if (action === 'done') await api.doneReminder(id);
      else await api.cancelReminder(id);
      notify(action === 'done' ? '已标记完成。' : '已删除提醒。');
      await load();
    } catch (error) {
      notify(errorMessage(error), 'error');
      await load();
    } finally {
      setBusyId(null);
    }
  };

  return (
    <div className="page reminders-page">
      <header className="page-heading split-heading">
        <div>
          <p className="eyebrow">提醒</p>
          <h1>到点提醒，别错过</h1>
          <p className="lede">
            到点时本机会在右下角弹出系统通知（网页没开也会提醒）；网页开着时右下角还会出现提醒卡片，可以“知道了”或稍后提醒。也可以在
            Claude Code 里说“明天下午 3 点提醒我给王工回电话”。
          </p>
        </div>
        <button className="btn btn-primary" type="button" onClick={openForm}>
          <Icon name="plus" size={16} /> 新增提醒
        </button>
      </header>

      <div className="reminder-tabs">
        <button
          type="button"
          className={cx('btn btn-sm', showHistory ? 'btn-ghost' : 'btn-dark')}
          onClick={() => setShowHistory(false)}
        >
          进行中 ({pending.length})
        </button>
        <button
          type="button"
          className={cx('btn btn-sm', showHistory ? 'btn-dark' : 'btn-ghost')}
          onClick={() => setShowHistory(true)}
        >
          已结束 ({history.length})
        </button>
      </div>

      {loading ? (
        <div className="empty-card">
          <Spinner label="正在查看提醒" />
        </div>
      ) : loadError ? (
        <div className="notice notice-error">
          <Icon name="info" />
          <span>{loadError}</span>
          <button
            className="btn btn-ghost btn-sm"
            type="button"
            onClick={() => {
              setLoading(true);
              void load().finally(() => setLoading(false));
            }}
          >
            再试一次
          </button>
        </div>
      ) : list.length === 0 ? (
        <div className={cx('empty-card', !showHistory && 'empty-first')}>
          <span className="empty-glyph">
            <Icon name="bell" size={22} />
          </span>
          <h3>{showHistory ? '还没有已结束的提醒' : '还没有提醒'}</h3>
          <p>
            {showHistory
              ? '完成或删除的提醒会留在这里。'
              : '点右上角“新增提醒”，或者在 Claude Code 里说“提醒我一下”。'}
          </p>
          {!showHistory ? (
            <button className="btn btn-primary" type="button" onClick={openForm}>
              <Icon name="plus" size={16} /> 新增提醒
            </button>
          ) : null}
        </div>
      ) : (
        <div className="reminder-list">
          {list.map((reminder) => {
            const recurring = reminder.repeat_kind !== 'none';
            const finished = reminder.status !== 'pending';
            return (
              <article key={reminder.id} className={cx('reminder-row', finished && 'is-finished')}>
                <span className="reminder-row-icon">
                  <Icon name="bell" size={18} />
                </span>
                <div className="reminder-row-main">
                  <strong className="reminder-row-text">{reminder.text}</strong>
                  <span className="reminder-row-meta">
                    {finished ? '' : `${reminderWhenLabel(reminder.remind_at)} · `}
                    {repeatLabel(reminder)}
                    {reminder.source === 'agent' ? (
                      <span className="event-tag tag-agent">来自 Claude Code</span>
                    ) : null}
                    {reminder.status === 'done' ? <span className="event-tag tag-quiet">已完成</span> : null}
                    {reminder.status === 'cancelled' ? (
                      <span className="event-tag tag-quiet">已取消</span>
                    ) : null}
                  </span>
                </div>
                {finished ? null : (
                  <div className="reminder-row-actions">
                    <button
                      className="btn btn-ghost btn-sm"
                      type="button"
                      disabled={busyId === reminder.id}
                      onClick={() => void act(reminder.id, 'done')}
                    >
                      {recurring ? '结束重复' : '完成'}
                    </button>
                    <button
                      className="btn btn-ghost btn-sm"
                      type="button"
                      disabled={busyId === reminder.id}
                      onClick={() => void act(reminder.id, 'cancel')}
                    >
                      删除
                    </button>
                  </div>
                )}
              </article>
            );
          })}
        </div>
      )}

      <Modal
        open={formOpen}
        onClose={() => setFormOpen(false)}
        title="新增提醒"
        footer={
          <>
            <button className="btn btn-ghost" type="button" onClick={() => setFormOpen(false)}>
              取消
            </button>
            <button
              className="btn btn-primary"
              type="button"
              disabled={saving || !text.trim()}
              onClick={() => void submit()}
            >
              {saving ? '保存中…' : '保存提醒'}
            </button>
          </>
        }
      >
        <div className="field">
          <label htmlFor="reminder-text">提醒内容</label>
          <textarea
            id="reminder-text"
            value={text}
            rows={3}
            maxLength={MAX_TEXT}
            placeholder="例如：给王工回电话"
            onChange={(event) => setText(event.target.value)}
          />
        </div>
        <div className="field-grid">
          <div className="field">
            <label htmlFor="reminder-when">提醒时间</label>
            <input
              id="reminder-when"
              type="datetime-local"
              value={when}
              onChange={(event) => onWhenChange(event.target.value)}
            />
          </div>
          <div className="field">
            <label htmlFor="reminder-repeat">重复</label>
            <select
              id="reminder-repeat"
              value={repeatKind}
              onChange={(event) => onRepeatChange(event.target.value as ReminderRepeatKind)}
            >
              {REPEAT_OPTIONS.map((option) => (
                <option key={option.value} value={option.value}>
                  {option.label}
                </option>
              ))}
            </select>
          </div>
          {repeatKind === 'weekly' ? (
            <div className="field">
              <label htmlFor="reminder-weekday">每周几</label>
              <select
                id="reminder-weekday"
                value={weekday}
                onChange={(event) => setWeekday(Number(event.target.value))}
              >
                {WEEKDAY_LABELS.map((label, index) => (
                  <option key={label} value={index + 1}>
                    {label}
                  </option>
                ))}
              </select>
            </div>
          ) : null}
          {repeatKind === 'monthly' ? (
            <div className="field">
              <label htmlFor="reminder-day">每月几号</label>
              <select id="reminder-day" value={day} onChange={(event) => setDay(Number(event.target.value))}>
                {Array.from({ length: 31 }, (_, index) => (
                  <option key={index + 1} value={index + 1}>
                    {index + 1} 号
                  </option>
                ))}
              </select>
            </div>
          ) : null}
        </div>
        {repeatKind !== 'none' ? (
          <p className="field-hint">
            第一次提醒按上面的日期时间；之后按所选规律重复（每月没有该日时按当月最后一天）。
          </p>
        ) : null}
        {formError ? <p className="form-error">{formError}</p> : null}
      </Modal>
    </div>
  );
}
