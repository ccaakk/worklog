#!/usr/bin/env node
/**
 * Builds the Windows installer: release/Worklog-Setup-<version>.exe.
 *
 * Steps:
 *   1. frontend: npm ci + npm run build
 *   2. backend: JDK 21 + mvnw clean package -Pdist (jar embeds frontend/dist)
 *   3. stage release/app: worklog.jar, jlink JRE, portable node.exe, skill, tools, launchers, docs
 *   4. safety scan the staged tree (no tokens, logs, databases, dev data or source)
 *   5. Inno Setup 6 (ISCC.exe) compile
 *
 * Requirements on the build machine: Node >= 20, JDK 21 (WORKLOG_JDK_HOME, JAVA_HOME or
 * ~/.jdks/ms-21.0.12.1), Inno Setup 6 (WORKLOG_ISCC, PATH or default install dirs).
 */
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const APP_VERSION = '1.0.0';
const here = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(here, '..');
const backendDir = path.join(repoRoot, 'backend');
const frontendDir = path.join(repoRoot, 'frontend');
const releaseDir = path.join(repoRoot, 'release');
const stageDir = path.join(releaseDir, 'app');
const skillSrc = path.join(repoRoot, '.claude', 'skills', 'worklog');
const packagingDir = path.join(repoRoot, 'packaging');

const JRE_MODULES = [
  'java.base',
  'java.logging',
  'java.xml',
  'java.naming',
  'java.sql',
  'java.desktop',
  'java.management',
  'java.instrument',
  'java.security.jgss',
  'java.security.sasl',
  'jdk.unsupported',
  'jdk.charsets',
  'jdk.crypto.ec',
  'jdk.net',
  'jdk.zipfs',
  'java.transaction.xa',
];

function step(title) {
  console.log(`\n== ${title}`);
}

function fail(message) {
  console.error(`\n构建失败：${message}`);
  process.exit(1);
}

function isFile(file) {
  try {
    return fs.statSync(file).isFile();
  } catch {
    return false;
  }
}

function run(command, args, options = {}) {
  const result = spawnSync(command, args, { stdio: 'inherit', ...options });
  if (result.error) {
    fail(`无法运行 ${command}：${result.error.message}`);
  }
  if (result.status !== 0) {
    fail(`命令失败（退出码 ${result.status}）：${command} ${args.join(' ')}`);
  }
  return result;
}

function runCapture(command, args, options = {}) {
  const result = spawnSync(command, args, { encoding: 'utf8', ...options });
  return {
    status: result.status,
    stdout: result.stdout || '',
    stderr: result.stderr || '',
    error: result.error,
  };
}

function shellLine(line, options = {}) {
  if (process.platform === 'win32') {
    // cmd /s /c takes the rest of the line verbatim; let the line carry its own quoting
    // so paths with spaces work and Node does not backslash-escape embedded quotes.
    const shell = process.env.ComSpec || 'cmd.exe';
    return run(shell, ['/d', '/s', '/c', line], { ...options, windowsVerbatimArguments: true });
  }
  return run('sh', ['-c', line], options);
}

function copyFile(source, dest) {
  if (!isFile(source)) fail(`缺少文件：${source}`);
  fs.mkdirSync(path.dirname(dest), { recursive: true });
  fs.copyFileSync(source, dest);
}

function walkFiles(dir) {
  const files = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) files.push(...walkFiles(full));
    else if (entry.isFile()) files.push(full);
  }
  return files;
}

function formatMb(bytes) {
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

function findJdk21() {
  const candidates = [];
  if (process.env.WORKLOG_JDK_HOME) candidates.push(process.env.WORKLOG_JDK_HOME);
  if (process.env.JAVA_HOME) candidates.push(process.env.JAVA_HOME);
  candidates.push(path.join(os.homedir(), '.jdks', 'ms-21.0.12.1'));
  const jdksDir = path.join(os.homedir(), '.jdks');
  try {
    for (const name of fs.readdirSync(jdksDir)) {
      if (/21/.test(name)) candidates.push(path.join(jdksDir, name));
    }
  } catch {
    // No ~/.jdks directory.
  }
  const seen = new Set();
  for (const candidate of candidates) {
    const home = path.resolve(candidate);
    if (seen.has(home.toLowerCase())) continue;
    seen.add(home.toLowerCase());
    const java = path.join(home, 'bin', 'java.exe');
    const jlink = path.join(home, 'bin', 'jlink.exe');
    const jar = path.join(home, 'bin', 'jar.exe');
    if (!isFile(java) || !isFile(jlink) || !isFile(jar)) continue;
    const version = runCapture(java, ['-version']);
    const match = `${version.stderr}\n${version.stdout}`.match(/version "(\d+)/);
    if (match && Number(match[1]) === 21) return home;
    if (match) console.log(`跳过 ${home}（Java ${match[1]}，需要 21）`);
  }
  return null;
}

function ensureBom(file) {
  const buffer = fs.readFileSync(file);
  if (buffer.length >= 3 && buffer[0] === 0xef && buffer[1] === 0xbb && buffer[2] === 0xbf) return;
  fs.writeFileSync(file, Buffer.concat([Buffer.from([0xef, 0xbb, 0xbf]), buffer]));
  console.log(`已为 ${path.relative(repoRoot, file)} 补上 UTF-8 BOM`);
}

function assertAsciiCrlf(file) {
  const buffer = fs.readFileSync(file);
  for (const byte of buffer) {
    if (byte > 0x7f) fail(`${file} 必须是纯 ASCII（中文提示放在 Node 脚本里）`);
  }
  const text = buffer.toString('ascii');
  if (!text.includes('\r\n') || /(^|[^\r])\n/.test(text)) {
    fail(`${file} 必须使用 CRLF 换行`);
  }
}

// ---------------------------------------------------------------- 1. frontend
step('构建前端（npm ci + npm run build）');
if (!isFile(path.join(frontendDir, 'package.json'))) fail(`找不到前端项目：${frontendDir}`);
shellLine('npm ci --no-audit --no-fund', { cwd: frontendDir });
shellLine('npm run build', { cwd: frontendDir });
if (!isFile(path.join(frontendDir, 'dist', 'index.html'))) fail('前端构建没有生成 frontend/dist/index.html');

// ---------------------------------------------------------------- 2. JDK + backend
step('解析 JDK 21 并打包后端（-Pdist）');
const jdkHome = findJdk21();
if (!jdkHome) {
  fail(
    '找不到 JDK 21。请设置 WORKLOG_JDK_HOME 指向 JDK 21，或确认 JAVA_HOME / ~/.jdks/ms-21.0.12.1 是 JDK 21。',
  );
}
console.log(`JDK 21：${jdkHome}`);
const mvnEnv = { ...process.env, JAVA_HOME: jdkHome };
if (process.platform === 'win32') {
  // Use an absolute path: some shells set NoDefaultCurrentDirectoryInExePath=1.
  shellLine(`call "${path.join(backendDir, 'mvnw.cmd')}" -q clean package -Pdist`, {
    cwd: backendDir,
    env: mvnEnv,
  });
} else {
  run(path.join(backendDir, 'mvnw'), ['-q', 'clean', 'package', '-Pdist'], { cwd: backendDir, env: mvnEnv });
}
const jarName = `worklog-backend-${APP_VERSION}.jar`;
const builtJar = path.join(backendDir, 'target', jarName);
if (!isFile(builtJar)) fail(`找不到构建产物：${builtJar}`);

// ---------------------------------------------------------------- 3. stage
step('准备 release/app 暂存目录');
fs.rmSync(releaseDir, { recursive: true, force: true });
fs.mkdirSync(stageDir, { recursive: true });

const stageJar = path.join(stageDir, 'worklog.jar');
fs.copyFileSync(builtJar, stageJar);
const jarTool = path.join(jdkHome, 'bin', 'jar.exe');
const jarList = runCapture(jarTool, ['tf', stageJar]);
if (jarList.error || jarList.status !== 0) fail(`无法读取 jar 内容：${jarList.stderr || jarList.error}`);
const entries = jarList.stdout.split(/\r?\n/).map((line) => line.trim());
if (!entries.includes('BOOT-INF/classes/static/index.html')) {
  fail('worklog.jar 内没有前端 index.html，请确认使用了 -Pdist 构建');
}
if (!entries.some((entry) => /^BOOT-INF\/classes\/static\/assets\/.+\.js$/.test(entry))) {
  fail('worklog.jar 内没有前端 assets/*.js');
}
console.log('已复制 worklog.jar（内置前端静态资源）');

step('生成精简 JRE（jlink）');
const jlinkExe = path.join(jdkHome, 'bin', 'jlink.exe');
const jreDir = path.join(stageDir, 'runtime', 'jre');
fs.mkdirSync(path.dirname(jreDir), { recursive: true });
run(jlinkExe, [
  '--add-modules',
  JRE_MODULES.join(','),
  '--output',
  jreDir,
  '--strip-debug',
  '--no-man-pages',
  '--no-header-files',
  '--compress=zip-6',
]);
const javaExe = path.join(jreDir, 'bin', 'java.exe');
if (!isFile(javaExe)) fail('jlink 没有生成 runtime/jre/bin/java.exe');
const moduleList = runCapture(javaExe, ['--list-modules']);
if (moduleList.error || moduleList.status !== 0 || !/^java\.sql@/m.test(moduleList.stdout)) {
  fail('精简 JRE 无法列出模块或缺少 java.sql');
}
console.log('已生成 runtime/jre');

step('复制便携 Node 运行时');
const sourceNode = process.env.WORKLOG_NODE_EXE || process.execPath;
if (!isFile(sourceNode)) fail(`找不到 Node 可执行文件：${sourceNode}`);
if (!process.env.WORKLOG_NODE_EXE && process.arch !== 'x64') {
  fail(`当前 Node 不是 x64（${process.arch}），请用 WORKLOG_NODE_EXE 指定 x64 node.exe`);
}
const nodeVersion = runCapture(sourceNode, ['--version']);
const nodeMajor = Number((nodeVersion.stdout.trim().match(/^v(\d+)\./) || [])[1]);
if (!Number.isInteger(nodeMajor) || nodeMajor < 20) {
  fail(`需要 Node >= 20，当前：${nodeVersion.stdout.trim() || nodeVersion.stderr.trim()}`);
}
const stageNode = path.join(stageDir, 'runtime', 'node', 'node.exe');
fs.mkdirSync(path.dirname(stageNode), { recursive: true });
fs.copyFileSync(sourceNode, stageNode);
console.log(`已复制 node.exe（${nodeVersion.stdout.trim()}）`);

step('复制 skill、工具、模板、启动器与文档（白名单）');
const stageSkill = path.join(stageDir, 'skill', 'worklog');
copyFile(path.join(skillSrc, 'SKILL.md'), path.join(stageSkill, 'SKILL.md'));
copyFile(path.join(skillSrc, 'scripts', 'worklog.mjs'), path.join(stageSkill, 'scripts', 'worklog.mjs'));
const libSrcDir = path.join(skillSrc, 'scripts', 'lib');
const requiredLibs = ['config.mjs', 'envfile.mjs', 'service.mjs'];
for (const name of fs.readdirSync(libSrcDir)) {
  if (!name.endsWith('.mjs')) continue;
  copyFile(path.join(libSrcDir, name), path.join(stageSkill, 'scripts', 'lib', name));
}
for (const required of requiredLibs) {
  if (!isFile(path.join(stageSkill, 'scripts', 'lib', required))) fail(`skill 缺少 scripts/lib/${required}`);
}
const referencesSrcDir = path.join(skillSrc, 'references');
if (!fs.existsSync(referencesSrcDir)) fail(`skill 缺少 references 目录：${referencesSrcDir}`);
for (const source of walkFiles(referencesSrcDir)) {
  if (!source.toLowerCase().endsWith('.md')) continue;
  const rel = path.relative(referencesSrcDir, source);
  copyFile(source, path.join(stageSkill, 'references', rel));
}
const requiredReferences = ['entity-resolution.md'];
for (const required of requiredReferences) {
  if (!isFile(path.join(stageSkill, 'references', required))) fail(`skill 缺少 references/${required}`);
}
console.log(`已复制 skill 参考文档：${requiredReferences.join('、')}`);

copyFile(path.join(repoRoot, 'scripts', 'install-worklog-skill.mjs'), path.join(stageDir, 'tools', 'install-skill.mjs'));
copyFile(path.join(packagingDir, 'tools', 'launcher.mjs'), path.join(stageDir, 'tools', 'launcher.mjs'));
copyFile(path.join(packagingDir, 'config.worklog.env.example'), path.join(stageDir, 'config', 'worklog.env.example'));
copyFile(path.join(packagingDir, 'README.md'), path.join(stageDir, 'README.md'));

for (const name of ['node-LICENSE.txt', 'react-LICENSE.txt', 'THIRD-PARTY-NOTICES.md']) {
  copyFile(path.join(packagingDir, 'licenses', name), path.join(stageDir, 'licenses', name));
}

const launchers = [
  ['start.cmd', '启动记工.cmd'],
  ['stop.cmd', '停止记工.cmd'],
  ['configure.cmd', '配置记工数据库.cmd'],
  ['repair.cmd', '修复ClaudeCode集成.cmd'],
];
for (const [sourceName, targetName] of launchers) {
  const sourceFile = path.join(packagingDir, 'launchers', sourceName);
  assertAsciiCrlf(sourceFile);
  copyFile(sourceFile, path.join(stageDir, targetName));
}

// ---------------------------------------------------------------- 4. safety scan
step('安全检查（禁止 token、日志、数据库、开发数据与源码进入安装包）');
const expectedTopLevel = new Set([
  'worklog.jar',
  'runtime',
  'skill',
  'tools',
  'config',
  'licenses',
  'README.md',
  '启动记工.cmd',
  '停止记工.cmd',
  '配置记工数据库.cmd',
  '修复ClaudeCode集成.cmd',
]);
const actualTopLevel = fs.readdirSync(stageDir);
for (const name of actualTopLevel) {
  if (!expectedTopLevel.has(name)) fail(`release/app 出现白名单之外的顶层条目：${name}`);
}
for (const name of expectedTopLevel) {
  if (!actualTopLevel.includes(name)) fail(`release/app 缺少：${name}`);
}

const devTokens = new Set();
for (const tokenFile of [path.join(backendDir, 'data', 'agent-token'), path.join(backendDir, 'target', 'test-data', 'agent-token')]) {
  try {
    const value = fs.readFileSync(tokenFile, 'utf8').trim();
    if (value.length >= 16) devTokens.add(value);
  } catch {
    // Token file not generated on this machine.
  }
}
const devTokenBuffers = [...devTokens].map((token) => ({ token, buffer: Buffer.from(token, 'utf8') }));
const forbiddenDirs = new Set(['node_modules', '.git', 'backups', 'legacy']);
const forbiddenExts = new Set(['.log', '.pid', '.db', '.sqlite', '.sqlite3', '.java', '.ts', '.tsx']);
const textExts = new Set(['.md', '.mjs', '.txt', '.example', '.cmd', '.yml', '.yaml', '.json', '.properties']);
let fileCount = 0;
let totalBytes = 0;
for (const file of walkFiles(stageDir)) {
  fileCount += 1;
  const stat = fs.statSync(file);
  totalBytes += stat.size;
  const rel = path.relative(stageDir, file);
  const base = path.basename(file);
  const lower = base.toLowerCase();
  for (const part of rel.split(path.sep).slice(0, -1)) {
    if (forbiddenDirs.has(part)) fail(`安装包不得包含目录：${rel}`);
  }
  const ext = path.extname(lower);
  if (forbiddenExts.has(ext)) fail(`安装包不得包含文件：${rel}`);
  if (lower === 'agent-token' || lower === 'config.json' || lower === 'worklog.pid') {
    fail(`安装包不得包含文件：${rel}`);
  }
  if ((lower === 'worklog.env' || lower.startsWith('worklog.env.')) && lower !== 'worklog.env.example') {
    fail(`安装包只能包含 worklog.env.example，不得包含：${rel}`);
  }
  const data = fs.readFileSync(file);
  for (const { buffer } of devTokenBuffers) {
    if (data.includes(buffer)) fail(`安装包文件疑似包含开发 token：${rel}`);
  }
  const isSmallText = textExts.has(ext) || lower === 'skill.md' || lower === 'readme.md';
  if (isSmallText) {
    const text = data.toString('utf8');
    const match = text.match(/[0-9a-fA-F]{48}/);
    if (match) fail(`文本文件疑似包含 48 位十六进制 token：${rel}`);
  }
}
console.log(`安全检查通过：${fileCount} 个文件，共 ${formatMb(totalBytes)}`);

// ---------------------------------------------------------------- 5. Inno Setup
step('查找 Inno Setup 6（ISCC.exe）');
function findIscc() {
  const candidates = [];
  if (process.env.WORKLOG_ISCC) candidates.push(process.env.WORKLOG_ISCC);
  if (process.env.LOCALAPPDATA) {
    candidates.push(path.join(process.env.LOCALAPPDATA, 'Programs', 'Inno Setup 6', 'ISCC.exe'));
  }
  for (const base of [process.env['ProgramFiles(x86)'], process.env.ProgramFiles, 'C:\\Program Files (x86)', 'C:\\Program Files']) {
    if (base) candidates.push(path.join(base, 'Inno Setup 6', 'ISCC.exe'));
  }
  for (const dir of String(process.env.PATH || '').split(path.delimiter)) {
    if (dir) candidates.push(path.join(dir, 'ISCC.exe'));
  }
  for (const candidate of candidates) {
    if (isFile(candidate)) return path.resolve(candidate);
  }
  return null;
}
const iscc = findIscc();
if (!iscc) {
  fail(
    [
      '找不到 Inno Setup 6 的 ISCC.exe。',
      '请先在构建机安装 Inno Setup 6（接收者不需要）：',
      '  winget install --id JRSoftware.InnoSetup -e --accept-package-agreements --accept-source-agreements',
      '或从 https://jrsoftware.org/isdl.php 下载安装，然后重新运行本脚本。',
      '也可用 WORKLOG_ISCC 指定 ISCC.exe 的完整路径。',
    ].join('\n'),
  );
}
console.log(`ISCC：${iscc}`);

step('编译安装包（ISCC）');
const issFile = path.join(packagingDir, 'installer', 'worklog.iss');
const islFile = path.join(packagingDir, 'installer', 'ChineseSimplified.isl');
if (!isFile(issFile)) fail(`找不到安装脚本：${issFile}`);
if (!isFile(islFile)) fail(`找不到中文语言文件：${islFile}`);
ensureBom(issFile);
run(iscc, [`/DAppVersion=${APP_VERSION}`, `/DStageDir=${stageDir}`, `/DOutputDir=${releaseDir}`, issFile], {
  cwd: repoRoot,
});
const installer = path.join(releaseDir, `Worklog-Setup-${APP_VERSION}.exe`);
if (!isFile(installer)) fail(`ISCC 没有生成预期文件：${installer}`);
console.log(`\n安装包已生成：${installer}（${formatMb(fs.statSync(installer).size)}）`);
