/**
 * 图片预览「上一张 / 下一张」回归守卫。
 *
 * 背景：消息图片改成同源相对路径后，gallery 仍把本地路径拼成 http://localhost:8081/...，
 * 点击的 URL 不在列表中，open() 把它追加到末尾：页码从 N / N 变成 N+1 / N+1，下一张跳回第一张，
 * 历史绝对路径还会因跨主机 Cookie 丢失而加载失败。
 *
 * 夹具只替换消息分页接口和四张合成图片的字节，不改真实消息、不写数据库。
 * 用法: node scripts/check-image-preview-gallery.mjs <ADMIN_JWT> [baseUrl]
 */
import { chromium } from 'playwright-core';

const TOKEN = process.argv[2] || process.env.QQAI_ADMIN_TOKEN;
const BASE = process.argv[3] || 'http://127.0.0.1:5173';
if (!TOKEN) {
  console.error('用法: node scripts/check-image-preview-gallery.mjs <ADMIN_JWT> [baseUrl]');
  process.exit(2);
}

const GROUP_ID = '999000222';
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8/5+hHgAHggJ/PzWvWQAAAABJRU5ErkJggg==', 'base64');
const base = { groupId: GROUP_ID, groupName: '图片预览验收群', userQq: '10001', userNickname: '验收用户' };
const MESSAGES = [
  { ...base, id: 910001, sendTime: '2026-12-17T10:00:01', messageType: 'IMAGE', content: '/images/repro/a.png' },
  { ...base, id: 910002, sendTime: '2026-12-17T10:00:02', messageType: 'VOICE', content: '/images/voice/repro/v.amr' },
  { ...base, id: 910003, sendTime: '2026-12-17T10:00:03', messageType: 'IMAGE', content: '/uploads/repro/b.png' },
  { ...base, id: 910004, sendTime: '2026-12-17T10:00:04', messageType: 'IMAGE', content: 'http://localhost:8081/images/repro/c.png' },
  { ...base, id: 910005, sendTime: '2026-12-17T10:00:05', messageType: 'IMAGE', content: '/images/repro/d.png' },
];
const EXPECTED = ['/images/repro/a.png', '/uploads/repro/b.png', '/images/repro/c.png', '/images/repro/d.png'];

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
const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, colorScheme: 'light' });
await ctx.addCookies([{ name: 'qqai_token', value: TOKEN, domain: '127.0.0.1', path: '/', httpOnly: true, sameSite: 'Lax' }]);
await ctx.route('**/api/messages/group/*/paged*', (route) => route.fulfill({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ code: 200, message: 'ok', data: { messages: MESSAGES, total: MESSAGES.length } }),
}));
await ctx.route(/\/images\/repro\/[a-z]\.png$/, (route) => route.fulfill({ status: 200, contentType: 'image/png', body: PNG }));
await ctx.route(/\/uploads\/repro\/[a-z]\.png$/, (route) => route.fulfill({ status: 200, contentType: 'image/png', body: PNG }));

const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (err) => errors.push('pageerror: ' + err.message));
page.on('console', (msg) => { if (msg.type() === 'error') errors.push('console: ' + msg.text()); });
await page.goto(BASE + '/', { waitUntil: 'domcontentloaded' });
await page.waitForTimeout(1500);

const visible = async (loc) => {
  try { return (await loc.count()) > 0 && await loc.first().isVisible(); } catch { return false; }
};
const clickIfVisible = async (loc) => {
  if (await visible(loc)) { await loc.first().click(); return true; }
  return false;
};
const groupItems = page.locator('.group-item');
if (!(await visible(groupItems))) {
  if (!(await clickIfVisible(page.locator('.qq-binding-header')))) {
    await clickIfVisible(page.locator('.nav-item').filter({ hasText: '对话' }));
    await page.waitForTimeout(400);
    await clickIfVisible(page.locator('.qq-binding-header'));
  }
  await page.waitForTimeout(500);
}
if ((await page.locator('.message-image img').count()) === 0 && (await visible(groupItems))) {
  await groupItems.first().click();
}
await page.waitForFunction(() => {
  const imgs = [...document.querySelectorAll('.message-image img')];
  return imgs.length === 4 && imgs.every((img) => img.complete && img.naturalWidth > 0);
}, { timeout: 20000 });

const state = async () => ({
  open: (await page.locator('.lp-lightbox').count()) > 0,
  counter: (await page.locator('.lp-counter').count()) ? (await page.locator('.lp-counter').innerText()).replace(/\s+/g, ' ').trim() : '',
  src: (await page.locator('.lp-image').count()) ? await page.locator('.lp-image').getAttribute('src') : '',
  zoom: (await page.locator('.lp-zoom-value').count()) ? (await page.locator('.lp-zoom-value').innerText()).trim() : '',
});
const waitState = async (want) => {
  try {
    await page.waitForFunction((w) => {
      const counter = document.querySelector('.lp-counter')?.textContent?.replace(/\s+/g, ' ').trim() || '';
      const src = document.querySelector('.lp-image')?.getAttribute('src') || '';
      return counter === w.counter && src === w.src;
    }, want, { timeout: 1800 });
  } catch { /* 由下一条断言报告实际状态 */ }
};
const expect = async (name, want) => {
  await waitState(want);
  const actual = await state();
  check(name, actual.open && actual.counter === want.counter && actual.src === want.src,
    `期望 ${want.counter} ${want.src}；实际 ${actual.counter || '(无页码)'} ${actual.src || '(无图片)'}`);
  return actual;
};

const thumbs = page.locator('.message-image img');
await thumbs.nth(0).click();
await page.locator('.lp-lightbox').waitFor({ state: 'visible' });
await expect('点第一张：页码 1 / 4，不追加重复项', { counter: '1 / 4', src: EXPECTED[0] });
check('多图时显示上一张 / 下一张按钮', await page.locator('.lp-prev').isVisible() && await page.locator('.lp-next').isVisible());
check('语音消息不混入图片图库', (await page.locator('.lp-counter').innerText()).replace(/\s+/g, ' ').trim() === '1 / 4');

await page.locator('.lp-next').click();
await expect('下一张：本地 /images 图 → /uploads 图', { counter: '2 / 4', src: EXPECTED[1] });
await page.locator('.lp-next').click();
await expect('下一张：兼容历史 localhost:8081 绝对地址并转同源', { counter: '3 / 4', src: EXPECTED[2] });
await page.locator('.lp-next').click();
await expect('下一张：仅有本地 content 的图片也进入同一序列', { counter: '4 / 4', src: EXPECTED[3] });
await page.locator('.lp-next').click();
await expect('最后一张点下一张：回到第一张', { counter: '1 / 4', src: EXPECTED[0] });
await page.locator('.lp-prev').click();
await expect('第一张点上一张：循环到最后一张', { counter: '4 / 4', src: EXPECTED[3] });

await page.keyboard.press('ArrowLeft');
await expect('键盘 ←：上一张', { counter: '3 / 4', src: EXPECTED[2] });
await page.keyboard.press('ArrowRight');
await expect('键盘 →：下一张', { counter: '4 / 4', src: EXPECTED[3] });

await page.locator('.lp-zoom-btn[aria-label="放大"]').click();
await page.locator('.lp-next').click();
const afterZoomNav = await expect('放大后切到下一张仍正确导航', { counter: '1 / 4', src: EXPECTED[0] });
check('切图后缩放复位为 100%', afterZoomNav.zoom === '100%', '实际 ' + afterZoomNav.zoom);

await page.keyboard.press('Escape');
await page.waitForTimeout(250);
check('ESC 关闭预览', (await page.locator('.lp-lightbox').count()) === 0);
await thumbs.nth(1).click();
await page.locator('.lp-lightbox').waitFor({ state: 'visible' });
await expect('从第二张打开：定位到 2 / 4 而不是首张或末尾', { counter: '2 / 4', src: EXPECTED[1] });
await page.keyboard.press('Escape');

check('全流程无 pageerror / console.error', errors.length === 0, errors.slice(0, 3).join(' | '));
await browser.close();

const failed = results.filter((r) => !r.ok);
console.log('');
console.log('通过 ' + (results.length - failed.length) + '/' + results.length);
if (failed.length) process.exit(1);
