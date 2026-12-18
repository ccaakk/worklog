import { ReportSkillsPanel } from './ReportSkillsPanel';

export function TemplatesPage() {
  return (
    <div className="page templates-page">
      <header className="page-heading">
        <p className="eyebrow">自定义模板</p>
        <h1>把日报、周报、月报存成 Claude Code 的 skill</h1>
        <p className="lede">
          导入的 md 会写到 <code>~/.claude/skills/&lt;固定名&gt;/SKILL.md</code>，在 Claude Code 里就能按 skill
          触发。每类只有一个固定名称，重复导入覆盖同一个，不会新建；也可以在 Claude Code 里说“帮我设计一个周报
          skill”，设计好后由它保存。
        </p>
      </header>

      <ReportSkillsPanel standalone />
    </div>
  );
}
