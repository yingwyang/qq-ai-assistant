<template>
  <div class="tab-panel admin-config">
    <AdminPageHeader title="配置管理" subtitle="运行时配置项；按服务分组维护，保存后依据标记决定是否需重启">
      <template #meta>
        <span v-if="hasUnsavedChanges" class="config-dirty-badge is-header">
          <span class="dirty-dot"></span>有未保存的修改
        </span>
      </template>
    </AdminPageHeader>

    <div v-if="restartRequired.length" class="config-restart-banner" role="status">
      <span class="config-restart-icon"><Icon name="warning" :size="17" /></span>
      <div class="config-restart-copy">
        <strong>以下配置已保存，但需要重启后端才会生效</strong>
        <div class="config-restart-tags">
          <span v-for="name in restartRequired" :key="name" class="config-restart-tag">{{ name }}</span>
        </div>
      </div>
      <button type="button" class="config-ghost-btn" @click="dismissRestartBanner">知道了</button>
    </div>

    <div v-if="configLoading" class="config-state" role="status">
      <span class="config-state-icon"><Icon name="loader" :size="22" class="is-spin" /></span>
      <strong class="config-state-title">正在读取运行时配置</strong>
      <span class="config-state-desc">从后端加载配置分组与字段，请稍候…</span>
    </div>

    <div v-else-if="configError" class="config-state is-error" role="alert">
      <span class="config-state-icon"><Icon name="alert-circle" :size="22" /></span>
      <strong class="config-state-title">加载配置失败</strong>
      <span class="config-state-desc">{{ configError }}</span>
      <button type="button" class="config-primary-btn" @click="loadConfig">
        <Icon name="refresh" :size="14" />重试
      </button>
    </div>

    <template v-else-if="configGroups.length">
      <section class="config-overview" aria-label="配置概览">
        <div class="config-overview-intro">
          <span class="config-kicker">RUNTIME SETTINGS</span>
          <h3>运行配置概览</h3>
          <p>分组管理连接、凭据与运行参数；每次只保存当前分组的改动。</p>
        </div>
        <div class="config-stats">
          <div
            v-for="stat in overviewStats"
            :key="stat.key"
            class="config-stat"
            :class="{ 'is-restart': stat.key === 'restart' }"
          >
            <span class="config-stat-icon"><Icon :name="stat.icon" :size="16" /></span>
            <span class="config-stat-copy">
              <strong>{{ stat.value }}</strong>
              <span>{{ stat.label }}</span>
            </span>
          </div>
        </div>
      </section>

      <section class="config-toolbar" aria-label="配置筛选与操作">
        <label class="config-search-box">
          <Icon name="search" :size="16" />
          <input
            v-model="configKeyword"
            type="text"
            placeholder="搜索配置项名称或 key…"
            aria-label="搜索配置项名称或 key"
            autocomplete="off"
            spellcheck="false"
          />
          <button
            v-if="configKeyword"
            type="button"
            class="config-search-clear"
            aria-label="清空搜索"
            title="清空搜索"
            @click="configKeyword = ''"
          >
            <Icon name="close" :size="14" />
          </button>
        </label>

        <div class="config-filters" role="group" aria-label="按属性筛选配置分组">
          <button
            v-for="filter in configFilters"
            :key="filter.key"
            type="button"
            class="config-filter-btn"
            :class="{ active: configFilter === filter.key }"
            :aria-pressed="configFilter === filter.key"
            @click="configFilter = filter.key"
          >
            {{ filter.label }}<span>{{ filter.count }}</span>
          </button>
        </div>

        <div class="config-toolbar-actions">
          <button
            type="button"
            class="config-ghost-btn"
            :class="{ 'is-active': showAllSecrets }"
            :title="'仅影响编辑中的密钥输入框；已保存的密钥不会回显'"
            @click="toggleShowAllSecrets"
          >
            <Icon :name="showAllSecrets ? 'lock' : 'eye'" :size="14" />
            {{ showAllSecrets ? '隐藏密钥' : '显示密钥' }}
          </button>
          <button type="button" class="config-ghost-btn is-accent" :disabled="configLoading" @click="loadConfig">
            <Icon name="refresh" :size="14" :class="{ 'is-spin': configLoading }" />重新加载
          </button>
        </div>
      </section>

      <p class="config-toolbar-hint">
        <Icon name="info" :size="13" />
        <span>“显示密钥”只作用于编辑输入框；已保存的密钥始终脱敏展示，编辑时留空代表不修改。</span>
      </p>

      <div v-if="filteredGroups.length === 0" class="config-state is-empty">
        <span class="config-state-icon"><Icon name="search" :size="21" /></span>
        <strong class="config-state-title">没有匹配的配置项</strong>
        <span class="config-state-desc">没有找到包含「{{ configKeyword.trim() }}」的名称或 key，换个关键词试试。</span>
        <button type="button" class="config-ghost-btn" @click="configKeyword = ''">
          <Icon name="close" :size="13" />清空搜索
        </button>
      </div>

      <div v-else-if="visibleGroups.length === 0" class="config-state is-empty">
        <span class="config-state-icon"><Icon name="filter" :size="21" /></span>
        <strong class="config-state-title">当前筛选下没有配置分组</strong>
        <span class="config-state-desc">「{{ activeFilterLabel }}」筛选没有匹配结果，查看全部分组继续。</span>
        <button type="button" class="config-ghost-btn" @click="configFilter = 'all'">
          <Icon name="layers" :size="13" />查看全部分组
        </button>
      </div>

      <div v-else class="config-workspace">
        <aside class="config-index" aria-label="配置分组目录">
          <span class="config-index-title">配置分组</span>
          <button
            v-for="group in visibleGroups"
            :key="group.name"
            type="button"
            class="config-index-item"
            :class="{ active: currentActiveGroup === group.name, dirty: isGroupDirty(group.name) }"
            @click="focusGroup(group.name)"
          >
            <span class="config-index-icon"><Icon :name="groupIcon(group.name)" :size="15" /></span>
            <span class="config-index-name">{{ group.name }}</span>
            <span v-if="isGroupDirty(group.name)" class="config-index-dirty" title="有未保存修改"></span>
            <span class="config-index-count">{{ group.items.length }}</span>
          </button>
          <div class="config-index-note">
            <Icon name="shield" :size="15" />
            <p>配置按分组保存；带「需重启」标记的字段生效前请重启后端。</p>
          </div>
        </aside>

        <div class="config-groups">
          <article
            v-for="group in visibleGroups"
            :id="'config-group-' + groupAnchor(group.name)"
            :key="group.name"
            class="config-group-card"
            :class="{ 'is-collapsed': collapsedGroups[group.name], 'is-editing': configEditing[group.name] }"
            :aria-labelledby="'config-group-title-' + groupAnchor(group.name)"
            @click="markActive(group.name)"
          >
            <header class="config-group-header">
              <div class="config-group-heading">
                <button
                  type="button"
                  class="collapse-toggle"
                  :aria-expanded="!collapsedGroups[group.name]"
                  :aria-controls="'config-group-body-' + groupAnchor(group.name)"
                  :aria-label="`${collapsedGroups[group.name] ? '展开' : '收起'} ${group.name} 配置`"
                  @click.stop="toggleGroup(group.name)"
                >
                  <Icon :name="collapsedGroups[group.name] ? 'expand' : 'collapse'" :size="16" />
                </button>
                <span class="config-group-icon"><Icon :name="groupIcon(group.name)" :size="18" /></span>
                <div class="config-group-title-block">
                  <div class="config-group-title-line">
                    <h4 :id="'config-group-title-' + groupAnchor(group.name)">{{ group.name }}</h4>
                    <span class="config-group-count">{{ group.items.length }} 项</span>
                    <span v-if="isGroupDirty(group.name)" class="config-dirty-badge">
                      <span class="dirty-dot"></span>未保存
                    </span>
                  </div>
                  <p class="config-group-caption">{{ groupCaption(group.name) }}</p>
                </div>
              </div>
              <div class="config-group-actions">
                <button
                  v-if="!configEditing[group.name]"
                  type="button"
                  class="config-ghost-btn is-edit"
                  @click.stop="startEditConfig(group.name)"
                >
                  <Icon name="edit" :size="13" />编辑
                </button>
                <template v-else>
                  <button
                    type="button"
                    class="config-primary-btn"
                    :disabled="configSaving || !isGroupDirty(group.name) || !canSaveGroup(group.name)"
                    :title="!isGroupDirty(group.name) ? '当前没有需要保存的修改' : (canSaveGroup(group.name) ? '' : '请先修正校验不通过的字段')"
                    @click.stop="saveConfig(group.name)"
                  >
                    <Icon name="success" :size="13" />{{ configSaving ? '保存中...' : '保存' }}
                  </button>
                  <button type="button" class="config-ghost-btn" @click.stop="cancelEditConfig(group.name)">
                    取消
                  </button>
                </template>
              </div>
            </header>

            <div v-show="!collapsedGroups[group.name]" :id="'config-group-body-' + groupAnchor(group.name)" class="config-items">
              <div
                v-for="item in group.items"
                :key="item.key"
                class="config-item"
                :class="{ 'is-secret': item.secret, 'has-error': !!fieldError(group.name, item.key) }"
              >
                <div class="config-item-head">
                  <div class="config-item-label">
                    <span class="config-item-title">{{ item.label }}</span>
                    <code class="config-key">{{ item.key }}</code>
                  </div>
                  <div class="config-item-tags">
                    <span v-if="item.restartRequired" class="config-tag is-restart">
                      <Icon name="refresh" :size="10" />需重启
                    </span>
                    <span v-if="item.secret" class="config-tag is-secret">
                      <Icon name="lock" :size="10" />密钥
                    </span>
                  </div>
                </div>
                <p v-if="item.description" class="config-desc">{{ item.description }}</p>

                <div class="config-item-value">
                  <template v-if="configEditing[group.name]">
                    <div class="config-edit-row">
                      <input
                        :type="item.secret && !configShowSecret[item.key] ? 'password' : 'text'"
                        class="config-input"
                        :class="{ 'has-error': fieldError(group.name, item.key) }"
                        v-model="configEditValues[item.key]"
                        :placeholder="inputPlaceholder(item)"
                        :aria-label="`${item.label}（${item.key}）`"
                        :aria-invalid="Boolean(fieldError(group.name, item.key))"
                        :autocomplete="item.secret ? 'new-password' : 'off'"
                        spellcheck="false"
                      />
                      <button
                        v-if="item.secret"
                        type="button"
                        class="btn-toggle-secret"
                        :class="{ 'is-active': configShowSecret[item.key] }"
                        :aria-label="`${configShowSecret[item.key] ? '隐藏' : '显示'} ${item.label}`"
                        :title="configShowSecret[item.key] ? '隐藏输入内容' : '显示输入内容'"
                        @click="toggleSecret(item.key)"
                      >
                        <Icon :name="configShowSecret[item.key] ? 'lock' : 'eye'" :size="13" />
                        {{ configShowSecret[item.key] ? '隐藏' : '显示' }}
                      </button>
                    </div>
                    <p v-if="fieldError(group.name, item.key)" class="config-field-error" role="alert">
                      <Icon name="alert-circle" :size="13" />{{ fieldError(group.name, item.key) }}
                    </p>
                    <p v-else-if="item.secret" class="config-edit-hint">
                      {{ item.value ? '已配置。留空保存不会覆盖原值。' : '当前未配置，可输入新值。' }}
                    </p>
                  </template>
                  <template v-else>
                    <span v-if="item.secret" class="config-value is-secret" :class="{ 'is-empty': !item.value }">
                      <template v-if="item.value">
                        <span class="config-secret-dots" aria-hidden="true">••••••••</span>
                        <span class="config-secret-status">已配置 · 已脱敏</span>
                      </template>
                      <span v-else class="config-empty-value">未配置</span>
                    </span>
                    <span v-else class="config-value" :class="{ 'is-empty': !item.value }">
                      {{ item.value || '未配置' }}
                    </span>
                  </template>
                </div>
              </div>
            </div>
          </article>
        </div>
      </div>
    </template>

    <div v-else class="config-state is-empty">
      <span class="config-state-icon"><Icon name="settings" :size="21" /></span>
      <strong class="config-state-title">暂无可配置项</strong>
      <span class="config-state-desc">后端没有返回运行时配置分组，请确认配置服务正常后重新加载。</span>
      <button type="button" class="config-ghost-btn" @click="loadConfig">
        <Icon name="refresh" :size="13" />重新加载
      </button>
    </div>
  </div>
</template>

<script>
import { computed, inject, nextTick, ref, watch } from 'vue';
import Icon from '../../components/Icon.vue';
import AdminPageHeader from '../../components/admin/AdminPageHeader.vue';

const CONFIG_FILTERS = [
  { key: 'all', label: '全部字段', matchItem: () => true },
  { key: 'restart', label: '需重启', matchItem: (item) => !!item.restartRequired },
  { key: 'secret', label: '含密钥', matchItem: (item) => !!item.secret },
];

const GROUP_META = [
  { test: /^astrbot$/i, icon: 'robot', caption: 'AstrBot 服务地址、访问 Token 与摘要模型' },
  { test: /^napcat$/i, icon: 'chat', caption: 'QQ 渠道 HTTP 接口、访问 Token 与 Webhook 校验' },
  { test: /^gpt[-_ ]?sovits$/i, icon: 'audio', caption: 'GPT-SoVITS 推理服务地址与访问 Token' },
  { test: /^minio$/i, icon: 'database', caption: '对象存储地址与访问凭据；未部署时媒体会落到本地磁盘' },
  { test: /^jwt$/i, icon: 'shield', caption: '登录令牌签名密钥与有效期；修改后需重启并重新登录' },
];

export default {
  name: 'AdminConfig',
  components: { Icon, AdminPageHeader },
  setup() {
    const config = inject('adminConfig');
    const configFilter = ref('all');
    const activeGroup = ref('');

    const groupMeta = (name) => GROUP_META.find((entry) => entry.test.test(name || ''));
    const groupIcon = (name) => groupMeta(name)?.icon || 'settings';
    const groupCaption = (name) => groupMeta(name)?.caption || '运行时参数配置';
    const groupAnchor = (name) => {
      const slug = String(name || '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
      return slug || 'group';
    };

    const activeFilterDef = computed(() =>
      CONFIG_FILTERS.find((filter) => filter.key === configFilter.value) || CONFIG_FILTERS[0]
    );
    const activeFilterLabel = computed(() => activeFilterDef.value.label);
    const configFilters = computed(() => {
      const items = (config.filteredGroups.value || []).flatMap((group) => group.items || []);
      return CONFIG_FILTERS.map((filter) => ({
        key: filter.key,
        label: filter.label,
        count: items.filter(filter.matchItem).length,
      }));
    });
    const visibleGroups = computed(() =>
      (config.filteredGroups.value || [])
        .map((group) => ({ ...group, items: group.items.filter(activeFilterDef.value.matchItem) }))
        .filter((group) => group.items.length > 0)
    );

    const overviewStats = computed(() => {
      const groups = Array.isArray(config.configGroups.value) ? config.configGroups.value : [];
      const items = groups.flatMap((group) => Array.isArray(group.items) ? group.items : []);
      return [
        { key: 'groups', icon: 'grid', value: groups.length, label: '配置分组' },
        { key: 'items', icon: 'layers', value: items.length, label: '配置项' },
        { key: 'secrets', icon: 'key', value: items.filter((item) => item.secret).length, label: '密钥字段' },
        { key: 'restart', icon: 'refresh', value: items.filter((item) => item.restartRequired).length, label: '需重启' },
      ];
    });

    const currentActiveGroup = computed(() =>
      visibleGroups.value.some((group) => group.name === activeGroup.value)
        ? activeGroup.value
        : (visibleGroups.value[0]?.name || '')
    );
    watch(visibleGroups, (list) => {
      if (!list.some((group) => group.name === activeGroup.value)) {
        activeGroup.value = list[0]?.name || '';
      }
    }, { immediate: true });

    const markActive = (name) => { activeGroup.value = name; };
    const focusGroup = (name) => {
      activeGroup.value = name;
      nextTick(() => {
        const el = document.getElementById('config-group-' + groupAnchor(name));
        if (!el) return;
        const reduceMotion = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
        el.scrollIntoView({ behavior: reduceMotion ? 'auto' : 'smooth', block: 'start' });
      });
    };

    // 始终对完整原始分组判脏：搜索或字段筛选不会把已修改的隐藏字段误判为“未改动”
    const isGroupDirty = (groupName) => {
      const group = config.configGroups.value.find((item) => item.name === groupName);
      return group ? config.isGroupDirty(group) : false;
    };
    const fieldError = (groupName, key) => (config.groupErrors(groupName) || {})[key] || '';
    const inputPlaceholder = (item) => {
      if (!item.secret) return '';
      return item.value ? '输入新值（留空不修改）' : '输入配置值';
    };

    return {
      configGroups: config.configGroups,
      filteredGroups: config.filteredGroups,
      configLoading: config.configLoading,
      configError: config.configError,
      configEditing: config.configEditing,
      configEditValues: config.configEditValues,
      configShowSecret: config.configShowSecret,
      collapsedGroups: config.collapsedGroups,
      configKeyword: config.configKeyword,
      showAllSecrets: config.showAllSecrets,
      restartRequired: config.restartRequired,
      configSaving: config.configSaving,
      hasUnsavedChanges: config.hasUnsavedChanges,
      startEditConfig: config.startEditConfig,
      cancelEditConfig: config.cancelEditConfig,
      saveConfig: config.saveConfig,
      isGroupDirty,
      groupErrors: config.groupErrors,
      canSaveGroup: config.canSaveGroup,
      toggleGroup: config.toggleGroup,
      toggleSecret: config.toggleSecret,
      toggleShowAllSecrets: config.toggleShowAllSecrets,
      dismissRestartBanner: config.dismissRestartBanner,
      loadConfig: config.loadConfig,
      configFilter,
      configFilters,
      visibleGroups,
      activeFilterLabel,
      overviewStats,
      currentActiveGroup,
      markActive,
      focusGroup,
      groupAnchor,
      groupIcon,
      groupCaption,
      fieldError,
      inputPlaceholder,
    };
  },
};
</script>

<style scoped>
.admin-config {
  --cfg-surface: var(--surface-1, var(--card-bg, #ffffff));
  --cfg-surface-2: var(--surface-2, var(--bg-tertiary, #f8f9fa));
  --cfg-surface-3: var(--surface-3, #f1f3f5);
  --cfg-ink-1: var(--ink-1, var(--text-primary, #263238));
  --cfg-ink-2: var(--ink-2, var(--text-secondary, #606c76));
  --cfg-ink-3: var(--ink-3, var(--text-muted, #8a97a5));
  --cfg-border: var(--border-1, var(--border-color, #e2e8f0));
  --cfg-border-2: var(--border-2, #cbd5df);
  --cfg-accent: var(--accent-strong, var(--accent-color, #3498db));
  --cfg-accent-ink: var(--accent-ink, var(--accent-color, #256da8));
  --cfg-on-accent: var(--on-accent, #ffffff);
  --cfg-accent-tint: var(--accent-tint, color-mix(in srgb, var(--accent-color, #3498db) 13%, #ffffff));
  --cfg-danger: var(--danger-color, #c0392b);
  --cfg-warning: var(--warning-color, #9a6500);
  --cfg-display: var(--font-display, "Noto Serif SC", "Source Han Serif SC", Georgia, "Songti SC", serif);
  --cfg-mono: var(--font-mono, "Cascadia Code", Consolas, ui-monospace, monospace);
  --cfg-ui: var(--font-ui, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif);
  --cfg-radius-sm: var(--radius-sm, 8px);
  --cfg-radius-md: var(--radius-md, 12px);
  --cfg-radius-lg: var(--radius-lg, 16px);
  --cfg-radius-pill: var(--radius-pill, 999px);
  --cfg-hover: var(--hover-wash, rgba(52, 152, 219, 0.08));
  --cfg-shadow-2: var(--shadow-2, 0 4px 18px rgba(20, 20, 19, 0.10));
  color: var(--cfg-ink-1);
  font-family: var(--cfg-ui);
}

.is-spin { animation: config-spin 1s linear infinite; }
@keyframes config-spin { to { transform: rotate(360deg); } }
@media (prefers-reduced-motion: reduce) {
  .is-spin { animation: none; }
}

/* 概览与指标 */
.config-overview {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 16px 24px;
  padding: 18px 20px;
  margin-bottom: 14px;
  background: var(--cfg-surface);
  border: 1px solid var(--cfg-border);
  border-radius: var(--cfg-radius-lg);
}
.config-overview-intro { flex: 1 1 250px; min-width: 0; }
.config-kicker {
  display: block;
  margin-bottom: 3px;
  color: var(--cfg-accent-ink);
  font-family: var(--cfg-mono);
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.11em;
}
.config-overview h3 {
  margin: 0 0 4px;
  color: var(--cfg-ink-1);
  font-family: var(--cfg-display);
  font-size: 20px;
  font-weight: 600;
  line-height: 1.4;
  letter-spacing: 0;
}
.config-overview p { margin: 0; color: var(--cfg-ink-2); font-size: 12px; line-height: 1.65; }
.config-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(96px, 1fr));
  gap: 8px;
  flex: 1 1 420px;
  max-width: 560px;
}
.config-stat {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
  padding: 9px 11px;
  background: var(--cfg-surface-2);
  border: 1px solid var(--cfg-border);
  border-radius: var(--cfg-radius-sm);
}
.config-stat-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  width: 28px;
  height: 28px;
  border-radius: 8px;
  background: var(--cfg-accent-tint);
  color: var(--cfg-accent-ink);
}
.config-stat.is-restart .config-stat-icon {
  background: color-mix(in srgb, var(--cfg-warning) 13%, transparent);
  color: var(--cfg-warning);
}
.config-stat-copy { display: flex; flex-direction: column; gap: 1px; min-width: 0; }
.config-stat-copy strong {
  color: var(--cfg-ink-1);
  font-family: var(--cfg-display);
  font-size: 21px;
  font-weight: 600;
  line-height: 1.15;
  font-variant-numeric: tabular-nums;
}
.config-stat-copy span { color: var(--cfg-ink-2); font-size: 11px; line-height: 1.4; white-space: nowrap; }

/* 保存后重启提示 */
.config-restart-banner {
  display: flex;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 10px 12px;
  padding: 12px 14px;
  margin-bottom: 14px;
  background: color-mix(in srgb, var(--cfg-warning) 9%, var(--cfg-surface));
  border: 1px solid color-mix(in srgb, var(--cfg-warning) 32%, var(--cfg-border));
  border-radius: var(--cfg-radius-md);
}
.config-restart-icon { display: inline-flex; flex: 0 0 auto; margin-top: 1px; color: var(--cfg-warning); }
.config-restart-copy { display: flex; flex: 1 1 300px; flex-direction: column; gap: 6px; min-width: 0; }
.config-restart-copy strong { color: var(--cfg-ink-1); font-size: 12.5px; font-weight: 600; line-height: 1.6; }
.config-restart-tags { display: flex; flex-wrap: wrap; gap: 6px; }
.config-restart-tag {
  padding: 2px 8px;
  color: var(--cfg-ink-2);
  background: var(--cfg-surface);
  border: 1px solid color-mix(in srgb, var(--cfg-warning) 25%, var(--cfg-border));
  border-radius: var(--cfg-radius-pill);
  font-family: var(--cfg-mono);
  font-size: 11px;
  line-height: 1.55;
}

/* 搜索、筛选与工具栏 */
.config-toolbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px 12px;
  padding: 10px 12px;
  margin-bottom: 8px;
  background: var(--cfg-surface);
  border: 1px solid var(--cfg-border);
  border-radius: var(--cfg-radius-md);
}
.config-search-box {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1 1 230px;
  max-width: 340px;
  height: 36px;
  padding: 0 10px;
  color: var(--cfg-ink-3);
  background: var(--input-bg, var(--cfg-surface));
  border: 1px solid var(--input-border, var(--cfg-border-2));
  border-radius: var(--cfg-radius-sm);
  transition: border-color 120ms ease, box-shadow 120ms ease;
}
.config-search-box:focus-within {
  color: var(--cfg-accent-ink);
  border-color: var(--cfg-accent);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--cfg-accent) 16%, transparent);
}
.config-search-box input {
  flex: 1;
  min-width: 0;
  height: 100%;
  padding: 0;
  border: 0;
  outline: none;
  background: transparent;
  color: var(--cfg-ink-1);
  font: inherit;
  font-size: 12.5px;
}
.config-search-box input::placeholder { color: var(--cfg-ink-3); }
.config-search-clear {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  width: 24px;
  height: 24px;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--cfg-ink-2);
  cursor: pointer;
}
.config-search-clear:hover { background: var(--cfg-hover); color: var(--cfg-ink-1); }
.config-filters {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 3px;
  padding: 3px;
  background: var(--cfg-surface-2);
  border: 1px solid var(--cfg-border);
  border-radius: var(--cfg-radius-pill);
}
.config-filter-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 10px;
  border: 0;
  border-radius: var(--cfg-radius-pill);
  background: transparent;
  color: var(--cfg-ink-2);
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  line-height: 1.35;
  white-space: nowrap;
  cursor: pointer;
  transition: background 120ms ease, color 120ms ease;
}
.config-filter-btn span { font-family: var(--cfg-mono); font-size: 10.5px; opacity: 0.82; }
.config-filter-btn:hover { color: var(--cfg-ink-1); }
.config-filter-btn.active {
  color: var(--cfg-accent-ink);
  background: var(--cfg-surface);
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(20, 20, 19, 0.08);
}
.config-toolbar-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-left: auto; }
.config-toolbar-hint {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin: 0 2px 14px;
  color: var(--cfg-ink-2);
  font-size: 11.5px;
  line-height: 1.65;
}
.config-toolbar-hint svg { flex: 0 0 auto; margin-top: 2px; color: var(--cfg-ink-3); }

/* 通用按钮 */
.config-ghost-btn,
.config-primary-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 34px;
  padding: 0 13px;
  border-radius: var(--cfg-radius-pill);
  font: inherit;
  font-size: 12.5px;
  font-weight: 500;
  line-height: 1.3;
  white-space: nowrap;
  cursor: pointer;
  transition: background 120ms ease, border-color 120ms ease, color 120ms ease, opacity 120ms ease;
}
.config-ghost-btn {
  background: var(--cfg-surface);
  border: 1px solid var(--cfg-border);
  color: var(--cfg-ink-2);
}
.config-ghost-btn:hover:not(:disabled) {
  background: var(--cfg-hover);
  border-color: var(--cfg-border-2);
  color: var(--cfg-ink-1);
}
.config-ghost-btn.is-accent { color: var(--cfg-accent-ink); border-color: color-mix(in srgb, var(--cfg-accent) 30%, var(--cfg-border)); }
.config-ghost-btn.is-accent:hover:not(:disabled) {
  color: var(--cfg-accent-ink);
  background: var(--cfg-accent-tint);
  border-color: color-mix(in srgb, var(--cfg-accent) 48%, var(--cfg-border));
}
.config-ghost-btn.is-active { color: var(--cfg-accent-ink); background: var(--cfg-accent-tint); border-color: color-mix(in srgb, var(--cfg-accent) 40%, var(--cfg-border)); }
.config-ghost-btn.is-edit { min-height: 32px; padding: 0 12px; }
.config-primary-btn {
  background: var(--cfg-accent);
  border: 1px solid var(--cfg-accent);
  color: var(--cfg-on-accent);
  font-weight: 600;
}
.config-primary-btn:hover:not(:disabled) { background: var(--accent-hover, var(--cfg-accent)); border-color: var(--accent-hover, var(--cfg-accent)); }
.config-ghost-btn:disabled,
.config-primary-btn:disabled { opacity: 0.46; cursor: not-allowed; }
.config-ghost-btn:focus-visible,
.config-primary-btn:focus-visible,
.config-filter-btn:focus-visible,
.config-index-item:focus-visible,
.collapse-toggle:focus-visible,
.btn-toggle-secret:focus-visible,
.config-search-clear:focus-visible {
  outline: 2px solid var(--cfg-accent);
  outline-offset: 2px;
}

/* 双栏工作区：左侧目录 + 右侧分组卡片 */
.config-workspace {
  display: grid;
  grid-template-columns: 190px minmax(0, 1fr);
  align-items: start;
  gap: 16px;
}
.config-index {
  position: sticky;
  top: 12px;
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 12px 10px 10px;
  background: var(--cfg-surface);
  border: 1px solid var(--cfg-border);
  border-radius: var(--cfg-radius-md);
}
.config-index-title {
  padding: 2px 8px 8px;
  color: var(--cfg-ink-3);
  font-family: var(--cfg-mono);
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.08em;
}
.config-index-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 7px 8px;
  border: 1px solid transparent;
  border-radius: var(--cfg-radius-sm);
  background: transparent;
  color: var(--cfg-ink-2);
  font: inherit;
  font-size: 12.5px;
  font-weight: 500;
  text-align: left;
  cursor: pointer;
  transition: background 120ms ease, color 120ms ease, border-color 120ms ease;
}
.config-index-item:hover { background: var(--cfg-surface-2); color: var(--cfg-ink-1); }
.config-index-item.active { background: var(--cfg-accent-tint); color: var(--cfg-accent-ink); font-weight: 600; }
.config-index-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  width: 24px;
  height: 24px;
  border-radius: 7px;
  background: var(--cfg-surface-2);
  color: var(--cfg-ink-2);
}
.config-index-item.active .config-index-icon {
  background: color-mix(in srgb, var(--cfg-accent) 16%, transparent);
  color: var(--cfg-accent-ink);
}
.config-index-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.config-index-dirty { flex: 0 0 auto; width: 6px; height: 6px; border-radius: 50%; background: var(--cfg-warning); }
.config-index-count {
  flex: 0 0 auto;
  min-width: 18px;
  padding: 1px 5px;
  border-radius: var(--cfg-radius-pill);
  background: var(--cfg-surface-2);
  color: var(--cfg-ink-2);
  font-family: var(--cfg-mono);
  font-size: 10.5px;
  line-height: 1.5;
  text-align: center;
}
.config-index-item.active .config-index-count { background: var(--cfg-surface); color: var(--cfg-accent-ink); }
.config-index-note {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  margin-top: 7px;
  padding: 10px 8px 2px;
  border-top: 1px solid var(--cfg-border);
  color: var(--cfg-ink-2);
  font-size: 11px;
  line-height: 1.65;
}
.config-index-note svg { flex: 0 0 auto; margin-top: 2px; color: var(--cfg-ink-3); }
.config-index-note p { margin: 0; }

.config-groups { display: flex; flex-direction: column; gap: 14px; min-width: 0; }
.config-group-card {
  background: var(--cfg-surface);
  border: 1px solid var(--cfg-border);
  border-radius: var(--cfg-radius-lg);
  box-shadow: var(--shadow-1, 0 1px 2px rgba(20, 20, 19, 0.04));
  overflow: hidden;
  scroll-margin-top: 16px;
  transition: border-color 150ms ease, box-shadow 150ms ease;
}
.config-group-card.is-editing {
  border-color: color-mix(in srgb, var(--cfg-accent) 52%, var(--cfg-border));
  box-shadow: var(--cfg-shadow-2);
}
.config-group-card:hover { border-color: var(--cfg-border-2); }
.config-group-card.is-editing:hover { border-color: color-mix(in srgb, var(--cfg-accent) 64%, var(--cfg-border)); }
.config-group-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px 12px;
  padding: 16px 18px;
  border-bottom: 1px solid var(--cfg-border);
  transition: background 150ms ease, border-color 150ms ease;
}
.config-group-card.is-collapsed .config-group-header { border-bottom-color: transparent; }
.config-group-card.is-editing .config-group-header {
  background: color-mix(in srgb, var(--cfg-accent-tint) 32%, var(--cfg-surface));
}
.config-group-heading { display: flex; align-items: flex-start; gap: 10px; flex: 1 1 280px; min-width: 0; }
.collapse-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  width: 28px;
  height: 28px;
  margin-top: 3px;
  padding: 0;
  border: 1px solid var(--cfg-border);
  border-radius: var(--cfg-radius-sm);
  background: var(--cfg-surface);
  color: var(--cfg-ink-2);
  cursor: pointer;
  transition: background 120ms ease, border-color 120ms ease, color 120ms ease;
}
.collapse-toggle:hover { background: var(--cfg-surface-2); border-color: var(--cfg-border-2); color: var(--cfg-ink-1); }
.config-group-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  width: 36px;
  height: 36px;
  border-radius: 10px;
  border: 1px solid color-mix(in srgb, var(--cfg-accent) 22%, transparent);
  background: var(--cfg-accent-tint);
  color: var(--cfg-accent-ink);
}
.config-group-title-block { flex: 1; min-width: 0; }
.config-group-title-line { display: flex; align-items: center; flex-wrap: wrap; gap: 7px 8px; }
.config-group-title-line h4 {
  margin: 0;
  color: var(--cfg-ink-1);
  font-family: var(--cfg-display);
  font-size: 19px;
  font-weight: 600;
  line-height: 1.35;
  letter-spacing: 0;
}
.config-group-count {
  padding: 1px 7px;
  border: 1px solid var(--cfg-border);
  border-radius: var(--cfg-radius-pill);
  background: var(--cfg-surface-2);
  color: var(--cfg-ink-2);
  font-family: var(--cfg-mono);
  font-size: 10.5px;
  line-height: 1.55;
  white-space: nowrap;
}
.config-dirty-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px;
  border: 1px solid color-mix(in srgb, var(--cfg-warning) 36%, var(--cfg-border));
  border-radius: var(--cfg-radius-pill);
  background: color-mix(in srgb, var(--cfg-warning) 12%, var(--cfg-surface));
  color: var(--cfg-ink-1);
  font-size: 10.5px;
  font-weight: 600;
  line-height: 1.55;
  white-space: nowrap;
}
.config-dirty-badge.is-header { align-self: center; }
.dirty-dot { display: inline-block; flex: 0 0 auto; width: 6px; height: 6px; border-radius: 50%; background: var(--cfg-warning); }
.config-group-caption { margin: 4px 0 0; color: var(--cfg-ink-2); font-size: 12px; line-height: 1.65; }
.config-group-actions { display: flex; align-items: center; gap: 7px; flex: 0 0 auto; align-self: center; }

/* 字段列表与字段卡 */
.config-items { display: flex; flex-direction: column; gap: 10px; padding: 14px 18px 18px; }
.config-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px 14px;
  background: var(--cfg-surface-2);
  border: 1px solid var(--cfg-border);
  border-radius: 10px;
  transition: border-color 150ms ease, background 150ms ease;
}
.config-group-card.is-editing .config-item {
  background: color-mix(in srgb, var(--cfg-surface-2) 62%, var(--cfg-surface));
}
.config-item.has-error {
  border-color: color-mix(in srgb, var(--cfg-danger) 52%, var(--cfg-border));
  background: color-mix(in srgb, var(--cfg-danger) 5%, var(--cfg-surface-2));
}
.config-item-head { display: flex; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; gap: 6px 12px; }
.config-item-label { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 8px; min-width: 0; }
.config-item-title { color: var(--cfg-ink-1); font-size: 13px; font-weight: 600; line-height: 1.55; }
.config-key {
  padding: 1px 6px;
  border: 1px solid var(--cfg-border);
  border-radius: 6px;
  background: var(--cfg-surface);
  color: var(--cfg-ink-2);
  font-family: var(--cfg-mono);
  font-size: 10.5px;
  font-weight: 500;
  line-height: 1.55;
  overflow-wrap: anywhere;
}
.config-item-tags { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.config-tag {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 7px;
  border-radius: var(--cfg-radius-pill);
  font-size: 10px;
  font-weight: 600;
  line-height: 1.5;
  white-space: nowrap;
}
.config-tag.is-restart {
  color: var(--cfg-ink-2);
  background: color-mix(in srgb, var(--cfg-warning) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--cfg-warning) 26%, transparent);
}
.config-tag.is-restart svg { color: var(--cfg-warning); }
.config-tag.is-secret {
  color: var(--cfg-ink-2);
  background: var(--cfg-surface);
  border: 1px solid var(--cfg-border);
}
.config-tag.is-secret svg { color: var(--cfg-accent-ink); }
.config-desc { margin: 0; color: var(--cfg-ink-2); font-size: 11.5px; line-height: 1.65; overflow-wrap: anywhere; }
.config-item-value { display: flex; flex-direction: column; gap: 6px; margin-top: 1px; min-width: 0; }
.config-value {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  width: 100%;
  min-height: 36px;
  padding: 7px 11px;
  background: var(--cfg-surface);
  border: 1px solid var(--cfg-border);
  border-radius: var(--cfg-radius-sm);
  color: var(--cfg-ink-1);
  font-family: var(--cfg-mono);
  font-size: 12px;
  line-height: 1.6;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}
.config-value.is-empty { color: var(--cfg-ink-2); font-family: var(--cfg-ui); }
.config-value.is-secret { font-family: var(--cfg-ui); }
.config-secret-dots { color: var(--cfg-ink-2); font-family: var(--cfg-mono); font-size: 13px; letter-spacing: 2px; line-height: 1; }
.config-secret-status { color: var(--cfg-ink-2); font-size: 11px; font-weight: 500; }
.config-empty-value { color: var(--cfg-ink-2); font-size: 12px; }

/* 编辑态输入与校验 */
.config-edit-row { display: flex; align-items: stretch; gap: 8px; min-width: 0; }
.config-input {
  flex: 1;
  width: 100%;
  min-width: 0;
  min-height: 36px;
  padding: 7px 11px;
  background: var(--input-bg, var(--cfg-surface));
  border: 1px solid var(--input-border, var(--cfg-border-2));
  border-radius: var(--cfg-radius-sm);
  color: var(--cfg-ink-1);
  font-family: var(--cfg-mono);
  font-size: 12.5px;
  line-height: 1.6;
  outline: none;
  box-shadow: none;
  transition: border-color 120ms ease, box-shadow 120ms ease;
}
.config-input::placeholder { color: var(--cfg-ink-3); }
.config-input:focus {
  border-color: var(--cfg-accent);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--cfg-accent) 16%, transparent);
}
.config-input.has-error { border-color: var(--cfg-danger); }
.config-input.has-error:focus { box-shadow: 0 0 0 3px color-mix(in srgb, var(--cfg-danger) 16%, transparent); }
.btn-toggle-secret {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  gap: 5px;
  min-height: 36px;
  padding: 0 11px;
  background: var(--cfg-surface);
  border: 1px solid var(--cfg-border);
  border-radius: var(--cfg-radius-sm);
  color: var(--cfg-ink-2);
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
  transition: background 120ms ease, border-color 120ms ease, color 120ms ease;
}
.btn-toggle-secret:hover { background: var(--cfg-surface-2); border-color: var(--cfg-border-2); color: var(--cfg-ink-1); }
.btn-toggle-secret.is-active {
  color: var(--cfg-accent-ink);
  background: var(--cfg-accent-tint);
  border-color: color-mix(in srgb, var(--cfg-accent) 38%, var(--cfg-border));
}
.config-field-error { display: flex; align-items: flex-start; gap: 5px; margin: 0; color: var(--cfg-danger); font-size: 11.5px; line-height: 1.6; }
.config-field-error svg { flex: 0 0 auto; margin-top: 2px; }
.config-edit-hint { margin: 0; color: var(--cfg-ink-2); font-size: 11px; line-height: 1.6; }

/* 加载、错误与筛选空态 */
.config-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  min-height: 240px;
  padding: 36px 24px;
  background: var(--cfg-surface);
  border: 1px dashed var(--cfg-border-2);
  border-radius: var(--cfg-radius-lg);
  text-align: center;
}
.config-state-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  margin-bottom: 3px;
  background: var(--cfg-surface-2);
  border-radius: 50%;
  color: var(--cfg-ink-2);
}
.config-state.is-error .config-state-icon { color: var(--cfg-danger); background: color-mix(in srgb, var(--cfg-danger) 11%, transparent); }
.config-state-title { color: var(--cfg-ink-1); font-family: var(--cfg-display); font-size: 17px; font-weight: 600; line-height: 1.5; }
.config-state-desc { max-width: 460px; color: var(--cfg-ink-2); font-size: 12px; line-height: 1.7; overflow-wrap: anywhere; }
.config-state .config-primary-btn,
.config-state .config-ghost-btn { margin-top: 8px; }

@media (max-width: 1080px) {
  .config-workspace { grid-template-columns: 1fr; }
  .config-index { position: static; flex-direction: row; align-items: center; flex-wrap: wrap; padding: 9px 10px; }
  .config-index-title, .config-index-note { display: none; }
  .config-index-item { width: auto; }
}
@media (max-width: 760px) {
  .config-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); max-width: none; }
  .config-toolbar-actions { width: 100%; margin-left: 0; }
  .config-search-box { max-width: none; flex-basis: 100%; }
  .config-group-header { padding: 14px; }
  .config-items { padding: 12px 14px 14px; }
  .config-group-actions { width: 100%; justify-content: flex-end; }
  .config-edit-row { flex-wrap: wrap; }
  .config-input { flex-basis: 180px; }
}
</style>
