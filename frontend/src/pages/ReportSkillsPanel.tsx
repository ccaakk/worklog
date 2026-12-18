import { useCallback, useEffect, useState } from 'react';
import type { ChangeEvent } from 'react';
import { api } from '../api';
import { Icon, Modal, Spinner, useToast } from '../components/ui';
import { cx, errorMessage, localDateTime } from '../lib';
import type { ReportSkill, ReportSkillKind, SkillCatalogEntry } from '../types';

const KINDS: Array<{ value: ReportSkillKind; label: string }> = [
  { value: 'daily', label: '日报' },
  { value: 'weekly', label: '周报' },
  { value: 'monthly', label: '月报' },
];

const REPORT_LABELS: Record<ReportSkillKind, string> = {
  daily: '日报模板',
  weekly: '周报模板',
  monthly: '月报模板',
};

const MAX_CHARS = 64 * 1024;

type TabValue = ReportSkillKind | 'all';

export function ReportSkillsPanel() {
  const [skills, setSkills] = useState<ReportSkill[]>([]);
  const [kind, setKind] = useState<TabValue>('daily');
  const [draft, setDraft] = useState('');
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [catalog, setCatalog] = useState<SkillCatalogEntry[]>([]);
  const [catalogDir, setCatalogDir] = useState('');
  const [catalogLoading, setCatalogLoading] = useState(false);
  const [catalogError, setCatalogError] = useState<string | null>(null);
  const notify = useToast();

  const load = useCallback(async () => {
    try {
      const data = await api.reportSkills();
      setSkills(data.skills);
      setLoadError(null);
    } catch (error) {
      setLoadError(errorMessage(error));
    }
  }, []);

  const loadCatalog = useCallback(async () => {
    setCatalogLoading(true);
    try {
      const data = await api.allSkills();
      setCatalog(data.skills);
      setCatalogDir(data.dir);
      setCatalogError(null);
    } catch (error) {
      setCatalogError(errorMessage(error));
    } finally {
      setCatalogLoading(false);
    }
  }, []);

  useEffect(() => {
    load().finally(() => setLoading(false));
  }, [load]);

  useEffect(() => {
    if (kind === 'all') void loadCatalog();
  }, [kind, loadCatalog]);

  useEffect(() => {
    if (kind === 'all') return;
    const current = skills.find((skill) => skill.kind === kind);
    if (current) setDraft(current.content ?? current.default_content);
  }, [skills, kind]);

  const current = kind === 'all' ? undefined : skills.find((skill) => skill.kind === kind);

  const onPickFile = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    if (file.size > MAX_CHARS) {
      notify('md 文件不能超过 64KB。', 'error');
      return;
    }
    try {
      setDraft(await file.text());
      notify(`已读入 ${file.name}，确认内容后点“保存并导入”。`, 'info');
    } catch (error) {
      notify(`读取文件失败：${errorMessage(error)}`, 'error');
    }
  };

  const save = async () => {
    if (saving || !current) return;
    if (!draft.trim()) {
      notify('SKILL.md 内容不能为空。', 'error');
      return;
    }
    setSaving(true);
    try {
      const result = await api.importReportSkill(kind, draft);
      const name = result.skill.name;
      const parts = [`已${result.created ? '新建' : '覆盖'} ${name}`];
      if (result.renamed_from) {
        parts.push(`名称已从 ${result.renamed_from} 统一为 ${name}`);
      }
      notify(`${parts.join('；')}：${result.skill.path}`);
      setSkills((list) => list.map((skill) => (skill.kind === kind ? result.skill : skill)));
    } catch (error) {
      notify(errorMessage(error), 'error');
    } finally {
      setSaving(false);
    }
  };

  const reveal = async (request: () => Promise<{ path: string; opened: boolean }>) => {
    try {
      const result = await request();
      notify(
        result.opened
          ? `已在资源管理器中打开：${result.path}`
          : `无法自动打开资源管理器，位置：${result.path}`,
        'info',
      );
    } catch (error) {
      notify(errorMessage(error), 'error');
    }
  };

  const deleteCurrent = async () => {
    if (!current || deleting) return;
    const target = current;
    setDeleting(true);
    try {
      const result = await api.deleteReportSkill(target.kind);
      setSkills((list) => list.map((skill) => (skill.kind === target.kind ? result.skill : skill)));
      setDraft(result.skill.default_content);
      setConfirmDelete(false);
      notify(result.removed ? `已删除模板 ${result.skill.name}` : `模板 ${result.skill.name} 本来就不存在`, 'info');
    } catch (error) {
      notify(errorMessage(error), 'error');
    } finally {
      setDeleting(false);
    }
  };

  return (
    <section className="report-skills-panel" aria-label="报告 skill">
      <div className="report-skills-head">
        <p className="eyebrow">报告 skill</p>
        <h2>日报 / 周报 / 月报，存成 Claude Code 的 skill</h2>
        <p className="lede">
          导入的 md 会写到 <code>~/.claude/skills/&lt;固定名&gt;/SKILL.md</code>，在 Claude Code 里就能按 skill
          触发。每类只有一个固定名称，重复导入覆盖同一个，不会新建；也可以在 Claude Code 里说“帮我设计一个周报
          skill”，设计好后由它保存。
        </p>
      </div>

      {loading ? (
        <div className="empty-card">
          <Spinner label="正在查看报告 skill" />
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
      ) : (
        <>
          <div className="report-skill-layout">
            <aside className="report-skill-rail" aria-label="自定义模板">
              <p className="report-skill-rail-title">自定义模板</p>
              <div className="report-skill-rail-list" role="tablist" aria-label="报告 skill 类型">
                {KINDS.map((item) => {
                  const skill = skills.find((entry) => entry.kind === item.value);
                  return (
                    <button
                      key={item.value}
                      type="button"
                      role="tab"
                      aria-selected={kind === item.value}
                      className={cx('report-skill-tab', kind === item.value && 'is-active')}
                      onClick={() => setKind(item.value)}
                    >
                      <span className="report-skill-tab-head">
                        <span className="report-skill-label">{item.label}</span>
                        <span className={cx('report-skill-state', skill?.installed && 'is-installed')}>
                          {skill?.installed ? '已导入' : '未导入'}
                        </span>
                      </span>
                      <code>{skill?.name ?? `worklog-${item.value}-report`}</code>
                    </button>
                  );
                })}
                <span className="report-skill-rail-divider" aria-hidden="true" />
                <button
                  type="button"
                  role="tab"
                  aria-selected={kind === 'all'}
                  className={cx('report-skill-tab', kind === 'all' && 'is-active')}
                  onClick={() => setKind('all')}
                >
                  <span className="report-skill-tab-head">
                    <span className="report-skill-label">全部 skill</span>
                  </span>
                  <code>~/.claude/skills</code>
                </button>
              </div>
            </aside>

            <div className="report-skill-stage">
          {kind === 'all' ? (
            <SkillCatalog
              dir={catalogDir}
              skills={catalog}
              loading={catalogLoading}
              error={catalogError}
              onRefresh={() => void loadCatalog()}
              onReveal={(dir) => void reveal(() => api.revealSkill(dir))}
            />
          ) : current ? (
            <div className="report-skill-editor">
              <div className="report-skill-meta">
                {current.installed ? (
                  <span>
                    已导入 · 更新于 {current.updated_at ? localDateTime(current.updated_at) : '—'} ·{' '}
                    <code>{current.path}</code>
                  </span>
                ) : (
                  <span>还没导入，下面预填的是默认骨架，可以直接改或上传本地 md。</span>
                )}
              </div>
              <textarea
                value={draft}
                onChange={(event) => setDraft(event.target.value.slice(0, MAX_CHARS))}
                rows={20}
                spellCheck={false}
                aria-label="SKILL.md 内容"
              />
              <div className="report-skill-actions">
                <label className="btn btn-ghost btn-sm report-skill-file">
                  选择本地 .md 文件
                  <input
                    type="file"
                    accept=".md,.markdown,text/markdown"
                    onChange={(event) => void onPickFile(event)}
                  />
                </label>
                <button
                  className="btn btn-ghost btn-sm"
                  type="button"
                  onClick={() => setDraft(current.default_content)}
                >
                  恢复默认骨架
                </button>
                <button
                  className="btn btn-ghost btn-sm"
                  type="button"
                  disabled={!current.installed}
                  title={current.installed ? undefined : '还没导入，没有可打开的文件'}
                  onClick={() => void reveal(() => api.revealReportSkill(current.kind))}
                >
                  打开所在文件夹
                </button>
                <button
                  className="btn btn-danger btn-sm"
                  type="button"
                  disabled={!current.installed}
                  title={current.installed ? undefined : '还没导入'}
                  onClick={() => setConfirmDelete(true)}
                >
                  删除模板
                </button>
                <span className="report-skill-note">
                  固定名称 <code>{current.name}</code>，导入时 frontmatter 的 name 会被统一。
                </span>
                <button
                  className="btn btn-primary"
                  type="button"
                  disabled={saving || !draft.trim()}
                  onClick={() => void save()}
                >
                  {saving ? <Spinner label="保存中" /> : '保存并导入'}
                </button>
              </div>
            </div>
          ) : null}
            </div>
          </div>
        </>
      )}

      <Modal
        open={confirmDelete}
        onClose={() => {
          if (!deleting) setConfirmDelete(false);
        }}
        title="删除报告模板"
        footer={
          <>
            <button
              className="btn btn-ghost"
              type="button"
              disabled={deleting}
              onClick={() => setConfirmDelete(false)}
            >
              取消
            </button>
            <button
              className="btn btn-danger"
              type="button"
              disabled={deleting}
              onClick={() => void deleteCurrent()}
            >
              {deleting ? <Spinner label="删除中" /> : '确认删除'}
            </button>
          </>
        }
      >
        <p className="modal-lede">
          将删除整个文件夹{' '}
          <code>{current?.path ? current.path.replace(/[\\/]SKILL\.md$/i, '') : ''}</code>（含其中的
          SKILL.md）。删除后这个 tab 回到“未导入”，可以重新编辑默认骨架再导入。
        </p>
      </Modal>
    </section>
  );
}

function SkillCatalog({
  dir,
  skills,
  loading,
  error,
  onRefresh,
  onReveal,
}: {
  dir: string;
  skills: SkillCatalogEntry[];
  loading: boolean;
  error: string | null;
  onRefresh: () => void;
  onReveal: (dir: string) => void;
}) {
  return (
    <div className="skill-catalog">
      <div className="skill-catalog-head">
        <span>
          <code>{dir || '~/.claude/skills'}</code>
          {skills.length > 0 ? ` · 共 ${skills.length} 个 skill` : ''}
        </span>
        <button className="btn btn-ghost btn-sm" type="button" onClick={onRefresh} disabled={loading}>
          <Icon name="refresh" size={14} /> 刷新
        </button>
      </div>
      {loading ? (
        <div className="empty-card">
          <Spinner label="正在读取 skill 目录" />
        </div>
      ) : error ? (
        <div className="notice notice-error">
          <Icon name="info" />
          <span>{error}</span>
          <button className="btn btn-ghost btn-sm" type="button" onClick={onRefresh}>
            再试一次
          </button>
        </div>
      ) : skills.length === 0 ? (
        <div className="empty-card">
          <p>这个目录下还没有带 SKILL.md 的 skill。</p>
        </div>
      ) : (
        <ul className="skill-catalog-list">
          {skills.map((skill) => (
            <li key={skill.dir} className="skill-catalog-item">
              <div className="skill-catalog-main">
                <div className="skill-catalog-title">
                  <code>{skill.dir}</code>
                  {skill.report_kind ? (
                    <span className="skill-tag is-report">{REPORT_LABELS[skill.report_kind]}</span>
                  ) : null}
                  {skill.worklog ? <span className="skill-tag is-worklog">记工</span> : null}
                  {!skill.report_kind && !skill.worklog ? <span className="skill-tag">其他</span> : null}
                </div>
                <p className="skill-catalog-desc">{skill.description || '（无 description）'}</p>
                <span className="skill-catalog-meta">
                  {skill.updated_at ? `更新于 ${localDateTime(skill.updated_at)}` : '更新时间未知'} ·{' '}
                  <code>{skill.path}</code>
                </span>
              </div>
              <button
                className="btn btn-ghost btn-sm"
                type="button"
                onClick={() => onReveal(skill.dir)}
              >
                打开文件所在位置
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
