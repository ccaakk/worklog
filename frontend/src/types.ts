export type ItemStatus = 'planned' | 'in_progress' | 'blocked' | 'done' | 'dropped';
export type ProgressBasis = 'stated' | 'confirmed_estimate';
export type Preset = 'this_week' | 'last_week' | 'this_month' | 'last_month' | 'custom';

export interface StatusInfo {
  timezone: string;
  today: string;
  now: string;
  pending_notes: number;
  pending_proposals: number;
}

export interface Item {
  id: string;
  title: string;
  category: string | null;
  detail: string | null;
  status: ItemStatus;
  progress: number | null;
  progress_basis: ProgressBasis | null;
  created_at: string;
  updated_at: string;
  merged_into: string | null;
}

export interface ProposedChange {
  id: string;
  kind: 'create' | 'update';
  target_item_id: string | null;
  occurred_on: string;
  title: string | null;
  category: string | null;
  status: ItemStatus | null;
  progress: number | null;
  progress_basis: ProgressBasis | null;
  summary: string;
  evidence: string;
  fields: Array<'title' | 'category' | 'detail' | 'status' | 'progress' | 'summary'>;
  decision: 'accepted' | 'ignored' | null;
  detail: string | null;
}

export interface Proposal {
  id: string;
  note_id: string;
  attempt: number;
  status: 'organizing' | 'pending' | 'applied' | 'partially_applied' | 'discarded' | 'failed';
  summary: string | null;
  error: string | null;
  model: string | null;
  proposed_by: string;
  confirmed_via: string | null;
  created_at: string;
  decided_at: string | null;
  changes: ProposedChange[];
}

export interface Note {
  id: string;
  raw_text: string;
  captured_at: string;
  captured_on: string;
  client_request_id: string | null;
  ignored_at: string | null;
  proposal: Proposal | null;
}

export interface NoteSearchHit {
  id: string;
  raw_text: string;
  snippet: string;
  captured_on: string;
  captured_at: string;
}

export interface NoteSearchResult {
  query: string;
  notes: NoteSearchHit[];
}

export interface StaleItem extends Item {
  last_active_on: string;
  days_idle: number;
  last_summary: string | null;
  last_occurred_on: string | null;
}

export interface StaleResult {
  days: number;
  today: string;
  items: StaleItem[];
}

export interface TimelineEvent {
  id: number;
  item_id: string;
  occurred_on: string;
  recorded_at: string;
  kind: 'create' | 'update' | 'merge';
  activity: boolean;
  patch: Record<string, unknown>;
  before: Record<string, unknown> | null;
  summary: string;
  evidence: string | null;
  note_id: string | null;
  proposal_id: string | null;
  actor: 'agent' | 'manual' | 'system';
  restored_from_merge: boolean;
}

export interface ItemDetail {
  item: Item;
  events: TimelineEvent[];
  total: number;
  has_more: boolean;
}

export interface MergePreview {
  source: Item;
  target: Item;
  resulting: Pick<Item, 'title' | 'category' | 'status' | 'progress' | 'progress_basis'>;
  moved_events: number;
}

export interface ReportMetrics {
  completed: number;
  active: number;
  denominator: number;
  completion_rate: number | null;
  known_progress: number;
  stated_progress: number;
  estimated_progress: number;
  avg_stated: number | null;
  avg_with_estimates: number | null;
}

export interface ReportItem {
  item_id: string;
  title: string;
  category: string | null;
  status: ItemStatus;
  progress: number | null;
  progress_basis: ProgressBasis | null;
  events: Array<{
    id: number;
    occurred_on: string;
    summary: string;
    evidence: string | null;
    changes: string[];
  }>;
}

export interface ReportPayload {
  kind: 'weekly' | 'monthly' | 'custom';
  period_start: string;
  period_end: string;
  period_label: string;
  timezone: string;
  generated_at: string;
  metrics: ReportMetrics;
  completed: ReportItem[];
  active: ReportItem[];
  excluded: Array<{
    item_id: string;
    title: string;
    status: ItemStatus;
    reason: 'planned' | 'dropped' | 'no_activity';
  }>;
  rule_notes: string[];
  fingerprint: string;
}

export interface ReportVersion {
  id: string;
  version: number;
  finalized_at: string;
  fingerprint: string;
  file_path: string;
  is_latest: boolean;
  same_as_current: boolean;
}

export interface ResolvedPeriod {
  preset: Preset;
  kind: 'weekly' | 'monthly' | 'custom';
  start: string;
  end: string;
  label: string;
  file_stem: string;
}

export interface PreviewResponse {
  period: ResolvedPeriod;
  preview: ReportPayload;
  current: {
    has_final: boolean;
    stale: boolean;
    same_as_latest: boolean;
    latest_id: string | null;
    latest_version: number | null;
  };
  versions: ReportVersion[];
}

export interface ReportRecord {
  id: string;
  kind: 'weekly' | 'monthly' | 'custom';
  period_start: string;
  period_end: string;
  version: number;
  generated_at: string;
  finalized_at: string;
  fingerprint: string;
  payload: ReportPayload;
  markdown: string;
  file_path: string;
}

export type ReportSkillKind = 'daily' | 'weekly' | 'monthly';

export interface ReportSkill {
  kind: ReportSkillKind;
  name: string;
  path: string;
  installed: boolean;
  updated_at: string | null;
  size: number | null;
  description: string | null;
  content: string | null;
  default_content: string;
}

export interface ReportSkillImportResult {
  skill: ReportSkill;
  created: boolean;
  renamed_from: string | null;
}

export interface ReportSkillDeleteResult {
  skill: ReportSkill;
  removed: boolean;
}

export interface SkillReveal {
  path: string;
  opened: boolean;
}

export interface SkillCatalogEntry {
  name: string;
  dir: string;
  path: string;
  description: string | null;
  report_kind: ReportSkillKind | null;
  worklog: boolean;
  updated_at: string | null;
  size: number | null;
}

export type ReminderRepeatKind = 'none' | 'daily' | 'weekly' | 'monthly';
export type ReminderStatus = 'pending' | 'done' | 'cancelled';

export interface Reminder {
  id: string;
  text: string;
  remind_at: string;
  repeat_kind: ReminderRepeatKind;
  repeat_weekday: number | null;
  repeat_day: number | null;
  time_of_day: string;
  status: ReminderStatus;
  fired_for_at: string | null;
  fired_at: string | null;
  acknowledged_at: string | null;
  snooze_until: string | null;
  created_at: string;
  updated_at: string;
  source: 'web' | 'agent';
}
