import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const vuePath = path.join(root, 'src/components/ChatInterface.vue');
const vue = fs.readFileSync(vuePath, 'utf8');
const scriptMatch = vue.match(/<script>([\s\S]*?)<\/script>/);
if (!scriptMatch) fail('ChatInterface.vue 缺少 script 块');
const script = scriptMatch[1];
const lines = script.trim().split(/\r?\n/).length;

const composables = [
  ['useChatMessages', ['messages', 'loadMessages', 'scrollToBottom', 'refreshUnseenCount']],
  ['useChatDigest', ['groupDigest', 'generateDigest', 'loadGroupDigest', 'exportDigests']],
  ['useChatSearch', ['runSearch', 'openTagSearch', 'jumpToMessage']],
  ['useChatComposer', ['sendComposerText', 'sendAttachFile', 'toggleReaction', 'maxUploadMb']],
  ['useChatSelection', ['toggleSelectionMode', 'forwardSelected', 'deleteSelected', 'analyzeWithType']],
];

for (const [name, symbols] of composables) {
  if (!script.includes(`import { ${name} } from '../composables/${name}'`)) fail(`ChatInterface 未从 ${name} 组合`);
  const file = path.join(root, `src/composables/${name}.js`);
  if (!fs.existsSync(file)) fail(`缺少 composable: ${name}`);
  const src = fs.readFileSync(file, 'utf8');
  if (!new RegExp(`export function ${name}\\s*\\(`).test(src)) fail(`${name} 缺少具名导出函数`);
  for (const symbol of symbols) {
    if (!src.includes(symbol)) fail(`${name} 缺少职责符号 ${symbol}`);
  }
}

if (lines > 130) fail(`ChatInterface script 仍有 ${lines} 行（预算 130 行），请拆回对应 composable`);
if (script.length > 10000) fail(`ChatInterface script 过大（${script.length} 字节，预算 10000）`);
if (/messageApi\./.test(script)) fail('ChatInterface script 不应直接调用 messageApi，应由职责 composable 负责');

console.log(`✅ ChatInterface 已拆分为 5 个职责 composables（script ${lines} 行，无直接 messageApi 调用）`);

function fail(message) {
  console.error(`❌ ${message}`);
  process.exit(1);
}
