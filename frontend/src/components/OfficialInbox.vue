<template>
  <section class="inbox" aria-label="官方机器人私聊">
    <header>
      <strong>私聊收件箱</strong>
      <span v-if="syncError">同步中断</span>
      <span v-else-if="box.online" class="online">● {{ box.name }} 在线</span>
      <span v-else>{{ loaded ? '网关未连接' : '正在连接…' }}</span>
      <small>{{ box.total }} 位联系人 · {{ box.card ? '互动卡片' : '文字菜单' }}</small>
      <button :disabled="busy || syncing" @click="refresh()">{{ syncing ? '同步中…' : '刷新' }}</button>
    </header>
    <p v-if="syncError" role="alert">{{ syncError }}</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <p v-else-if="loaded && !box.total">还没有私信。在 QQ 里单独给机器人发送一条文字私信，选择联系人后即可使用「AI 起草」。</p>
    <div v-if="box.total" class="workspace">
      <nav aria-label="私聊联系人">
        <button v-for="c in box.contacts" :key="c.id" :title="c.peer" :aria-pressed="c.id === selected"
                :disabled="busy" @click="open(c.id)">
          <b>{{ shortName(c.peer) }}</b>
          <small>{{ date(c.lastActivity) }} {{ c.autoReply ? ' · AI' : '' }}</small>
        </button>
        <footer v-if="box.total > 20">
          <button :disabled="!page || busy || syncing" @click="move(-1)">上一页</button>
          <button :disabled="(page + 1) * 20 >= box.total || busy || syncing" @click="move(1)">下一页</button>
        </footer>
      </nav>
      <article v-if="contact">
        <header>
          <b class="peer" :title="contact.peer">{{ contact.peer }}</b>
          <button :disabled="busy || !!syncError" :aria-pressed="contact.autoReply" @click="toggleAuto">
            {{ contact.autoReply ? '关闭自动回复' : '开启自动回复' }}
          </button>
        </header>
        <div ref="feed" class="feed" role="log" aria-label="私聊记录">
          <button v-if="more" :disabled="busy || syncing" @click="older">更早的消息</button>
          <div v-for="m in rows" :key="m.id" class="row" :class="{ mine: m.outbound }">
            <small>{{ m.outbound ? '机器人' : '对方' }} · {{ date(m.createdMs) }}</small>
            <div class="bubble">
              <div v-if="m.text">{{ m.text }}</div>
              <div v-for="(a, i) in m.attachments" :key="i">
                <a v-if="a.url" :href="a.url" target="_blank" rel="noopener noreferrer">
                  <img v-if="a.type?.startsWith('image/')" class="preview" :src="a.url" :alt="a.name"
                       referrerpolicy="no-referrer" loading="lazy" @error="$event.target.hidden = true">
                  {{ a.name }} ↗
                </a>
                <span v-else>{{ a.name }} {{ m.outbound ? '已发送' : '（无可用链接）' }}</span>
              </div>
              <span v-if="!m.text && !m.attachments.length">[暂不支持的消息]</span>
            </div>
          </div>
        </div>
        <div class="tools">
          <button :disabled="busy || !!syncError || !!text || !!file" @click="draft">AI 起草</button>
          <button :disabled="busy || !!text || !!file || !canSend" @click="send(true)">
            {{ box.card ? '发指令卡片' : '发文字菜单' }}
          </button>
          <button :disabled="busy || !!text" @click="picker.click()">添加附件</button>
          <input ref="picker" type="file" hidden @change="choose">
        </div>
        <p v-if="file">{{ file.name }} <button :disabled="busy" @click="file = null">移除</button></p>
        <textarea v-else v-model="text" :disabled="busy" rows="3" maxlength="2000"
                  placeholder="输入回复，或由 AI 根据最近一条私信起草" aria-label="回复内容"></textarea>
        <footer>
          <small>{{ expires > now ? '被动回复至 ' + date(expires) : '被动回复已过期' }}</small>
          <label><input v-model="active" type="checkbox" :disabled="busy"> 主动发送（消耗额度）</label>
          <button class="send" :disabled="!canSend || busy || (!text.trim() && !file)" @click="send(false)">
            {{ busy ? '处理中…' : '发送' }}
          </button>
        </footer>
        <p>附件上限 5 MB，支持图片、音频、视频和文件。AI 仅处理文字。开启自动回复后可使用 /帮助、/时间 和 /ai 问题。</p>
      </article>
      <p v-else>选择联系人查看私信</p>
    </div>
  </section>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue';
import { officialInboxApi as api } from '../services/api';
import { showConfirm } from './ConfirmDialog.vue';
import { showToast } from './Toast.vue';

const box = ref({ contacts: [], total: 0 });
const selected = ref(null);
const contact = ref(null);
const page = ref(0);
const rows = ref([]);
const more = ref(false);
const active = ref(false);
const now = ref(Date.now());
const expires = ref(0);
const text = ref('');
const file = ref(null);
const picker = ref();
const feed = ref();
const busy = ref(false);
const syncing = ref(false);
const loaded = ref(false);
const error = ref('');
const syncError = ref('');
const canSend = computed(() => !syncError.value && box.value.online && (active.value || expires.value > now.value));
const shortName = name => name.length > 15 ? name.slice(0, 6) + '…' + name.slice(-6) : name;
const date = ms => ms ? new Date(ms).toLocaleString('zh-CN', {
  month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false
}) : '未知时间';
let generation = 0;
let timer;
let disposed = false;
let retryAt = 0;
let failures = 0;
const drafts = new Map();

function select(id) {
  if (selected.value && text.value) drafts.set(selected.value, text.value);
  selected.value = id;
  contact.value = box.value.contacts.find(c => c.id === id) || null;
  error.value = '';
  rows.value = [];
  text.value = drafts.get(id) || '';
  drafts.delete(id);
  active.value = more.value = false;
  expires.value = 0;
  file.value = null;
}

function open(id) {
  if (id === selected.value) return;
  select(id);
  // 联系人已从当前页选出。分页、手动刷新和定时轮询仍会更新列表。
  refresh({ historyOnly: !syncError.value });
}

function move(delta) {
  refresh({ targetPage: page.value + delta });
}

function clearInbox() {
  select(null);
  drafts.clear();
  page.value = 0;
  box.value = { contacts: [], total: 0 };
}

async function refresh({ historyOnly = false, targetPage = page.value } = {}) {
  const version = ++generation;
  syncing.value = true;
  try {
    if (!historyOnly) {
      const result = await api.list(targetPage);
      if (version !== generation) return;
      if (!Array.isArray(result?.contacts)) throw new Error('未读到联系人列表');
      if (box.value.appId && result.appId !== box.value.appId) {
        clearInbox();
        if (targetPage) return refresh();
      }
      if (targetPage && !result.contacts.length) return refresh({ targetPage: 0 });
      if (page.value !== targetPage || !result.total) select(null);
      page.value = targetPage;
      box.value = result;
      loaded.value = true;
      // 联系人按最新活动排序，收发消息会使其移到其他页，保留正在编辑的会话。
      contact.value = result.contacts.find(c => c.id === selected.value) || contact.value;
    }
    const history = selected.value ? await api.history(selected.value) : null;
    if (version !== generation) return;
    if (selected.value && !Array.isArray(history?.items)) throw new Error('未读到私聊记录');
    syncError.value = '';
    failures = retryAt = 0;
    if (!selected.value) return;
    const recent = [...history.items].reverse();
    const existing = rows.value;
    const bottom = !feed.value || feed.value.scrollHeight - feed.value.scrollTop - feed.value.clientHeight < 48;
    const overlap = existing.findIndex(m => m.id === recent[0]?.id);
    rows.value = overlap < 0 ? recent : [...existing.slice(0, overlap), ...recent];
    if (overlap < 0) more.value = history.more;
    expires.value = history.replyUntil;
    now.value = Date.now();
    await nextTick();
    if (version === generation && bottom && feed.value) feed.value.scrollTop = feed.value.scrollHeight;
  } catch (e) {
    if (version !== generation) return;
    const denied = e.status === 401 || e.status === 403;
    if (denied) clearInbox();
    else if (e.status === 404) select(null);
    retryAt = denied ? Infinity : Date.now() + Math.min(60000, 10000 * 2 ** failures++);
    syncError.value = (e.message || '同步失败') + (denied ? '，请确认当前机器人身份后刷新' : '，稍后自动重试');
  } finally {
    if (version === generation) syncing.value = false;
  }
}

async function older() {
  busy.value = true;
  error.value = '';
  try {
    const data = await api.history(selected.value, rows.value[0].id);
    if (disposed) return;
    const height = feed.value.scrollHeight;
    rows.value.unshift(...data.items.reverse());
    more.value = data.more;
    await nextTick();
    if (feed.value) feed.value.scrollTop += feed.value.scrollHeight - height;
  } catch (e) { error.value = e.message; }
  finally { busy.value = false; }
}

async function act(fn) {
  if (busy.value) return;
  generation++;
  syncing.value = false;
  busy.value = true;
  error.value = '';
  try { await fn(); }
  catch (e) { error.value = e.message; }
  finally { busy.value = false; }
}

function toggleAuto() {
  act(async () => {
    const enabled = !contact.value.autoReply;
    if (enabled && !await showConfirm('允许机器人自动回复此联系人吗？文字将提交给 AI 服务，可能产生费用。')) return;
    if (disposed) return;
    if (await api.autoReply(selected.value, enabled) !== enabled) throw new Error('自动回复设置未确认，请刷新核实');
    contact.value.autoReply = enabled;
  });
}

function draft() {
  act(async () => { text.value = (await api.draft(selected.value)).text; });
}

function choose(event) {
  const choice = event.target.files[0];
  event.target.value = '';
  if (!choice) return;
  if (!choice.size || choice.size > 5 * 1024 * 1024) return showToast('请选择不超过 5 MB 的非空文件', 'warning');
  file.value = choice;
}

function send(menu) {
  act(async () => {
    if ((menu || active.value) && !await showConfirm('确认向 ' + shortName(contact.value.peer) +
      (active.value ? ' 主动发送' : ' 发送') + (menu ? '指令菜单？' : '消息？'))) return;
    if (disposed) return;
    const sent = file.value ? await api.media(selected.value, file.value, active.value)
      : await api.send(selected.value, { text: text.value.trim(), menu, active: active.value });
    if (disposed) return;
    if (sent !== true) throw new Error('未收到发送确认，请先在 QQ 核实');
    file.value = null;
    text.value = '';
    active.value = false;
    if (feed.value) feed.value.scrollTop = feed.value.scrollHeight;
    await refresh();
  });
}

onMounted(() => {
  refresh();
  timer = setInterval(() => {
    now.value = Date.now();
    if (!document.hidden && !busy.value && !syncing.value && now.value >= retryAt) refresh();
  }, 10000);
});
onUnmounted(() => { disposed = true; generation++; clearInterval(timer); });
</script>

<style scoped>
.inbox { margin: 20px 0; border: 1px solid var(--border-color); border-radius: 10px; overflow: hidden; font-size: 13px; color: var(--text-primary); }
header, footer, .tools { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.inbox > header { padding: 14px; background: var(--bg-tertiary); }
header button, .send { margin-left: auto; }
.online, a { color: var(--accent-ink); }
p, small { color: var(--text-muted); font-size: 12px; line-height: 1.6; }
p { margin: 12px; overflow-wrap: anywhere; }
p[role="alert"] { color: var(--danger-color); }
.workspace { display: grid; grid-template-columns: minmax(140px, 26%) minmax(0, 1fr); }
nav { border-right: 1px solid var(--border-color); max-height: 550px; overflow: auto; padding: 6px; }
button, textarea { background: var(--bg-primary); border: 1px solid var(--border-color); color: inherit; border-radius: 6px; padding: 6px 10px; font: inherit; }
button { cursor: pointer; }
button:disabled { opacity: .5; cursor: default; }
button:hover:enabled, button[aria-pressed="true"] { color: var(--accent-ink); background: var(--accent-tint); }
nav > button { display: block; text-align: left; width: 100%; padding: 11px 8px; border: none; }
nav > button, .peer { min-width: 0; overflow-wrap: anywhere; }
nav small { display: block; margin-top: 3px; }
article { padding: 12px; min-width: 0; }
.peer { flex: 1; overflow: hidden; text-overflow: ellipsis; }
.feed { height: 270px; overflow-y: auto; margin: 12px 0; padding: 10px; background: var(--bg-tertiary); border-radius: 8px; }
.preview:not([hidden]) { display: block; max-width: 100%; max-height: 180px; border-radius: 6px; }
.row { margin-bottom: 10px; }
.mine { text-align: right; }
.bubble { width: fit-content; padding: 8px 11px; border-radius: 8px; max-width: 85%; text-align: left; background: var(--bg-primary); overflow-wrap: anywhere; white-space: pre-wrap; }
.mine .bubble { margin-left: auto; background: var(--accent-tint); }
textarea { margin: 10px 0; resize: vertical; width: 100%; box-sizing: border-box; }
.send { background: var(--accent-strong); color: var(--on-accent); }
article p { margin: 10px 0 0; }
@media (max-width: 620px) {
  .workspace { grid-template-columns: minmax(0, 1fr); }
  nav { display: flex; border-right: 0; border-bottom: 1px solid var(--border-color); }
  nav > button, nav footer { min-width: 145px; }
}
</style>
