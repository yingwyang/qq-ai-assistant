/**
 * 管理后台导航的键盘可操作性守卫。
 * 验证原生按钮语义、Tab 焦点环、Enter / Space 切换页面、aria-current 同步及 1440×900 侧栏是否完整可见。
 * 只读取后台页面与客户端路由状态，不修改任何业务数据。
 *
 * 用法: node scripts/check-admin-nav-keyboard.mjs <ADMIN_JWT> [baseUrl]
 */
import { chromium } from 'playwright-core';

const TOKEN = process.argv[2] || process.env.QQAI_ADMIN_TOKEN;
const BASE = process.argv[3] || 'http://127.0.0.1:5173';
if (!TOKEN) {
  console.error('用法: node scripts/check-admin-nav-keyboard.mjs <ADMIN_JWT> [baseUrl]');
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
const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
await ctx.addCookies([{ name: 'qqai_token', value: TOKEN, domain: '127.0.0.1', path: '/', httpOnly: true, sameSite: 'Lax' }]);
const page = await ctx.newPage();
const pageErrors = [];
page.on('pageerror', (err) => pageErrors.push(err.message));
await page.goto(BASE + '/admin?tab=dashboard', { waitUntil: 'domcontentloaded' });
await page.locator('.admin-sidebar .nav-item').first().waitFor({ state: 'visible', timeout: 15000 });

const semantics = await page.locator('.admin-sidebar .nav-item').evaluateAll((els) => els.map((el) => ({
  tag: el.tagName, type: el.getAttribute('type'), label: el.innerText.trim(), current: el.getAttribute('aria-current'), tabIndex: el.tabIndex,
})));
check('全部 17 项导航是可 Tab 聚焦的原生按钮', semantics.length === 17 && semantics.every((i) => i.tag === 'BUTTON' && i.type === 'button' && i.tabIndex === 0), `共 ${semantics.length} 项`);
check('当前页仅有一个 aria-current=page', semantics.filter((i) => i.current === 'page').length === 1 && semantics.find((i) => i.current === 'page')?.label === '数据概览');

const layout = await page.evaluate(() => {
  const sidebar = document.querySelector('.admin-sidebar');
  const last = [...sidebar.querySelectorAll('.nav-item')].at(-1);
  const aside = sidebar.getBoundingClientRect();
  const rect = last.getBoundingClientRect();
  return { scrollHeight: sidebar.scrollHeight, clientHeight: sidebar.clientHeight, lastBottom: rect.bottom, asideBottom: aside.bottom, lastLabel: last.innerText.trim() };
});
check('1440×900 下最后一项导航全部位于侧栏可见区域内', layout.lastBottom <= layout.asideBottom + 1, `${layout.lastLabel} bottom=${Math.round(layout.lastBottom)} ≤ sidebar bottom=${Math.round(layout.asideBottom)}；scroll/client=${layout.scrollHeight}/${layout.clientHeight}`);

const logItem = page.locator('.admin-sidebar .nav-item').filter({ hasText: '系统日志' });
await logItem.focus();
// 先按 Tab 再 Shift+Tab 回到按钮，确保焦点环处于键盘交互模式。
await page.keyboard.press('Tab');
await page.keyboard.press('Shift+Tab');
const focusStyle = await logItem.evaluate((el) => {
  const s = getComputedStyle(el);
  return { focused: document.activeElement === el, outlineStyle: s.outlineStyle, outlineWidth: s.outlineWidth };
});
check('键盘聚焦时显示清晰的实线焦点环（≥2px）', focusStyle.focused && focusStyle.outlineStyle !== 'none' && parseFloat(focusStyle.outlineWidth) >= 2, JSON.stringify(focusStyle));
await page.keyboard.press('Enter');
await page.waitForURL(/[?&]tab=log(?:&|$)/, { timeout: 8000 });
await page.locator('.admin-logs').waitFor({ state: 'visible', timeout: 8000 });
check('聚焦后按 Enter 可切换后台页面并同步 aria-current', (await logItem.getAttribute('aria-current')) === 'page' && (await page.locator('.admin-logs').count()) === 1);

const mediaItem = page.locator('.admin-sidebar .nav-item').filter({ hasText: '媒体管理' });
await mediaItem.focus();
await page.keyboard.press('Space');
await page.waitForURL(/[?&]tab=media(?:&|$)/, { timeout: 8000 });
await page.locator('.admin-media').waitFor({ state: 'visible', timeout: 8000 });
check('聚焦后按 Space 可切换后台页面并同步 aria-current', (await mediaItem.getAttribute('aria-current')) === 'page' && (await page.locator('.admin-media').count()) === 1);
check('全流程无未捕获页面异常', pageErrors.length === 0, pageErrors.slice(0, 2).join(' | '));

await browser.close();
const failed = results.filter((r) => !r.ok);
console.log('');
console.log('通过 ' + (results.length - failed.length) + '/' + results.length);
if (failed.length) process.exit(1);
