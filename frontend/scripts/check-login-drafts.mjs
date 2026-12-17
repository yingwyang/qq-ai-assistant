/**
 * 登录 / 注册草稿隐私守卫。
 *
 * 表单草稿允许跨刷新保留账号/昵称/邀请码，但密码与确认密码绝不能进入 sessionStorage。
 * 同时验证旧版本留下的含密码草稿会在进入页面时被就地剥离，且认证字段带正确的 autocomplete。
 * 不提交登录或注册请求，只使用浏览器本地假数据。
 *
 * 用法: node scripts/check-login-drafts.mjs [baseUrl]
 */
import { chromium } from 'playwright-core';

const BASE = process.argv[2] || 'http://127.0.0.1:5173';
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
const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 } });
const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (err) => errors.push('pageerror: ' + err.message));
page.on('console', (msg) => { if (msg.type() === 'error') errors.push('console: ' + msg.text()); });

const readDrafts = () => page.evaluate(() => ({
  login: sessionStorage.getItem('login_form_draft'),
  register: sessionStorage.getItem('register_form_draft'),
}));
const leaked = (drafts, secrets) => {
  const text = (drafts.login || '') + '\n' + (drafts.register || '');
  if (secrets.some((secret) => text.includes(secret))) return true;
  return ['password', 'confirmPassword', 'new-password', 'confirm-password'].some((key) => text.includes(`"${key}`));
};

await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
const loginUsername = page.locator('form.login-form input[name="username"]');
const loginPassword = page.locator('form.login-form input[name="password"]');
check('登录账号使用 autocomplete=username', (await loginUsername.getAttribute('autocomplete')) === 'username');
check('登录密码使用 autocomplete=current-password', (await loginPassword.getAttribute('autocomplete')) === 'current-password');

await loginUsername.fill('draft-user');
await loginPassword.fill('DraftSecret9!');
await page.waitForTimeout(150);
let drafts = await readDrafts();
check('输入登录密码后不会写入草稿', !leaked(drafts, ['DraftSecret9!']), '草稿=' + (drafts.login || '(空)'));
check('非敏感登录账号仍会保存', (drafts.login || '').includes('draft-user'));
await page.reload({ waitUntil: 'domcontentloaded' });
check('刷新后恢复账号', (await loginUsername.inputValue()) === 'draft-user');
check('刷新后密码仍为空（不恢复密码）', (await loginPassword.inputValue()) === '');

// 模拟旧版本留下的含敏感字段草稿：进入页面应自动清理。
await page.evaluate(() => {
  sessionStorage.setItem('login_form_draft', JSON.stringify({ username: 'legacy-user', password: 'LegacyPass1!', confirmPassword: 'LegacyPass1!' }));
  sessionStorage.setItem('register_form_draft', JSON.stringify({ username: 'legacy-reg', nickname: '旧昵称', password: 'OldRegPass1!', confirmPassword: 'OldRegPass1!', inviteCode: 'OLDINV88' }));
});
await page.reload({ waitUntil: 'domcontentloaded' });
await page.locator('form.login-form').waitFor({ state: 'visible' });
await page.waitForTimeout(100);
drafts = await readDrafts();
check('进入登录页会剥离旧登录草稿中的密码', !leaked(drafts, ['LegacyPass1!']), '草稿=' + (drafts.login || '(空)'));
check('同时剥离旧注册草稿中的密码和确认密码', !leaked(drafts, ['OldRegPass1!']), '草稿=' + (drafts.register || '(空)'));
check('旧草稿中的账号/昵称/邀请码仍被保留', (drafts.login || '').includes('legacy-user') && (drafts.register || '').includes('legacy-reg') && (drafts.register || '').includes('OLDINV88'));
check('清理后密码输入框为空', (await loginPassword.inputValue()) === '');

await page.locator('.form-switch a').click();
const regUsername = page.locator('form.login-form input[name="username"]');
const regNickname = page.locator('form.login-form input[name="nickname"]');
const regPassword = page.locator('form.login-form input[name="new-password"]');
const regConfirm = page.locator('form.login-form input[name="confirm-password"]');
const regInvite = page.locator('form.login-form input[name="inviteCode"]');
await regUsername.waitFor({ state: 'visible' });
check('注册账号/密码/确认密码使用合适的 autocomplete',
  (await regUsername.getAttribute('autocomplete')) === 'username'
  && (await regPassword.getAttribute('autocomplete')) === 'new-password'
  && (await regConfirm.getAttribute('autocomplete')) === 'new-password');
check('切换注册后恢复旧草稿里的安全字段', (await regUsername.inputValue()) === 'legacy-reg' && (await regNickname.inputValue()) === '旧昵称' && (await regInvite.inputValue()) === 'OLDINV88');
check('切换注册后密码/确认密码为空', (await regPassword.inputValue()) === '' && (await regConfirm.inputValue()) === '');

await regUsername.fill('new-user');
await regNickname.fill('新昵称');
await regPassword.fill('NewRegSecret8!');
await regConfirm.fill('NewRegSecret8!');
await page.waitForTimeout(150);
drafts = await readDrafts();
check('输入注册密码后草稿仍不包含密码字段', !leaked(drafts, ['NewRegSecret8!']), '草稿=' + (drafts.register || '(空)'));
check('注册账号/昵称/邀请码照常保存', (drafts.register || '').includes('new-user') && (drafts.register || '').includes('新昵称') && (drafts.register || '').includes('OLDINV88'));
await page.reload({ waitUntil: 'domcontentloaded' });
check('刷新后停留在注册并恢复非敏感字段',
  (await page.locator('form.login-form input[name="username"]').inputValue()) === 'new-user'
  && (await page.locator('form.login-form input[name="nickname"]').inputValue()) === '新昵称'
  && (await page.locator('form.login-form input[name="inviteCode"]').inputValue()) === 'OLDINV88');
check('刷新后注册密码和确认密码均为空',
  (await page.locator('form.login-form input[name="new-password"]').inputValue()) === ''
  && (await page.locator('form.login-form input[name="confirm-password"]').inputValue()) === '');
check('全流程无 pageerror / console.error', errors.length === 0, errors.slice(0, 3).join(' | '));

await browser.close();
const failed = results.filter((r) => !r.ok);
console.log('');
console.log('通过 ' + (results.length - failed.length) + '/' + results.length);
if (failed.length) process.exit(1);
