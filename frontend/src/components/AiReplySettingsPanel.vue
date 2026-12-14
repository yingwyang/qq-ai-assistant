<template>
  <div class="ai-reply-panel">
    <div class="panel-head">
      <div>
        <h2>QQ 自动回复设置</h2>
        <p class="panel-sub">不用懂技术，按下面三步勾选、填号码，最后点「保存设置」就可以了。</p>
      </div>
      <button class="btn-refresh" :disabled="loading" @click="loadConfig">
        {{ loading ? '读取中...' : '重新读取' }}
      </button>
    </div>

    <!-- 第一步：开关 -->
    <div class="section-card step-card">
      <div class="step-title"><span class="step-num">1</span> 什么时候自动回复？</div>
      <p class="ai-desc">先把总开关打开，再选择想让它在哪里回复。默认都是关闭的，不会自己乱发消息。</p>

      <div class="switch-list">
        <label class="switch-row main-switch">
          <input type="checkbox" v-model="config.enabled" />
          <span class="switch-text">
            <b>打开 QQ 自动回复 <span class="switch-state" :class="config.enabled ? 'on' : 'off'">{{ config.enabled ? '已打开' : '已关闭' }}</span></b>
            <em>这是总开关。关掉它，下面选了什么都不会自动回复。</em>
          </span>
        </label>

        <label class="switch-row" :class="{ dim: !config.enabled }">
          <input type="checkbox" v-model="config.privateEnabled" :disabled="!config.enabled" />
          <span class="switch-text">
            <b>别人私聊我时，自动回复</b>
            <em>有人给你发 QQ 私信，机器人会帮着回话。</em>
          </span>
        </label>

        <label class="switch-row" :class="{ dim: !config.enabled }">
          <input type="checkbox" v-model="config.groupEnabled" :disabled="!config.enabled" />
          <span class="switch-text">
            <b>群里有人的消息 @机器人 时，自动回复</b>
            <em>必须在群里 @ 机器人 才会回复，普通聊天不会打扰大家。</em>
          </span>
        </label>
      </div>
    </div>

    <!-- 第二步：名单 -->
    <div class="section-card step-card">
      <div class="step-title"><span class="step-num">2</span> 哪些群、哪些人可以回复？<span class="optional">（可以不填，不填就是默认全部可以）</span></div>

      <details class="help-box">
        <summary>不知道群号 / QQ 号在哪里看？点这里</summary>
        <ul>
          <li><b>群号：</b>打开 QQ 群 → 点右上角「≡」或「设置」→ 群资料页面上面的一串数字（例如 1082243522）。</li>
          <li><b>QQ 号：</b>点对方头像 → 资料卡里「QQ 号」后面的一串数字。</li>
          <li>填好号码后按<b>回车</b>就能加上；不想要了，点号码旁边的 <b>×</b> 就能删掉。</li>
        </ul>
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
          <p class="id-list-desc">{{ field.desc }}</p>

          <div v-if="parseIds(config[field.key]).length" class="id-cards">
            <span v-for="id in parseIds(config[field.key])" :key="id" class="id-card">
              <span class="id-card-text">{{ id }}</span>
              <button
                type="button"
                class="id-card-remove"
                :title="'删除 ' + id"
                :aria-label="'删除 ' + id"
                @click="removeId(field.key, id)"
              >×</button>
            </span>
          </div>
          <p v-else class="empty-hint">{{ field.emptyHint }}</p>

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
              <button type="button" class="id-add-ok" @click="confirmAdd(field.key)">填好了</button>
              <button type="button" class="id-add-cancel" @click="cancelAdd">算了</button>
            </template>
          </div>
        </div>
      </div>

      <p class="ai-desc tip-line">小提示：如果同一个号码既在「会回复」又在「不回复」里，以「不回复」为准；每个名单最多填 50 个号码。</p>
    </div>

    <!-- 第三步：确认保存 -->
    <div class="section-card step-card">
      <div class="step-title"><span class="step-num">3</span> 确认一下，然后保存</div>
      <div class="preview-box">
        <div class="preview-label">保存后会是这样：</div>
        <ul>
          <li v-for="(line, i) in previewLines" :key="i">{{ line }}</li>
        </ul>
      </div>
      <div class="ai-actions">
        <button class="btn-action primary save-btn" :disabled="saving || !dirty" @click="saveConfig">
          {{ saving ? '正在保存...' : (dirty ? '保存设置' : '已保存，无需再点') }}
        </button>
        <button class="btn-action" :disabled="saving || !dirty" @click="reset">不保存，恢复原样</button>
        <span v-if="dirty" class="dirty-tip">有修改还没保存</span>
      </div>
      <p class="saved-note">点「保存设置」后马上生效，不用重启任何东西。上次读取时间：{{ lastStatusAt || '—' }}</p>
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
    desc: '这里空着的时候，所有群都可以自动回复；填了号码，就只有这些群会回复。',
    emptyHint: '现在是空的：所有群都可以自动回复。',
    addLabel: '添加群号（选填）', placeholder: '输入群号，按回车也可以',
  },
  {
    key: 'groupBlacklist', title: '这些群不回复', alias: '群黑名单', tone: 'deny',
    desc: '填在这里的群，就算上面允许了，也不会自动回复。',
    emptyHint: '现在是空的：没有特别禁止的群。',
    addLabel: '添加不回复的群号（选填）', placeholder: '输入群号，按回车也可以',
  },
  {
    key: 'userWhitelist', title: '只回复这些人', alias: '人白名单', tone: 'allow',
    desc: '这里空着的时候，所有人都可以自动回复；填了 QQ 号后，只回复这些人（私聊和群聊都生效）。',
    emptyHint: '现在是空的：所有人都可以自动回复。',
    addLabel: '添加 QQ 号（选填）', placeholder: '输入 QQ 号，按回车也可以',
  },
  {
    key: 'userBlacklist', title: '这些人不回复', alias: '人黑名单', tone: 'deny',
    desc: '填在这里的 QQ 号，私聊和群聊都不会自动回复（即使也在上面的允许名单里）。',
    emptyHint: '现在是空的：没有特别禁止的人。',
    addLabel: '添加不回复的 QQ 号（选填）', placeholder: '输入 QQ 号，按回车也可以',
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

    /** 用大白话总结当前设置，方便小白确认会有什么效果 */
    const previewLines = computed(() => {
      if (!config.enabled) {
        return ['自动回复现在是关闭的：私聊和群里都不会自动回复。'];
      }
      const lines = [];
      lines.push(config.privateEnabled ? '私聊：别人发来消息时，会自动回复。' : '私聊：不会自动回复。');
      if (!config.groupEnabled) {
        lines.push('群聊：不会自动回复。');
      } else {
        const gw = parseIds(config.groupWhitelist);
        const gb = parseIds(config.groupBlacklist);
        let scope = '所有群';
        if (gb.length) scope += `（但群 ${gb.join('、')} 不回复）`;
        if (gw.length) scope = `只有群 ${gw.join('、')}${gb.length ? `（其中群 ${gb.join('、')} 仍不回复）` : ''}`;
        lines.push(`群聊：${scope}；有人 @机器人 时会自动回复。`);
      }
      const uw = parseIds(config.userWhitelist);
      const ub = parseIds(config.userBlacklist);
      if (uw.length) lines.push(`只有这些 QQ 号能触发回复：${uw.join('、')}（私聊和群聊都算）。`);
      if (ub.length) lines.push(`这些 QQ 号永远不会自动回复：${ub.join('、')}。`);
      if (!uw.length && !ub.length) lines.push('所有人（QQ 号）都可以触发回复。');
      return lines;
    });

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
        showToast(e?.message || '读取设置失败，请稍后再试', 'error');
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
        showToast('请先输入号码', 'warning');
        return;
      }
      if (!/^\d{1,20}$/.test(value)) {
        showToast('这里只能填数字，比如群号 1082243522 或 QQ 号 123456789', 'warning');
        return;
      }
      const ids = parseIds(config[key]);
      if (ids.includes(value)) {
        showToast('这个号码已经填过了，不用重复填', 'info');
        cancelAdd();
        return;
      }
      if (ids.length >= MAX_IDS) {
        showToast(`最多只能填 ${MAX_IDS} 个号码，已经满了`, 'warning');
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
        showToast('保存成功！新的设置马上生效', 'success');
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
      config, loading, saving, dirty, lastStatusAt,
      listFields: LIST_FIELDS, editingKey, draft, addInput,
      parseIds, previewLines, loadConfig, startAdd, cancelAdd, confirmAdd, removeId,
      saveConfig, reset,
    };
  },
};
</script>

<style scoped>
/* 与用户中心保持一致：卡片/标题/按钮全部在本组件内定义（父级 scoped 样式不会作用到子组件内部） */
.ai-reply-panel { width: 100%; }
.section-card {
  background: var(--card-bg, #fff);
  border-radius: 8px;
  padding: 20px;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06);
}
.section-card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 15px;
}
.section-card-header h4 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary, #333);
  display: flex;
  align-items: center;
  gap: 8px;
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
.btn-refresh { padding: 8px 14px; border: 1px solid var(--border-color, #dcdfe6); border-radius: 6px; background: var(--card-bg, #fff); color: var(--text-secondary, #555); font-size: 13px; cursor: pointer; white-space: nowrap; transition: all 0.15s; }
.btn-refresh:hover:not(:disabled) { border-color: #3498db; color: #3498db; }
.btn-refresh:disabled { opacity: 0.55; cursor: not-allowed; }
.step-card { margin-bottom: 16px; }
.step-title { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 15px; font-weight: 600; color: var(--text-primary, #333); margin-bottom: 8px; }
.step-num { display: inline-flex; align-items: center; justify-content: center; width: 22px; height: 22px; border-radius: 50%; background: #3498db; color: #fff; font-size: 12px; font-weight: 600; }
.optional { font-size: 12px; font-weight: 400; color: var(--text-muted, #999); }
.ai-desc { font-size: 13px; color: var(--text-muted, #888); margin: 0 0 12px 0; line-height: 1.7; }
.tip-line { margin-top: 12px; margin-bottom: 0; }
.switch-list { display: flex; flex-direction: column; gap: 10px; }
.switch-row { display: flex; align-items: flex-start; gap: 10px; padding: 11px 12px; border: 1px solid var(--border-color, #eceff3); border-radius: 8px; background: var(--bg-tertiary, #f8f9fa); cursor: pointer; }
.switch-row.main-switch { border-color: #aed6f1; background: #ebf5fb; }
.switch-row.dim { opacity: .55; }
.switch-row input[type="checkbox"] { margin-top: 3px; width: 16px; height: 16px; accent-color: #3498db; }
.switch-text { display: flex; flex-direction: column; gap: 3px; }
.switch-text b { font-size: 13.5px; color: var(--text-primary, #333); }
.switch-text em { font-style: normal; font-size: 12px; color: var(--text-muted, #888); line-height: 1.5; }
.switch-state { font-size: 11.5px; font-weight: 500; margin-left: 6px; }
.on { color: #16a34a; }
.off { color: #dc2626; }
.help-box { margin-bottom: 14px; border: 1px solid #d6eaf8; background: #f0f8ff; border-radius: 8px; padding: 9px 12px; font-size: 12.5px; color: var(--text-secondary, #555); }
.help-box summary { cursor: pointer; color: #2980b9; font-weight: 500; }
.help-box ul { margin: 8px 0 0 0; padding-left: 18px; line-height: 1.8; }
.id-lists { display: flex; flex-direction: column; gap: 14px; }
.id-list-card { border: 1px solid var(--border-color, #e5e7eb); border-radius: 12px; padding: 14px 16px; background: var(--card-bg, #fff); }
.id-list-card.allow { border-left: 3px solid #22c55e; }
.id-list-card.deny { border-left: 3px solid #ef4444; }
.id-list-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 4px; }
.id-list-title { font-size: 14px; font-weight: 600; color: var(--text-primary, var(--text-secondary, #555)); }
.alias-tag { font-size: 11px; font-weight: 400; color: #9ca3af; margin-left: 4px; }
.tone-badge { font-size: 11px; padding: 2px 8px; border-radius: 10px; white-space: nowrap; }
.tone-badge.allow { background: #dcfce7; color: #15803d; }
.tone-badge.deny { background: #fee2e2; color: #b91c1c; }
.id-list-desc { font-size: 12px; color: var(--text-muted, #6b7280); margin: 0 0 10px 0; line-height: 1.6; }
.empty-hint { font-size: 12px; color: #9ca3af; margin: 0 0 10px 0; }
.id-cards { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; }
.id-card { display: inline-flex; align-items: center; gap: 6px; padding: 5px 8px 5px 10px; border: 1px solid var(--border-color, #e5e7eb); border-radius: 8px; background: var(--bg-tertiary, #f9fafb); font-size: 13px; color: var(--text-primary, #374151); }
.id-card-remove { display: inline-flex; align-items: center; justify-content: center; width: 18px; height: 18px; padding: 0; border: none; border-radius: 50%; background: transparent; color: #9ca3af; font-size: 15px; line-height: 1; cursor: pointer; }
.id-card-remove:hover { background: #fee2e2; color: #dc2626; }
.id-add-zone { display: flex; align-items: center; justify-content: center; min-height: 50px; border: 1px dashed var(--border-color, #d1d5db); border-radius: 10px; background: var(--bg-tertiary, #fafafa); padding: 8px 12px; }
.id-add-trigger { display: inline-flex; align-items: center; justify-content: center; gap: 6px; width: 100%; height: 34px; border: none; background: transparent; color: var(--text-secondary, #555); font-size: 13px; cursor: pointer; }
.id-add-trigger:hover { color: #111827; }
.id-add-input { flex: 1; min-width: 0; height: 34px; padding: 6px 10px; border: 1px solid var(--border-color, #d1d5db); border-radius: 7px; font-size: 13px; background: var(--input-bg, #fff); color: var(--text-primary, #333); }
.id-add-ok, .id-add-cancel { height: 34px; padding: 0 12px; margin-left: 8px; border: 1px solid var(--border-color, #d1d5db); border-radius: 7px; background: var(--input-bg, #fff); color: #374151; font-size: 13px; cursor: pointer; }
.id-add-ok { border-color: #3498db; color: #3498db; }
.id-add-ok:hover { background: #ebf5fb; }
.preview-box { border-radius: 10px; background: #f0fdf4; border: 1px solid #bbf7d0; padding: 10px 14px; font-size: 13px; color: #166534; margin-bottom: 14px; }
.preview-label { font-weight: 600; margin-bottom: 4px; }
.preview-box ul { margin: 0; padding-left: 18px; line-height: 1.8; }
.ai-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; }
.save-btn { font-weight: 600; }
.dirty-tip { font-size: 12px; color: #b45309; }
.saved-note { margin: 10px 0 0 0; font-size: 12px; color: var(--text-muted, #999); }
@media (max-width: 760px) {
  .panel-head { flex-direction: column; }
}
</style>
