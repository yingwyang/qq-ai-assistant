<template>
  <div class="official-bot-panel">
    <div class="panel-header">
      <div>
        <h3>我的 QQ 官方机器人（进阶设置，可跳过）</h3>
        <p>只有把 QQ 官方机器人作为 IM 渠道时才需要配置。请先在 QQ 开放平台完成认证并取得 AppID 与 AppSecret；未配置时可跳过，不影响其他渠道。同一时间全站只启用一个官方机器人。</p>
      </div>
      <a href="https://q.qq.com/" target="_blank" rel="noopener" class="platform-link">QQ 开放平台</a>
    </div>

    <div v-if="error" class="panel-msg error">{{ error }}</div>
    <div v-if="message" class="panel-msg success">{{ message }}</div>

    <div class="status-row">
      <span class="status-pill" :class="{ on: status.active }">{{ status.active ? '当前启用' : (status.configured ? '已配置未启用' : '未配置') }}</span>
      <span v-if="status.activeOwnerUserId && !status.activeOwnerIsMe" class="status-hint">当前 active 属于其他用户（userId={{ status.activeOwnerUserId }}）</span>
      <span v-else-if="status.configured && !status.active" class="status-hint">填好后点「保存」，再点「使用这个机器人」</span>
    </div>

    <div class="form-grid">
      <label>AppID
        <input v-model.trim="form.appId" placeholder="QQ 开放平台机器人 AppID" />
      </label>
      <label>AppSecret
        <input v-model="form.appSecret" type="password" :placeholder="status.secretConfigured ? '已配置：' + status.appSecretMasked + '（留空不修改）' : '机器人 AppSecret'" />
      </label>
      <label>机器人名称
        <input v-model.trim="form.botName" placeholder="例如：XX助手" />
      </label>
      <label>二维码图片 URL / 官方分享链接
        <input v-model.trim="form.addQrUrl" placeholder="/uploads/... 或 https://..." />
      </label>
    </div>

    <div v-if="form.addQrUrl" class="qr-preview">
      <img v-if="isImageUrl(form.addQrUrl)" :src="form.addQrUrl" alt="添加官方机器人二维码" />
      <div v-else class="qr-link-box">
        <a :href="form.addQrUrl" target="_blank" rel="noopener">打开添加机器人页面</a>
        <p>这是 QQ 官方分享链接，不是图片 URL；打开页面后扫码即可。</p>
      </div>
      <p v-if="isImageUrl(form.addQrUrl)">群主扫码添加机器人，并在群设置中开启“接收所有消息”</p>
    </div>

    <div class="actions">
      <button class="btn-primary" :disabled="saving" @click="save">{{ saving ? '保存中...' : '保存' }}</button>
      <button class="btn-secondary" :disabled="activating || !status.configured || status.active" @click="activate">
        {{ activating ? '切换中...' : '使用这个机器人' }}
      </button>
      <span class="hint">切换后需要管理员重启一次后端服务才会生效，并在「IM 接入」中确认当前运行渠道。</span>
    </div>

    <OfficialInbox v-if="status.active && status.activeOwnerIsMe" :key="status.savedAppId" />

    <div class="bind-box">
      <h4>官方群身份绑定（只有官方群需要）</h4>
      <p>官方群没有 QQ 号。点下面按钮生成一个绑定码，然后在官方群里发送「绑定 123456」（把 123456 换成你的绑定码）即可。</p>
      <div class="actions">
        <button class="btn-secondary" :disabled="bindingLoading" @click="generateBindCode">
          {{ bindingLoading ? '生成中...' : '生成绑定码' }}
        </button>
        <span v-if="bindCode" class="bind-code">绑定码：{{ bindCode }}<span class="hint">（10 分钟内有效）</span></span>
      </div>
      <div v-if="bindMessage" class="panel-msg success">{{ bindMessage }}</div>
      <div v-if="bindings.length" class="binding-list">
        <div v-for="b in bindings" :key="b.id" class="binding-row">
          <span>群 {{ b.groupOpenid }}</span>
          <span class="hint">member {{ b.memberOpenid }}</span>
        </div>
      </div>
      <p v-else class="hint">暂无官方群绑定</p>
    </div>

    <div class="capability-box">
      <h4>官方群能力与本地限制</h4>
      <ul>
        <li>支持群聊文本、@、图片、TTS 语音与群图片/文件出站；单文件不得超过 5MB。图片附带文字回复时分成两条发送，文件可随群消息被动回复，未选回复对象时按主动消息发送。</li>
        <li>被动回复默认窗口 60 分钟，过期后需等群成员重新发言。主动消息本地默认 Bot 30 条/分钟、单群 20 条/分钟、单群 1000 条/天；最终以 QQ 开放平台返回为准。</li>
        <li>收到官方回执后，可在 60 秒内撤回网页刚发的最后一条群文字。切换群聊或刷新页面后入口消失，撤回以 QQ 确认为准。</li>
        <li>多选群消息后可合并为文字分享。尚未接入原生合并转发、其他成员撤回同步、表情回应和戳一戳。</li>
      </ul>
    </div>

    <div class="help-box">
      <h4>配置步骤</h4>
      <ol>
        <li>在 QQ 开放平台完成主体认证，创建机器人，拿 AppID / AppSecret</li>
        <li>在「使用范围和人员」获取“添加到群和消息列表”的二维码图片 URL 或官方分享链接，粘贴到上方对应字段</li>
        <li>保存配置并设为当前机器人</li>
        <li>管理员重启后端后，在「IM 接入」确认当前运行渠道为 QQ 官方机器人</li>
        <li>群主把机器人拉进群，并按开放平台要求开启群消息权限与“主动发言”</li>
      </ol>
    </div>
  </div>
</template>

<script>
import { onMounted, reactive, ref } from 'vue';
import { userApi } from '../services/api';
import { isImageUrl } from '../utils/mediaUrl';
import OfficialInbox from './OfficialInbox.vue';

export default {
  name: 'UserOfficialBotPanel',
  components: { OfficialInbox },
  setup() {
    const form = reactive({ appId: '', appSecret: '', botName: '', addQrUrl: '' });
    const status = reactive({ configured: false, active: false, activeOwnerUserId: null, activeOwnerIsMe: false, secretConfigured: false, appSecretMasked: '' });
    const saving = ref(false);
    const activating = ref(false);
    const message = ref('');
    const error = ref('');
    const bindCode = ref('');
    const bindings = ref([]);
    const bindingLoading = ref(false);
    const bindMessage = ref('');

    const apply = (data) => {
      const d = data || {};
      status.configured = !!d.configured;
      status.savedAppId = d.appId || '';
      status.active = !!d.active;
      status.activeOwnerUserId = d.activeOwnerUserId ?? null;
      status.activeOwnerIsMe = d.activeOwnerIsMe ?? !!d.active;
      status.secretConfigured = !!d.secretConfigured;
      status.appSecretMasked = d.appSecretMasked || '';
      form.appId = d.appId || form.appId;
      form.botName = d.botName || form.botName;
      form.addQrUrl = d.addQrUrl || form.addQrUrl;
      form.appSecret = '';
    };

    const load = async () => {
      error.value = '';
      try {
        apply(await userApi.getOfficialBot());
      } catch (e) {
        error.value = '读取官方机器人配置失败：' + e.message;
      }
    };

    const save = async () => {
      saving.value = true;
      message.value = '';
      error.value = '';
      try {
        const payload = {
          appId: form.appId,
          botName: form.botName,
          addQrUrl: form.addQrUrl,
        };
        if (form.appSecret) payload.appSecret = form.appSecret;
        apply(await userApi.saveOfficialBot(payload));
        message.value = '配置已保存';
      } catch (e) {
        error.value = '保存失败：' + e.message;
      } finally {
        saving.value = false;
      }
    };

    const loadBindings = async () => {
      try { bindings.value = await userApi.getOfficialBindings(); } catch (e) { bindings.value = []; }
    };

    const generateBindCode = async () => {
      bindingLoading.value = true;
      bindMessage.value = '';
      try {
        const data = await userApi.generateOfficialBindCode();
        bindCode.value = data?.code || '';
        bindMessage.value = '验证码已生成，请在官方群里发送：绑定 ' + bindCode.value;
      } catch (e) {
        bindMessage.value = '生成失败：' + e.message;
      } finally {
        bindingLoading.value = false;
      }
    };

    const activate = async () => {
      activating.value = true;
      message.value = '';
      error.value = '';
      try {
        apply(await userApi.activateOfficialBot());
        message.value = '已设为当前官方机器人；重启后端后生效';
      } catch (e) {
        error.value = '切换失败：' + e.message;
      } finally {
        activating.value = false;
      }
    };

    onMounted(() => { load(); loadBindings(); });
    return { form, status, saving, activating, message, error, save, activate, isImageUrl,
      bindCode, bindings, bindingLoading, bindMessage, generateBindCode };
  },
};
</script>

<style scoped>
.official-bot-panel { max-width: 760px; }
.panel-header { display: flex; justify-content: space-between; gap: 16px; align-items: flex-start; margin-bottom: 14px; }
.panel-header h3 { margin: 0 0 6px; font-size: 18px; color: var(--text-primary, #333); }
.panel-header p { margin: 0; font-size: 13px; line-height: 1.6; color: var(--text-muted, #888); }
.platform-link { flex-shrink: 0; font-size: 13px; color: #3498db; text-decoration: none; }
.panel-msg { padding: 9px 12px; border-radius: 6px; font-size: 13px; margin-bottom: 12px; }
.panel-msg.error { color: #c0392b; background: #fdecea; }
.panel-msg.success { color: #1e7e4a; background: #eef8f2; }
.status-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 14px; }
.status-pill { font-size: 12px; padding: 3px 9px; border-radius: 12px; background: #f0f0f0; color: #777; }
.status-pill.on { background: #e8f4fd; color: #2471a3; }
.status-hint { font-size: 12px; color: var(--text-muted, #888); }
.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.form-grid label { display: flex; flex-direction: column; gap: 6px; font-size: 12px; color: var(--text-secondary, #555); }
.form-grid input { padding: 9px 10px; border: 1px solid var(--border-color, #ddd); border-radius: 4px; background: var(--input-bg, #fff); color: var(--text-primary, #333); }
.qr-preview { margin-top: 14px; display: flex; align-items: center; gap: 14px; padding: 12px; border: 1px dashed var(--border-color, #ddd); border-radius: 6px; }
.qr-link-box { display: flex; flex-direction: column; gap: 6px; }
.qr-link-box a { color: #3498db; font-size: 13px; text-decoration: none; }
.qr-link-box p { font-size: 12px; color: var(--text-muted, #888); }
.qr-preview img { width: 110px; height: 110px; object-fit: contain; background: #fff; }
.qr-preview p { margin: 0; font-size: 12px; color: var(--text-muted, #888); line-height: 1.6; }
.actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin-top: 16px; }
.btn-primary, .btn-secondary { padding: 8px 16px; border-radius: 4px; border: none; cursor: pointer; font-size: 13px; }
.btn-primary { background: #3498db; color: #fff; }
.btn-secondary { background: #ecf0f1; color: #333; }
button:disabled { opacity: 0.55; cursor: not-allowed; }
.hint { font-size: 12px; color: var(--text-muted, #888); }
.bind-box { margin-top: 20px; padding: 14px 16px; border-radius: 6px; background: var(--bg-tertiary, #f8f9fa); }
.bind-box h4 { margin: 0 0 8px; font-size: 14px; }
.bind-box > p { margin: 0 0 10px; font-size: 12px; line-height: 1.6; color: var(--text-muted, #888); }
.bind-code { font-size: 13px; font-weight: 600; color: #2471a3; }
.binding-list { margin-top: 10px; border-top: 1px solid var(--border-color, #eee); }
.binding-row { display: flex; gap: 12px; flex-wrap: wrap; padding: 8px 0; border-bottom: 1px solid var(--border-color, #eee); font-size: 12px; }
.help-box { margin-top: 20px; padding: 14px 16px; border-radius: 6px; background: var(--bg-tertiary, #f8f9fa); }
.capability-box { margin-top: 20px; padding: 14px 16px; border: 1px solid var(--border-color, #e8e8e8); border-radius: 6px; background: var(--bg-tertiary, #f8f9fa); }
.capability-box h4 { margin: 0 0 8px; font-size: 13px; }
.capability-box ul { margin: 0; padding-left: 20px; color: var(--text-secondary, #666); font-size: 12px; line-height: 1.75; }
.capability-box li + li { margin-top: 3px; }
.help-box h4 { margin: 0 0 8px; font-size: 13px; }
.help-box ol { margin: 0; padding-left: 20px; font-size: 12px; line-height: 1.8; color: var(--text-secondary, #666); }
@media (max-width: 640px) { .form-grid { grid-template-columns: 1fr; } .panel-header { flex-direction: column; } }
</style>
