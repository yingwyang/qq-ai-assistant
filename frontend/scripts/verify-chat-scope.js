import { computed, createApp, h, nextTick, reactive } from 'vue';
import { useChatMessages } from '../src/composables/useChatMessages.js';
import { useChatDigest } from '../src/composables/useChatDigest.js';
import { messageApi } from '../src/services/api.js';

// Keep the group and message IDs identical so only the receiving account can disambiguate them.
export async function checkChatScope() {
  const check = (pass, reason) => { if (!pass) throw Error(reason); };
  const flush = async () => {
    await nextTick();
    for (let i = 0; i < 8; i++) await Promise.resolve();
  };
  const original = { ...messageApi };
  const NativeSocket = window.WebSocket;
  const sockets = [];
  const accounts = [];
  const summaries = [];
  const props = reactive({ group: { groupId: 'g', ownerQq: 'A' } });
  let chat, digest, finishMembers, finishDigest, pushes = 0;
  const app = createApp({
    setup() {
      const groupId = computed(() => props.group?.groupId || '');
      const selfQq = computed(() => props.group?.ownerQq || '');
      digest = useChatDigest(groupId, selfQq);
      chat = useChatMessages({ props, groupId, selfQq, emit() {},
        loadDigest: digest.loadGroupDigest, resetDigest: digest.resetDigest });
      return () => h('div');
    }
  });
  window.WebSocket = class {
    static OPEN = 1;
    static CONNECTING = 0;
    readyState = 1;
    constructor() { sockets.push(this); queueMicrotask(() => this.onopen?.()); }
    send() {}
    close() { this.readyState = 3; queueMicrotask(() => this.onclose?.()); }
    receive(payload) { this.onmessage({ data: JSON.stringify({ groupId: 'g', ...payload }) }); }
  };
  Object.assign(messageApi, {
    getMessagesByGroupIdPaged: async (groupId, page, size, selfQq) => {
      accounts.push(selfQq);
      return { messages: [{ id: 1, messageId: 'm', groupId, selfQq, content: selfQq }], total: 1 };
    },
    getGroupReadState: async () => null,
    getUnreadCount: async () => ({ count: 0 }),
    getGroupMembers: (gid, account) => account === 'A'
      ? new Promise(resolve => { finishMembers = resolve; }) : [{ qq: '7', nickname: account }],
    getLatestGroupDigest: (gid, account) => account === 'A'
      ? new Promise(resolve => { finishDigest = resolve; }) : { summary: 'LLM 响应错误: usage limit reached' },
    getGroupDigests: async () => [],
    pushGroupDigest: async () => { pushes++; },
    summarize: () => new Promise(resolve => summaries.push(resolve))
  });
  try {
    app.mount(document.createElement('div'));
    await flush();
    const oldSummary = chat.summarizeOne(chat.messages.value[0]);
    props.group.ownerQq = 'B';
    await flush();
    props.group.groupName = 'renamed';
    await flush();
    check(accounts.join() === 'A,B' && chat.messages.value[0].content === 'B', '切换账号或群改名导致重复加载');
    const newSummary = chat.summarizeOne(chat.messages.value[0]);
    finishMembers([{ qq: '7', nickname: 'A' }]);
    finishDigest({ summary: 'A' });
    summaries[0]({ summary: { summary: 'A' } });
    await oldSummary;
    await flush();
    check(chat.qqNicknameMap.value.get('7') === 'B', '旧账号昵称覆盖新账号');
    check(chat.isSummarizing(1) && !chat.renderMessages.value[0].aiSummaryView, '旧摘要改变新账号状态');
    summaries[1]({ summary: { summary: 'B' } });
    await newSummary;
    check(chat.renderMessages.value[0].aiSummaryView.text === 'B', '没有显示新账号摘要');
    check(digest.groupDigest.value.invalid && !digest.groupDigest.value.summary.includes('usage limit'), '旧日报覆盖或模型错误泄漏');
    digest.openPushConfirm();
    check(!digest.pushConfirmOpen.value, '允许预览无效日报');
    digest.pushConfirmOpen.value = true;
    await digest.confirmPush();
    check(!pushes, '无效日报被推送');
    const socket = sockets[0];
    socket.receive({ type: 'new_message', message: { id: 2, selfQq: 'A' } });
    socket.receive({ type: 'message_recalled', selfQq: 'A', messageId: 'm' });
    check(chat.messages.value.length === 1 && !chat.messages.value[0].recalled, '跨账号事件污染');
    socket.receive({ type: 'message_recalled', selfQq: 'B', messageId: 'm' });
    check(chat.messages.value[0].recalled, '本账号撤回未生效');
    props.group = null;
    await flush();
    check(!chat.messages.value.length && !digest.groupDigest.value, '关闭会话仍保留旧数据');
  } finally {
    app.unmount();
    Object.assign(messageApi, original);
    window.finishChatScope = () => {
      window.WebSocket = NativeSocket;
      check(sockets.length === 1, '重复连接或组件卸载后仍重连');
    };
  }
}
