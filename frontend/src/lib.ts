import type { ItemStatus, ProgressBasis, TimelineEvent } from './types';

export const STATUS_LABEL: Record<ItemStatus, string> = {
  planned: '计划中',
  in_progress: '推进中',
  blocked: '受阻',
  done: '已完成',
  dropped: '已放弃',
};

export const STATUS_ORDER: ItemStatus[] = [
  'in_progress',
  'blocked',
  'planned',
  'done',
  'dropped',
];

export const STATUS_HINT: Record<ItemStatus, string> = {
  planned: '还没开工，不算本期有进展',
  in_progress: '正在做',
  blocked: '在等别人或外部条件',
  done: '已经交付或收尾',
  dropped: '不打算继续了',
};

export function basisLabel(basis: ProgressBasis | null | undefined): string {
  if (basis === 'confirmed_estimate') return '估算（已确认）';
  if (basis === 'stated') return '明确值';
  return '未评估';
}

export function parseDate(date: string): Date {
  const [y, m, d] = date.split('-').map(Number) as [number, number, number];
  return new Date(Date.UTC(y, m - 1, d));
}

export function dateString(date: Date): string {
  return date.toISOString().slice(0, 10);
}

export function addDays(date: string, days: number): string {
  const dt = parseDate(date);
  dt.setUTCDate(dt.getUTCDate() + days);
  return dateString(dt);
}

export function shortDate(date: string): string {
  if (!date) return '';
  const [, m, d] = date.split('-').map(Number) as [number, number, number];
  return `${m}月${d}日`;
}

export function fullDate(date: string): string {
  if (!date) return '';
  const [y, m, d] = date.split('-').map(Number) as [number, number, number];
  return `${y}年${m}月${d}日`;
}

export function weekday(date: string): string {
  return ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][parseDate(date).getUTCDay()] ?? '';
}

export function localDateTime(iso: string): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  const now = new Date();
  const sameYear = d.getFullYear() === now.getFullYear();
  const pad = (n: number) => String(n).padStart(2, '0');
  const base = `${sameYear ? '' : `${d.getFullYear()}年`}${d.getMonth() + 1}月${d.getDate()}日 ${pad(d.getHours())}:${pad(d.getMinutes())}`;
  return base;
}

export function formatPercent(rate: number | null): string {
  if (rate === null) return '—';
  const value = Math.round(rate * 1000) / 10;
  return `${Number.isInteger(value) ? value : value.toFixed(1)}%`;
}

export function progressText(progress: number | null, basis: ProgressBasis | null): string {
  if (progress === null) return '未评估';
  return basis === 'confirmed_estimate' ? `约 ${progress}%（估算）` : `${progress}%`;
}

export function eventChangeLabels(event: TimelineEvent): string[] {
  const patch = event.patch;
  const labels: string[] = [];
  if (typeof patch.status === 'string') {
    labels.push(`状态 → ${STATUS_LABEL[patch.status as ItemStatus] ?? patch.status}`);
  }
  if ('progress' in patch) {
    if (patch.progress === null) labels.push('进度 → 未评估');
    else {
      const basis =
        patch.progress_basis === 'confirmed_estimate'
          ? '估算'
          : patch.progress_basis === 'stated'
            ? '明确'
            : '';
      labels.push(`进度 → ${String(patch.progress)}%${basis ? `（${basis}）` : ''}`);
    }
  } else if ('progress_basis' in patch) {
    labels.push(patch.progress_basis === 'confirmed_estimate' ? '进度改记为估算' : '进度改记为明确值');
  }
  if (typeof patch.title === 'string') labels.push(`名称 → ${patch.title}`);
  if ('category' in patch) {
    labels.push(`分类 → ${typeof patch.category === 'string' ? patch.category : '无'}`);
  }
  if ('detail' in patch) {
    labels.push(patch.detail === null ? '需求说明已清空' : '需求说明已更新');
  }
  return labels;
}

export function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : '出了点问题，请再试一次';
}

export function cx(...classes: Array<string | false | null | undefined>): string {
  return classes.filter(Boolean).join(' ');
}
