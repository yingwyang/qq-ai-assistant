/**
 * 同一登录用户 + 同一群 + 两个接收账号的真实浏览器作用域验收。
 *
 * 全部业务接口都在浏览器侧 mock，仅使用真实页面与真实登录 Cookie，不写数据库、不调用模型：
 * 1) 切换接收账号后消息列表与今日速览立即清空，慢响应不得覆盖新账号；
 * 2) 旧账号迟到的会话详情不得改写新账号当前会话与 localStorage；
 * 3) 旧账号迟到的 AstrBot 回复不得写入新账号消息区或当前会话；
 * 4) 旧账号迟到的新建会话响应不得污染新账号会话列表/当前会话；
 * 5) 请求参数必须携带当前接收账号 selfQq。
 *
 * 用法: node scripts/e2e-account-scope.mjs <USER_JWT> [baseUrl]
 */
import { chromium } from 'playwright-core';

const TOKEN = process.argv[2] || process.env.QQAI_USER_TOKEN;
const BASE = (process.argv[3] || 'http://127.0.0.1:5173').replace(/\/$/, '');
if (!TOKEN) {
  console.error('用法: node scripts/e2e-account-scope.mjs <USER_JWT> [baseUrl]');
  process.exit(2);
}

function tokenUid(token) {
  try {
    const payload = token.split('.')[1];
    const json = Buffer.from(payload.replace(/-/g, '+').replace(/_/g, '/'), 'base64').toString('utf8');
    const uid = Number(JSON.parse(json).uid);
    if (Number.isFinite(uid) && uid > 0) return uid;
  } catch { /* fall through */ }
  return 9001;
}

const UID = tokenUid(TOKEN);
const GROUP_ID = '5001';
const ACCOUNT_A = '111001';
const ACCOUNT_B = '222002';
const KEY_A = `astrbot_current_conversation_${UID}_${GROUP_ID}_${ACCOUNT_A}`;
const KEY_B = `astrbot_current_conversation_${UID}_${GROUP_ID}_${ACCOUNT_B}`;
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const results = [];
const check = (name, ok, detail = '') => {
  results.push({ name, ok, detail });
  console.log((ok ? '✅' : '❌') + ' ' + name + (detail ? ' — ' + detail : ''));
};

const delays = {
  messages: { [ACCOUNT_A]: 0, [ACCOUNT_B]: 0 },
  digestLatest: { [ACCOUNT_A]: 0, [ACCOUNT_B]: 0 },
  conversations: { [ACCOUNT_A]: 0, [ACCOUNT_B]: 0 },
  conversationDetail: { [ACCOUNT_A]: 0, [ACCOUNT_B]: 0 },
  send: 0,
  create: 0,
};
const counters = {
  messages: { [ACCOUNT_A]: 0, [ACCOUNT_B]: 0 },
  digestLatest: { [ACCOUNT_A]: 0, [ACCOUNT_B]: 0 },
  conversations: { [ACCOUNT_A]: 0, [ACCOUNT_B]: 0 },
  conversationDetail: { [ACCOUNT_A]: 0, [ACCOUNT_B]: 0 },
  send: 0,
  create: 0,
};
const requests = {
  messages: [],
  digestLatest: [],
  conversations: [],
  conversationDetail: [],
  send: [],
  create: [],
};

async function waitUntil(predicate, timeoutMs = 5000, label = 'condition') {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await predicate()) return;
    await sleep(25);
  }
  throw new Error(`等待超时：${label}`);
}

const standard = (data) => ({ code: 200, message: 'ok', data });
const json = async (route, status, body, waitMs = 0) => {
  if (waitMs > 0) await sleep(waitMs);
  return route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
};

const browser = await chromium.launch({
  executablePath: process.env.CHROME_PATH || 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
  headless: true,
  args: ['--no-sandbox'],
});
const ctx = await browser.newContext({ viewport: { width: 1680, height: 1050 } });
await ctx.addCookies([{
  name: 'qqai_token',
  value: TOKEN,
  domain: '127.0.0.1',
  path: '/',
  httpOnly: true,
  sameSite: 'Lax',
}]);
await ctx.addInitScript(({ uid }) => {
  localStorage.setItem('isLoggedIn', 'true');
  localStorage.setItem('user_role', 'USER');
  localStorage.setItem('user_info', JSON.stringify({
    id: uid,
    username: 'scope-e2e',
    nickname: '作用域验收用户',
    role: 'USER',
  }));
  localStorage.setItem('sidebar_recent_expanded', 'true');
  localStorage.setItem('sidebar_qq_expanded', JSON.stringify(['111001', '222002']));
}, { uid: UID });

const groupFor = (account) => ({
  groupId: GROUP_ID,
  ownerQq: account,
  groupName: account === ACCOUNT_A ? '同群双号测试-甲' : '同群双号测试-乙',
  official: false,
  pinned: false,
  unreadCount: 0,
  lastMessageTime: account === ACCOUNT_A ? '2026-12-21T10:00:00' : '2026-12-21T10:01:00',
  groupType: 'OTHER',
});

const histories = {
  [ACCOUNT_A]: {
    conversationId: 'conv-111',
    title: '甲号专属会话',
    message: '甲号会话历史秘密',
    secret: '甲号群消息秘密',
    digest: '甲号今日速览秘密',
  },
  [ACCOUNT_B]: {
    conversationId: 'conv-222',
    title: '乙号专属会话',
    message: '乙号会话历史秘密',
    secret: '乙号群消息秘密',
    digest: '乙号今日速览秘密',
  },
};

await ctx.route('**/api/**', async (route) => {
  const req = route.request();
  const url = new URL(req.url());
  const path = url.pathname;
  const method = req.method();
  const selfQq = url.searchParams.get('selfQq') || '';

  if (path === '/api/auth/me') {
    return json(route, 200, standard({
      id: UID,
      username: 'scope-e2e',
      nickname: '作用域验收用户',
      role: 'USER',
    }));
  }

  if (path === '/api/user/qq-bindings' && method === 'GET') {
    return json(route, 200, standard([
      { id: 1, qqNumber: ACCOUNT_A, nickname: '甲号', active: true, isDefault: true },
      { id: 2, qqNumber: ACCOUNT_B, nickname: '乙号', active: true, isDefault: false },
    ]));
  }

  if (path === '/api/messages/recent-groups') {
    return json(route, 200, standard([groupFor(ACCOUNT_A), groupFor(ACCOUNT_B)]));
  }

  if (path === '/api/credits/balance') {
    return json(route, 200, standard({ balance: 100, tier: 'FREE' }));
  }

  if (path === '/api/user/settings') {
    return json(route, 200, standard({
      botName: '测试助手',
      llmModel: 'test/model',
      llmModels: [],
      providers: [],
    }));
  }

  if (path === '/api/astrbot/models') {
    return json(route, 200, {
      status: 'ok',
      models: [{
        id: 'test/model',
        name: '测试模型',
        enabled: true,
        provider: 'test',
        modalities: ['text'],
      }],
      count: 1,
      source: 'scope-e2e',
    });
  }

  if (path === '/api/astrbot/status') {
    return json(route, 200, { status: 'online', persona: { personaName: '测试人格' } });
  }

  if (path === `/api/messages/group/${GROUP_ID}/paged`) {
    const account = selfQq === ACCOUNT_A ? ACCOUNT_A : ACCOUNT_B;
    counters.messages[account] += 1;
    requests.messages.push(selfQq);
    const wait = delays.messages[account];
    if (wait > 0) await sleep(wait);
    const item = histories[account];
    return json(route, 200, standard({
      messages: [{
        id: account === ACCOUNT_A ? 101 : 202,
        messageId: account === ACCOUNT_A ? 'msg-101' : 'msg-202',
        groupId: GROUP_ID,
        groupName: groupFor(account).groupName,
        sendTime: '2026-12-21 10:00:00',
        serverRecvMs: account === ACCOUNT_A ? 1797820000101 : 1797820000202,
        userNickname: account === ACCOUNT_A ? '甲号成员' : '乙号成员',
        userQq: '999000',
        selfQq: account,
        messageType: 'TEXT',
        content: item.secret,
      }],
      hasMore: false,
      total: 1,
    }));
  }

  if (path === `/api/messages/group/${GROUP_ID}/members`) {
    return json(route, 200, standard([]));
  }

  if (path === `/api/messages/read/${GROUP_ID}`) {
    return json(route, 200, standard(method === 'GET' ? { lastSeenMessageId: null, lastSeenRecvMs: null } : {}));
  }

  if (path === `/api/messages/seen/${GROUP_ID}` || path === `/api/messages/unread/${GROUP_ID}`) {
    return json(route, 200, standard(path.includes('/unread/') ? { count: 0 } : {}));
  }

  if (path === `/api/groups/${GROUP_ID}/digest/latest`) {
    const account = selfQq === ACCOUNT_A ? ACCOUNT_A : ACCOUNT_B;
    counters.digestLatest[account] += 1;
    requests.digestLatest.push(selfQq);
    const wait = delays.digestLatest[account];
    if (wait > 0) await sleep(wait);
    return json(route, 200, standard({
      digestDate: '2026-12-21',
      summary: histories[account].digest,
      tags: [],
      sentiment: 'neutral',
      messageCount: 1,
      selfQq: account,
    }));
  }

  if (path === `/api/groups/${GROUP_ID}/digests`) {
    const account = selfQq === ACCOUNT_A ? ACCOUNT_A : ACCOUNT_B;
    return json(route, 200, standard([{
      digestDate: '2026-12-21',
      summary: histories[account].digest,
      tags: [],
      sentiment: 'neutral',
      messageCount: 1,
      selfQq: account,
    }]));
  }

  if (path === '/api/astrbot/conversations' && method === 'GET') {
    const groupId = url.searchParams.get('groupId') || '';
    requests.conversations.push({ groupId, selfQq });
    const account = selfQq === ACCOUNT_A ? ACCOUNT_A : (selfQq === ACCOUNT_B ? ACCOUNT_B : '');
    if (account) {
      counters.conversations[account] += 1;
      const wait = delays.conversations[account];
      if (wait > 0) await sleep(wait);
    }
    const data = account ? [{
      conversationId: histories[account].conversationId,
      title: histories[account].title,
      messageCount: 1,
      timeUpdated: '2026-12-21T10:05:00',
      groupId: GROUP_ID,
    }] : [];
    return json(route, 200, standard(data));
  }

  if (path === '/api/astrbot/conversations' && method === 'POST') {
    const body = req.postDataJSON() || {};
    const account = body.selfQq === ACCOUNT_A ? ACCOUNT_A : ACCOUNT_B;
    counters.create += 1;
    requests.create.push(body);
    const wait = delays.create;
    if (wait > 0) await sleep(wait);
    return json(route, 200, {
      status: 'ok',
      data: {
        conversationId: `conv-created-${account}`,
        title: body.title || '新对话',
        messageCount: 0,
        groupId: body.groupId,
      },
    });
  }

  if (path === `/api/astrbot/conversations/${histories[ACCOUNT_A].conversationId}`) {
    counters.conversationDetail[ACCOUNT_A] += 1;
    requests.conversationDetail.push({ conversationId: 'conv-111', selfQq });
    const wait = delays.conversationDetail[ACCOUNT_A];
    if (wait > 0) await sleep(wait);
    return json(route, 200, {
      status: 'ok',
      data: { title: histories[ACCOUNT_A].title },
    });
  }

  if (path === `/api/astrbot/conversations/${histories[ACCOUNT_A].conversationId}/messages`) {
    return json(route, 200, {
      status: 'ok',
      data: [{ role: 'USER', content: histories[ACCOUNT_A].message, timeCreated: '2026-12-21T10:00:00' }],
    });
  }

  if (path === `/api/astrbot/conversations/${histories[ACCOUNT_B].conversationId}`) {
    counters.conversationDetail[ACCOUNT_B] += 1;
    requests.conversationDetail.push({ conversationId: 'conv-222', selfQq });
    const wait = delays.conversationDetail[ACCOUNT_B];
    if (wait > 0) await sleep(wait);
    return json(route, 200, {
      status: 'ok',
      data: { title: histories[ACCOUNT_B].title },
    });
  }

  if (path === `/api/astrbot/conversations/${histories[ACCOUNT_B].conversationId}/messages`) {
    return json(route, 200, {
      status: 'ok',
      data: [{ role: 'USER', content: histories[ACCOUNT_B].message, timeCreated: '2026-12-21T10:01:00' }],
    });
  }

  if (path === '/api/astrbot/send' && method === 'POST') {
    const body = req.postDataJSON() || {};
    const account = body.selfQq === ACCOUNT_A ? ACCOUNT_A : ACCOUNT_B;
    counters.send += 1;
    requests.send.push(body);
    const wait = delays.send;
    if (wait > 0) await sleep(wait);
    return json(route, 200, {
      status: 'ok',
      data: account === ACCOUNT_A ? '甲号迟到回复' : '乙号迟到回复',
      conversationId: `conv-sent-${account}`,
      cost: 0,
      balance: 100,
    });
  }

  return route.continue();
});

const page = await ctx.newPage();
const pageErrors = [];
page.on('pageerror', (error) => pageErrors.push(error.message));

const groupA = page.locator('.sidebar .group-item').filter({ hasText: '同群双号测试-甲' }).first();
const groupB = page.locator('.sidebar .group-item').filter({ hasText: '同群双号测试-乙' }).first();
const center = page.locator('.center-panel');
const right = page.locator('.right-panel');

const waitCenterMessage = (text) =>
  center.locator('.message-content').filter({ hasText: text }).first().waitFor({ state: 'visible', timeout: 12000 });
const waitCenterDigest = (text) =>
  center.locator('.group-digest').filter({ hasText: text }).first().waitFor({ state: 'visible', timeout: 12000 });
const waitRightMessage = (text) =>
  right.locator('.chat-messages').getByText(text, { exact: true }).first().waitFor({ state: 'visible', timeout: 12000 });
const scopedValue = (key) => page.evaluate((storageKey) => localStorage.getItem(storageKey), key);

await page.goto(BASE + '/', { waitUntil: 'domcontentloaded' });
await groupA.waitFor({ state: 'visible', timeout: 15000 });
await groupB.waitFor({ state: 'visible', timeout: 15000 });

await groupA.click();
await waitCenterMessage(histories[ACCOUNT_A].secret);
await waitCenterDigest(histories[ACCOUNT_A].digest);
check('首次进入甲号时消息与日报均按 selfQq=111 加载',
  requests.messages.includes(ACCOUNT_A) && requests.digestLatest.includes(ACCOUNT_A));

await right.locator('button[title="对话历史"]').click();
const convA = right.locator('.conversation-panel .conversation-item').filter({ hasText: histories[ACCOUNT_A].title });
await convA.waitFor({ state: 'visible', timeout: 8000 });
await convA.locator('.conv-content').click();
await waitRightMessage(histories[ACCOUNT_A].message);
check('甲号历史会话与 localStorage 使用甲号作用域',
  (await right.locator('.header-subtitle-text').innerText()).includes(histories[ACCOUNT_A].title)
  && (await scopedValue(KEY_A)) === histories[ACCOUNT_A].conversationId
  && (await scopedValue(KEY_B)) === null);

// ---- 竞态 1：甲号会话详情晚到，不得污染已切换到的乙号 ----
const detailBefore = counters.conversationDetail[ACCOUNT_A];
delays.conversationDetail[ACCOUNT_A] = 900;
await right.locator('button[title="对话历史"]').click();
const convASlow = right.locator('.conversation-panel .conversation-item').filter({ hasText: histories[ACCOUNT_A].title });
await convASlow.waitFor({ state: 'visible', timeout: 8000 });
await convASlow.locator('.conv-content').click();
await waitUntil(() => counters.conversationDetail[ACCOUNT_A] > detailBefore, 3000, '甲号会话详情请求启动');
await groupB.click();
await waitCenterMessage(histories[ACCOUNT_B].secret);
await waitCenterDigest(histories[ACCOUNT_B].digest);
await sleep(1050);
const rightTextAfterDetailRace = await right.locator('.chat-messages').innerText();
const subtitleAfterDetailRace = await right.locator('.header-subtitle-text').innerText();
check('迟到的甲号会话详情未写入乙号消息区/标题/localStorage',
  !rightTextAfterDetailRace.includes(histories[ACCOUNT_A].message)
  && !subtitleAfterDetailRace.includes(histories[ACCOUNT_A].title)
  && (await scopedValue(KEY_B)) !== histories[ACCOUNT_A].conversationId,
  `subtitle=${subtitleAfterDetailRace}`);
delays.conversationDetail[ACCOUNT_A] = 0;

// ---- 乙号独立加载与 localStorage ----
await right.locator('button[title="对话历史"]').click();
const convB = right.locator('.conversation-panel .conversation-item').filter({ hasText: histories[ACCOUNT_B].title });
await convB.waitFor({ state: 'visible', timeout: 8000 });
check('乙号会话列表不含甲号会话',
  (await right.locator('.conversation-panel .conversation-item').filter({ hasText: histories[ACCOUNT_A].title }).count()) === 0);
await convB.locator('.conv-content').click();
await waitRightMessage(histories[ACCOUNT_B].message);
check('乙号历史会话与 localStorage 使用乙号作用域',
  (await right.locator('.header-subtitle-text').innerText()).includes(histories[ACCOUNT_B].title)
  && (await scopedValue(KEY_B)) === histories[ACCOUNT_B].conversationId
  && (await scopedValue(KEY_A)) === histories[ACCOUNT_A].conversationId);

// ---- 竞态 2：甲号慢日报响应晚到 + 切号瞬间不得继续显示乙号消息/日报 ----
const digestBefore = counters.digestLatest[ACCOUNT_A];
delays.digestLatest[ACCOUNT_A] = 900;
await groupA.click();
await sleep(120);
const centerTextDuringSwitch = await center.innerText();
check('切到甲号的加载间隙不再显示乙号消息或日报',
  !centerTextDuringSwitch.includes(histories[ACCOUNT_B].secret)
  && !centerTextDuringSwitch.includes(histories[ACCOUNT_B].digest));
await waitCenterMessage(histories[ACCOUNT_A].secret);
await waitUntil(() => counters.digestLatest[ACCOUNT_A] > digestBefore, 3000, '甲号慢日报请求启动');
await groupB.click();
await waitCenterMessage(histories[ACCOUNT_B].secret);
await waitCenterDigest(histories[ACCOUNT_B].digest);
await sleep(1050);
const centerTextAfterDigestRace = await center.innerText();
check('迟到的甲号日报未覆盖乙号消息区与日报',
  centerTextAfterDigestRace.includes(histories[ACCOUNT_B].secret)
  && centerTextAfterDigestRace.includes(histories[ACCOUNT_B].digest)
  && !centerTextAfterDigestRace.includes(histories[ACCOUNT_A].secret)
  && !centerTextAfterDigestRace.includes(histories[ACCOUNT_A].digest));
delays.digestLatest[ACCOUNT_A] = 0;

// ---- 竞态 3：甲号慢消息响应晚到，不得覆盖乙号消息列表与日报 ----
const msgBefore = counters.messages[ACCOUNT_A];
delays.messages[ACCOUNT_A] = 900;
await groupA.click();
await waitUntil(() => counters.messages[ACCOUNT_A] > msgBefore, 3000, '甲号慢消息请求启动');
await groupB.click();
await waitCenterMessage(histories[ACCOUNT_B].secret);
await waitCenterDigest(histories[ACCOUNT_B].digest);
await sleep(1050);
const centerTextAfterMessageRace = await center.innerText();
check('迟到的甲号消息响应未覆盖乙号消息列表与日报',
  centerTextAfterMessageRace.includes(histories[ACCOUNT_B].secret)
  && centerTextAfterMessageRace.includes(histories[ACCOUNT_B].digest)
  && !centerTextAfterMessageRace.includes(histories[ACCOUNT_A].secret)
  && !centerTextAfterMessageRace.includes(histories[ACCOUNT_A].digest));
delays.messages[ACCOUNT_A] = 0;

// ---- 竞态 4：甲号慢 AstrBot 回复晚到，不得写入乙号 ----
await groupA.click();
await waitCenterMessage(histories[ACCOUNT_A].secret);
await waitRightMessage(histories[ACCOUNT_A].message);
const sendBefore = counters.send;
delays.send = 900;
const input = right.locator('.chat-input-area input[type="text"]');
await waitUntil(() => input.isEnabled(), 5000, '甲号输入框可用');
await input.fill('甲号会迟到的问题');
await right.locator('.chat-input-area .send-btn').click();
await waitUntil(() => counters.send > sendBefore, 3000, '甲号发送请求启动');
await groupB.click();
await waitCenterMessage(histories[ACCOUNT_B].secret);
await sleep(1050);
const rightTextAfterSendRace = await right.locator('.chat-messages').innerText();
check('迟到的甲号 AstrBot 回复未污染乙号消息区/当前会话',
  !rightTextAfterSendRace.includes('甲号迟到回复')
  && (await scopedValue(KEY_B)) !== 'conv-sent-111',
  `keyB=${await scopedValue(KEY_B)}`);
check('乙号未因旧发送的 finally 卡在发送中状态',
  !(await right.locator('.chat-input-area .send-btn').innerText()).includes('发送中')
  && !(await right.locator('.chat-input-area input[type="text"]').isDisabled()));
check('甲号发送请求携带 selfQq=111', requests.send.some((body) => body.selfQq === ACCOUNT_A));
delays.send = 0;

// ---- 竞态 5：甲号慢“新建会话”响应晚到，不得污染乙号列表/当前会话 ----
await groupA.click();
await waitCenterMessage(histories[ACCOUNT_A].secret);
await waitRightMessage(histories[ACCOUNT_A].message);
const createBefore = counters.create;
delays.create = 850;
await right.locator('button[title="新对话"]').click();
await waitUntil(() => counters.create > createBefore, 3000, '甲号新建会话请求启动');
await groupB.click();
await waitCenterMessage(histories[ACCOUNT_B].secret);
await sleep(1000);
await right.locator('button[title="对话历史"]').click();
await right.locator('.conversation-panel .conversation-item').filter({ hasText: histories[ACCOUNT_B].title })
  .waitFor({ state: 'visible', timeout: 8000 });
const panelTextAfterCreateRace = await right.locator('.conversation-panel').innerText();
const panelItemsAfterCreateRace = await right.locator('.conversation-panel .conversation-item').count();
check('迟到的甲号新建会话未污染乙号会话列表/当前会话',
  panelItemsAfterCreateRace === 1
  && !panelTextAfterCreateRace.includes('新对话')
  && (await scopedValue(KEY_B)) !== 'conv-created-111',
  `items=${panelItemsAfterCreateRace} keyB=${await scopedValue(KEY_B)}`);
check('新建会话请求携带甲号 selfQq', requests.create.some((body) => body.selfQq === ACCOUNT_A));
delays.create = 0;

const groupedConversationRequests = requests.conversations.filter((r) => r.groupId);
check('关键请求均携带接收账号 selfQq',
  requests.messages.every(Boolean)
  && requests.digestLatest.every(Boolean)
  && groupedConversationRequests.length > 0
  && groupedConversationRequests.every((r) => r.groupId === GROUP_ID && r.selfQq));
check('全流程无未捕获页面异常', pageErrors.length === 0, pageErrors.slice(0, 2).join(' | '));

await browser.close();
const failed = results.filter((r) => !r.ok);
console.log('');
console.log('通过 ' + (results.length - failed.length) + '/' + results.length);
if (failed.length) process.exit(1);
