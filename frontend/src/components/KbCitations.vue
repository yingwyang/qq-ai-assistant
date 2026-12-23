<template>
  <div class="kb-citations">
    <span>群记录</span>
    <button v-for="(item, index) in citations" :key="item.messageId" type="button"
            class="kb-citation" :aria-expanded="selected === item.messageId"
            :title="[item.sender, item.sendTime, '#' + item.messageId].filter(Boolean).join(' · ')"
            @click="toggle(item.messageId)">
      [{{ index + 1 }}] {{ item.sender || '群成员' }}
    </button>
    <div v-if="selected" role="status" class="kb-original">
      <span v-if="loading">正在核对原消息…</span>
      <span v-else-if="notice">{{ notice }}</span>
      <template v-else-if="original">
        <div class="kb-origin">{{ original.sender }} · {{ original.sendTime }} · #{{ original.messageId }}</div>
        <div class="kb-text">{{ original.content }}</div>
      </template>
    </div>
  </div>
</template>

<script setup>
import { onUnmounted, ref, watch } from 'vue';
import { messageApi } from '../services/api';

const props = defineProps({ citations: Array, groupId: String, selfQq: String });
const selected = ref(null);
const original = ref(null);
const loading = ref(false);
const notice = ref('');
let seq = 0;

function reset() {
  seq++;
  selected.value = null;
  original.value = null;
  notice.value = '';
  loading.value = false;
}
watch(() => [props.groupId, props.selfQq, props.citations], reset);
onUnmounted(reset);

async function toggle(id) {
  const close = selected.value === id;
  reset();
  if (close || !id || !props.groupId || !props.selfQq) return;
  const current = seq;
  selected.value = id;
  loading.value = true;
  try {
    const result = await messageApi.getEvidence(props.groupId, props.selfQq, id);
    if (seq !== current) return;
    if (String(result?.messageId) !== String(id)) {
      notice.value = '原消息已不可用';
      return;
    }
    original.value = result;
    const el = document.getElementById('msg-' + id);
    if (el) {
      el.scrollIntoView({ behavior: 'smooth', block: 'center' });
      el.animate([{ outline: '2px solid var(--accent, currentColor)' }, { outline: '2px solid transparent' }], 2500);
    }
  } catch (error) {
    if (seq === current) notice.value = [403, 404].includes(error.status)
      ? '原消息已不可用或无权查看' : '读取原消息失败，请稍后重试';
  } finally {
    if (seq === current) loading.value = false;
  }
}
</script>

<style scoped>
.kb-citations {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
  font-size: 12px;
}
.kb-citation {
  padding: 3px 7px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: color-mix(in srgb, currentColor 8%, transparent);
  color: inherit;
  font: inherit;
  cursor: pointer;
  max-width: min(180px, 100%);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.kb-citation:hover, .kb-citation[aria-expanded="true"] { outline: 1px solid currentColor; }
.kb-original {
  flex-basis: 100%;
  min-width: 0;
  padding: 4px 10px;
  border-inline-start: 2px solid var(--accent, currentColor);
  overflow-wrap: anywhere;
  line-height: 1.6;
}
.kb-origin { font-variant-numeric: tabular-nums; }
.kb-text {
  margin-top: 4px;
  font-size: 14px;
  white-space: pre-wrap;
  max-height: 14em;
  overflow: auto;
}
</style>
