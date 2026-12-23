// Isolated browser smoke test. All /api traffic terminates in local fixtures.
import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';
import { createServer } from 'vite';
import vue from '@vitejs/plugin-vue';
import { officialTranscript } from '../src/utils/officialTranscript.js';

const message = { groupId: 'g', selfQq: 'official', userNickname: '同学', content: '例子 @all [CQ:at,qq=1] https://example.org/file' };
const text = officialTranscript([{ ...message, timestamp: 200, messageType: 'IMAGE' }, { ...message, timestamp: 100 }], 'g');
assert(!/https:|@all|CQ:/.test(text));
assert(text.indexOf('例子') < text.indexOf('[图片]'));
assert.throws(() => officialTranscript([message], 'other'));
assert.throws(() => officialTranscript([{ ...message, recalled: true }], 'g'));
assert.throws(() => officialTranscript([{ ...message, content: '字'.repeat(2001) }], 'g'));
assert.throws(() => officialTranscript(Array(21).fill(message), 'g'));

const root = fileURLToPath(new URL('..', import.meta.url));
const server = await createServer({
  root, configFile: false, envFile: false, plugins: [vue(), {
    name: 'inbox-smoke',
    resolveId(id) { if (id === '/test.js') return id; },
    load(id) {
      if (id === '/test.js') return `
        import {createApp,h,ref,effectScope} from 'vue';
        import {useChatComposer} from '/src/composables/useChatComposer.js';
        import {messageApi} from '/src/services/api.js';
        import {checkChatScope} from '/scripts/verify-chat-scope.js';
        window.checkChatScope = checkChatScope;
        import {useChatSelection} from '/src/composables/useChatSelection.js';
        const scope = effectScope();
        scope.run(() => {
          const groupId = ref('g');
          const composer = useChatComposer({groupId, currentGroupName: ref('群'), scrollToBottom() {}});
          const selection = useChatSelection({
            props: {group: {official: true}}, groupId, capabilities: composer.capabilities,
            messages: ref([{groupId: 'g', id: 1, content: '第一条'}, {groupId: 'g', id: 2, content: '第二条'}]),
            prepareShare: composer.prepareShare
          });
          selection.toggleSelectionMode();
          selection.isMultiSelect.value = true;
          selection.toggleMessageSelection(1);
          selection.toggleMessageSelection(2);
          composer.composerText.value = '未发送';
          selection.shareSelected();
          if (composer.composerText.value !== '未发送') throw Error('草稿被覆盖');
          composer.composerText.value = '';
          selection.shareSelected();
          const result = composer.composerText.value;
          if (!result.includes('第一条') || !result.includes('第二条') || selection.isSelectionMode.value) throw Error('合并分享失败');
          groupId.value = 'other';
          if (composer.composerText.value) throw Error('草稿跨群');
          groupId.value = 'g';
          if (composer.composerText.value !== result) throw Error('返回原群丢失草稿');
        });
        scope.stop();
        window.checkComposer = async () => {
          const scope = effectScope();
          const groupId = ref('a'), selfQq = ref('1');
          const c = scope.run(() => useChatComposer({groupId, selfQq, official:ref(true), currentGroupName:ref('群'),scrollToBottom(){}}));
          const original = {...messageApi};
          const originalFetch = window.fetch;
          let finish, sent = 0;
          try {
            messageApi.sendGroupText = () => new Promise(resolve => { finish = resolve; sent++; });
            messageApi.sendOfficialTts = messageApi.sendGroupMedia = () => {sent++;};
            c.composerText.value = '发送中';
            const pending = c.sendComposerText();
            await c.sendOfficialTts();
            groupId.value = 'b';
            c.composerText.value = '其他群的草稿';
            finish({sent:true, textRecall:{id:'old',validForSeconds:60}});
            await pending;
            if (c.composerText.value !== '其他群的草稿' || c.recentText.value) throw Error('回执跨群');
            groupId.value = 'a';
            if (c.composerText.value) throw Error('已发送的消息被恢复为草稿');
            c.composerText.value = '第一句';
            const second = c.sendComposerText();
            c.composerText.value = '第二句';
            finish({sent:true});
            await second;
            if (c.composerText.value !== '第二句') throw Error('输入被慢回执覆盖');
            messageApi.getGroupMembers = () => new Promise(resolve => {finish=resolve;});
            const members = c.toggleAtPicker();
            selfQq.value = '2';
            finish([{qq:'old'}]);
            await members;
            if (c.composerText.value || c.filteredMembers.value.length) throw Error('草稿或成员跨账号');
            c.capabilities.value = {fileSend:true};
            window.fetch = () => new Promise(resolve => {finish=resolve;});
            const drop = c.onDropAttach({dataTransfer:{files:[],getData:t=>t==='text/plain'?'/image':''}});
            selfQq.value = '1';
            finish(new Response(new Blob(['image'],{type:'image/png'})));
            await drop;
            if (sent !== 2 || c.sendBusy.value || c.composerText.value !== '第二句') throw Error('拖入附件串群或重复发送');
          } finally {
            scope.stop();
            window.fetch = originalFetch;
            Object.assign(messageApi, original);
          }
        };
        import Panel from '/src/components/UserOfficialBotPanel.vue';
        import Admin from '/src/views/admin/AdminImChannel.vue';
        import Dialog from '/src/components/ConfirmDialog.vue';
        import '/src/style.css';
        import '/src/styles/tokens.css';
        import '/src/styles/base.css';
        import '/src/styles/claude.css';
        import Chat from '/src/components/AstrBotChat.vue';
        import {createRouter,createMemoryHistory} from 'vue-router';
        import {extractImageUrl} from '/src/utils/messageParser.js';
        if (extractImageUrl({messageType:'IMAGE',content:'配图\\nhttps://example.org/image'}) !== 'https://example.org/image') throw Error('图片地址不正确');
        const account = ref('2');
        window.switchUser = id => {account.value=id;};
        const app = createApp({render:()=> location.search === '?evidence' ? h(Chat,{userId:account.value,groupId:'g',selfQq:'B'}) :
          location.search === '?models' ? h(Chat,{userId:account.value}) :
          [h(location.search === '?admin' ? Admin : Panel),h(Dialog)]});
        window.notices = [];
        app.provide('adminShowMsg', (text,level)=>window.notices.push({text,level}));
        app.use(createRouter({history:createMemoryHistory(),routes:[]}));
        app.mount('#app');
      `;
    },
  }], logLevel: 'error',
  server: { host: '127.0.0.1', port: 0, hmr: false, open: false },
});
const edge = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
let browser;
try {
  await server.listen();
  const origin = server.resolvedUrls.local[0];
  browser = await chromium.launch({ executablePath: process.env.CHROME_PATH || (existsSync(edge) ? edge : undefined) });
  const page = await browser.newPage();
  await page.clock.install();
  page.setDefaultTimeout(8000);
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  const calls = [];
  const savedModels = [];
  let evidenceReads = 0;
  let imageWithEvidence = false;
  let rejectSave = false;
  let rejectSync = false;
  let syncCount = 0;
  let rejectSettings = false;
  let rejectList = false;
  let pageMoved = false;
  let failSend = false;
  let adminForm;
  let adminProvider = 'official';
  let syncPayload;
  let providers = [
    {name:'siliconflow',baseUrl:'https://api.siliconflow.cn/v1',apiKey:''},
    {name:'deepseek',baseUrl:'https://api.deepseek.com/v1',apiKey:''},
    {name:'opencodego',baseUrl:'https://opencode.ai/inference/go/v1',apiKey:''},
  ];
  const now = Date.now();
  const contacts = [1, 2].map(id => ({ id, peer: 'contact-' + id, lastActivity: now, autoReply: false }));
  let items = [{ id: 1, text: '收到的消息', createdMs: now, outbound: false, attachments: [] }];
  const base = '/api/user/official-bot/direct';
  await page.route('**/*', async route => {
    const req = route.request();
    const { pathname, searchParams } = new URL(req.url());
    if (!req.url().startsWith(origin)) return route.abort();
    if (pathname === '/') return route.fulfill({ contentType: 'text/html', body: '<div id="app"></div><script type="module" src="/test.js"></script>' });
    if (!pathname.startsWith('/api/')) return route.continue();
    if (pathname === '/api/admin/im/config') {
      if (req.method() === 'PUT') {
        adminForm = req.postDataJSON();
        adminProvider = adminForm.provider;
      }
      return route.fulfill({ json:{code:200,data:{
        currentProvider:'official', provider:adminProvider, currentProviderLabel:'QQ 官方机器人',
        restartRequired:adminProvider!=='official', providers:['napcat','snowluma','official'].map(key=>({key,label:key,available:true})),
        onebot:{apiUrl:'http://localhost:3000',tokenMasked:'****',webhookTokenMasked:'****'},
      }}});
    }
    if (pathname === '/api/admin/im/official-bots') return route.fulfill({json:{code:200,data:{
      bots:[{userId:1,botName:'演示机器人',appId:'app1',active:true,addQrUrl:'https://example.org/'+'a'.repeat(130)}],online:true
    }}});
    if (pathname === '/api/admin/im/test') return route.fulfill({json:{code:200,data:{
      provider:'official', online:false, message:'当前网关未连接'
    }}});
    if (page.url().endsWith('?models') || page.url().endsWith('?evidence')) {
      const ok = result => route.fulfill({ json: {status:'ok', ...result} });
      if (pathname === '/api/astrbot/send') {
        const body = req.postDataJSON();
        if (!body.useKb || body.groupId !== 'g' || body.selfQq !== 'B') errors.push('群历史请求未绑定接收账号');
        return ok({ data:'周五截止 [1]', citations:[{messageId:42,sender:'甲',content:'截断片段'}] });
      }
      if (pathname === '/api/kb/evidence') {
        if (searchParams.get('groupId') !== 'g' || searchParams.get('selfQq') !== 'B'
            || searchParams.get('messageId') !== '42') errors.push('原文请求作用域错误');
        if (++evidenceReads > 1) return route.fulfill({status:404,json:{code:404,message:'已撤回'}});
        return route.fulfill({json:{code:200,data:{messageId:42,sender:'甲',sendTime:'2026-12-22 09:00',content:'周五截止，提交 <b>报名表</b>'}}});
      }
      if (pathname === '/api/astrbot/send-with-image') {
        const body = req.postDataBuffer().toString();
        imageWithEvidence = /name="useKb"\s+true/.test(body) && /name="selfQq"\s+B/.test(body);
        return ok({data:'没有可引用的群记录，本次未调用模型，未扣积分。', cost:0, kbStatus:'empty', citations:[]});
      }
      if (pathname === '/api/astrbot/conversations') {
        if (req.method() !== 'GET') return ok({status:'error',message:'模拟创建失败'});
        return ok({data:['first','second'].map(conversationId => ({conversationId, title:conversationId, timeUpdated:now}))});
      }
      if (pathname === '/api/astrbot/conversations/first/messages') {
        return ok({data:[{role:'USER',content:'应保留的旧会话内容',timeCreated:now}]});
      }
      if (pathname === '/api/astrbot/conversations/second/messages') return ok({status:'error',message:'读取失败'});
      if (pathname.startsWith('/api/astrbot/conversations/')) return ok({data:{conversationId:pathname.split('/').at(-1)}});
      if (pathname === '/api/user/settings') {
        if (rejectSettings) return ok({status:'error',message:'读取设置失败'});
        if (searchParams.get('userId') === '3') return ok({data:{providers:[], llmModel:''}});
        if (req.method() !== 'GET') {
          const form = req.postDataJSON();
          if (form.llmModel) errors.push('保存设置覆盖默认模型');
          providers = form.providers.map(p => ({...p,apiKey:p.apiKey ? '****' : ''}));
        }
        return ok({data:{llmModel:'other/limited', providers}});
      }
      if (pathname === '/api/astrbot/models') return ok({models:[
        {id:'other/limited',enabled:true,provider:'other'},
        {id:'deepseek/deepseek-flash',enabled:true,provider:'deepseek'},
        {id:'opencodego/' + 'long-model-name-'.repeat(6),enabled:true,provider:'opencodego'}
      ]});
      if (pathname === '/api/user/providers/inject') {
        syncCount++;
        syncPayload = req.postDataJSON();
        if (rejectSync) return ok({status:'error',message:'连接中断'});
        return ok({data:{id:'deepseek',modelsAdded:[]}});
      }
      if (pathname === '/api/user/provider-models/fetch') return ok({status:'error', message:'提供商拒绝授权（401）'});
      if (pathname === '/api/astrbot/set-model') {
        if (rejectSave) return ok({status:'error',message:'模型保存失败'});
        savedModels.push(req.postDataJSON().model);
        return ok({});
      }
      return ok({data:[], conversations:[]});
    }
    let data;
    if (pathname === '/api/user/official-bot') {
      data = { active: true, configured: true, appId: 'test', activeOwnerIsMe: req.method() === 'GET' ? true : undefined };
    } else if (pathname === '/api/user/official-bindings') data = [];
    else if (pathname === base) {
      if (rejectList) return route.fulfill({status:503,json:{message:'服务暂不可用'}});
      data = { total: pageMoved ? 21 : 2, contacts:pageMoved ? contacts.slice(1) : contacts, card:true, online:true, appId:'test', name:'演示机器人' };
    }
    else if (pathname === base + '/1') data = { items, more: false, replyUntil: now + 3600000 };
    else if (pathname === base + '/2') data = { items: [], more: false, replyUntil: 0 };
    else if (pathname === base + '/1/draft') data = { text: '模拟 AI 草稿' };
    else if (pathname === base + '/1/auto-reply') data = contacts[0].autoReply = searchParams.get('enabled') === 'true';
    else if (pathname === base + '/1/messages') {
      if (failSend) return route.fulfill({json:{code:409,status:'error',message:'模拟发送失败',data:null}});
      const body = req.postDataJSON();
      calls.push(body);
      items.unshift({ id: items.length + 1, text: body.menu ? '菜单' : body.text, outbound: true, createdMs: now, attachments: [] });
      data = true;
    } else if (pathname === base + '/1/media') {
      calls.push({ file: req.postDataBuffer().includes(Buffer.from('image.png')) });
      data = true;
    } else errors.push('unexpected ' + pathname);
    return route.fulfill({ json: { code: 200, data } });
  });
  const button = name => page.getByRole('button', { name, exact: true });
  await page.goto(origin);
  await page.evaluate(() => window.checkComposer());
  await page.evaluate(() => window.checkChatScope());
  await page.clock.fastForward(1200);
  await page.evaluate(() => window.finishChatScope());
  await button('保存').click();
  await page.getByText('配置已保存', { exact: true }).waitFor();
  await page.locator('nav button').first().click();
  await page.getByText('收到的消息', { exact: true }).waitFor();
  await button('AI 起草').click();
  await page.waitForFunction(() => document.querySelector('textarea')?.value === '模拟 AI 草稿');
  assert.equal(calls.length, 0);
  await page.locator('nav button').nth(1).click();
  await page.getByText('被动回复已过期', { exact: true }).waitFor();
  assert.equal(await page.locator('textarea').inputValue(), '');
  await page.locator('textarea').fill('新草稿');
  assert(await button('发送').isDisabled());
  await page.locator('nav button').first().click();
  await page.getByText('收到的消息', { exact: true }).waitFor();
  rejectList = true;
  await page.locator('.inbox header button').first().click();
  await page.locator('.inbox [role=alert]').filter({hasText:'自动重试'}).waitFor();
  assert.equal(await page.locator('textarea').inputValue(),'模拟 AI 草稿');
  assert(await button('发送').isDisabled());
  rejectList = false;
  pageMoved = true;
  await page.clock.fastForward(21000);
  await page.locator('.inbox [role=alert]').waitFor({state:'hidden'});
  assert.equal(await page.locator('.peer').innerText(),'contact-1');
  assert.equal(await page.locator('textarea').inputValue(),'模拟 AI 草稿');
  pageMoved = false;
  failSend = true;
  await button('发送').click();
  await page.locator('.inbox [role=alert]').filter({hasText:'模拟发送失败'}).waitFor();
  assert.equal(await page.locator('textarea').inputValue(),'模拟 AI 草稿');
  failSend = false;
  await button('发送').click();
  await page.getByText('模拟 AI 草稿', { exact: true }).first().waitFor();
  await button('开启自动回复').click();
  await button('确定').click();
  await button('关闭自动回复').waitFor();
  await button('发指令卡片').click();
  await button('确定').click();
  await page.getByText('菜单', { exact: true }).waitFor();
  await page.locator('.inbox input[type=file]').setInputFiles({ name: 'image.png', mimeType: 'image/png', buffer: Buffer.from([1, 2, 3]) });
  await button('发送').click();
  await button('移除').waitFor({ state: 'hidden' });
  assert.deepEqual(calls, [{ text: '模拟 AI 草稿', menu: false, active: false }, { text: '', menu: true, active: false }, { file: true }]);
  await page.setViewportSize({ width: 375, height: 760 });
  const width = await page.locator('.inbox').evaluate(el => el.scrollWidth - el.clientWidth);
  assert(width <= 1);
  await page.setViewportSize({width:1035,height:905});
  await page.goto(origin + '?models');
  await page.locator('[title="设置（新手可以不用改）"]').click();
  await page.locator('#default-model option[value="deepseek/deepseek-flash"]').waitFor({ state:'attached' });
  await page.locator('.provider-list').getByText('opencodego', {exact:true}).click();
  for (const [width, height, skin, theme] of [
    [1088, 839, 'claude', 'dark'], [1035, 905, 'claude', 'light'],
    [768, 768, 'classic', 'light'], [375, 760, 'claude', 'dark']
  ]) {
    await page.setViewportSize({width, height});
    await page.evaluate(({skin, theme}) => {
      document.documentElement.dataset.skin = skin;
      document.querySelector('#app').className = 'theme-' + theme;
    }, {skin, theme});
    const panel = page.locator('.model-switch');
    const sizes = await panel.evaluate(el => {
      const form = el.parentElement;
      const css = getComputedStyle(form);
      const content = el.closest('.settings-content');
      const label = el.querySelector('label');
      return {
        width: el.offsetWidth,
        available: form.clientWidth - parseFloat(css.paddingLeft) - parseFloat(css.paddingRight),
        overflow: content.scrollWidth - content.clientWidth,
        labelHeight: label.offsetHeight,
        clipped: el.scrollHeight - el.clientHeight,
      };
    });
    const detail = width + 'px ' + JSON.stringify(sizes);
    assert(Math.abs(sizes.width - sizes.available) <= 2, '默认回复模型没有撑满表单 ' + detail);
    assert(sizes.labelHeight < 36 && sizes.clipped <= 1, '默认回复模型文字折行异常或被裁剪 ' + detail);
    assert(sizes.overflow <= 1, '提供商配置出现横向溢出 ' + detail);
    assert(await panel.locator('select').isVisible());
    assert(await panel.getByRole('button', {name:'应用模型'}).isVisible());
  }
  await page.setViewportSize({width:1035,height:905});
  await page.locator('.provider-list').getByText('deepseek', {exact:true}).click();
  await page.getByPlaceholder('输入 API Key', {exact:true}).fill('test-fixture');
  assert.equal(await button('保存配置').count(), 1);
  assert.equal(await button('保存设置').count(), 0);
  rejectSync = true;
  await button('保存配置').click();
  await page.locator('.provider-notice').filter({hasText:'同步失败'}).waitFor();
  assert.equal(await page.getByPlaceholder('输入 API Key',{exact:true}).inputValue(), '****');
  rejectSync = false;
  await button('保存配置').click();
  await page.locator('.provider-notice').filter({hasText:'已同步到 AstrBot'}).waitFor();
  assert.equal(syncCount, 2);
  assert.deepEqual(savedModels, []);
  await button('保存并启用 DeepSeek Flash').click();
  await page.locator('.provider-notice').filter({hasText:'默认模型已保存'}).waitFor();
  assert.deepEqual(syncPayload, {provider:{id:'deepseek',baseUrl:'https://api.deepseek.com/v1'},models:['deepseek-flash']});
  assert.deepEqual(savedModels, ['deepseek/deepseek-flash']);
  await button('从提供商拉取').click();
  await page.locator('.provider-notice').filter({hasText:'401'}).waitFor();
  await page.locator('#default-model').selectOption('other/limited');
  await button('应用模型').click();
  await page.locator('.provider-notice').filter({hasText:'other/limited'}).waitFor();
  assert.deepEqual(savedModels, ['deepseek/deepseek-flash','other/limited']);
  rejectSave = true;
  await page.locator('#default-model').selectOption('deepseek/deepseek-flash');
  await button('应用模型').click();
  await page.locator('.provider-notice').filter({hasText:'模型保存失败'}).waitFor();
  assert.match(await page.locator('.model-switch').innerText(), /已保存的默认模型 · other\/limited/);
  await page.locator('[title="新增提供商"]').click();
  await page.getByPlaceholder('输入提供商名称').fill('temporary');
  await page.locator('.btn-provider-confirm').click();
  assert.equal(await page.locator('.provider-item').count(), 4);
  await page.locator('.settings-dialog-footer .btn-cancel').click();
  await page.locator('[title="设置（新手可以不用改）"]').click();
  await page.locator('#default-model').waitFor();
  assert.equal(await page.locator('.provider-item').count(), 3);
  rejectSettings = true;
  await page.evaluate(() => window.switchUser('3'));
  await page.locator('[title="设置（新手可以不用改）"]').click();
  await button('重新读取设置').waitFor();
  assert(await button('保存配置').isDisabled());
  rejectSettings = false;
  await button('重新读取设置').click();
  await page.locator('#default-model').waitFor();
  assert.equal(await page.locator('.provider-item').count(), 1);
  assert.equal(await page.getByPlaceholder('输入 API Key',{exact:true}).inputValue(), '');
  assert.match(await page.locator('.model-switch').innerText(), /跟随 AstrBot 默认配置/);
  await page.locator('.settings-dialog-footer .btn-cancel').click();
  const history = page.locator('[title="对话历史"]');
  await history.click();
  await page.locator('.conv-title').filter({hasText:'first'}).click();
  const previous = page.getByText('应保留的旧会话内容',{exact:true});
  await previous.waitFor();
  await history.click();
  await page.locator('.conv-title').filter({hasText:'second'}).click();
  await page.locator('.chat-inline-error').filter({hasText:'对话加载失败'}).waitFor();
  assert(await previous.isVisible());
  await page.locator('button[title="新对话"]').click();
  await page.locator('.chat-inline-error').filter({hasText:'新建对话失败'}).waitFor();
  assert(await previous.isVisible());
  await page.setViewportSize({width:375,height:760});
  await page.goto(origin + '?evidence');
  await page.locator('.kb-toggle input').check();
  await page.locator('.input-row input[type=text]').fill('报名什么时候截止？');
  await page.locator('.send-btn').click();
  const source = page.locator('.kb-citation');
  await source.click();
  await page.locator('.kb-text').waitFor();
  assert.equal(await page.locator('.kb-text').textContent(), '周五截止，提交 <b>报名表</b>');
  assert.equal(await page.locator('.kb-text b').count(), 0);
  assert.match(await page.locator('.kb-origin').innerText(), /2026-12-22 09:00 · #42/);
  await source.click();
  await source.click();
  await page.getByText('原消息已不可用或无权查看').waitFor();
  assert.equal(await page.locator('.kb-text').count(), 0);
  await page.locator('.image-file-input').setInputFiles({name:'image.png', mimeType:'image/png', buffer:Buffer.from([1, 2, 3])});
  await page.locator('.input-row input[type=text]').fill('报名表');
  await page.locator('.send-btn').click();
  await page.getByText('没有可引用的群记录，本次未调用模型，未扣积分。').waitFor();
  assert(imageWithEvidence);
  assert.equal(evidenceReads, 2);
  await page.goto(origin + '?admin');
  await page.getByText('已连接当前机器人',{exact:true}).waitFor();
  assert(await page.evaluate(()=>document.documentElement.scrollWidth <= innerWidth+1));
  await button('测试配置').click();
  await page.getByText('未连接当前机器人',{exact:true}).waitFor();
  assert.equal(await page.evaluate(()=>window.notices.at(-1).level),'error');
  await page.locator('.provider-card').filter({hasText:'snowluma'}).click();
  assert(await button('测试配置').isDisabled());
  assert.equal(await page.getByPlaceholder(/留空不修改/).count(), 2);
  await button('保存配置').click();
  await page.locator('.im-alert').filter({hasText:'配置已保存'}).waitFor();
  assert.equal(adminForm.provider,'snowluma');
  assert(!('onebotToken' in adminForm || 'onebotWebhookToken' in adminForm));
  assert.deepEqual(errors, []);
  console.log('群聊慢回执、草稿隔离、私聊恢复、发送失败、合并分享、图片、主题布局、模型同步重试、账号切换、引用原文、无证据提示和 IM 管理检查通过');
} finally {
  await browser?.close();
  await server.close();
}
