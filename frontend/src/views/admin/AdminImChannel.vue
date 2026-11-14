<template>
  <div class="tab-panel admin-im-channel">
    <AdminPageHeader title="IM 接入" subtitle="选择 NapCat / SnowLuma / QQ 官方机器人，并配置对应登录入口">
      <template #meta>
        <span class="page-header-meta">当前生效：{{ config.currentProviderLabel || '—' }}</span>
      </template>
      <button class="btn-action" :disabled="loading" @click="load">
        {{ loading ? '刷新中...' : '刷新配置' }}
      </button>
    </AdminPageHeader>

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
          :class="{ active: form.provider === p.key, disabled: !p.available }"
          @click="selectProvider(p)"
        >
          <span class="provider-name">{{ p.label }}</span>
          <span class="provider-desc">{{ p.description }}</span>
          <span v-if="!p.available" class="provider-badge">未配置，可先填写</span>
          <span v-else-if="form.provider === p.key" class="provider-badge selected">已选择</span>
        </button>
      </div>
    </section>

    <section v-if="form.provider === 'snowluma'" class="im-card">
      <h3>SnowLuma 配置</h3>
      <p class="im-hint">
        SnowLuma 运行在 Docker/Linux 容器中，登录走 noVNC 远程桌面；HTTP token 与 WS token 可能不同。
      </p>
      <div class="form-grid">
        <label>OneBot HTTP 地址
          <input v-model.trim="form.onebotApiUrl" placeholder="http://127.0.0.1:3000" />
        </label>
        <label>OneBot Token
          <input v-model="form.onebotToken" type="password" :placeholder="secretPlaceholder('onebotTokenMasked', '留空表示不校验')" />
        </label>
        <label>Webhook Token
          <input v-model="form.onebotWebhookToken" type="password" :placeholder="secretPlaceholder('onebotWebhookTokenMasked', '与 SnowLuma OneBot 回调 token 一致')" />
        </label>
        <label>noVNC 登录地址
          <input v-model.trim="form.snowlumaVncUrl" placeholder="http://127.0.0.1:6081" />
        </label>
        <label>SnowLuma WebUI
          <input v-model.trim="form.snowlumaWebuiUrl" placeholder="http://127.0.0.1:5099" />
        </label>
      </div>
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
      <h3>QQ 官方机器人配置</h3>
      <div class="im-alert warn">
        官方网关已具备最小实现（WebSocket + 群文本消息）。激活前请确认 AppID/AppSecret 已保存、客户已完成机器人认证，
        并在 <a href="https://q.qq.com/" target="_blank" rel="noopener">QQ 开放平台</a> 的「使用范围和人员」下载添加机器人二维码。
        保存后需要重启后端才会启动官方网关。
      </div>
      <div class="form-grid">
        <label>AppID
          <input v-model.trim="form.officialAppId" placeholder="102xxxxx" />
        </label>
        <label>AppSecret
          <input v-model="form.officialAppSecret" type="password" :placeholder="secretPlaceholder('appSecretMasked', '留空则保持原值')" />
        </label>
        <label>机器人名称
          <input v-model.trim="form.officialBotName" placeholder="QQ 官方机器人" />
        </label>
        <label>添加机器人二维码 URL
          <input v-model.trim="form.officialAddQrUrl" placeholder="/uploads/im/official-add-qr.png 或 https://..." />
        </label>
      </div>
      <p class="im-hint">
        二维码在开放平台「使用范围和人员」里下载，建议由客户自行上传/替换。官方模式没有“客户登录 QQ”二维码，
        只有“添加机器人到群/消息列表”。
      </p>
    </section>

    <div class="im-actions">
      <button class="btn-action promote" :disabled="saving || !canSave" @click="save">
        {{ saving ? '保存中...' : '保存配置' }}
      </button>
      <button class="btn-action" :disabled="saving" @click="testConfig">测试配置</button>
      <span class="im-hint">保存后需要重启后端才能切换渠道。</span>
    </div>
  </div>
</template>

<script>
import { computed, inject, onMounted, reactive, ref } from 'vue';
import AdminPageHeader from '../../components/admin/AdminPageHeader.vue';
import { adminApi } from '../../services/api';

export default {
  name: 'AdminImChannel',
  components: { AdminPageHeader },
  setup() {
    const showMsg = inject('adminShowMsg', null);
    const loading = ref(false);
    const saving = ref(false);
    const config = ref({});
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
    const canSave = computed(() => true);

    const secretPlaceholder = (key, fallback) => {
      const masked = config.value.onebot?.[key] || config.value.official?.[key];
      return masked ? '已配置：' + masked + '（留空不修改）' : fallback;
    };

    const load = async () => {
      loading.value = true;
      try {
        const data = await adminApi.getImConfig();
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
      } catch (e) {
        if (showMsg) showMsg('读取 IM 配置失败：' + e.message, 'error');
      } finally {
        loading.value = false;
      }
    };

    const selectProvider = (p) => {
      form.provider = p.key;
    };

    const save = async () => {
      saving.value = true;
      try {
        const payload = {
          provider: form.provider,
          onebotApiUrl: form.onebotApiUrl,
          onebotToken: form.onebotToken,
          onebotWebhookToken: form.onebotWebhookToken,
          onebotWebuiUrl: form.onebotWebuiUrl,
          snowlumaVncUrl: form.snowlumaVncUrl,
          snowlumaWebuiUrl: form.snowlumaWebuiUrl,
          officialAppId: form.officialAppId,
          officialBotName: form.officialBotName,
          officialAddQrUrl: form.officialAddQrUrl,
        };
        if (form.officialAppSecret) payload.officialAppSecret = form.officialAppSecret;
        const data = await adminApi.updateImConfig(payload);
        config.value = data || {};
        form.onebotToken = '';
        form.onebotWebhookToken = '';
        form.officialAppSecret = '';
        if (showMsg) showMsg(form.provider === 'official' && !config.value.official?.gatewayReady
          ? '官方机器人配置已保存；重启后端后启动官方网关'
          : 'IM 配置已保存；重启后端后生效', 'success');
      } catch (e) {
        if (showMsg) showMsg('保存 IM 配置失败：' + e.message, 'error');
      } finally {
        saving.value = false;
      }
    };

    const testConfig = async () => {
      try {
        const data = await adminApi.testImConfig();
        if (showMsg) showMsg(data?.message || '配置检查完成', 'success');
      } catch (e) {
        if (showMsg) showMsg('配置检查失败：' + e.message, 'error');
      }
    };

    onMounted(load);
    return { loading, saving, config, form, providers, canSave, secretPlaceholder, load, selectProvider, save, testConfig };
  },
};
</script>

<style scoped>
.admin-im-channel { max-width: 980px; }
.im-alert { margin: 0 0 16px; padding: 12px 14px; border-radius: 6px; font-size: 13px; line-height: 1.6; }
.im-alert.ok { background: #eef8f2; color: #1e7e4a; border: 1px solid #c7ead7; }
.im-alert.warn { background: #fff8e6; color: #8a5a00; border: 1px solid #f0d58a; }
.im-card { background: var(--card-bg, #fff); border: 1px solid var(--border-color, #e8e8e8); border-radius: 8px; padding: 18px; margin-bottom: 16px; }
.im-card h3 { margin: 0 0 6px; font-size: 15px; }
.im-hint { margin: 6px 0; font-size: 12px; color: var(--text-muted, #888); line-height: 1.6; }
.provider-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; margin-top: 12px; }
.provider-card { position: relative; text-align: left; padding: 14px; border: 1px solid var(--border-color, #ddd); border-radius: 8px; background: var(--card-bg, #fff); cursor: pointer; }
.provider-card.active { border-color: #3498db; box-shadow: 0 0 0 2px rgba(52, 152, 219, 0.12); }
.provider-card.disabled { opacity: 0.55; cursor: not-allowed; }
.provider-name { display: block; font-weight: 600; color: var(--text-primary, #333); }
.provider-desc { display: block; margin-top: 6px; font-size: 12px; color: var(--text-muted, #888); line-height: 1.5; }
.provider-badge { position: absolute; top: 10px; right: 10px; font-size: 11px; padding: 2px 6px; border-radius: 10px; background: #f0f0f0; color: #777; }
.provider-badge.selected { background: #e8f4fd; color: #2471a3; }
.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; margin-top: 12px; }
.form-grid label { display: flex; flex-direction: column; gap: 6px; font-size: 12px; color: var(--text-secondary, #555); }
.form-grid input { padding: 8px 10px; border: 1px solid var(--border-color, #ddd); border-radius: 4px; background: var(--input-bg, #fff); color: var(--text-primary, #333); }
.readonly-list { margin-top: 12px; border-top: 1px solid var(--border-color, #eee); }
.readonly-list div { display: flex; justify-content: space-between; gap: 16px; padding: 9px 0; border-bottom: 1px solid var(--border-color, #eee); font-size: 13px; }
.readonly-list span { color: var(--text-muted, #888); }
.im-actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.im-actions .btn-action { padding: 8px 16px; }
</style>
