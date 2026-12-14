<template>
  <div class="ai-reply-panel">
    <div class="panel-head">
      <div>
        <h2>AI 自动回复</h2>
        <p class="panel-sub">配置 QQ 私聊 / 群聊的 AI 自动回复开关，以及群、人白黑名单</p>
      </div>
      <button class="btn-refresh" :disabled="loading" @click="loadConfig">
        {{ loading ? '刷新中...' : '刷新配置' }}
      </button>
    </div>

    <div class="section-card">
      <div class="section-card-header">
        <h4>功能开关</h4>
        <span class="ai-settings-note">保存后立即生效，无需重启后端 · 状态于 {{ lastStatusAt || '—' }} 更新</span>
      </div>
      <p class="ai-desc">
        总开关默认关闭；打开后还需开启对应场景（私聊 / 群聊）并满足白黑名单才会自动回复。
        群聊仅当群成员 <b>@机器人</b> 时触发，其他群消息不会触发。
      </p>
      <div class="switch-list">
        <label class="switch-row">
          <input type="checkbox" v-model="config.enabled" />
          <span class="switch-text">
            <b>总开关</b>
            <em>关闭时私聊和群聊自动回复都不触发</em>
          </span>
        </label>
        <label class="switch-row">
          <input type="checkbox" v-model="config.privateEnabled" />
          <span class="switch-text">
            <b>私聊自动回复</b>
            <em>对方发来 QQ 私信时，生成回复并回发</em>
          </span>
        </label>
        <label class="switch-row">
          <input type="checkbox" v-model="config.groupEnabled" />
          <span class="switch-text">
            <b>群聊自动回复</b>
            <em>群成员 @机器人 时，带群历史片段生成回复并发送到群</em>
          </span>
        </label>
      </div>
      <p class="ai-summary-line">
        当前状态：总开关 <b :class="config.enabled ? 'on' : 'off'">{{ config.enabled ? '开启' : '关闭' }}</b>
        · 私聊 <b :class="config.privateEnabled ? 'on' : 'off'">{{ config.privateEnabled ? '开启' : '关闭' }}</b>
        · 群聊 <b :class="config.groupEnabled ? 'on' : 'off'">{{ config.groupEnabled ? '开启' : '关闭' }}</b>
      </p>
    </div>

    <div class="section-card" style="margin-top: 16px;">
      <div class="section-card-header">
        <h4>
          白名单 / 黑名单
          <span v-if="dirty" class="dirty-badge">有未保存修改</span>
        </h4>
      </div>
      <p class="ai-desc">
        多个 QQ 号/群号用逗号、空格或换行分隔，仅支持数字。<b>黑名单优先</b>；白名单为空表示不限制，非空时只允许白名单内的对象。
        群名单只作用于群聊；人名单同时作用于私聊对方和群聊发送者。
      </p>

      <div class="list-grid">
        <div class="ai-field">
          <label>群白名单（群号）</label>
          <textarea v-model.trim="config.groupWhitelist" rows="3" placeholder="如 1082243522，多个用逗号分隔"></textarea>
        </div>
        <div class="ai-field">
          <label>群黑名单（群号）</label>
          <textarea v-model.trim="config.groupBlacklist" rows="3" placeholder="黑名单内的群不会自动回复"></textarea>
        </div>
        <div class="ai-field">
          <label>人白名单（QQ 号）</label>
          <textarea v-model.trim="config.userWhitelist" rows="3" placeholder="只回复这些人的私聊/群消息"></textarea>
        </div>
        <div class="ai-field">
          <label>人黑名单（QQ 号）</label>
          <textarea v-model.trim="config.userBlacklist" rows="3" placeholder="黑名单内的人不回复（优先于白名单）"></textarea>
        </div>
      </div>

      <div class="ai-actions">
        <button class="btn-action primary" :disabled="saving || !dirty" @click="saveConfig">
          {{ saving ? '保存中...' : '保存配置' }}
        </button>
        <button class="btn-action" :disabled="saving || !dirty" @click="reset">撤销修改</button>
      </div>
    </div>
  </div>
</template>

<script>
import { ref, reactive, computed, onMounted } from 'vue';
import { aiReplyApi } from '../services/api';
import { showToast } from '../components/Toast.vue';

const FIELDS = ['enabled', 'privateEnabled', 'groupEnabled',
  'groupWhitelist', 'groupBlacklist', 'userWhitelist', 'userBlacklist'];

function emptyConfig() {
  return {
    enabled: false, privateEnabled: false, groupEnabled: false,
    groupWhitelist: '', groupBlacklist: '', userWhitelist: '', userBlacklist: '',
  };
}

export default {
  name: 'AiReplySettingsPanel',
  setup() {
    const config = reactive(emptyConfig());
    const original = ref('');
    const loading = ref(false);
    const saving = ref(false);
    const lastStatusAt = ref('');

    const snapshot = () => JSON.stringify(FIELDS.reduce((acc, k) => {
      acc[k] = config[k];
      return acc;
    }, {}));
    const dirty = computed(() => snapshot() !== original.value);

    const apply = (data) => {
      const src = data || {};
      FIELDS.forEach((k) => {
        config[k] = k.endsWith('Whitelist') || k.endsWith('Blacklist')
          ? (src[k] || '') : !!src[k];
      });
      original.value = snapshot();
    };

    const loadConfig = async () => {
      loading.value = true;
      try {
        const res = await aiReplyApi.getConfig();
        apply(res);
        lastStatusAt.value = new Date().toLocaleTimeString('zh-CN');
      } catch (e) {
        showToast(e?.message || '获取 AI 回复配置失败', 'error');
      } finally {
        loading.value = false;
      }
    };

    const saveConfig = async () => {
      if (!dirty.value || saving.value) return;
      saving.value = true;
      try {
        const payload = {};
        FIELDS.forEach((k) => { payload[k] = config[k]; });
        const res = await aiReplyApi.updateConfig(payload);
        apply(res);
        lastStatusAt.value = new Date().toLocaleTimeString('zh-CN');
        showToast('AI 自动回复配置已保存并生效', 'success');
      } catch (e) {
        showToast(e?.message || '保存失败', 'error');
      } finally {
        saving.value = false;
      }
    };

    const reset = () => {
      try { apply(JSON.parse(original.value)); } catch (e) { apply(emptyConfig()); }
    };

    onMounted(loadConfig);

    return { config, loading, saving, dirty, lastStatusAt, loadConfig, saveConfig, reset };
  },
};
</script>

<style scoped>
.ai-reply-panel { max-width: 980px; }
.panel-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; margin-bottom: 14px; }
.panel-head h2 { margin: 0 0 4px 0; font-size: 18px; color: var(--text-primary, #333); }
.panel-sub { margin: 0; font-size: 12.5px; color: var(--text-muted, #888); }
.btn-refresh { padding: 6px 12px; border: 1px solid var(--border-color, #d8dee9); border-radius: 6px; background: var(--bg-tertiary, #fff); color: var(--text-secondary, #555); font-size: 12.5px; cursor: pointer; white-space: nowrap; }
.ai-desc { font-size: 13px; color: var(--text-muted, #888); margin: 0 0 14px 0; line-height: 1.7; }
.ai-settings-note { font-size: 11.5px; color: var(--text-muted, #999); }
.switch-list { display: flex; flex-direction: column; gap: 10px; }
.switch-row { display: flex; align-items: flex-start; gap: 10px; padding: 10px 12px; border: 1px solid var(--border-color, #eceff3); border-radius: 8px; background: var(--bg-tertiary, #f8f9fa); cursor: pointer; }
.switch-row input[type="checkbox"] { margin-top: 2px; }
.switch-text { display: flex; flex-direction: column; gap: 3px; }
.switch-text b { font-size: 13px; color: var(--text-primary, #333); }
.switch-text em { font-style: normal; font-size: 12px; color: var(--text-muted, #888); }
.ai-summary-line { margin: 12px 0 0 0; font-size: 12.5px; color: var(--text-secondary, #666); }
.on { color: #16a34a; }
.off { color: #dc2626; }
.dirty-badge { font-size: 11px; font-weight: 400; color: #b45309; background: #fef3c7; padding: 1px 6px; border-radius: 6px; }
.list-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px 16px; margin-bottom: 14px; }
.ai-field { display: flex; flex-direction: column; gap: 5px; }
.ai-field label { font-size: 12px; color: var(--text-secondary, #666); }
.ai-field textarea { padding: 7px 10px; border: 1px solid var(--border-color, #d8dee9); border-radius: 6px; background: var(--input-bg, #fff); color: var(--text-primary, #333); font-size: 13px; resize: vertical; min-height: 70px; }
.ai-actions { display: flex; gap: 12px; }
@media (max-width: 760px) {
  .list-grid { grid-template-columns: 1fr; }
  .panel-head { flex-direction: column; }
}
</style>
