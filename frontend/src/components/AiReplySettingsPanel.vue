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
        黑名单优先；白名单为空表示不限制，非空时只允许白名单内的对象。群名单只作用于群聊；
        人名单同时作用于私聊对方和群聊发送者。每个名单最多 50 个。
      </p>

      <div class="id-lists">
        <div v-for="field in listFields" :key="field.key" class="id-list-card">
          <div class="id-list-title">{{ field.title }}</div>
          <p class="id-list-desc">{{ field.desc }}</p>

          <div v-if="parseIds(config[field.key]).length" class="id-cards">
            <span v-for="id in parseIds(config[field.key])" :key="id" class="id-card">
              <span class="id-card-text">{{ id }}</span>
              <button
                type="button"
                class="id-card-remove"
                :title="'移除 ' + id"
                :aria-label="'移除 ' + id"
                @click="removeId(field.key, id)"
              >×</button>
            </span>
          </div>

          <div class="id-add-zone">
            <template v-if="editingKey !== field.key">
              <button type="button" class="id-add-trigger" @click="startAdd(field.key)">
                ＋ {{ field.addLabel }}
              </button>
            </template>
            <template v-else>
              <input
                ref="addInput"
                v-model.trim="draft"
                class="id-add-input"
                type="text"
                inputmode="numeric"
                :placeholder="field.placeholder"
                @keyup.enter="confirmAdd(field.key)"
                @keyup.esc="cancelAdd"
              />
              <button type="button" class="id-add-ok" @click="confirmAdd(field.key)">添加</button>
              <button type="button" class="id-add-cancel" @click="cancelAdd">取消</button>
            </template>
          </div>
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
import { ref, reactive, computed, nextTick, onMounted } from 'vue';
import { aiReplyApi } from '../services/api';
import { showToast } from '../components/Toast.vue';

const FIELDS = ['enabled', 'privateEnabled', 'groupEnabled',
  'groupWhitelist', 'groupBlacklist', 'userWhitelist', 'userBlacklist'];

const LIST_FIELDS = [
  {
    key: 'groupWhitelist', title: '群白名单',
    desc: '未设置时允许所有群；设置后仅允许白名单内的群触发自动回复，最多 50 个。',
    addLabel: '添加群号', placeholder: '输入群号，回车添加',
  },
  {
    key: 'groupBlacklist', title: '群黑名单',
    desc: '黑名单内的群不会触发自动回复；黑名单优先于白名单，最多 50 个。',
    addLabel: '添加群号', placeholder: '输入群号，回车添加',
  },
  {
    key: 'userWhitelist', title: '人白名单',
    desc: '未设置时允许所有人；设置后仅允许白名单内 QQ（私聊/群聊发送者）触发，最多 50 个。',
    addLabel: '添加 QQ 号', placeholder: '输入 QQ 号，回车添加',
  },
  {
    key: 'userBlacklist', title: '人黑名单',
    desc: '黑名单内的 QQ 不触发自动回复（优先于白名单），最多 50 个。',
    addLabel: '添加 QQ 号', placeholder: '输入 QQ 号，回车添加',
  },
];

const MAX_IDS = 50;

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
    const editingKey = ref('');
    const draft = ref('');
    const addInput = ref(null);

    const parseIds = (raw) => {
      if (!raw) return [];
      return [...new Set(String(raw).split(/[,，;；\s]+/).map(s => s.trim()).filter(Boolean))];
    };
    const writeIds = (key, ids) => {
      config[key] = ids.join(',');
    };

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

    const startAdd = async (key) => {
      editingKey.value = key;
      draft.value = '';
      await nextTick();
      const el = Array.isArray(addInput.value) ? addInput.value[0] : addInput.value;
      if (el && el.focus) el.focus();
    };

    const cancelAdd = () => {
      editingKey.value = '';
      draft.value = '';
    };

    const confirmAdd = (key) => {
      const value = (draft.value || '').trim();
      if (!value) {
        showToast('请输入 QQ 号/群号', 'warning');
        return;
      }
      if (!/^\d{1,20}$/.test(value)) {
        showToast('只能输入数字 QQ 号/群号', 'warning');
        return;
      }
      const ids = parseIds(config[key]);
      if (ids.includes(value)) {
        showToast('该号码已在名单中', 'info');
        cancelAdd();
        return;
      }
      if (ids.length >= MAX_IDS) {
        showToast(`最多只能添加 ${MAX_IDS} 个`, 'warning');
        return;
      }
      writeIds(key, [...ids, value]);
      cancelAdd();
    };

    const removeId = (key, id) => {
      writeIds(key, parseIds(config[key]).filter(x => x !== id));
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

    return {
      config, loading, saving, dirty, lastStatusAt,
      listFields: LIST_FIELDS, editingKey, draft, addInput,
      parseIds, loadConfig, startAdd, cancelAdd, confirmAdd, removeId,
      saveConfig, reset,
    };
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

/* 名单卡片：参考「服务器 IP 白名单」样式 */
.id-lists { display: flex; flex-direction: column; gap: 14px; margin-bottom: 16px; }
.id-list-card {
  border: 1px solid var(--border-color, #e5e7eb);
  border-radius: 12px;
  padding: 14px 16px;
  background: var(--card-bg, #fff);
}
.id-list-title { font-size: 14px; font-weight: 600; color: var(--text-primary, #4b5563); margin-bottom: 4px; }
.id-list-desc { font-size: 12px; color: var(--text-muted, #6b7280); margin: 0 0 12px 0; line-height: 1.6; }
.id-cards { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; }
.id-card {
  display: inline-flex; align-items: center; gap: 6px;
  padding: 5px 8px 5px 10px;
  border: 1px solid var(--border-color, #e5e7eb);
  border-radius: 8px;
  background: var(--bg-tertiary, #f9fafb);
  font-size: 13px; color: var(--text-primary, #374151);
}
.id-card-remove {
  display: inline-flex; align-items: center; justify-content: center;
  width: 18px; height: 18px; padding: 0;
  border: none; border-radius: 50%;
  background: transparent; color: #9ca3af;
  font-size: 15px; line-height: 1; cursor: pointer;
}
.id-card-remove:hover { background: #fee2e2; color: #dc2626; }
.id-add-zone {
  display: flex; align-items: center; justify-content: center;
  min-height: 52px;
  border: 1px dashed var(--border-color, #d1d5db);
  border-radius: 10px;
  background: var(--bg-tertiary, #fafafa);
  padding: 8px 12px;
}
.id-add-trigger {
  display: inline-flex; align-items: center; justify-content: center; gap: 6px;
  width: 100%; height: 36px;
  border: none; background: transparent; color: #4b5563;
  font-size: 13px; cursor: pointer;
}
.id-add-trigger:hover { color: #111827; }
.id-add-input {
  flex: 1; min-width: 0; height: 36px;
  padding: 6px 10px;
  border: 1px solid var(--border-color, #d1d5db);
  border-radius: 7px;
  font-size: 13px;
  background: var(--input-bg, #fff);
  color: var(--text-primary, #333);
}
.id-add-ok, .id-add-cancel {
  height: 36px; padding: 0 12px; margin-left: 8px;
  border: 1px solid var(--border-color, #d1d5db); border-radius: 7px;
  background: var(--input-bg, #fff); color: #374151; font-size: 13px; cursor: pointer;
}
.id-add-ok { border-color: #4f46e5; color: #4f46e5; }
.id-add-ok:hover { background: #eef2ff; }
.ai-actions { display: flex; gap: 12px; }
@media (max-width: 760px) {
  .panel-head { flex-direction: column; }
}
</style>
