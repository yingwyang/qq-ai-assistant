/**
 * AI 对话历史与新建会话的失败恢复守卫（只 mock 会话接口，不调用模型、不写真实数据）。
 *
 * 覆盖：
 * 1) 历史列表首次失败 -> 明确错误 + 重试，不能伪装成“暂无对话历史”；
 * 2) 已有列表刷新失败 -> 保留上次成功记录并标注是旧记录，恢复后清除提示；
 * 3) 打开某个会话失败 -> 保留当前会话与消息，不清空现场，重试成功才切换；
 * 4) 新建对话失败 -> 保留现场并可重试；正常点「新对话」不得把 DOM 点击事件当 title 序列化；
 * 5) 新建成功后写入新会话 id 并清空消息区。
 *
 * 用法: node scripts/check-chat-history-states.mjs <JWT> [baseUrl]
 */
import { chromium } from 'playwright-core';

const TOKEN = process.argv[2] || process.env.QQAI_ADMIN_TOKEN;
const BASE = process.argv[3] || 'http://127.0.0.1:5173';
if (!TOKEN) {
  console.error('用法: node scripts/check-chat-history-states.mjs <JWT> [baseUrl]');
  process.exit(2);
}
let uid = 0;
try {
  const payload = TOKEN.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
  uid = Number(JSON.parse(Buffer.from(payload, 'base64').toString('utf8')).uid);
} catch { /* 用非法值让下面的等待明确失败 */ }
const SCOPED_KEY = `astrbot_current_conversation_${uid}_general_general`;
const results = [];
const check = (name, ok, detail = '') => {
  results.push({ name, ok, detail });
  console.log((ok ? '✅' : '❌') + ' ' + name + (detail ? ' — ' + detail : ''));
};

let listMode = 'fail';
let detailFail = true;
let createMode = 'fail';
const createBodies = [];
const list = [
  { conversationId: 'conv-current', title: '当前会话', messageCount: 1, timeUpdated: '2026-12-17T10:00:00', groupId: null },
  { conversationId: 'conv-other', title: '另一会话', messageCount: 1, timeUpdated: '2026-12-17T09:00:00', groupId: null },
];
const json = (route, status, body) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });

const browser = await chromium.launch({
  executablePath: process.env.CHROME_PATH || 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
  headless: true,
  args: ['--no-sandbox'],
});
const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
await ctx.addCookies([{ name: 'qqai_token', value: TOKEN, domain: '127.0.0.1', path: '/', httpOnly: true, sameSite: 'Lax' }]);
await ctx.addInitScript((key) => localStorage.setItem(key, 'conv-current'), SCOPED_KEY);
await ctx.route('**/api/astrbot/conversations**', async (route) => {
  const req = route.request();
  const path = new URL(req.url()).pathname;
  const method = req.method();
  if (path.endsWith('/conversations') && method === 'GET') {
    if (listMode === 'fail') return json(route, 500, { message: '注入的历史列表读取失败' });
    return json(route, 200, { status: 'ok', data: list });
  }
  if (path.endsWith('/conversations') && method === 'POST') {
    const body = req.postDataJSON();
    createBodies.push(body);
    if (createMode === 'fail') return json(route, 500, { message: '注入的新建会话失败' });
    return json(route, 200, { status: 'ok', data: { conversationId: 'conv-created', title: body.title || '新对话', messageCount: 0 } });
  }
  if (path.endsWith('/conv-current')) {
    return json(route, 200, { status: 'ok', data: { title: '当前会话' } });
  }
  if (path.endsWith('/conv-current/messages')) {
    return json(route, 200, { status: 'ok', data: [{ role: 'USER', content: '已打开的测试消息', timeCreated: '2026-12-17T10:00:00' }] });
  }
  if (path.endsWith('/conv-other')) {
    if (detailFail) return json(route, 500, { message: '注入的会话详情读取失败' });
    return json(route, 200, { status: 'ok', data: { title: '另一会话' } });
  }
  if (path.endsWith('/conv-other/messages')) {
    return json(route, 200, { status: 'ok', data: [{ role: 'USER', content: '另一段历史消息', timeCreated: '2026-12-17T09:00:00' }] });
  }
  return route.continue();
});
const page = await ctx.newPage();
const pageErrors = [];
page.on('pageerror', (err) => pageErrors.push(err.message));

await page.goto(BASE + '/', { waitUntil: 'domcontentloaded' });
const historyBtn = page.locator('.right-panel button[title="对话历史"]').first();
await historyBtn.waitFor({ state: 'visible', timeout: 20000 });
await page.getByText('已打开的测试消息', { exact: true }).waitFor({ state: 'visible', timeout: 20000 });

await historyBtn.click();
const firstError = page.locator('.conversation-panel .conversations-state.is-error');
await firstError.waitFor({ state: 'visible', timeout: 8000 });
check('历史列表读取失败时显示明确错误与重试', (await firstError.innerText()).includes('对话历史加载失败') && (await firstError.innerText()).includes('重试'));
check('首次加载失败不显示「暂无对话历史」', (await page.locator('.conversation-panel .empty-conversations').count()) === 0);

listMode = 'success';
await firstError.locator('.conversations-retry-btn').click();
await page.locator('.conversation-panel .conversation-item').first().waitFor({ state: 'visible', timeout: 8000 });
check('重试成功出现真实会话列表且错误消失', (await page.locator('.conversation-panel .conversation-item').count()) === 2 && (await page.locator('.conversation-panel .conversations-state').count()) === 0);

listMode = 'fail';
await page.locator('.conversation-panel .close-btn').click();
await historyBtn.click();
const staleBanner = page.locator('.conversation-panel .conversation-inline-error');
await staleBanner.waitFor({ state: 'visible', timeout: 8000 });
check('已有列表刷新失败时保留旧记录', (await page.locator('.conversation-panel .conversation-item').count()) === 2);
check('刷新失败明确标注显示的是上次成功加载记录', (await staleBanner.innerText()).includes('刷新失败') && (await staleBanner.innerText()).includes('上次成功加载'));

listMode = 'success';
await staleBanner.locator('button').click();
await staleBanner.waitFor({ state: 'hidden', timeout: 8000 });
check('历史列表恢复后旧记录警告消失', (await page.locator('.conversation-panel .conversation-item').count()) === 2);

await page.locator('.conversation-panel .conversation-item').filter({ hasText: '另一会话' }).locator('.conv-content').click();
const chatError = page.locator('.chat-messages .chat-inline-error');
await chatError.waitFor({ state: 'visible', timeout: 8000 });
check('切换会话失败给出可重试提示', (await chatError.innerText()).includes('对话加载失败') && (await chatError.innerText()).includes('已保留当前对话'));
check('切换失败时原会话消息与当前会话 id 均保持不变',
  (await page.locator('.chat-messages').innerText()).includes('已打开的测试消息')
  && (await page.evaluate((key) => localStorage.getItem(key), SCOPED_KEY)) === 'conv-current');

detailFail = false;
await chatError.locator('.chat-inline-retry').click();
await page.locator('.chat-messages').getByText('另一段历史消息', { exact: true }).waitFor({ state: 'visible', timeout: 8000 });
check('重试成功后才切换到目标会话并清除错误',
  (await chatError.count()) === 0
  && (await page.evaluate((key) => localStorage.getItem(key), SCOPED_KEY)) === 'conv-other');

const newBtn = page.locator('.right-panel button[title="新对话"]').first();
await newBtn.click();
await chatError.waitFor({ state: 'visible', timeout: 8000 });
check('新建会话失败时保留当前会话内容并提示重试', (await chatError.innerText()).includes('新建对话失败') && (await page.locator('.chat-messages').innerText()).includes('另一段历史消息'));
check('点击「新对话」提交的请求体不包含 DOM 事件或多余 title',
  createBodies.length === 1 && createBodies[0] && typeof createBodies[0] === 'object' && !('title' in createBodies[0]), JSON.stringify(createBodies[0] || null));

createMode = 'success';
await chatError.locator('.chat-inline-retry').click();
await page.waitForFunction((key) => localStorage.getItem(key) === 'conv-created', SCOPED_KEY, { timeout: 8000 });
check('重试新建成功后切到新会话并清空消息区', (await page.locator('.chat-messages .empty-chat').count()) === 1 && (await chatError.count()) === 0);
check('重试请求仍然没有把点击事件写进 title', createBodies.length === 2 && createBodies.every((b) => b && typeof b === 'object' && !('title' in b)));
check('全流程无未捕获页面异常', pageErrors.length === 0, pageErrors.slice(0, 2).join(' | '));

await browser.close();
const failed = results.filter((r) => !r.ok);
console.log('');
console.log('通过 ' + (results.length - failed.length) + '/' + results.length);
if (failed.length) process.exit(1);
