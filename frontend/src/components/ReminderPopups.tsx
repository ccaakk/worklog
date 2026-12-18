import { useCallback, useEffect, useState } from 'react';
import { api } from '../api';
import { Icon, useToast } from './ui';
import { errorMessage, reminderWhenLabel, repeatLabel } from '../lib';
import type { Reminder } from '../types';

/** Persistent bottom-right reminder cards while the page is open; polls the due list every 5 seconds. */
export function ReminderPopups() {
  const [due, setDue] = useState<Reminder[]>([]);
  const [busyId, setBusyId] = useState<string | null>(null);
  const notify = useToast();

  const refresh = useCallback(async () => {
    try {
      const data = await api.dueReminders();
      setDue(data.reminders);
    } catch {
      // Keep the cards already shown; the next poll retries.
    }
  }, []);

  useEffect(() => {
    void refresh();
    const timer = window.setInterval(() => {
      void refresh();
    }, 5000);
    const onFocus = () => {
      void refresh();
    };
    const onVisibility = () => {
      if (document.visibilityState === 'visible') void refresh();
    };
    window.addEventListener('focus', onFocus);
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener('focus', onFocus);
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [refresh]);

  const act = async (reminder: Reminder, action: 'ack' | 'done' | 'snooze', minutes = 0) => {
    if (busyId) return;
    setBusyId(reminder.id);
    try {
      if (action === 'ack') await api.ackReminder(reminder.id);
      else if (action === 'done') await api.doneReminder(reminder.id);
      else await api.snoozeReminder(reminder.id, minutes);
      setDue((current) => current.filter((item) => item.id !== reminder.id));
      if (action === 'snooze') {
        notify(`已延后${minutes === 60 ? ' 1 小时' : ` ${minutes} 分钟`}再提醒。`, 'info');
      }
    } catch (error) {
      notify(errorMessage(error), 'error');
    } finally {
      setBusyId(null);
      void refresh();
    }
  };

  if (due.length === 0) return null;

  return (
    <div className="reminder-popups" aria-live="assertive">
      {due.map((reminder) => {
        const recurring = reminder.repeat_kind !== 'none';
        const when = reminder.fired_for_at ?? reminder.remind_at;
        const busy = busyId === reminder.id;
        return (
          <div key={reminder.id} className="reminder-popup" role="alert">
            <div className="reminder-popup-head">
              <span className="reminder-popup-icon">
                <Icon name="bell" size={16} />
              </span>
              <span className="reminder-popup-kicker">提醒 · {reminderWhenLabel(when)}</span>
            </div>
            <strong className="reminder-popup-text">{reminder.text}</strong>
            {recurring ? <span className="reminder-popup-meta">{repeatLabel(reminder)}</span> : null}
            <div className="reminder-popup-actions">
              <button
                className="btn btn-primary btn-sm"
                type="button"
                disabled={busy}
                onClick={() => void act(reminder, 'ack')}
              >
                知道了
              </button>
              <button
                className="btn btn-ghost btn-sm"
                type="button"
                disabled={busy}
                onClick={() => void act(reminder, 'snooze', 10)}
              >
                10 分钟后
              </button>
              <button
                className="btn btn-ghost btn-sm"
                type="button"
                disabled={busy}
                onClick={() => void act(reminder, 'snooze', 60)}
              >
                1 小时后
              </button>
              {recurring ? (
                <button
                  className="btn btn-ghost btn-sm"
                  type="button"
                  disabled={busy}
                  onClick={() => void act(reminder, 'done')}
                >
                  停止重复
                </button>
              ) : null}
            </div>
          </div>
        );
      })}
    </div>
  );
}
