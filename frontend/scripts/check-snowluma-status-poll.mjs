/**
 * 实际用户菜单「机器人接入」的 SnowLuma 状态刷新守卫。
 *
 * 旧行为只在展开子菜单时取一次 admission：管理员去 SnowLuma 完成远程登录后，
 * 菜单一直停在旧提示，无法判断是否已经上线。本脚本只 mock admission 的服务端状态，
 * 验证菜单保持打开时 3 秒轮询能反映 离线→在线→离线，并在关闭后停止轮询。
 *
 * 用法: node scripts/check-snowluma-status-poll.mjs <ADMIN_JWT> [baseUrl]
 */
import { chromium } from 'playwright-core';

const TOKEN = process.argv[2] || process.env.QQAI_ADMIN_TOKEN;
const BASE = process.argv[3] || 'http://127.0.0.1:5173';
if (!TOKEN) {
  console.error('用法: node scripts/check-snowluma-status-poll.mjs <ADMIN_JWT> [baseUrl]');
  process.exit(2);
}
const results = [];
const check = (name, ok, detail = '') => {
  results.push({ name, ok, detail });
  console.log((ok ? '✅' : '❌') + ' ' + name + (detail ? ' — ' + detail : ''));
};

const browser = await chromium.launch({
  executablePath: process.env.CHROME_PATH || 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
  headless: true,
  args: ['--no-sandbox'],
});
const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
await ctx.addCookies([{ name: 'qqai_token', value: TOKEN, domain: '127.0.0.1', path: '/', httpOnly: true, sameSite: 'Lax' }]);
let online = false;
let admissionCalls = 0;
await ctx.route('**/api/system/im/admission', (route) => {
  admissionCalls++;
  return route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      code: 200,
      message: 'ok',
      data: {
        provider: 'snowluma',
        type: 'vnc',
        title: 'SnowLuma 登录（验收夹具）',
        instructions: '在 SnowLuma 控制台完成远程登录',
        actionUrl: 'http://127.0.0.1:3000/ui/',
        loginState: online ? 'online' : 'offline',
      },
    }),
  });
});
const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (err) => errors.push('pageerror: ' + err.message));
page.on('console', (msg) => { if (msg.type() === 'error') errors.push('console: ' + msg.text()); });

await page.goto(BASE + '/', { waitUntil: 'domcontentloaded' });
await page.locator('.footer-user-info').click({ timeout: 20000 });
const menu = page.locator('.user-menu-popover');
await menu.waitFor({ state: 'visible' });
await menu.locator('.menu-item.has-submenu').filter({ hasText: '机器人接入' }).click();
const state = page.locator('.qq-vnc-state');
await state.waitFor({ state: 'visible', timeout: 8000 });
check('展开 SnowLuma 接入菜单即显示等待上线', (await state.innerText()).includes('等待 OneBot 上线'), await state.innerText());

online = true;
let sawOnline = true;
try {
  await page.waitForFunction(() => document.querySelector('.qq-vnc-state')?.textContent?.includes('OneBot 已在线'), { timeout: 6000 });
} catch { sawOnline = false; }
check('菜单保持打开：SnowLuma 上线后自动变为「OneBot 已在线」', sawOnline, await state.innerText());

online = false;
let sawOffline = true;
try {
  await page.waitForFunction(() => {
    const el = document.querySelector('.qq-vnc-state');
    return el && !el.classList.contains('is-online') && el.textContent.includes('等待 OneBot 上线');
  }, { timeout: 6000 });
} catch { sawOffline = false; }
check('OneBot 下线后状态会回到等待上线', sawOffline, await state.innerText());

await page.keyboard.press('Escape');
await menu.waitFor({ state: 'hidden' });
await page.waitForTimeout(400);
const callsAfterClose = admissionCalls;
await page.waitForTimeout(3600);
check('关闭用户菜单后停止 admission 轮询', admissionCalls === callsAfterClose, `关闭后新增 ${admissionCalls - callsAfterClose} 次`);
check('全流程无 pageerror / console.error', errors.length === 0, errors.slice(0, 3).join(' | '));

await browser.close();
const failed = results.filter((r) => !r.ok);
console.log('');
console.log('通过 ' + (results.length - failed.length) + '/' + results.length);
if (failed.length) process.exit(1);
