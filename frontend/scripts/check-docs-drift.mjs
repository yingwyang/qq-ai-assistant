/**
 * 站内文档防漂移守卫。
 *
 * 文档是运行时直接打包的 Markdown，旧口径不会经过构建报错。本脚本把
 * doc/CONTENT_UI_UPDATE_PLAN.md C3 的约定固化为红灯：
 * - 26 篇正文与 tree.js 一一对应，front-matter、标题与日期合法；
 * - 文档内指向站内页面的链接必须指向真实 slug；
 * - 禁止旧密码规则、旧页面数、旧三组件、旧管理员密码说明与旧状态三键描述。
 *
 * 确需保留旧口径的历史说明，用以下成对注释包住，正文仍会展示：
 * <!-- docs-guard: historical-start -->旧说明<!-- docs-guard: historical-end -->
 */

import fs from 'node:fs';
import path from 'node:path';

const FRONTEND = path.resolve('.');
const DOCS = path.join(FRONTEND, 'src', 'docs');
const TREE = path.join(DOCS, 'tree.js');
const HIST_START = 'docs-guard: historical-start';
const HIST_END = 'docs-guard: historical-end';
const TODAY = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date());
const errors = [];
let checkedDocs = 0;
let checkedLinks = 0;

function walkMarkdown(dir) {
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...walkMarkdown(p));
    else if (entry.isFile() && path.extname(entry.name) === '.md') out.push(p);
  }
  return out.sort();
}

function rel(file) {
  return path.relative(FRONTEND, file).replaceAll('\\', '/');
}

function maskHistorical(source) {
  const lines = source.split(/\r?\n/);
  let inside = false;
  const masked = lines.map((line) => {
    if (line.includes(HIST_START)) {
      if (inside) errors.push('历史标记嵌套：' + line.trim());
      inside = true;
      return '';
    }
    if (line.includes(HIST_END)) {
      if (!inside) errors.push('历史标记结束但此前没有开始：' + line.trim());
      inside = false;
      return '';
    }
    return inside ? '' : line;
  });
  if (inside) errors.push('历史标记开始后缺少 historical-end');
  return masked;
}

function maskFencedCode(lines) {
  let fence = null;
  return lines.map((line) => {
    const m = line.match(/^\s*(`{3,}|~{3,})/);
    if (m) {
      const marker = m[1][0];
      if (!fence) fence = marker;
      else if (fence === marker) fence = null;
      return '';
    }
    return fence ? '' : line;
  });
}

function checkCopy(file, source) {
  const lines = maskFencedCode(maskHistorical(source));
  lines.forEach((line, index) => {
    const where = `${rel(file)}:${index + 1}`;
    const push = (what) => errors.push(`${where} ${what}`);

    if (/(?:至少|最少|不小于|>=?)\s*6\s*位|密码长度至少为\s*6/.test(line)) {
      push('密码规则仍是旧的最小 6 位（现为 8–64 位且同时含大小写字母和数字）');
    }
    if (/暂不支持自助找回/.test(line)) {
      push('保留已过期的找回密码旧文案');
    }
    if (/(?:13|16)\s*个(?:管理)?页面/.test(line)) {
      push('后台页面数量仍是旧值（当前 17 个管理页面）');
    }

    // 准确说明「不打印到日志」时允许出现这些词，只拦截肯定式旧说法。
    for (const m of line.matchAll(/打印到日志|打印一次/g)) {
      const before = line.slice(Math.max(0, m.index - 24), m.index);
      const clause = before.split(/[，。；,;\n]/).pop() || '';
      if (!/(?:不|未)[^，。；,;]{0,18}$/.test(clause)) {
        push('初始管理员密码仍被描述为打印到日志或打印一次');
        break;
      }
    }

    if (/三件套/.test(line)) {
      push('仍把组件描述为旧三件套');
    }
    if (line.includes('AstrBot') && line.includes('GPT-SoVITS') && line.includes('NapCat')
      && !line.includes('Embedding') && !/(?:历史|旧版|不再|迁移前)/.test(line)) {
      push('组件清单仍固定在旧三件套（应包含 SnowLuma 与 Embedding，或明确是历史说明）');
    }

    if (line.includes('component-status')) {
      const lower = line.toLowerCase();
      const describesThree = /只返回.{0,16}(?:三个|3\s*个)|仅返回.{0,16}(?:三个|3\s*个)|三个对象|三键/.test(line)
        || (lower.includes('astrbot') && lower.includes('napcat') && lower.includes('gptsovits')
          && !/snowluma|embedding/i.test(line));
      if (describesThree && !/(?:不再|不是|并非|旧版|历史)/.test(line)) {
        push('仍将兼容端点 component-status 描述为只返回旧三键');
      }
    }
  });
}

function checkFrontMatter(file, raw) {
  const fm = raw.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n/);
  if (!fm) {
    errors.push(`${rel(file)} 缺少合法 front-matter`);
    return null;
  }
  const fields = {};
  for (const line of fm[1].split(/\r?\n/)) {
    const m = /^([A-Za-z_][\w-]*):\s*(.*)$/.exec(line.trim());
    if (m) fields[m[1]] = m[2].trim().replace(/^(['"])(.*)\1$/, '$2');
  }
  for (const key of ['title', 'description', 'updated']) {
    if (!fields[key]) errors.push(`${rel(file)} front-matter 缺少 ${key}`);
  }
  if (fields.updated && !/^\d{4}-\d{2}-\d{2}$/.test(fields.updated)) {
    errors.push(`${rel(file)} updated 不是 YYYY-MM-DD：${fields.updated}`);
  }
  if (fields.updated && /^\d{4}-\d{2}-\d{2}$/.test(fields.updated) && fields.updated > TODAY) {
    errors.push(`${rel(file)} updated 晚于本次复核日期：${fields.updated}`);
  }
  return { fields, body: raw.slice(fm[0].length) };
}

const markdownFiles = walkMarkdown(DOCS);
const treeSource = fs.readFileSync(TREE, 'utf8');
const entries = [];
for (const line of treeSource.split(/\r?\n/)) {
  if (!line.includes('filePath:')) continue;
  const m = line.match(/slug:\s*'([^']+)'.*filePath:\s*'([^']+)'/);
  if (!m) {
    errors.push(`${rel(TREE)} 无法解析页面条目：${line.trim()}`);
    continue;
  }
  if (!m[2].startsWith('/docs/')) {
    errors.push(`${rel(TREE)} filePath 必须以 /docs/ 开头：${m[2]}`);
    continue;
  }
  entries.push({ slug: m[1], file: path.join(DOCS, m[2].slice('/docs/'.length)) });
  if (m[2].slice('/docs/'.length).includes('..')) errors.push(`${rel(TREE)} filePath 不允许目录穿越`);
}

const slugSet = new Set();
const entryFiles = new Set();
for (const { slug, file } of entries) {
  if (slugSet.has(slug)) errors.push(`${rel(TREE)} 重复 slug：${slug}`);
  slugSet.add(slug);
  if (!fs.existsSync(file)) errors.push(`${rel(TREE)} 引用的正文不存在：${slug} -> ${rel(file)}`);
  entryFiles.add(path.resolve(file));
}
for (const file of markdownFiles) {
  if (!entryFiles.has(path.resolve(file))) errors.push(`${rel(file)} 未登记到 tree.js 的页面入口`);
}
if (entries.length === 0) errors.push(`${rel(TREE)} 没有解析到任何文档条目`);

checkCopy(TREE, treeSource);
for (const { slug, file } of entries) {
  if (!fs.existsSync(file)) continue;
  checkedDocs += 1;
  const raw = fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, '');
  const parsed = checkFrontMatter(file, raw);
  if (!parsed) continue;
  checkCopy(file, parsed.body);

  const h1Lines = maskFencedCode(maskHistorical(parsed.body)).filter((line) => /^#\s+\S/.test(line));
  if (h1Lines.length > 0) errors.push(`${rel(file)} 正文标题由 frontmatter title 渲染，不要再写 # 一级标题`);

  const withoutFences = maskFencedCode(maskHistorical(parsed.body)).join('\n').replace(/`+[^`\n]*`+/g, '');
  for (const match of withoutFences.matchAll(/\[[^\]\n]+\]\(([^)\n]+)\)/g)) {
    const rawTarget = match[1].trim();
    const target = rawTarget.split(/\s+/)[0].replace(/^<|>$/g, '');
    if (!target || /^(?:https?:|mailto:|tel:)/i.test(target)) continue;
    checkedLinks += 1;
    let candidate = target.split('#')[0].split('?')[0];
    if (candidate.startsWith('/docs/')) candidate = candidate.slice('/docs/'.length);
    else if (candidate.startsWith('/')) {
      if (/^\/(?:login|reset-password|admin|user-center)?\/?$/.test(candidate)) continue;
      errors.push(`${rel(file)} 站内链接未使用文档 slug：${rawTarget}`);
      continue;
    }
    candidate = candidate.replace(/\/$/, '');
    if (candidate.endsWith('.md') || candidate.includes('/') || !slugSet.has(candidate)) {
      errors.push(`${rel(file)} 站内链接找不到文档：${rawTarget}（当前页 ${slug}）`);
    }
  }
}

if (errors.length > 0) {
  console.error('❌ 站内文档防漂移守卫未通过：');
  [...new Set(errors)].forEach((e) => console.error('   - ' + e));
  process.exit(1);
}
console.log(`✅ 站内文档防漂移守卫通过（${checkedDocs} 篇与 tree.js 一一对应，${checkedLinks} 个站内链接均有效，无旧口径残留）`);
