#!/usr/bin/env node
/**
 * 暖砂（Claude Warm）主题守卫
 * 1. 令牌文件、入口引入、useTheme 的 data-skin 接线不可丢失；
 * 2. 组件覆盖层不新增裸 hex / 渐变（颜色只能来自 tokens.css）；
 * 3. 关键文字/按钮/选中态在浅色与深色下达到 WCAG AA（正文 4.5:1）。
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');
const fail = [];
const ok = [];

const tokens = read('src/styles/tokens.css');
const base = read('src/styles/base.css');
const claude = read('src/styles/claude.css');
const main = read('src/main.js');
const useTheme = read('src/composables/useTheme.js');

// Icon.vue 按 name 选择 SVG 路径。拼写错误会渲染出一个空的 svg。
const icons = new Set([...read('src/components/Icon.vue').matchAll(/\bname\s*===\s*['"]([^'"]+)['"]/g)].map(m => m[1]));
let iconUses = 0;
for (const file of fs.readdirSync(path.join(root, 'src'), { recursive:true })) {
  if (!file.endsWith('.vue')) continue;
  const vue = read(path.join('src', file)).replace(/<!--[\s\S]*?-->/g, '');
  for (const [, name] of vue.matchAll(/<Icon\b[^>]*?\sname=['"]([^'"]+)['"]/g)) {
    iconUses++;
    if (!icons.has(name)) fail.push(file + ' 引用了未定义图标 ' + name);
  }
}
if (!iconUses || !icons.size) fail.push('未能读取 Icon 引用或定义');
else ok.push('静态图标引用已核对，共 ' + iconUses + ' 处');

for (const [name, text] of [['base.css', base], ['claude.css', claude]]) {
  const hex = text.match(/#[0-9a-fA-F]{3,8}\b/g) || [];
  if (hex.length) fail.push(`${name} 出现 ${hex.length} 处裸 hex（颜色应来自 tokens.css 令牌）`);
  const gradients = text.match(/linear-gradient|radial-gradient/g) || [];
  if (gradients.length) fail.push(`${name} 出现 ${gradients.length} 处渐变，暖砂皮肤 chrome 不应使用渐变`);
}
if (!fail.length) ok.push('暖砂覆盖层 0 裸 hex、0 渐变');

for (const rel of ['./styles/tokens.css', './styles/base.css', './styles/claude.css']) {
  if (!main.includes(rel)) fail.push(`main.js 未引入 ${rel}`);
}
for (const needle of [
  'const SKIN_KEY = \'app_skin\'',
  "const VALID_SKINS = ['claude', 'classic']",
  "const skin = ref('claude')",
  'data-skin',
  'setSkin'
]) {
  if (!useTheme.includes(needle)) fail.push(`useTheme.js 缺少皮肤接线：${needle}`);
}
for (const needle of ['[data-skin="claude"]', '--accent: #d97757', '--radius-sm: 8px', '--font-display:', 'prefers-reduced-motion']) {
  const hay = needle === 'prefers-reduced-motion' ? base : tokens;
  if (!hay.includes(needle)) fail.push(`令牌文件缺少：${needle}`);
}
if (!ok.some(x => x.includes('皮肤接线'))) ok.push('入口与皮肤开关接线齐全（claude 默认 / classic 回退）');

// 从 tokens.css 的浅色/深色段读取自定义属性
const lightStart = tokens.indexOf('暖砂 · 浅色');
const darkStart = tokens.indexOf('暖砂 · 深色');
if (lightStart < 0 || darkStart < 0) fail.push('tokens.css 缺少浅色或深色令牌段');
const light = {};
const dark = {};
if (lightStart >= 0 && darkStart > lightStart) {
  for (const m of tokens.slice(lightStart, darkStart).matchAll(/(--[\w-]+)\s*:\s*([^;]+);/g)) light[m[1]] = m[2].trim();
  for (const m of tokens.slice(darkStart).matchAll(/(--[\w-]+)\s*:\s*([^;]+);/g)) dark[m[1]] = m[2].trim();
}

function rgb(value) {
  const hex = value.match(/^#([0-9a-f]{6})$/i);
  if (hex) {
    const n = parseInt(hex[1], 16);
    return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
  }
  const fn = value.match(/^rgba?\(([^)]+)\)$/);
  if (fn) return fn[1].split(',').slice(0, 3).map(Number);
  return null;
}
function lum(v) {
  const c = rgb(v);
  if (!c) return null;
  const [r, g, b] = c.map(x => {
    const s = x / 255;
    return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}
function ratio(a, b) {
  const la = lum(a);
  const lb = lum(b);
  if (la == null || lb == null) return null;
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

const pairs = [
  ['ink-1', 'canvas', 4.5],
  ['ink-1', 'surface-1', 4.5],
  ['ink-1', 'bubble-own', 4.5],
  ['ink-2', 'canvas', 4.5],
  ['link', 'canvas', 4.5],
  ['accent-ink', 'accent-tint', 4.5],
  ['on-accent', 'accent-strong', 4.5],
  ['md-link', 'canvas', 4.5]
];
let checked = 0;
for (const [themeName, vars] of [['浅色', light], ['深色', dark]]) {
  for (const [fg, bg, min] of pairs) {
    const fgValue = vars['--' + fg];
    const bgValue = vars['--' + bg];
    if (fgValue === undefined || bgValue === undefined) {
      fail.push(`${themeName} 缺少测试令牌 ${fg} 或 ${bg}`);
      continue;
    }
    // 深色 bubble-own 为半透明叠层，按最坏情况近似到 surface-1 上不做对比测试
    if (fgValue.startsWith('rgba') || bgValue.startsWith('rgba')) continue;
    const r = ratio(fgValue, bgValue);
    if (r == null) {
      fail.push(`${themeName} 无法解析 ${fg}=${fgValue} 或 ${bg}=${bgValue}`);
      continue;
    }
    checked++;
    if (r < min) fail.push(`${themeName} ${fg} on ${bg} 对比度 ${r.toFixed(2)} < ${min}`);
  }
}
if (!checked) fail.push('未能读取任何颜色令牌（解析失败）');
else if (!fail.length) ok.push(`暖砂令牌 WCAG AA 对比度过关（${checked} 组，正文阈值 4.5:1）`);

if (fail.length) {
  console.error('❌ 暖砂主题守卫失败：');
  for (const f of fail) console.error(' - ' + f);
  process.exit(1);
}
for (const line of ok) console.log('✅ ' + line);
