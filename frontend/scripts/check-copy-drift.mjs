/**
 * 页面文案防漂移守卫：把已经修过的事实性错误固化为静态红灯。
 *
 * 规则来源见 doc/CONTENT_UI_UPDATE_PLAN.md 的 C0–C2：
 * - 密码规则以 8–64 位 + 大小写字母 + 数字为准，前端不能退回「至少 6 位」。
 * - 不能保留已无入口的「暂不支持自助找回」旧弹窗文案。
 * - 注册邀请码不能把「开启门禁」与「可留空」写在同一句里。
 * - 组件说明不能再固定为旧三件套或 13/16 个后台页面。
 */

import fs from 'node:fs';
import path from 'node:path';

const SRC = path.resolve('src');
const EXT = new Set(['.vue', '.js']);

function stripComments(code) {
  return code
    .replace(/<!--[\s\S]*?-->/g, '')
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/(^|[^:])\/\/[^\n]*/g, '$1');
}

function walk(dir) {
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...walk(p));
    else if (EXT.has(path.extname(entry.name))) out.push(p);
  }
  return out;
}

const RULES = [
  { re: /密码长度至少为6位|密码[^<\n]{0,12}至少\s*6\s*位|新密码（至少6位）/g, what: '仍使用旧的「至少 6 位」密码规则' },
  { re: /暂不支持自助找回/g, what: '保留已过期的找回密码旧文案' },
  { re: /邀请码（开启注册门禁时必填，可留空）|邀请码（如未开放注册可留空）/g, what: '邀请码提示把门禁必填与可留空混写' },
  { re: /AstrBot、NapCat、GPT-SoVITS|AstrBot \/ NapCat \/ GPT-SoVITS/g, what: '仍把组件固定描述为旧三件套' },
  { re: /(?:13|16)\s*个页面/g, what: '后台页面数量仍为旧值（当前 17 个）' },
  { re: /注册开关开启后生效/g, what: '邀请码页把注册开放与邀请码门禁混为一个开关' },
  { re: /人设|智能体/g, what: '用户界面仍使用旧术语「人设」或「智能体」（统一为人格与 AI 助手）' }
];

const violations = [];
for (const file of walk(SRC)) {
  const code = stripComments(fs.readFileSync(file, 'utf8'));
  const lines = code.split(/\r?\n/);
  for (const { re, what } of RULES) {
    lines.forEach((line, idx) => {
      re.lastIndex = 0;
      if (re.test(line)) {
        violations.push(`${path.relative(process.cwd(), file)}:${idx + 1} ${what}`);
      }
    });
  }
}

if (violations.length > 0) {
  console.error('❌ 页面文案存在过期口径（详见 doc/CONTENT_UI_UPDATE_PLAN.md）：');
  violations.forEach((v) => console.error('   - ' + v));
  process.exit(1);
}

console.log(`✅ 页面文案防漂移守卫通过（${RULES.length} 条规则，源码无旧口径残留）`);
