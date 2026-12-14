<template>
  <div class="ai-reply-panel">
    <div class="panel-head">
      <div>
        <h2>QQ 自动回复设置</h2>
        <p class="panel-sub">改完点最下面的「保存设置」就行。</p>
      </div>
      <button class="btn-refresh" :disabled="loading" @click="loadConfig">
        {{ loading ? '读取中...' : '重新读取' }}
      </button>
    </div>

    <!-- 1. 开关 -->
    <div class="section-card step-card">
      <div class="step-title"><span class="step-num">1</span> 什么时候自动回复？</div>

      <div class="switch-list">
        <label class="switch-row main-switch">
          <input type="checkbox" v-model="config.enabled" />
          <span class="switch-text">
            <b>打开 QQ 自动回复 <span class="switch-state" :class="config.enabled ? 'on' : 'off'">{{ config.enabled ? '已打开' : '已关闭' }}</span></b>
            <em>关掉后，下面全部不回复</em>
          </span>
        </label>
        <label class="switch-row" :class="{ dim: !config.enabled }">
          <input type="checkbox" v-model="config.privateEnabled" :disabled="!config.enabled" />
          <span class="switch-text">
            <b>私聊自动回复</b>
            <em>别人私聊时自动回复</em>
          </span>
        </label>
        <label class="switch-row" :class="{ dim: !config.enabled }">
          <input type="checkbox" v-model="config.groupEnabled" :disabled="!config.enabled" />
          <span class="switch-text">
            <b>群聊自动回复</b>
            <em>群成员 @机器人 时自动回复</em>
          </span>
        </label>
      </div>
    </div>

    <!-- 2. 名单 -->
    <div class="section-card step-card">
      <div class="step-title">
        <span class="step-num">2</span> 哪些群 / 哪些人
        <span class="optional">可不填</span>
      </div>
      <p class="rule-hint">不填 = 不限制 · 黑名单优先 · 每个名单最多 50 个</p>

      <details class="help-box">
        <summary>群号 / QQ 号怎么找？</summary>
        <p>群号：打开 QQ 群 → 右上角「设置」→ 群资料。QQ 号：点对方头像 → 资料卡。</p>
      </details>

      <div class="id-lists">
        <div v-for="field in listFields" :key="field.key" class="id-list-card" :class="field.tone">
          <div class="id-list-head">
            <div class="id-list-title">
              {{ field.title }}
              <span class="alias-tag">{{ field.alias }}</span>
            </div>
            <span class="tone-badge" :class="field.tone">{{ field.tone === 'allow' ? '会回复' : '不回复' }}</span>
          </div>

          <div v-if="parseIds(config[field.key]).length" class="id-cards">
            <span v-for="id in parseIds(config[field.key])" :key="id" class="id-card">
              <span>{{ id }}</span>
              <button
                type="button"
                class="id-card-remove"
                :title="'删除 ' + id"
                :aria-label="'删除 ' + id"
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
    </div>

    <!-- 3. 保存 -->
    <div class="section-card step-card">
      <div class="step-title"><span class="step-num">3</span> 保存</div>
      <div class="ai-actions">
        <button class="btn-action primary" :disabled="saving || !dirty" @click="saveConfig">
          {{ saving ? '正在保存...' : '保存设置' }}
        </button>
        <button v-if="dirty" class="btn-action" :disabled="saving" @click="reset">撤销修改</button>
        <span v-if="dirty" class="dirty-tip">有修改还没保存</span>
        <span v-else-if="savedOnce" class="saved-tip">已保存，马上生效</span>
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
    key: 'groupWhitelist', title: '只回复这些群', alias: '群白名单', tone: 'allow',
    addLabel: '添加群号', placeholder: '输入群号，按回车',
  },
  {
    key: 'groupBlacklist', title: '这些群不回复', alias: '群黑名单', tone: 'deny',
    addLabel: '添加群号', placeholder: '输入群号，按回车',
  },
  {
    key: 'userWhitelist', title: '只回复这些人', alias: '人白名单', tone: 'allow',
    addLabel: '添加 QQ 号', placeholder: '输入 QQ 号，按回车',
  },
  {
    key: 'userBlacklist', title: '这些人不回复', alias: '人黑名单', tone: 'deny',
    addLabel: '添加 QQ 号', placeholder: '输入 QQ 号，按回车',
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
    const savedOnce = ref(false);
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
        apply(await aiReplyApi.getConfig());
        savedOnce.value = false;
      } catch (e) {
        showToast(e?.message || '读取失败，请稍后再试', 'error');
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
      if (!value) return;
      if (!/^\d{1,20}$/.test(value)) {
        showToast('只能填数字号码，比如群号 1082243522', 'warning');
        return;
      }
      const ids = parseIds(config[key]);
      if (ids.includes(value)) {
        showToast('这个号码已经填过了', 'info');
        cancelAdd();
        return;
      }
      if (ids.length >= MAX_IDS) {
        showToast(`最多填 ${MAX_IDS} 个号码`, 'warning');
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
        apply(await aiReplyApi.updateConfig(payload));
        savedOnce.value = true;
        showToast('已保存', 'success');
      } catch (e) {
        showToast(e?.message || '保存失败，请稍后再试', 'error');
      } finally {
        saving.value = false;
      }
    };

    const reset = () => {
      try { apply(JSON.parse(original.value)); } catch (e) { apply(emptyConfig()); }
    };

    onMounted(loadConfig);

    return {
      config, loading, saving, dirty, savedOnce,
      listFields: LIST_FIELDS, editingKey, draft, addInput,
      parseIds, loadConfig, startAdd, cancelAdd, confirmAdd, removeId,
      saveConfig, reset,
    };
  },
};
</script>

<style scoped>
/* 与用户中心一致：卡片/标题/按钮样式全部在本组件内定义（父级 scoped 样式不会作用到子组件内部） */
.ai-reply-panel { width: 100%; }
.section-card {
  background: var(--card-bg, #fff);
  border-radius: 8px;
  padding: 20px;
  box-shadow: 0 2px 8px var(--card-shadow, rgba(0, 0, 0, 0.06));
}
.section-card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 15px;
}
.btn-action {
  padding: 8px 16px;
  border: 1px solid var(--border-color, #dcdfe6);
  border-radius: 6px;
  background: var(--card-bg, #fff);
  color: var(--text-secondary, #555);
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s;
}
.btn-action:hover:not(:disabled) { border-color: #3498db; color: #3498db; }
.btn-action:disabled { opacity: 0.55; cursor: not-allowed; }
.btn-action.primary { background: #3498db; border-color: #3498db; color: #fff; }
.btn-action.primary:hover:not(:disabled) { background: #2980b9; border-color: #2980b9; color: #fff; }

.panel-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; margin-bottom: 14px; }
.panel-head h2 { margin: 0 0 4px 0; font-size: 19px; color: var(--text-primary, #333); }
.panel-sub { margin: 0; font-size: 13px; color: var(--text-muted, #888); line-height: 1.6; }
.btn-refresh {
  padding: 8px 14px;
  border: 1px solid var(--border-color, #dcdfe6);
  border-radius: 6px;
  background: var(--card-bg, #fff);
  color: var(--text-secondary, #555);
  font-size: 13px;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.15s;
}
.btn-refresh:hover:not(:disabled) { border-color: #3498db; color: #3498db; }
.btn-refresh:disabled { opacity: 0.55; cursor: not-allowed; }

.step-card { margin-bottom: 16px; }
.step-title {
  display: flex; align-items: center; flex-wrap: wrap; gap: 8px;
  font-size: 15px; font-weight: 600; color: var(--text-primary, #333); margin-bottom: 12px;
}
.step-num {
  display: inline-flex; align-items: center; justify-content: center;
  width: 22px; height: 22px; border-radius: 50%;
  background: #3498db; color: #fff; font-size: 12px; font-weight: 600;
}
.optional { font-size: 12px; font-weight: 400; color: var(--text-muted, #999); }
.rule-hint { margin: -4px 0 12px 0; font-size: 12px; color: var(--text-muted, #888); }

.switch-list { display: flex; flex-direction: column; gap: 10px; }
.switch-row {
  display: flex; align-items: flex-start; gap: 10px;
  padding: 11px 12px;
  border: 1px solid var(--border-color, #eceff3);
  border-radius: 8px;
  background: var(--bg-tertiary, #f8f9fa);
  cursor: pointer;
}
.switch-row.main-switch { border-color: var(--accent-color, #3498db); background: var(--bg-primary, #f5f7fa); }
.switch-row.dim { opacity: 0.55; }
.switch-row input[type="checkbox"] { margin-top: 3px; width: 16px; height: 16px; accent-color: #3498db; }
.switch-text { display: flex; flex-direction: column; gap: 3px; }
.switch-text b { font-size: 13.5px; color: var(--text-primary, #333); }
.switch-text em { font-style: normal; font-size: 12px; color: var(--text-muted, #888); line-height: 1.5; }
.switch-state { font-size: 11.5px; font-weight: 500; margin-left: 6px; }
.on { color: #16a34a; }
.off { color: #dc2626; }

.help-box {
  margin-bottom: 12px;
  border: 1px solid var(--border-color, #d6eaf8);
  background: var(--bg-tertiary, #f0f8ff);
  border-radius: 8px;
  padding: 8px 12px;
  font-size: 12.5px;
  color: var(--text-secondary, #555);
}
.help-box summary { cursor: pointer; color: var(--accent-color, #2980b9); font-weight: 500; }
.help-box p { margin: 6px 0 2px 0; line-height: 1.7; color: var(--text-secondary, #555); }

.id-lists { display: flex; flex-direction: column; gap: 12px; }
.id-list-card {
  border: 1px solid var(--border-color, #e5e7eb);
  border-radius: 10px;
  padding: 12px 14px;
  background: var(--card-bg, #fff);
}
.id-list-card.allow { border-left: 3px solid #22c55e; }
.id-list-card.deny { border-left: 3px solid #ef4444; }
.id-list-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 8px; }
.id-list-title { font-size: 14px; font-weight: 600; color: var(--text-primary, #333); }
.alias-tag { font-size: 11px; font-weight: 400; color: var(--text-muted, #999); margin-left: 4px; }
.tone-badge { font-size: 11px; padding: 2px 8px; border-radius: 10px; white-space: nowrap; }
.tone-badge.allow { background: #dcfce7; color: #15803d; }
.tone-badge.deny { background: #fee2e2; color: #b91c1c; }
.id-cards { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 8px; }
.id-card {
  display: inline-flex; align-items: center; gap: 6px;
  padding: 5px 8px 5px 10px;
  border: 1px solid var(--border-color, #e5e7eb);
  border-radius: 8px;
  background: var(--bg-tertiary, #f9fafb);
  font-size: 13px;
  color: var(--text-primary, #374151);
}
.id-card-remove {
  display: inline-flex; align-items: center; justify-content: center;
  width: 18px; height: 18px; padding: 0;
  border: none; border-radius: 50%;
  background: transparent; color: var(--text-muted, #9ca3af);
  font-size: 15px; line-height: 1; cursor: pointer;
}
.id-card-remove:hover { background: rgba(231, 76, 60, 0.15); color: #e74c3c; }
.id-add-zone {
  display: flex; align-items: center; justify-content: center;
  min-height: 44px;
  border: 1px dashed var(--border-color, #d1d5db);
  border-radius: 8px;
  background: var(--bg-tertiary, #fafafa);
  padding: 6px 10px;
}
.id-add-trigger {
  display: inline-flex; align-items: center; justify-content: center; gap: 6px;
  width: 100%; height: 32px;
  border: none; background: transparent;
  color: var(--text-secondary, #555);
  font-size: 13px; cursor: pointer;
}
.id-add-trigger:hover { color: var(--accent-color, #3498db); }
.id-add-input {
  flex: 1; min-width: 0; height: 32px;
  padding: 6px 10px;
  border: 1px solid var(--border-color, #d1d5db);
  border-radius: 6px;
  font-size: 13px;
  background: var(--input-bg, #fff);
  color: var(--text-primary, #333);
}
.id-add-ok, .id-add-cancel {
  height: 32px; padding: 0 12px; margin-left: 8px;
  border: 1px solid var(--border-color, #d1d5db);
  border-radius: 6px;
  background: var(--card-bg, #fff);
  color: var(--text-secondary, #555);
  font-size: 13px; cursor: pointer;
}
.id-add-ok { border-color: #3498db; color: #3498db; }
.id-add-ok:hover { background: rgba(52, 152, 219, 0.1); }

.ai-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
.dirty-tip { font-size: 12px; color: var(--text-muted, #999); }
.saved-tip { font-size: 12px; color: var(--success-color, #27ae60); }

/* 暗色主题：避免硬编码浅色底 */
.theme-dark .switch-row.main-switch { background: var(--bg-tertiary, #0f3460); }
.theme-dark .help-box { background: var(--bg-tertiary, #0f3460); }
.theme-dark .tone-badge.allow { background: rgba(34, 197, 94, 0.18); color: #4ade80; }
.theme-dark .tone-badge.deny { background: rgba(239, 68, 68, 0.18); color: #f87171; }
.theme-dark .id-add-zone { background: var(--bg-primary, #1a1a2e); }

@media (max-width: 760px) {
  .panel-head { flex-direction: column; }
}
</style>
