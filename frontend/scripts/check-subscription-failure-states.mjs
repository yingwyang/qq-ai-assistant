/**
 * 订阅页「接口失败不撒谎」回归。
 *
 * 1) 套餐接口失败时绝不能回退到过期的本地价格并继续允许购买；应展示错误/重试，恢复后才出现真实套餐。
 * 2) 订单读取失败时应显示错误态，不能伪装成“还没有买过”；已有列表刷新失败要保留旧数据并明确标注。
 * 只拦截两个 GET 接口，不下单、不改账户。
 *
 * 用法: node scripts/check-subscription-failure-states.mjs <JWT> [baseUrl]
 */
import { chromium } from 'playwright-core';

const TOKEN = process.argv[2] || process.env.QQAI_ADMIN_TOKEN;
const BASE = process.argv[3] || 'http://127.0.0.1:5173';
if (!TOKEN) {
  console.error('用法: node scripts/check-subscription-failure-states.mjs <JWT> [baseUrl]');
  process.exit(2);
}
const results = [];
const check = (name, ok, detail = '') => {
  results.push({ name, ok, detail });
  console.log((ok ? '✅' : '❌') + ' ' + name + (detail ? ' — ' + detail : ''));
};

let plansFail = true;
let ordersFail = true;
let planCalls = 0;
let orderCalls = 0;
const PLAN = { planCode: 'LITE', tier: 'LITE', planName: '验收积分包', price: 9.9, credits: 2000, durationDays: 30, category: 'DIRECT', features: ['2000 积分'] };
const ORDER = { orderNo: 'VERIFY-ORDER-001', planName: '验收积分包', amount: 9.9, credits: 2000, status: 'PENDING', createdAt: '2026-12-17T10:00:00' };

const browser = await chromium.launch({
  executablePath: process.env.CHROME_PATH || 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
  headless: true,
  args: ['--no-sandbox'],
});
const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 }, colorScheme: 'light' });
await ctx.addCookies([{ name: 'qqai_token', value: TOKEN, domain: '127.0.0.1', path: '/', httpOnly: true, sameSite: 'Lax' }]);
await ctx.route(/\/api\/subscriptions\/plans(?:\?|$)/, (route) => {
  planCalls++;
  if (plansFail) return route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ message: '注入的套餐读取失败' }) });
  return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 200, data: [PLAN] }) });
});
await ctx.route(/\/api\/subscriptions\/orders(?:\?|$)/, (route) => {
  orderCalls++;
  if (ordersFail) return route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ message: '注入的订单读取失败' }) });
  return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 200, data: { content: [ORDER], totalElements: 1, totalPages: 1 } }) });
});
const page = await ctx.newPage();
const pageErrors = [];
page.on('pageerror', (err) => pageErrors.push(err.message));

await page.goto(BASE + '/user-center?tab=subscription', { waitUntil: 'domcontentloaded' });
const ordersErrorPanel = page.locator('.subscription-dashboard .state-panel.is-error').filter({ hasText: '购买记录加载失败' });
await ordersErrorPanel.waitFor({ state: 'visible', timeout: 15000 });
check('套餐请求失败时订单错误不冒充空态', (await page.getByText('还没有买过会员或积分', { exact: true }).count()) === 0);

await page.locator('.btn-upgrade').first().click();
await page.locator('.upgrade-dialog').waitFor({ state: 'visible' });
const planError = page.locator('.upgrade-dialog .state-panel.is-error');
await planError.waitFor({ state: 'visible', timeout: 8000 });
const errText = (await planError.innerText()).replace(/\s+/g, ' ');
check('套餐接口失败：显示明确错误与重试', errText.includes('套餐价格暂时无法加载') && errText.includes('重新加载'), errText);
check('套餐接口失败：不回退到 7 个硬编码套餐、不出售', (await page.locator('.upgrade-dialog .plan-card').count()) === 0 && (await page.locator('.upgrade-dialog .plan-card-btn').count()) === 0);
check('失败期间没有兜底假价格', !(await page.locator('.upgrade-dialog').innerText()).includes('直购积分·100000'));

plansFail = false;
const planCallsBeforeRetry = planCalls;
await planError.locator('.state-action').click();
await page.locator('.upgrade-dialog .plan-card').first().waitFor({ state: 'visible', timeout: 8000 });
check('套餐重试成功后只展示服务端真实档位', planCalls > planCallsBeforeRetry && (await page.locator('.upgrade-dialog .plan-card').count()) === 1 && (await page.locator('.upgrade-dialog').innerText()).includes('验收积分包'));
check('购买入口文案改为申请购买而非立即到账', (await page.locator('.upgrade-dialog .plan-card-btn').innerText()).includes('申请购买') && !(await page.locator('.upgrade-dialog').innerText()).includes('立即到账'));
await page.locator('.upgrade-close').click();

ordersFail = false;
const orderCallsBefore = orderCalls;
await ordersErrorPanel.locator('.state-action').click();
await page.locator('.orders-table tbody tr').first().waitFor({ state: 'visible', timeout: 8000 });
check('订单重试成功后显示真实记录', orderCalls > orderCallsBefore && (await page.locator('.orders-table').innerText()).includes('VERIFY-ORDER-001') && (await page.locator('.subscription-dashboard .state-panel.is-error').count()) === 0);

ordersFail = true;
await page.locator('.order-filter select').selectOption({ index: 1 });
await page.locator('.orders-inline-error').waitFor({ state: 'visible', timeout: 8000 });
check('已有订单刷新失败时保留上次成功列表', (await page.locator('.orders-table').isVisible()) && (await page.locator('.orders-table').innerText()).includes('VERIFY-ORDER-001'));
check('保留旧列表时明确标注刷新失败与重试', (await page.locator('.orders-inline-error').innerText()).includes('刷新失败') && (await page.locator('.orders-inline-error').innerText()).includes('上次成功加载'));
ordersFail = false;
await page.locator('.orders-inline-error button').click();
await page.locator('.orders-inline-error').waitFor({ state: 'hidden', timeout: 8000 });
check('内联重试成功后错误提示消失', (await page.locator('.orders-table').innerText()).includes('VERIFY-ORDER-001'));
check('全流程无未捕获页面异常', pageErrors.length === 0, pageErrors.slice(0, 3).join(' | '));

await browser.close();
const failed = results.filter((r) => !r.ok);
console.log('');
console.log('通过 ' + (results.length - failed.length) + '/' + results.length);
if (failed.length) process.exit(1);
