<template>
  <div ref="rootRef" class="model-picker" @keydown="onRootKeydown">
    <button
      ref="triggerRef"
      type="button"
      class="model-picker-trigger"
      :class="{ 'is-open': open }"
      :disabled="disabled || loading"
      aria-haspopup="listbox"
      :aria-expanded="open"
      :aria-controls="listId"
      :title="triggerTitle"
      @click="toggleMenu"
      @keydown.down.prevent.stop="openMenu"
      @keydown.up.prevent.stop="openMenu"
    >
      <span class="model-picker-value">{{ triggerLabel }}</span>
      <span v-if="selectedProvider" class="model-picker-provider">{{ selectedProvider }}</span>
      <svg class="model-picker-chevron" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <polyline points="6 9 12 15 18 9"></polyline>
      </svg>
    </button>

    <Transition name="model-picker-pop">
      <div v-if="open" class="model-picker-menu" role="presentation">
        <div class="model-picker-search-row">
          <Icon name="search" :size="14" />
          <input
            ref="searchRef"
            v-model="query"
            class="model-picker-search"
            type="text"
            role="combobox"
            aria-label="搜索模型"
            aria-autocomplete="list"
            :aria-expanded="open"
            :aria-controls="listId"
            :aria-activedescendant="activeOptionId"
            placeholder="搜索模型或提供商…"
            autocomplete="off"
            spellcheck="false"
          />
          <button v-if="query" type="button" class="model-picker-clear" title="清空搜索" aria-label="清空搜索" @click="clearQuery">
            <Icon name="close" :size="12" />
          </button>
        </div>

        <div :id="listId" ref="listRef" class="model-picker-list" role="listbox" aria-label="可用模型">
          <button
            v-if="missingIndex >= 0"
            :id="optionId(missingIndex)"
            type="button"
            role="option"
            class="model-picker-option is-missing"
            :class="{ 'is-active': activeIndex === missingIndex }"
            :data-option-index="missingIndex"
            :aria-selected="false"
            tabindex="-1"
            @mousedown.prevent
            @mouseenter="activeIndex = missingIndex"
            @click="choose(flatOptions[missingIndex])"
          >
            <span class="model-picker-option-name">{{ flatOptions[missingIndex].label }}</span>
            <Icon name="warning" :size="14" class="model-picker-warning" />
          </button>

          <button
            v-if="defaultIndex >= 0"
            :id="optionId(defaultIndex)"
            type="button"
            role="option"
            class="model-picker-option is-default"
            :class="{ 'is-active': activeIndex === defaultIndex, 'is-selected': !modelValue }"
            :data-option-index="defaultIndex"
            :aria-selected="!modelValue"
            tabindex="-1"
            @mousedown.prevent
            @mouseenter="activeIndex = defaultIndex"
            @click="choose(flatOptions[defaultIndex])"
          >
            <span class="model-picker-option-name">默认模型</span>
            <span class="model-picker-option-note">交给 AstrBot 自动选择</span>
            <Icon v-if="!modelValue" name="check" :size="14" class="model-picker-check" />
          </button>

          <template v-for="group in renderGroups" :key="group.key">
            <div class="model-picker-group" role="presentation">
              <span>{{ group.title }}</span>
              <span class="model-picker-group-count">{{ group.models.length }}</span>
            </div>
            <button
              v-for="m in group.models"
              :id="optionId(m.optionIndex)"
              :key="m.id"
              type="button"
              role="option"
              class="model-picker-option"
              :class="{ 'is-active': activeIndex === m.optionIndex, 'is-selected': modelValue === m.id }"
              :data-option-index="m.optionIndex"
              :aria-selected="modelValue === m.id"
              :title="m.id"
              tabindex="-1"
              @mousedown.prevent
              @mouseenter="activeIndex = m.optionIndex"
              @click="choose(flatOptions[m.optionIndex])"
            >
              <span class="model-picker-option-name">{{ m.label }}</span>
              <Icon v-if="modelValue === m.id" name="check" :size="14" class="model-picker-check" />
            </button>
          </template>

          <div v-if="!flatOptions.length" class="model-picker-empty">
            <Icon name="search" :size="20" />
            <span>没有匹配的模型</span>
            <small>试试其它模型名或提供商关键词</small>
          </div>
        </div>

        <div class="model-picker-footer" aria-hidden="true">
          <span><kbd>↑</kbd><kbd>↓</kbd> 选择</span>
          <span><kbd>Enter</kbd> 确认</span>
          <span><kbd>Esc</kbd> 关闭</span>
        </div>
      </div>
    </Transition>
  </div>
</template>

<script setup>
import { ref, computed, watch, nextTick, onMounted, onUnmounted } from 'vue';
import Icon from './Icon.vue';

const props = defineProps({
  modelValue: { type: String, default: '' },
  groups: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  disabled: { type: Boolean, default: false },
  missing: { type: Boolean, default: false },
  missingLabel: { type: String, default: '' }
});

const emit = defineEmits(['update:modelValue']);

const listId = 'model-picker-listbox';
const rootRef = ref(null);
const triggerRef = ref(null);
const searchRef = ref(null);
const listRef = ref(null);
const open = ref(false);
const query = ref('');
const activeIndex = ref(-1);

const normalizedQuery = computed(() => query.value.trim().toLowerCase());

const groupTitle = (group) => String(group.label || group.key || '')
  .replace(/\s*[（(]\d+[）)]\s*$/, '');

const displayGroups = computed(() => {
  const keyword = normalizedQuery.value;
  return (props.groups || []).map(group => {
    const title = groupTitle(group);
    const provider = `${group.key || ''} ${title}`.toLowerCase();
    const models = (group.models || []).filter(m => {
      if (!keyword) return true;
      return provider.includes(keyword)
        || String(m.label || '').toLowerCase().includes(keyword)
        || String(m.id || '').toLowerCase().includes(keyword)
        || String(m.fullName || '').toLowerCase().includes(keyword);
    });
    return { key: group.key, title, models };
  }).filter(group => group.models.length);
});

const flatOptions = computed(() => {
  const options = [];
  if (props.missing && props.modelValue) {
    options.push({
      key: '__missing__',
      value: props.modelValue,
      label: `${props.missingLabel || props.modelValue}（不在当前列表）`,
      missing: true
    });
  }
  if (!normalizedQuery.value) {
    options.push({ key: '__default__', value: '', label: '默认模型' });
  }
  for (const group of displayGroups.value) {
    for (const m of group.models) {
      options.push({
        key: `${group.key}:${m.id}`,
        value: m.id,
        label: m.label || m.id
      });
    }
  }
  return options;
});

const renderGroups = computed(() => {
  const indexByKey = new Map(flatOptions.value.map((o, i) => [o.key, i]));
  return displayGroups.value.map(group => ({
    key: group.key,
    title: group.title,
    models: group.models.map(m => ({
      ...m,
      optionIndex: indexByKey.get(`${group.key}:${m.id}`)
    }))
  }));
});

const missingIndex = computed(() => flatOptions.value.findIndex(o => o.key === '__missing__'));
const defaultIndex = computed(() => flatOptions.value.findIndex(o => o.key === '__default__'));

const selectedEntry = computed(() => {
  for (const group of props.groups || []) {
    const found = (group.models || []).find(m => m.id === props.modelValue);
    if (found) return { model: found, provider: groupTitle(group) };
  }
  return null;
});

const triggerLabel = computed(() => {
  if (!props.modelValue) return '默认模型';
  if (selectedEntry.value) return selectedEntry.value.model.label || selectedEntry.value.model.id;
  return props.missing
    ? `${props.missingLabel || props.modelValue}（不在当前列表）`
    : props.modelValue;
});

const selectedProvider = computed(() => selectedEntry.value?.provider || '');
const triggerTitle = computed(() => {
  if (!props.modelValue) return '当前使用默认模型，点击选择模型';
  const provider = selectedProvider.value ? ` · ${selectedProvider.value}` : '';
  return `当前模型：${triggerLabel.value}${provider}`;
});

const optionId = (index) => `${listId}-opt-${index}`;
const activeOptionId = computed(() =>
  open.value && activeIndex.value >= 0 ? optionId(activeIndex.value) : undefined);

const scrollActiveIntoView = () => {
  nextTick(() => {
    if (!open.value || activeIndex.value < 0) return;
    const el = listRef.value?.querySelector(`[data-option-index="${activeIndex.value}"]`);
    el?.scrollIntoView({ block: 'nearest' });
  });
};

const resetActiveToSelection = () => {
  const options = flatOptions.value;
  if (!options.length) {
    activeIndex.value = -1;
    return;
  }
  const selectedIndex = options.findIndex(o => !o.missing && o.value === props.modelValue);
  activeIndex.value = selectedIndex >= 0 ? selectedIndex : 0;
  scrollActiveIntoView();
};

const openMenu = () => {
  if (props.disabled || props.loading) return;
  open.value = true;
  query.value = '';
  nextTick(() => {
    resetActiveToSelection();
    searchRef.value?.focus();
  });
};

const closeMenu = (restoreFocus = false) => {
  if (!open.value) return;
  open.value = false;
  query.value = '';
  activeIndex.value = -1;
  if (restoreFocus) nextTick(() => triggerRef.value?.focus());
};

const toggleMenu = () => {
  if (open.value) closeMenu();
  else openMenu();
};

const choose = (option) => {
  if (!option || option.missing) {
    closeMenu(true);
    return;
  }
  const changed = option.value !== props.modelValue;
  closeMenu(true);
  if (changed) emit('update:modelValue', option.value);
};

const clearQuery = () => {
  query.value = '';
  searchRef.value?.focus();
};

const moveActive = (delta) => {
  const len = flatOptions.value.length;
  if (!len) {
    activeIndex.value = -1;
    return;
  }
  if (activeIndex.value < 0) activeIndex.value = delta > 0 ? 0 : len - 1;
  else activeIndex.value = (activeIndex.value + delta + len) % len;
  scrollActiveIntoView();
};

const chooseActive = () => {
  const option = flatOptions.value[activeIndex.value];
  if (option) choose(option);
};

const onRootKeydown = (event) => {
  if (!open.value || event.isComposing) return;
  if (event.key === 'Escape') {
    event.preventDefault();
    event.stopPropagation();
    closeMenu(true);
  } else if (event.key === 'ArrowDown') {
    event.preventDefault();
    moveActive(1);
  } else if (event.key === 'ArrowUp') {
    event.preventDefault();
    moveActive(-1);
  } else if (event.key === 'Home' && flatOptions.value.length) {
    event.preventDefault();
    activeIndex.value = 0;
    scrollActiveIntoView();
  } else if (event.key === 'End' && flatOptions.value.length) {
    event.preventDefault();
    activeIndex.value = flatOptions.value.length - 1;
    scrollActiveIntoView();
  } else if (event.key === 'Enter') {
    event.preventDefault();
    chooseActive();
  } else if (event.key === 'Tab') {
    closeMenu();
  }
};

const onDocumentPointerDown = (event) => {
  if (!open.value) return;
  if (rootRef.value && !rootRef.value.contains(event.target)) closeMenu();
};

watch(query, () => {
  if (!open.value) return;
  activeIndex.value = flatOptions.value.length ? 0 : -1;
  scrollActiveIntoView();
});

watch(() => props.modelValue, () => {
  if (open.value) closeMenu();
});

watch(() => props.disabled || props.loading, (blocked) => {
  if (blocked) closeMenu();
});

onMounted(() => document.addEventListener('pointerdown', onDocumentPointerDown, true));
onUnmounted(() => document.removeEventListener('pointerdown', onDocumentPointerDown, true));
</script>

<style scoped>
.model-picker {
  --mp-bg: var(--input-bg, var(--card-bg, #ffffff));
  --mp-panel: var(--surface-1, var(--card-bg, #ffffff));
  --mp-subtle: var(--surface-2, var(--bg-tertiary, #f8fafc));
  --mp-text: var(--ink-1, var(--text-primary, #1f2937));
  --mp-muted: var(--ink-2, var(--text-secondary, #64748b));
  --mp-border: var(--border-2, var(--border-color, #cbd5e1));
  --mp-hover: var(--hover-wash, rgba(15, 23, 42, 0.06));
  --mp-selected: var(--accent-tint, #eef2ff);
  --mp-accent: var(--accent-strong, var(--accent-color, #2563eb));
  --mp-shadow: var(--shadow-3, 0 14px 38px rgba(15, 23, 42, 0.18), 0 2px 8px rgba(15, 23, 42, 0.08));
  position: relative;
  display: flex;
  flex: 1 1 auto;
  min-width: 0;
}

:global(.theme-dark) .model-picker {
  --mp-bg: var(--input-bg, #1f2937);
  --mp-panel: var(--surface-1, var(--card-bg, #1e293b));
  --mp-subtle: var(--surface-2, #273449);
  --mp-text: var(--ink-1, var(--text-primary, #f1f5f9));
  --mp-muted: var(--ink-2, var(--text-secondary, #94a3b8));
  --mp-border: var(--border-2, var(--border-color, #334155));
  --mp-hover: var(--hover-wash, rgba(148, 163, 184, 0.14));
  --mp-selected: var(--accent-tint, rgba(59, 130, 246, 0.18));
  --mp-accent: var(--accent-strong, var(--accent-color, #7dd3fc));
  --mp-shadow: var(--shadow-3, 0 18px 44px rgba(0, 0, 0, 0.45), 0 2px 8px rgba(0, 0, 0, 0.25));
}

.model-picker-trigger {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  min-width: 0;
  max-width: 100%;
  height: 34px;
  padding: 0 9px 0 11px;
  border: 1px solid var(--mp-border);
  border-radius: 9px;
  background: var(--mp-bg);
  color: var(--mp-text);
  font-family: inherit;
  font-size: 13px;
  line-height: 1.2;
  cursor: pointer;
  outline: none;
  transition: border-color 0.16s ease, box-shadow 0.16s ease, background-color 0.16s ease;
}

.model-picker-trigger:hover:not(:disabled) {
  border-color: var(--mp-accent);
  background: var(--mp-panel);
}

.model-picker-trigger:focus-visible,
.model-picker-trigger.is-open {
  border-color: var(--mp-accent);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--mp-accent) 18%, transparent);
}

.model-picker-trigger:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.model-picker-value {
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  text-align: left;
  font-weight: 500;
}

.model-picker-provider {
  flex: 0 1 auto;
  max-width: 88px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--mp-subtle);
  color: var(--mp-muted);
  font-size: 11px;
  font-weight: 500;
}

.model-picker-chevron {
  flex: 0 0 auto;
  color: var(--mp-muted);
  transition: transform 0.16s ease;
}

.model-picker-trigger.is-open .model-picker-chevron {
  transform: rotate(180deg);
  color: var(--mp-accent);
}

.model-picker-menu {
  position: absolute;
  left: 0;
  bottom: calc(100% + 8px);
  z-index: 90;
  display: flex;
  flex-direction: column;
  width: min(340px, calc(100vw - 32px));
  max-height: min(450px, calc(100vh - 150px));
  padding: 8px;
  border: 1px solid var(--mp-border);
  border-radius: 14px;
  background: var(--mp-panel);
  color: var(--mp-text);
  box-shadow: var(--mp-shadow);
  transform-origin: bottom left;
}

.model-picker-search-row {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: 7px;
  height: 36px;
  padding: 0 8px 0 10px;
  border: 1px solid var(--mp-border);
  border-radius: 9px;
  background: var(--mp-subtle);
  color: var(--mp-muted);
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}

.model-picker-search-row:focus-within {
  border-color: var(--mp-accent);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--mp-accent) 15%, transparent);
}

.model-picker-search {
  flex: 1 1 auto;
  min-width: 0;
  border: none;
  outline: none;
  background: transparent;
  color: var(--mp-text);
  font: inherit;
  font-size: 13px;
}

.model-picker-search::placeholder {
  color: var(--mp-muted);
  opacity: 0.86;
}

.model-picker-clear {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--mp-muted);
  cursor: pointer;
}

.model-picker-clear:hover {
  background: var(--mp-hover);
  color: var(--mp-text);
}

.model-picker-list {
  flex: 1 1 auto;
  min-height: 0;
  margin: 7px -3px 0;
  padding: 0 3px;
  overflow-y: auto;
  overscroll-behavior: contain;
  scrollbar-width: thin;
  scrollbar-color: var(--mp-border) transparent;
}

.model-picker-group {
  position: sticky;
  top: 0;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 8px 4px;
  background: var(--mp-panel);
  color: var(--mp-muted);
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.025em;
  text-transform: none;
}

.model-picker-group-count {
  min-width: 20px;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--mp-subtle);
  color: var(--mp-muted);
  font-size: 10px;
  font-weight: 600;
  text-align: center;
}

.model-picker-option {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  min-height: 34px;
  padding: 6px 9px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--mp-text);
  font-family: inherit;
  font-size: 13px;
  line-height: 1.35;
  text-align: left;
  cursor: pointer;
}

.model-picker-option.is-active {
  background: var(--mp-hover);
}

.model-picker-option.is-selected {
  background: var(--mp-selected);
  color: var(--mp-text);
  font-weight: 600;
}

.model-picker-option.is-selected.is-active {
  background: color-mix(in srgb, var(--mp-accent) 16%, var(--mp-panel));
}

.model-picker-option.is-missing {
  color: var(--mp-muted);
  font-size: 12px;
}

.model-picker-option.is-default {
  margin-bottom: 3px;
  border-bottom: 1px solid var(--mp-border);
  border-radius: 8px 8px 0 0;
  padding-bottom: 9px;
}

.model-picker-option-name {
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.model-picker-option-note {
  flex: 0 0 auto;
  color: var(--mp-muted);
  font-size: 11px;
  font-weight: 400;
}

.model-picker-check {
  flex: 0 0 auto;
  color: var(--mp-accent);
}

.model-picker-warning {
  flex: 0 0 auto;
  color: var(--mp-muted);
}

.model-picker-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  padding: 26px 12px 24px;
  color: var(--mp-muted);
  font-size: 13px;
  text-align: center;
}

.model-picker-empty small {
  font-size: 11px;
  opacity: 0.85;
}

.model-picker-footer {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 7px;
  padding: 7px 4px 1px;
  border-top: 1px solid var(--mp-border);
  color: var(--mp-muted);
  font-size: 10.5px;
  white-space: nowrap;
}

.model-picker-footer kbd {
  display: inline-block;
  min-width: 16px;
  margin-right: 2px;
  padding: 1px 4px;
  border: 1px solid var(--mp-border);
  border-radius: 4px;
  background: var(--mp-subtle);
  color: var(--mp-muted);
  font-family: inherit;
  font-size: 10px;
  line-height: 1.35;
  text-align: center;
}

.model-picker-pop-enter-active,
.model-picker-pop-leave-active {
  transition: opacity 0.13s ease, transform 0.13s ease;
}

.model-picker-pop-enter-from,
.model-picker-pop-leave-to {
  opacity: 0;
  transform: translateY(4px) scale(0.985);
}

@media (max-width: 640px) {
  .model-picker-provider {
    display: none;
  }

  .model-picker-menu {
    width: min(340px, calc(100vw - 116px));
  }

  .model-picker-footer {
    display: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .model-picker-pop-enter-active,
  .model-picker-pop-leave-active {
    transition: none;
  }
}
</style>
