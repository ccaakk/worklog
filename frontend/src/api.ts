import type {
  Item,
  ItemDetail,
  ItemStatus,
  MergePreview,
  Note,
  NoteSearchResult,
  PreviewResponse,
  Proposal,
  ReportRecord,
  ReportSkill,
  ReportSkillDeleteResult,
  ReportSkillImportResult,
  SkillCatalogEntry,
  SkillReveal,
  Reminder,
  StaleResult,
  StatusInfo,
} from './types';

export class ApiError extends Error {
  status: number;
  constructor(message: string, status: number) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  let response: Response;
  try {
    response = await fetch(path, {
      ...init,
      headers: { 'Content-Type': 'application/json', ...(init?.headers ?? {}) },
    });
  } catch {
    throw new ApiError('连不上本机服务。请确认程序仍在运行。', 0);
  }
  const text = await response.text();
  let data: unknown = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = null;
  }
  if (!response.ok) {
    const message =
      data && typeof data === 'object' && 'error' in data && typeof data.error === 'string'
        ? data.error
        : `请求没有成功（${response.status}）`;
    throw new ApiError(message, response.status);
  }
  return data as T;
}

export const api = {
  get: <T>(path: string) => request<T>(path),
  post: <T>(path: string, body: unknown = {}) =>
    request<T>(path, { method: 'POST', body: JSON.stringify(body) }),
  patch: <T>(path: string, body: unknown) =>
    request<T>(path, { method: 'PATCH', body: JSON.stringify(body) }),
  del: <T>(path: string) => request<T>(path, { method: 'DELETE' }),

  status: () => api.get<StatusInfo>('/api/status'),

  notes: () => api.get<{ notes: Note[] }>('/api/notes?limit=40'),
  submitNote: (text: string) => api.post<{ note: Note }>('/api/notes', { text }),
  searchNotes: (q: string) =>
    api.get<NoteSearchResult>(`/api/notes/search?q=${encodeURIComponent(q)}`),
  ignoreNote: (id: string) => api.post<{ note: Note }>(`/api/notes/${id}/ignore`),
  unignoreNote: (id: string) => api.post<{ note: Note }>(`/api/notes/${id}/unignore`),
  stale: () => api.get<StaleResult>('/api/stale'),
  confirmProposal: (id: string, changes: unknown[]) =>
    api.post<{ proposal: Proposal }>(`/api/proposals/${id}/confirm`, { changes }),
  discardProposal: (id: string) =>
    api.post<{ proposal: Proposal }>(`/api/proposals/${id}/discard`),

  items: (includeMerged = false) =>
    api.get<{ items: Item[]; categories: string[]; today: string }>(
      `/api/items${includeMerged ? '?include_merged=1' : ''}`,
    ),
  item: (id: string, beforeId?: number) =>
    api.get<ItemDetail>(`/api/items/${id}${beforeId != null ? `?before_id=${beforeId}` : ''}`),
  createItem: (input: Record<string, unknown>) =>
    api.post<{ item: Item }>('/api/items', input),
  patchItem: (id: string, input: Record<string, unknown>) =>
    api.patch<ItemDetail>(`/api/items/${id}`, input),
  reopenItem: (id: string, occurredOn: string) =>
    api.post<ItemDetail>(`/api/items/${id}/reopen`, { occurred_on: occurredOn }),
  mergePreview: (id: string, intoId: string) =>
    api.post<{ preview: MergePreview }>(`/api/items/${id}/merge-preview`, {
      into_item_id: intoId,
    }),
  mergeItem: (id: string, intoId: string) =>
    api.post<ItemDetail>(`/api/items/${id}/merge`, { into_item_id: intoId }),

  preview: (query: string) => api.get<PreviewResponse>(`/api/reports/preview?${query}`),
  finalize: (input: {
    preset: string;
    start?: string;
    end?: string;
    expected_fingerprint: string;
  }) => api.post<{ report: ReportRecord }>('/api/reports/finalize', input),

  reportSkills: () => api.get<{ skills: ReportSkill[] }>('/api/report-skills'),
  importReportSkill: (kind: string, content: string) =>
    api.post<ReportSkillImportResult>(`/api/report-skills/${kind}`, { content }),
  deleteReportSkill: (kind: string) =>
    api.del<ReportSkillDeleteResult>(`/api/report-skills/${encodeURIComponent(kind)}`),
  revealReportSkill: (kind: string) =>
    api.post<SkillReveal>(`/api/report-skills/${encodeURIComponent(kind)}/reveal`),
  allSkills: () => api.get<{ dir: string; skills: SkillCatalogEntry[] }>('/api/skills'),
  revealSkill: (dir: string) =>
    api.post<SkillReveal>(`/api/skills/${encodeURIComponent(dir)}/reveal`),

  reminders: (all = false) =>
    api.get<{ now: string; reminders: Reminder[] }>(`/api/reminders${all ? '?all=1' : ''}`),
  dueReminders: () => api.get<{ reminders: Reminder[] }>('/api/reminders/due'),
  createReminder: (input: Record<string, unknown>) =>
    api.post<{ reminder: Reminder }>('/api/reminders', input),
  ackReminder: (id: string) => api.post<{ reminder: Reminder }>(`/api/reminders/${id}/ack`),
  snoozeReminder: (id: string, minutes: number) =>
    api.post<{ reminder: Reminder }>(`/api/reminders/${id}/snooze`, { minutes }),
  doneReminder: (id: string) => api.post<{ reminder: Reminder }>(`/api/reminders/${id}/done`),
  cancelReminder: (id: string) => api.post<{ reminder: Reminder }>(`/api/reminders/${id}/cancel`),
};

export type ManualItemInput = {
  title: string;
  category: string | null;
  detail?: string | null;
  status: ItemStatus;
  progress: number | null;
  progress_basis?: 'stated' | 'confirmed_estimate' | null;
  occurred_on?: string;
  summary?: string;
};
