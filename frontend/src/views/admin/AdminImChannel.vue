<template>
  <div class="tab-panel admin-im-channel">
    <AdminPageHeader title="IM 接入" subtitle="在 NapCat / SnowLuma / QQ 官方机器人之间选择当前渠道，配置登录入口并确认生效状态">
      <template #meta>
        <span class="page-header-meta">当前生效：{{ config.currentProviderLabel || '—' }}</span>
      </template>
      <button class="btn-action" :disabled="busy" @click="load">
        {{ loading ? '刷新中...' : '刷新配置' }}
      </button>
    </AdminPageHeader>

    <div v-if="!ready" class="im-alert warn" role="status">{{ loading ? '正在读取渠道配置…' : '未读到渠道配置，请刷新后再操作。' }}</div>
    <template v-else>
    <div v-if="config.restartRequired" class="im-alert warn">
      配置已保存，但当前运行仍是 <b>{{ config.currentProviderLabel }}</b>；重启后端后切换到
      <b>{{ config.providerLabel }}</b>。
    </div>
    <div v-else class="im-alert ok">
      当前运行渠道：<b>{{ config.currentProviderLabel }}</b>。修改渠道后需要重启后端生效。
    </div>

    <section class="im-card">
      <h3>选择接入渠道</h3>
      <p class="im-hint">同一时间只启动一个渠道；同一 QQ 账号不要同时接两个注入端。</p>
      <div class="provider-grid">
        <button
          v-for="p in providers"
          :key="p.key"
          type="button"
          class="provider-card"
          :class="{ active: form.provider === p.key }"
          :disabled="busy"
          @click="selectProvider(p)"
        >
          <span class="provider-name">{{ p.label }}</span>
          <span class="provider-desc">{{ p.description }}</span>
          <span v-if="!p.available" class="provider-badge">未配置</span>
          <span v-else-if="form.provider === p.key" class="provider-badge selected">已选择</span>
        </button>
      </div>
    </section>

    <section v-if="form.provider === 'snowluma'" class="im-card">
      <h3>SnowLuma 配置</h3>
      <p class="im-hint">
        支持两种形态：Windows 本地发行版与 Docker/Linux（noVNC）。
        <b>本地版登录流程</b>：先在本机 QQ 客户端登录（扫码或账号密码）→ 打开 SnowLuma 控制台「进程注入」→ 加载；
        加载成功后 OneBot 自动上线。控制台带 <code>X-Frame-Options: DENY</code>，只能新窗口打开，不能内嵌 iframe。
      </p>
      <fieldset class="form-grid" :disabled="busy">
        <label>OneBot HTTP 地址
          <input v-model.trim="form.onebotApiUrl" placeholder="http://127.0.0.1:3000" />
        </label>
        <label>OneBot Token
          <input v-model="form.onebotToken" type="password" :placeholder="secretPlaceholder('tokenMasked', '留空表示不校验')" />
        </label>
        <label>Webhook Token
          <input v-model="form.onebotWebhookToken" type="password" :placeholder="secretPlaceholder('webhookTokenMasked', '与 SnowLuma OneBot 回调 token 一致')" />
        </label>
        <label>noVNC 登录地址
          <input v-model.trim="form.snowlumaVncUrl" placeholder="http://127.0.0.1:6081" />
        </label>
        <label>SnowLuma WebUI
          <input v-model.trim="form.snowlumaWebuiUrl" placeholder="http://127.0.0.1:5099" />
        </label>
      </fieldset>
      <div class="im-actions">
        <a :href="form.snowlumaWebuiUrl || 'http://127.0.0.1:5099'" target="_blank" rel="noopener" class="btn-link">
          打开 SnowLuma 登录页（WebUI）
        </a>
        <a v-if="form.snowlumaVncUrl" :href="form.snowlumaVncUrl" target="_blank" rel="noopener" class="btn-link">
          打开 noVNC（Docker 形态）
        </a>
      </div>
      <p class="im-hint">
        在 SnowLuma 里把 HTTP 上报地址填成 <code>http://&lt;后端地址&gt;:8081/api/napcat/webhook</code>，
        Token 与本页「Webhook Token」一致；否则网页收不到消息。
      </p>
      <p class="im-hint">
        noVNC 仅对管理员开放。部署时请把 6081 绑定在 127.0.0.1 或通过 SSH 隧道访问，不要直接暴露公网。
      </p>
    </section>

    <section v-else-if="form.provider === 'napcat'" class="im-card">
      <h3>NapCat 配置</h3>
      <p class="im-hint">
        继续使用现有 <code>napcat.api-url</code> / <code>napcat.token</code> / <code>napcat.webhook-token</code>。
        切换到其他渠道后再切回 NapCat 会清空 OneBot 覆盖项，避免串配置。
      </p>
      <div class="readonly-list">
        <div><span>OneBot 地址</span><b>{{ config.onebot?.apiUrl || '—' }}</b></div>
        <div><span>Token</span><b>{{ config.onebot?.tokenConfigured ? '已配置' : '未配置' }}</b></div>
        <div><span>Webhook Token</span><b>{{ config.onebot?.webhookTokenConfigured ? '已配置' : '未配置' }}</b></div>
        <div><span>WebUI</span><b>{{ config.onebot?.webuiUrl || '—' }}</b></div>
      </div>
    </section>

    <section v-else class="im-card">
      <h3>QQ 官方机器人（用户自助配置）</h3>
      <div class="official-capability-note">
        <b>官方群当前能力与本地限制</b>
        <p>支持群文本、@、图片、TTS 语音与群图片/文件出站，单文件不得超过 5MB；图片附带文字回复时分成两条发送，文件可随群消息被动回复，未选回复对象时按主动消息发送。</p>
        <p>被动回复默认窗口 60 分钟；主动消息本地默认 Bot 30 条/分钟、单群 20 条/分钟、单群 1000 条/天，最终以 QQ 开放平台返回为准。</p>
        <p>收到官方回执后，发送人可在 60 秒内尝试撤回网页刚发的最后一条群文字。合并分享使用文字，暂不支持原生合并转发、其他成员撤回同步、表情回应与戳一戳。</p>
        <p>当前机器人所有者可在个人中心管理私聊、附件、AI 回复和指令菜单。切换机器人后，需等待对应网关上线才能发送。</p>
      </div>
      <div class="im-alert warn">
        AppID / AppSecret / 添加机器人二维码由每个用户在「个人中心 → 官方机器人」自行配置；
        当前部署同一时间只启用一个 active 机器人。管理员可在这里切换 active。
        切换后需要重启后端才会重建官方 WebSocket。
      </div>

      <p v-if="botError" role="alert" class="im-alert warn">{{ botError }}</p>
      <div v-else-if="activeBot" class="readonly-list">
        <div><span>当前 active</span><b>userId={{ activeBot.userId }} · {{ activeBot.botName || '官方机器人' }}</b></div>
        <div><span>AppID</span><b>{{ activeBot.appId }}</b></div>
        <div><span>实际网关</span><b>{{ gatewayOnline ? '已连接当前机器人' : '未连接当前机器人' }}</b></div>
        <div><span>AppSecret</span><b>{{ activeBot.secretConfigured ? activeBot.appSecretMasked : '未配置' }}</b></div>
        <div><span>添加二维码</span><b>{{ activeBot.addQrUrl || '未配置' }}</b></div>
      </div>
      <p v-else class="im-hint">暂无用户启用官方机器人。请先让用户到「个人中心 → 官方机器人」填写并启用。</p>

      <div v-if="officialBots.length" class="official-bot-list">
        <div v-for="bot in officialBots" :key="bot.userId" class="official-bot-row">
          <span>userId={{ bot.userId }} · {{ bot.botName || '未命名' }}</span>
          <span class="bot-appid">{{ bot.appId }}</span>
          <span v-if="bot.active" class="bot-active">当前</span>
          <button v-else class="btn-link" :disabled="busy" @click="activateBot(bot.userId)">切换为 active</button>
        </div>
      </div>
      <p class="im-hint">用户配置入口：个人中心 → 官方机器人。管理员只负责切换 active，不保存用户的 AppSecret。</p>
    </section>

    <div class="im-actions">
      <button class="btn-action promote" :disabled="busy || !canSave" @click="save">
        {{ saving ? '保存中...' : '保存配置' }}
      </button>
      <button class="btn-action" :disabled="busy || dirty" @click="testConfig">{{ testing ? '测试中…' : '测试配置' }}</button>
      <span class="im-hint">{{ dirty ? '请先保存修改，再测试配置。' : '切换渠道后需要重启后端。' }}</span>
    </div>
    </template>
  </div>
</template>

<script>
import { computed, inject, onMounted, reactive, ref } from 'vue';
import AdminPageHeader from '../../components/admin/AdminPageHeader.vue';
import { adminApi } from '../../services/api';
import { showConfirm } from '../../components/ConfirmDialog.vue';

export default {
  name: 'AdminImChannel',
  components: { AdminPageHeader },
  setup() {
    const showMsg = inject('adminShowMsg', null);
    const loading = ref(false);
    const saving = ref(false);
    const testing = ref(false);
    const activating = ref(false);
    const botError = ref('');
    const ready = ref(false);
    const busy = computed(() => loading.value || saving.value || testing.value || activating.value);
    const config = ref({});
    const officialBots = ref([]);
    const form = reactive({
      provider: 'napcat',
      onebotApiUrl: '',
      onebotToken: '',
      onebotWebhookToken: '',
      onebotWebuiUrl: '',
      snowlumaVncUrl: '',
      snowlumaWebuiUrl: '',
      officialAppId: '',
      officialAppSecret: '',
      officialBotName: '',
      officialAddQrUrl: '',
    });

    const providers = computed(() => config.value.providers || []);
    const activeBot = computed(() => officialBots.value.find(b => b.active) || null);
    const gatewayOnline = ref(false);
    const dirty = computed(() => form.provider !== (config.value.provider || config.value.currentProvider)
      || (form.provider === 'snowluma' && !!(form.onebotToken || form.onebotWebhookToken ||
        form.onebotApiUrl !== (config.value.onebot?.apiUrl || '') ||
        form.snowlumaVncUrl !== (config.value.snowluma?.vncUrl || '') ||
        form.snowlumaWebuiUrl !== (config.value.snowluma?.webuiUrl || ''))));
    const canSave = computed(() => ready.value && providers.value.some(p => p.key === form.provider)
      && (form.provider !== 'snowluma' || !!form.onebotApiUrl)
      && (form.provider !== 'official' || !!activeBot.value));

    const secretPlaceholder = (key, fallback) => {
      const masked = config.value.onebot?.[key] || config.value.official?.[key];
      return masked ? '已配置：' + masked + '（留空不修改）' : fallback;
    };

    const load = async () => {
      if (busy.value) return;
      loading.value = true;
      try {
        const data = await adminApi.getImConfig();
        if (!Array.isArray(data?.providers) || !data.providers.length) throw new Error('渠道列表为空');
        config.value = data || {};
        const p = data.provider || data.currentProvider || 'napcat';
        form.provider = p;
        form.onebotApiUrl = data.onebot?.apiUrl || '';
        form.onebotToken = '';
        form.onebotWebhookToken = '';
        form.onebotWebuiUrl = data.onebot?.webuiUrl || '';
        form.snowlumaVncUrl = data.snowluma?.vncUrl || '';
        form.snowlumaWebuiUrl = data.snowluma?.webuiUrl || '';
        form.officialAppId = data.official?.appId || '';
        form.officialAppSecret = '';
        form.officialBotName = data.official?.botName || '';
        form.officialAddQrUrl = data.official?.addQrUrl || '';
        await loadOfficialBots();
        ready.value = true;
      } catch (e) {
        ready.value = false;
        if (showMsg) showMsg('读取 IM 配置失败：' + e.message, 'error');
      } finally {
        loading.value = false;
      }
    };

    const selectProvider = (p) => {
      form.provider = p.key;
    };

    const save = async () => {
      if (!canSave.value || busy.value) return;
      saving.value = true;
      try {
        const payload = form.provider !== 'snowluma' ? { provider: form.provider } : {
          provider: form.provider,
          onebotApiUrl: form.onebotApiUrl,
          ...(form.onebotToken.trim() && { onebotToken: form.onebotToken }),
          ...(form.onebotWebhookToken.trim() && { onebotWebhookToken: form.onebotWebhookToken }),
          onebotWebuiUrl: form.onebotWebuiUrl,
          snowlumaVncUrl: form.snowlumaVncUrl,
          snowlumaWebuiUrl: form.snowlumaWebuiUrl,
        };
        const data = await adminApi.updateImConfig(payload);
        if (data?.provider !== form.provider) throw new Error('未确认渠道变更，请刷新核实');
        config.value = data || {};
        form.onebotToken = '';
        form.onebotWebhookToken = '';
        form.officialAppSecret = '';
        if (showMsg) showMsg(data.restartRequired ? '配置已保存，重启后端后切换渠道' : '配置已保存', 'success');
      } catch (e) {
        if (showMsg) showMsg('保存 IM 配置失败：' + e.message, 'error');
      } finally {
        saving.value = false;
      }
    };

    const loadOfficialBots = async () => {
      try {
        const data = await adminApi.getOfficialBots();
        if (!Array.isArray(data?.bots)) throw new Error('机器人列表格式异常');
        botError.value = '';
        officialBots.value = data?.bots || [];
        gatewayOnline.value = !!data?.online;
      } catch (e) {
        officialBots.value = [];
        gatewayOnline.value = false;
        botError.value = '读取机器人列表失败，请刷新配置。' + e.message;
      }
    };

    const activateBot = async (userId) => {
      if (busy.value) return;
      activating.value = true;
      try {
        if (!await showConfirm('切换到用户 ' + userId + ' 的机器人后，当前连接会停止。需要重启后端才能重新收发消息，确定切换吗？')) return;
        await adminApi.activateOfficialBot(userId);
        await loadOfficialBots();
        if (activeBot.value?.userId !== userId) throw new Error('未确认切换结果，请刷新核实');
        if (showMsg) showMsg('已切换官方机器人 active；重启后端后生效', 'success');
      } catch (e) {
        if (showMsg) showMsg('切换失败：' + e.message, 'error');
      } finally { activating.value = false; }
    };

    const testConfig = async () => {
      if (busy.value || !ready.value || dirty.value) return;
      testing.value = true;
      try {
        const data = await adminApi.testImConfig();
        if (data?.provider === 'official') gatewayOnline.value = data.online === true;
        const ob = data?.onebot;
        let text = data?.message || '配置检查完成';
        if (ob && ob.reachable) {
          text += `（延迟 ${ob.latencyMs}ms）`;
        }
        if (showMsg) showMsg(text, data?.online === true ? 'success' : 'error');
      } catch (e) {
        if (showMsg) showMsg('配置检查失败：' + e.message, 'error');
      } finally { testing.value = false; }
    };

    onMounted(load);
    return { loading, saving, testing, busy, ready, dirty, botError, config, form, providers, officialBots, activeBot, gatewayOnline, canSave, secretPlaceholder, load, selectProvider, save, testConfig, activateBot };
  },
};
</script>

<style scoped>
.admin-im-channel { max-width: 980px; }
.im-alert { margin: 0 0 16px; padding: 12px 14px; border-radius: 6px; font-size: 13px; line-height: 1.6; }
  .im-alert.ok { background: color-mix(in srgb, var(--success-color, #2f7d5c) 13%, var(--card-bg, #fff)); color: var(--success-color, #2f7d5c); border: 1px solid color-mix(in srgb, var(--success-color, #2f7d5c) 38%, var(--card-bg, #fff)); }
  .im-alert.warn { background: color-mix(in srgb, var(--warning-color, #9a6500) 13%, var(--card-bg, #fff)); color: var(--warning-color, #9a6500); border: 1px solid color-mix(in srgb, var(--warning-color, #9a6500) 38%, var(--card-bg, #fff)); }
.im-card { background: var(--card-bg, #fff); border: 1px solid var(--border-color, #e8e8e8); border-radius: 8px; padding: 18px; margin-bottom: 16px; }
.im-card h3 { margin: 0 0 6px; font-size: 15px; }
.im-hint { margin: 6px 0; font-size: 12px; color: var(--text-muted, #888); line-height: 1.6; }
.provider-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; margin-top: 12px; }
.provider-card { position: relative; text-align: left; padding: 14px; border: 1px solid var(--border-color, #ddd); border-radius: 8px; background: var(--card-bg, #fff); cursor: pointer; }
.provider-card.active { border-color: #3498db; box-shadow: 0 0 0 2px rgba(52, 152, 219, 0.12); }
.provider-card:disabled { opacity: 0.55; cursor: wait; }
.provider-card:has(.provider-badge) .provider-name { padding-right: 55px; }
.form-grid { min-width: 0; padding: 0; margin-inline: 0; border: 0; }
.readonly-list b, .official-bot-row span, .im-hint, .provider-name { min-width: 0; overflow-wrap: anywhere; }
.readonly-list span { flex-shrink: 0; }
.provider-name { display: block; font-weight: 600; color: var(--text-primary, #333); }
.provider-desc { display: block; margin-top: 6px; font-size: 12px; color: var(--text-muted, #888); line-height: 1.5; }
  .provider-badge { position: absolute; top: 10px; right: 10px; font-size: 11px; padding: 2px 6px; border-radius: 10px; background: var(--bg-tertiary, #f0f0f0); color: var(--text-secondary, #777); }
  .provider-badge.selected { background: color-mix(in srgb, var(--info-color, #2a6fc4) 16%, var(--card-bg, #fff)); color: var(--info-color, #2a6fc4); }
.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; margin-top: 12px; }
.form-grid label { display: flex; flex-direction: column; gap: 6px; font-size: 12px; color: var(--text-secondary, #555); }
.form-grid input { padding: 8px 10px; border: 1px solid var(--border-color, #ddd); border-radius: 4px; background: var(--input-bg, #fff); color: var(--text-primary, #333); }
.readonly-list { margin-top: 12px; border-top: 1px solid var(--border-color, #eee); }
.readonly-list div { display: flex; justify-content: space-between; gap: 16px; padding: 9px 0; border-bottom: 1px solid var(--border-color, #eee); font-size: 13px; }
.readonly-list span { color: var(--text-muted, #888); }
.official-bot-list { margin-top: 14px; border-top: 1px solid var(--border-color, #eee); }
.official-bot-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; padding: 9px 0; border-bottom: 1px solid var(--border-color, #eee); font-size: 12px; }
.bot-appid { color: var(--text-muted, #888); font-family: ui-monospace, monospace; }
  .bot-active { color: var(--info-color, #2471a3); background: color-mix(in srgb, var(--info-color, #2a6fc4) 16%, var(--card-bg, #fff)); border-radius: 10px; padding: 2px 7px; }
.im-actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.im-actions .btn-action { padding: 8px 16px; }
.official-capability-note {
  margin: 0 0 14px;
  padding: 12px 14px;
  border: 1px solid var(--border-color, #e8e8e8);
  border-radius: 8px;
  background: var(--bg-tertiary, #f8f9fa);
  color: var(--text-secondary, #666);
  font-size: 12.5px;
  line-height: 1.7;
}
.official-capability-note b { display: block; margin-bottom: 4px; color: var(--text-primary, #333); font-size: 13px; }
.official-capability-note p { margin: 0; }
.official-capability-note p + p { margin-top: 2px; }
@media (max-width: 640px) {
  .provider-grid, .form-grid { grid-template-columns: minmax(0, 1fr); }
  .form-grid input { min-width: 0; }
  .readonly-list div { flex-direction: column; gap: 4px; }
  .official-capability-note { padding: 10px 12px; }
}
</style>
