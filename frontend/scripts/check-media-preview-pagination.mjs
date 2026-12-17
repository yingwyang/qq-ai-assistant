/**
 * 媒体管理「上一个 / 下一个」跨页回归守卫。
 *
 * 表格每页 20 条，预览相册每页 40 条。此前从表格某行打开预览时直接拿表格页当预览页，
 * 单图模式走到本页末尾会跳到下一张预览页，跳过中间 20 个文件；从第二页打开还会显示错序号。
 * 只拦截媒体文件列表 GET，注入 100 条合成文件，不访问真实媒体、不发写请求。
 *
 * 用法: node scripts/check-media-preview-pagination.mjs <ADMIN_JWT> [baseUrl]
 */
import { chromium } from 'playwright-core';

const TOKEN = process.argv[2] || process.env.QQAI_ADMIN_TOKEN;
const BASE = process.argv[3] || 'http://127.0.0.1:5173';
if (!TOKEN) {
  console.error('用法: node scripts/check-media-preview-pagination.mjs <ADMIN_JWT> [baseUrl]');
  process.exit(2);
}

const TOTAL = 100;
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8/5+hHgAHggJ/PzWvWQAAAABJRU5ErkJggg==', 'base64');
const FILES = Array.from({ length: TOTAL }, (_, i) => {
  const n = String(i + 1).padStart(3, '0');
  return {
    id: 880000 + i + 1,
    fileName: `预览测试-${n}.png`,
    fileType: 'IMAGE',
    fileSize: 1024 + i,
    url: `/images/repro/m${n}.png`,
    createdAt: '2026-12-17T10:00:00',
  };
});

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
const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 }, colorScheme: 'light' });
await ctx.addCookies([{ name: 'qqai_token', value: TOKEN, domain: '127.0.0.1', path: '/', httpOnly: true, sameSite: 'Lax' }]);
const requests = [];
await ctx.route(/\/api\/messages\/media-files\?/, async (route) => {
  if (route.request().method() !== 'GET') return route.continue();
  const url = new URL(route.request().url());
  const page = Number(url.searchParams.get('page') || 0);
  const size = Number(url.searchParams.get('size') || 20);
  requests.push({ page, size });
  await route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      code: 200,
      message: 'ok',
      data: { content: FILES.slice(page * size, page * size + size), totalElements: TOTAL, totalPages: Math.ceil(TOTAL / size) },
    }),
  });
});
await ctx.route(/\/images\/repro\/m\d+\.png$/, (route) => route.fulfill({ status: 200, contentType: 'image/png', body: PNG }));

const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (err) => errors.push('pageerror: ' + err.message));
page.on('console', (msg) => { if (msg.type() === 'error') errors.push('console: ' + msg.text()); });

const rows = () => page.locator('.media-table tbody tr');
const previewTitle = async () => (await page.locator('.preview-single .preview-title').innerText()).replace(/\s+/g, ' ').trim();
const nextBtn = () => page.locator('.preview-nav-btn').filter({ hasText: '下一个' });
const prevBtn = () => page.locator('.preview-nav-btn').filter({ hasText: '上一个' });
const waitPreviewName = async (name) => {
  try {
    await page.waitForFunction((wanted) => {
      const el = document.querySelector('.preview-single .preview-title span');
      return el && el.textContent.trim() === wanted;
    }, name, { timeout: 3000 });
  } catch { /* 下一条断言给出实际值 */ }
};

await page.goto(BASE + '/admin?tab=media', { waitUntil: 'domcontentloaded' });
await page.waitForSelector('.media-table tbody tr', { timeout: 25000 });
check('媒体表格每页 20 条（输入夹具已生效）', (await rows().count()) === 20, '行数=' + (await rows().count()));

// 1) 表格第 1 页打开第一张，连续「下一个」到第 20 张后应当进入第 21 张，而不是第 41 张。
await rows().first().locator('.btn-preview').click();
await page.locator('.preview-single').waitFor({ state: 'visible' });
const firstTitle = await previewTitle();
check('从表格打开能定位第 1 / 100 张', firstTitle.includes('预览测试-001.png') && firstTitle.includes('第 1 / 100 个'), firstTitle);
for (let i = 0; i < 20; i++) {
  await nextBtn().click();
  if (i === 18) await waitPreviewName('预览测试-020.png');
  if (i === 19) await waitPreviewName('预览测试-021.png');
}
const after20 = await previewTitle();
check('连续下一个到页边界：第 20 张后进入第 21 张，不跳过中间文件', after20.includes('预览测试-021.png') && after20.includes('第 21 / 100 个'), after20);
check('预览页按自己的 40 条粒度加载（前 20 条在预览第 1 页）', requests.some((r) => r.size === 40), JSON.stringify(requests));

await page.locator('.preview-close').click();
await page.waitForTimeout(200);

// 2) 表格第 2 页打开第一张（全局第 21 张）：序号应准确，「上一个」应可回到第 20 张。
await page.locator('.btn-page').filter({ hasText: '下一页' }).click();
await page.waitForFunction(() => document.querySelector('.media-table tbody tr .file-name-cell')?.textContent?.trim() === '预览测试-021.png');
await rows().first().locator('.btn-preview').click();
await page.locator('.preview-single').waitFor({ state: 'visible' });
const page2Title = await previewTitle();
check('从表格第 2 页打开仍显示全局第 21 / 100 张', page2Title.includes('预览测试-021.png') && page2Title.includes('第 21 / 100 个'), page2Title);
const canGoPrev = !(await prevBtn().isDisabled());
check('全局第 21 张的「上一个」按钮可用', canGoPrev);
if (canGoPrev) {
  await prevBtn().click();
  await waitPreviewName('预览测试-020.png');
  const beforeTitle = await previewTitle();
  check('第 21 张点上一个准确回到第 20 张', beforeTitle.includes('预览测试-020.png') && beforeTitle.includes('第 20 / 100 个'), beforeTitle);
} else {
  check('第 21 张点上一个准确回到第 20 张', false, '「上一个」被错误禁用');
}

check('全流程无 pageerror / console.error', errors.length === 0, errors.slice(0, 3).join(' | '));
await browser.close();

const failed = results.filter((r) => !r.ok);
console.log('');
console.log('通过 ' + (results.length - failed.length) + '/' + results.length);
if (failed.length) process.exit(1);
