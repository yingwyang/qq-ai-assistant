<template>
  <div class="tab-panel admin-components">
    <AdminPageHeader title="组件控制" subtitle="QQ 渠道、AI 对话、语音合成与 RAG Embedding 等组件的启停与状态">
      <template #meta>
        <span class="page-header-meta">状态更新于 {{ lastStatusAt || '—' }}</span>
      </template>
      <button class="btn-action promote" :disabled="isStartingAll" @click="startAllComponents">
        {{ isStartingAll ? '启动中...' : '一键启动全部' }}
      </button>
      <button class="btn-action delete" :disabled="isStoppingAll" @click="stopAllComponents">
        {{ isStoppingAll ? '停止中...' : '一键停止全部' }}
      </button>
      <button class="btn-action" :disabled="isRefreshing" @click="getComponentStatus">
        {{ isRefreshing ? '刷新中...' : '刷新状态' }}
      </button>
    </AdminPageHeader>

    <p class="auto-refresh-note">面板打开时每 5 秒自动刷新一次状态；离开本页后停止轮询。卡片标注组件是否会在管理员登录后自动启动；「仅手动启动」的组件仍可在这里手动启停。</p>

    <!-- 运行指标：进程启动以来累计（重启归零），要看趋势请抓 /actuator/prometheus -->
    <div class="metrics-card">
      <div class="metrics-head">
        <div class="metrics-title-group">
          <h4>运行指标（进程启动以来）</h4>
          <span v-if="uptimeText" class="metrics-caption">后端已运行 {{ uptimeText }}</span>
        </div>
        <button class="btn-link" :disabled="metricsLoading" @click="loadMetrics">
          {{ metricsLoading ? '刷新中...' : '刷新' }}
        </button>
      </div>
      <div class="metrics-grid">
        <div class="metric">
          <span class="metric-label">AI 成功率</span>
          <span class="metric-value">{{ pct(metrics.ai.successRate) }}</span>
          <span class="metric-sub">调用 {{ metrics.ai.total || 0 }} · 失败 {{ metrics.ai.error || 0 }} · 平均 {{ metrics.ai.avgMs || 0 }}ms</span>
        </div>
        <div class="metric">
          <span class="metric-label">入站处理</span>
          <span class="metric-value">{{ metrics.inbound.total || 0 }} 条</span>
          <span class="metric-sub">平均 {{ metrics.inbound.avgMs || 0 }}ms · 峰值 {{ metrics.inbound.maxMs || 0 }}ms · 失败 {{ metrics.inbound.error || 0 }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">消息发送</span>
          <span class="metric-value">{{ pct(metrics.reply.successRate) }}</span>
          <span class="metric-sub">发送 {{ metrics.reply.total || 0 }} · 失败 {{ metrics.reply.error || 0 }} · 平均 {{ metrics.reply.avgMs || 0 }}ms</span>
        </div>
        <div class="metric">
          <span class="metric-label">TTS 合成</span>
          <span class="metric-value">{{ pct(metrics.tts.successRate) }}</span>
          <span class="metric-sub">合成 {{ metrics.tts.total || 0 }} · 失败 {{ metrics.tts.error || 0 }} · 平均 {{ metrics.tts.avgMs || 0 }}ms · 排队超时 {{ metrics.ttsQueue.error || 0 }}</span>
        </div>
      </div>
    </div>

    <!-- 知识库（RAG）：实时状态 + 按群补索引 -->
    <div class="metrics-card kb-card">
      <div class="metrics-head">
        <div class="metrics-title-group">
          <h4>知识库（RAG）</h4>
          <span class="metrics-caption">让群聊历史成为回答依据</span>
        </div>
        <button class="btn-link" :disabled="kbLoading" @click="loadKbStatus">
          {{ kbLoading ? '刷新中...' : '刷新' }}
        </button>
      </div>
      <div v-if="kbError" class="kb-notice" role="alert">
        <span>{{ kbError }}</span>
        <button class="kb-retry" type="button" @click="loadKbStatus">重试</button>
      </div>
      <div class="metrics-grid kb-metrics-grid">
        <div class="metric">
          <span class="metric-label">检索状态</span>
          <span class="metric-value kb-state-value" :class="{ 'is-on': kb.enabled === true, 'is-off': kb.enabled === false, 'is-unknown': kb.enabled === undefined || kb.enabled === null }">
            <span class="kb-state-dot"></span>{{ kbEnabledText }}
          </span>
          <span class="metric-sub">{{ kbModeSummary }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">Embedding 模型</span>
          <span class="metric-value metric-value-model">{{ kb.model || '—' }}</span>
          <span class="metric-sub">向量维度 {{ kb.dim ?? '—' }}</span>
        </div>
        <div class="metric">
          <span class="metric-label">已索引切片</span>
          <span class="metric-value">{{ kbChunksText }}</span>
          <span class="metric-sub">新消息自动入队 · 删除同步清理</span>
        </div>
        <div class="metric">
          <span class="metric-label">每轮证据上限</span>
          <span class="metric-value">{{ kb.finalK !== undefined && kb.finalK !== null ? kb.finalK + ' 条' : '—' }}</span>
          <span class="metric-sub">仅当前群召回 · 回答附带来源</span>
        </div>
      </div>
      <div class="kb-reindex">
        <div class="kb-reindex-copy">
          <span class="kb-reindex-title">按群补索引</span>
          <span class="kb-reindex-hint">新消息会自动索引；较早的历史消息按群号补建向量。向量服务异常时会自动降级为关键词检索。</span>
        </div>
        <form class="kb-reindex-form" novalidate @submit.prevent="submitKbReindex">
          <input
            v-model.trim="reindexGroupId"
            class="kb-input kb-input-group"
            type="text"
            inputmode="numeric"
            autocomplete="off"
            maxlength="64"
            placeholder="输入群号"
            aria-label="要补索引的群号"
          />
          <label class="kb-limit-label">
            <span>最多</span>
            <input
              v-model.number="reindexLimit"
              class="kb-input kb-input-limit"
              type="number"
              min="1"
              max="5000"
              step="1"
              aria-label="单次最多投递条数"
            />
            <span>条</span>
          </label>
          <button class="kb-reindex-btn" type="submit" :disabled="reindexing || kb.enabled === false">
            {{ reindexing ? '投递中...' : '开始补索引' }}
          </button>
        </form>
        <p v-if="reindexFeedback" class="kb-reindex-feedback" :class="{ 'is-error': reindexError }" role="status">{{ reindexFeedback }}</p>
      </div>
    </div>

    <div class="component-grid">
      <div v-for="item in components" :key="item.key" class="component-card">
        <div class="component-header">
          <div class="component-status-dot" :class="{ active: item.running, degraded: item.state === 'DEGRADED', failed: item.state === 'FAILED' }"></div>
          <span class="component-title">{{ item.title }}</span>
          <span class="component-mode-tag" :class="{ auto: item.autoStart }">{{ item.autoStart ? '登录后自动启动' : '仅手动启动' }}</span>
          <span class="component-status-text">{{ item.statusText }}</span>
        </div>
        <p v-if="item.hint" class="component-hint">{{ item.hint }}</p>
        <div class="component-actions">
          <button class="btn-start" :disabled="item.starting || item.running || !item.canStart" :title="item.canStart ? '' : (item.running ? '组件已在运行' : '后端当前不允许启动该组件')" @click="item.start()">
            {{ item.starting ? '启动中...' : '启动' }}
          </button>
          <button class="btn-stop" :disabled="item.stopping || !item.running || !item.canStop" :title="item.canStop ? '' : (!item.running ? '组件未运行' : '后端当前不允许停止该组件')" @click="item.stop()">
            {{ item.stopping ? '停止中...' : '停止' }}
          </button>
          <button class="btn-restart" :disabled="item.restarting || item.starting || item.stopping" @click="item.restart()">
            {{ item.restarting ? '重启中...' : '重启' }}
          </button>
        </div>
        <p v-if="componentErrors[item.key]" class="component-error">
          最近一次操作失败：{{ componentErrors[item.key] }}
        </p>
        <a v-if="item.hasWebui" :href="item.webui" target="_blank" class="webui-link" @click="onOpenWebUi(item, $event)">
          <Icon name="globe" :size="14" /> 打开 {{ item.title }} WebUI
        </a>
      </div>
    </div>

    <!-- 运行配置概览（只读） -->
    <div class="component-grid two-col">
      <div class="section-card">
        <div class="section-card-header">
          <h4>AI 摘要</h4>
          <button class="btn-link" @click="setActiveTab('ai-summary')">前往设置</button>
        </div>
        <div v-if="summaryLoading" class="component-readonly">读取中...</div>
        <div v-else class="component-readonly">
          <div class="readonly-row">
            <span>功能开关</span>
            <span :class="summaryConfig.enabled === false ? 'text-danger' : 'text-ok'">
              {{ summaryConfig.enabled === false ? '已关闭（摘要接口返回 403）' : '已开启' }}
            </span>
          </div>
          <div class="readonly-row"><span>每日额度</span><span>{{ summaryConfig.dailyLimit ?? '-' }} 条</span></div>
          <div class="readonly-row"><span>最短内容长度</span><span>{{ summaryConfig.minLength ?? '-' }}</span></div>
          <div class="readonly-row"><span>群白名单</span><span>{{ summaryConfig.groupWhitelist || '全部群' }}</span></div>
          <div class="readonly-row"><span>定时日报</span><span>{{ summaryConfig.digestCron || '未配置' }}</span></div>
        </div>
      </div>

      <div class="section-card">
        <div class="section-card-header">
          <h4>AstrBot 人格</h4>
          <button class="btn-link" @click="setActiveTab('config')">前往配置</button>
        </div>
        <div v-if="personaLoading" class="component-readonly">读取中...</div>
        <div v-else-if="personaError" class="component-readonly text-danger">{{ personaError }}</div>
        <div v-else class="component-readonly">
          <div class="readonly-row"><span>可用人格</span><span>{{ personas.length }} 个</span></div>
          <ul class="persona-list">
            <li v-for="p in personas.slice(0, 6)" :key="p.id || p.name">
              {{ p.name || p.id }}
              <span v-if="p.isDefault" class="restart-badge">默认</span>
            </li>
          </ul>
          <p class="persona-note">人格即「两层提示词」中的人格层，管理员可让用户在前端自助切换。</p>
        </div>
      </div>
    </div>

    <!-- 渠道感知：NapCat 显示二维码，SnowLuma 显示控制台入口，官方显示添加机器人 -->
    <div v-if="admission.type === 'qr' && admission.provider !== 'official'" class="section-card">
      <div class="section-card-header">
        <h4>NapCat 登录</h4>
        <span class="page-header-meta">WebUI：{{ napCatWebUiUrl || 'http://127.0.0.1:6099/webui' }}</span>
      </div>
      <div class="login-area">
        <div v-if="qrCode" class="qrcode-box">
          <img :src="qrCode" alt="NapCat登录二维码" />
          <p>请使用 QQ 扫码登录</p>
          <button class="btn-refresh" @click="refreshQrCode">刷新二维码</button>
          <label class="auto-login-label"><input type="checkbox" v-model="autoLogin" @change="onAutoLoginChange" /> 下次自动登录</label>
        </div>
        <div v-else class="loading-box"><p>获取登录二维码中...</p></div>
      </div>
    </div>

    <div v-else-if="admission.type === 'vnc'" class="section-card">
      <div class="section-card-header">
        <h4>{{ admission.title || 'SnowLuma 登录' }}</h4>
        <span class="page-header-meta">{{ admission.loginState === 'online' ? 'OneBot 在线' : '等待登录' }}</span>
      </div>
      <div class="login-area">
        <p class="channel-hint">{{ admission.instructions }}</p>
        <a :href="admission.actionUrl" target="_blank" rel="noopener" class="btn-refresh">
          {{ admission.loginMode === 'webui' ? '打开 SnowLuma 控制台（进程注入）' : '打开 SnowLuma 远程登录' }}
        </a>
      </div>
    </div>

    <div v-else-if="admission.type === 'qr' && admission.provider === 'official'" class="section-card">
      <div class="section-card-header">
        <h4>{{ admission.title || '添加官方机器人' }}</h4>
        <span class="page-header-meta">{{ admission.loginState === 'online' ? '网关在线' : '网关离线' }}</span>
      </div>
      <div class="login-area">
        <p class="channel-hint">{{ admission.instructions }}</p>
        <img v-if="admission.imageUrl" :src="admission.imageUrl" alt="官方机器人二维码" class="channel-qr" />
        <a v-if="admission.imageUrl" :href="admission.imageUrl" target="_blank" rel="noopener" class="btn-refresh">打开二维码</a>
      </div>
    </div>
  </div>
</template>

<script>
import { computed, inject, onMounted, onUnmounted, ref } from 'vue';
import Icon from '../../components/Icon.vue';
import AdminPageHeader from '../../components/admin/AdminPageHeader.vue';
import { adminApi, astrBotApi, systemApi } from '../../services/api';

export default {
  name: 'AdminComponents',
  components: { Icon, AdminPageHeader },
  setup() {
    const ctrl = inject('adminComponentCtrl');
    const formatBytes = inject('adminFormatFileSize');
    const setActiveTab = inject('adminSetActiveTab', null);
    const showSystemMsg = inject('adminShowMsg', null);

    const statusText = (c) => {
      if (c.state === 'DEGRADED') return '降级（探测失败）';
      if (c.state === 'FAILED') return '失败';
      if (c.state === 'STARTING') return '启动中';
      if (c.state === 'STOPPING') return '停止中';
      return c.running ? '运行中' : '已停止';
    };
    const componentHints = {
      napcat: 'QQ 渠道 · OneBot 接入',
      snowluma: 'QQ 渠道 · Gateway 接入',
      astrbot: 'AI 对话 · 模型网关',
      'gpt-sovits': 'TTS · 语音合成推理',
      embedding: 'RAG 向量化 · 知识库检索',
    };

    const components = computed(() => (ctrl.components.value || []).map((c) => ({
      key: c.id,
      id: c.id,
      title: c.displayName || c.id,
      running: !!c.running,
      state: c.state,
      statusText: statusText(c),
      autoStart: c.autoStart !== false,
      canStart: c.actions?.start !== false,
      canStop: c.actions?.stop !== false,
      starting: ctrl.pending.value[c.id] === 'starting',
      stopping: ctrl.pending.value[c.id] === 'stopping',
      restarting: ctrl.pending.value[c.id] === 'restarting',
      start: () => ctrl.startComponent(c.id),
      stop: () => ctrl.stopComponent(c.id),
      restart: () => ctrl.restartComponent(c.id),
      hasWebui: !!(c.webUi && c.webUi !== '#'),
      webui: c.webUi || '',
      hint: componentHints[c.id] || c.capability || '',
      onOpen: c.legacyKey === 'napcat' ? ctrl.openNapCatWebUI : null,
    })));
    const embeddingComponent = computed(() => components.value.find((c) => c.id === 'embedding'));
    // AI 摘要当前配置（只读概览，设置页可改）
    const summaryConfig = ref({});
    const summaryLoading = ref(true);
    const loadSummaryConfig = async () => {
      summaryLoading.value = true;
      try {
        summaryConfig.value = (await adminApi.getAiSummaryConfig()) || {};
      } catch (e) {
        summaryConfig.value = {};
        if (showSystemMsg) showSystemMsg('读取 AI 摘要配置失败: ' + e.message, 'error');
      } finally {
        summaryLoading.value = false;
      }
    };

    // AstrBot 人格列表（只读）
    const personas = ref([]);
    const personaLoading = ref(true);
    const personaError = ref('');
    const loadPersonas = async () => {
      personaLoading.value = true;
      personaError.value = '';
      try {
        const res = await astrBotApi.getPersonas();
        personas.value = Array.isArray(res) ? res : (res && res.personas) || [];
      } catch (e) {
        personaError.value = '读取人格失败：' + e.message;
      } finally {
        personaLoading.value = false;
      }
    };

    // 登录卡片要按当前渠道渲染：NapCat=二维码，SnowLuma=控制台/进程注入，官方=添加机器人
    const admission = ref({});
    const loadAdmission = async () => {
      try {
        admission.value = (await systemApi.getImAdmission()) || {};
      } catch (e) {
        admission.value = {};
      }
    };

    // 业务指标摘要：进程启动以来累计（重启归零），30 秒刷一次就够
    const metrics = ref({ ai: {}, inbound: {}, reply: {}, tts: {}, ttsQueue: {} });
    const metricsLoading = ref(false);
    const loadMetrics = async () => {
      metricsLoading.value = true;
      try {
        const res = await adminApi.getMetricsSummary();
        metrics.value = (res && res.data) || { ai: {}, inbound: {}, reply: {}, tts: {}, ttsQueue: {} };
      } catch (e) {
        // 指标不可用不影响组件控制
      } finally {
        metricsLoading.value = false;
      }
    };
    const pct = (v) => (v === null || v === undefined ? '—' : Number(v).toFixed(1) + '%');
    const uptimeText = computed(() => {
      const seconds = Number(metrics.value.uptimeSeconds);
      if (!Number.isFinite(seconds) || seconds < 0) return '';
      if (seconds < 60) return `${Math.floor(seconds)} 秒`;
      const hours = Math.floor(seconds / 3600);
      const minutes = Math.floor((seconds % 3600) / 60);
      return hours > 0 ? `${hours} 小时 ${minutes} 分钟` : `${minutes} 分钟`;
    });
    let metricsTimer = null;

    // RAG 知识库：状态直接返回 ApiResponse.data（request 已拆包）；按群补索引交给管理员显式触发
    const kb = ref({});
    const kbLoading = ref(false);
    const kbError = ref('');
    const loadKbStatus = async () => {
      kbLoading.value = true;
      try {
        const res = await adminApi.getKbStatus();
        kb.value = res || {};
        kbError.value = '';
      } catch (e) {
        // 读取失败保留旧值，但明确提示，避免误显示为“已关闭 / 0 片”
        kbError.value = '读取知识库状态失败：' + (e.message || '请稍后重试');
      } finally {
        kbLoading.value = false;
      }
    };
    const kbEnabledText = computed(() => {
      if (kb.value.enabled === true) return '已启用';
      if (kb.value.enabled === false) return '已关闭';
      return '—';
    });
    const kbModeSummary = computed(() => {
      if (kb.value.mode === 'hybrid') {
        if (embeddingComponent.value && !embeddingComponent.value.running) {
          return embeddingComponent.value.starting ? '关键词兜底 · 向量服务启动中' : '关键词兜底 · 向量服务未运行';
        }
        return kb.value.vector === false ? '关键词兜底 · 向量未就绪' : '混合召回 · 向量 + 关键词';
      }
      if (kb.value.mode) return '检索模式 · ' + kb.value.mode;
      if (kb.value.enabled === false) return '未开启检索增强';
      return '读取中…';
    });
    const kbChunksText = computed(() => {
      if (kb.value.chunks === undefined || kb.value.chunks === null) return '—';
      const count = Number(kb.value.chunks);
      return Number.isFinite(count) ? count.toLocaleString('zh-CN') + ' 片' : '—';
    });

    // 按群补索引：只投递任务到 kb.index.queue，不直接等待 embedding 完成
    const reindexGroupId = ref('');
    const reindexLimit = ref(1000);
    const reindexing = ref(false);
    const reindexFeedback = ref('');
    const reindexError = ref(false);
    const submitKbReindex = async () => {
      if (reindexing.value) return;
      const groupId = String(reindexGroupId.value ?? '').trim();
      reindexFeedback.value = '';
      reindexError.value = true;
      if (!groupId) {
        reindexFeedback.value = '请先输入要补索引的群号。';
        return;
      }
      if (!/^[A-Za-z0-9_-]{1,64}$/.test(groupId)) {
        reindexFeedback.value = '群号只能包含字母、数字、短横线或下划线。';
        return;
      }
      const limit = Number(reindexLimit.value);
      if (!Number.isInteger(limit) || limit < 1 || limit > 5000) {
        reindexFeedback.value = '单次投递条数需为 1～5000 的整数。';
        return;
      }
      if (kb.value.enabled === false) {
        reindexFeedback.value = '知识库当前已关闭，请先在配置中启用后再补索引。';
        return;
      }
      reindexing.value = true;
      try {
        const res = await adminApi.reindexKb(groupId, limit);
        const queued = Number(res && res.queued);
        reindexError.value = false;
        reindexFeedback.value = `已为群 ${groupId} 投递 ${Number.isFinite(queued) ? queued : 0} 条消息到索引队列。`;
        loadKbStatus();
      } catch (e) {
        reindexFeedback.value = '补索引失败：' + (e.message || '请稍后重试');
      } finally {
        reindexing.value = false;
      }
    };

    onMounted(() => {
      loadSummaryConfig();
      loadPersonas();
      loadAdmission();
      loadMetrics();
      loadKbStatus();
      metricsTimer = setInterval(() => { loadMetrics(); loadKbStatus(); }, 30000);
    });
    onUnmounted(() => {
      if (metricsTimer) clearInterval(metricsTimer);
    });

    /** NapCat 的 WebUI 地址是运行时探测出来的，需要走 composable 打开而不是固定 href */
    const onOpenWebUi = (item, event) => {
      if (!item.onOpen) return;
      event.preventDefault();
      item.onOpen();
    };

    return {
      components,
      onOpenWebUi,
      componentStatus: ctrl.componentStatus,
      componentErrors: ctrl.componentErrors,
      lastStatusAt: ctrl.lastStatusAt,
      isRefreshing: ctrl.isRefreshing,
      isStartingAll: ctrl.isStartingAll,
      isStoppingAll: ctrl.isStoppingAll,
      startAllComponents: ctrl.startAllComponents,
      stopAllComponents: ctrl.stopAllComponents,
      getComponentStatus: ctrl.getComponentStatus,
      qrCode: ctrl.qrCode,
      napCatWebUiUrl: ctrl.napCatWebUiUrl,
      autoLogin: ctrl.autoLogin,
      refreshQrCode: ctrl.refreshQrCode,
      onAutoLoginChange: ctrl.onAutoLoginChange,
      admission,
      loadAdmission,
      summaryConfig,
      summaryLoading,
      metrics,
      metricsLoading,
      loadMetrics,
      uptimeText,
      kb,
      kbLoading,
      loadKbStatus,
      kbError,
      kbEnabledText,
      kbModeSummary,
      kbChunksText,
      reindexGroupId,
      reindexLimit,
      reindexing,
      reindexFeedback,
      reindexError,
      submitKbReindex,
      pct,
      personas,
      personaLoading,
      personaError,
      formatBytes,
      setActiveTab: setActiveTab || (() => {}),
    };
  },
};
</script>

<style scoped>
.auto-refresh-note { font-size: 12px; color: var(--text-muted, #888); margin: 0 0 14px 0; }

/* 运行指标：三列小卡，数字优先 */
.metrics-card {
  background: var(--card-bg, #fff);
  border: 1px solid var(--border-color, #e8e8e8);
  border-radius: 10px;
  padding: 14px 16px;
  margin-bottom: 16px;
}
.metrics-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 10px; }
.metrics-head h4 { margin: 0; font-size: 14px; color: var(--text-primary, #333); }
.metrics-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 14px; }
.metric { display: flex; flex-direction: column; gap: 3px; }
.metric-label { font-size: 12px; color: var(--text-muted, #999); }
.metric-value { font-size: 20px; font-weight: 700; color: var(--text-primary, #333); font-variant-numeric: tabular-nums; }
.metric-sub { font-size: 11.5px; color: var(--text-muted, #999); }
@media (max-width: 768px) { .metrics-grid { grid-template-columns: 1fr; } }
.component-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 16px; margin-bottom: 20px; }
.component-grid.two-col { grid-template-columns: repeat(2, 1fr); }
.component-card { background: var(--card-bg, #fff); border: 1px solid var(--border-color, #e8e8e8); border-radius: 8px; padding: 18px; }
.component-header { display: flex; align-items: center; gap: 8px; margin-bottom: 14px; }
.component-status-dot { width: 10px; height: 10px; border-radius: 50%; background: #e74c3c; transition: background 0.3s; }
.component-status-dot.active { background: #27ae60; }
.component-status-dot.degraded { background: #f39c12; }
.component-status-dot.failed { background: #e74c3c; }
.component-title { flex: 1; font-weight: 600; font-size: 14px; color: var(--text-primary, #333); }
.component-mode-tag { flex-shrink: 0; padding: 1px 6px; border-radius: 3px; font-size: 10.5px; line-height: 1.55; color: var(--text-secondary, #666); background: var(--bg-tertiary, #f0f0f0); white-space: nowrap; }
.component-mode-tag.auto { color: var(--accent-color, #2471a3); background: color-mix(in srgb, var(--accent-color, #3498db) 12%, transparent); }
.component-status-text { font-size: 12px; color: var(--text-muted, #888); }
.component-hint { margin: -8px 0 14px; font-size: 11.5px; line-height: 1.55; color: var(--ink-2, var(--text-secondary, #666)); }
.component-actions { display: flex; gap: 8px; margin-bottom: 12px; }
.component-actions button { flex: 1; padding: 8px 0; border: none; border-radius: 4px; cursor: pointer; font-size: 13px; font-weight: 500; transition: all 0.2s; }
.btn-start:not(:disabled) { background: #3498db; color: #fff; }
.btn-start:not(:disabled):hover { background: #2980b9; }
.btn-stop:not(:disabled) { background: #e74c3c; color: #fff; }
.btn-stop:not(:disabled):hover { background: #c0392b; }
.btn-restart:not(:disabled) { background: #b35c00; color: #fff; }
.btn-restart:not(:disabled):hover { background: #8f4a00; }
button:disabled { background: #ddd; color: var(--text-muted, #999); cursor: not-allowed; }
.theme-dark button:disabled { background: rgba(255, 255, 255, 0.12); color: var(--text-muted, #8c8c8c); }
.component-error { margin: 0 0 10px 0; font-size: 12px; color: #e74c3c; line-height: 1.5; word-break: break-all; }
.theme-dark .component-error { color: #ef9a9a; }
.webui-link { display: flex; align-items: center; justify-content: center; gap: 6px; padding: 8px; background: var(--bg-tertiary, #f0f7ff); border-radius: 4px; color: var(--accent-color, #1976d2); text-decoration: none; font-size: 12px; transition: background 0.2s; }
.webui-link:hover { background: rgba(52, 152, 219, 0.18); }
.login-area { display: flex; justify-content: center; }
.qrcode-box { text-align: center; }
.qrcode-box img { width: 180px; height: 180px; border: 1px solid var(--border-color, #e0e0e0); border-radius: 6px; }
.qrcode-box p { margin: 8px 0; font-size: 13px; color: var(--text-secondary, #666); }
.btn-refresh { padding: 6px 14px; background: var(--bg-tertiary, #f8f9fa); border: 1px solid var(--border-color, #dee2e6); border-radius: 4px; color: var(--text-secondary, #666); cursor: pointer; font-size: 12px; }
.auto-login-label { display: flex; align-items: center; gap: 6px; margin-top: 10px; font-size: 12px; color: var(--text-secondary, #666); cursor: pointer; }
.auto-login-label input[type="checkbox"] { width: 14px; height: 14px; cursor: pointer; }
.loading-box { padding: 40px; color: var(--text-muted, #888); }
.component-readonly { display: flex; flex-direction: column; gap: 8px; font-size: 13px; color: var(--text-primary, #333); }
.readonly-row { display: flex; justify-content: space-between; gap: 12px; }
.readonly-row > span:first-child { color: var(--text-muted, #888); }
.text-ok { color: var(--success-color, #27ae60); }
.text-danger { color: var(--danger-color, #e74c3c); }
.persona-list { margin: 0; padding-left: 18px; font-size: 13px; color: var(--text-primary, #333); display: flex; flex-direction: column; gap: 4px; }
.persona-note { margin: 4px 0 0 0; font-size: 11.5px; color: var(--text-muted, #999); line-height: 1.5; }
.restart-badge { display: inline-block; margin-left: 6px; padding: 1px 6px; background: rgba(52, 152, 219, 0.14); color: #2980b9; border-radius: 3px; font-size: 10px; }
.theme-dark .restart-badge { background: rgba(52, 152, 219, 0.22); color: #64b5f6; }
.channel-hint { margin: 0 0 12px 0; font-size: 13px; line-height: 1.7; color: var(--text-muted, #888); }
.channel-qr { display: block; width: 180px; height: 180px; margin: 8px auto 12px; border-radius: 8px; background: #fff; }
.login-area .btn-refresh { display: inline-block; text-decoration: none; text-align: center; }
@media (max-width: 1100px) { .component-grid, .component-grid.two-col { grid-template-columns: 1fr; } }

/* 运行指标标题旁的附加值，以及知识库状态/补索引工具 */
.metrics-title-group { display: flex; align-items: baseline; flex-wrap: wrap; gap: 4px 10px; min-width: 0; }
.metrics-caption { font-size: 11.5px; color: var(--text-muted, #888); line-height: 1.5; }
.metric-value-model { font-size: 13px; line-height: 1.65; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, "Liberation Mono", monospace; font-weight: 600; overflow-wrap: anywhere; }
.kb-metrics-grid { grid-template-columns: minmax(0, .9fr) minmax(0, 1.55fr) minmax(0, 1fr) minmax(0, 1fr); }
.kb-state-value { display: inline-flex; align-items: center; gap: 7px; }
.kb-state-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--text-muted, #999); flex: 0 0 auto; }
.kb-state-value.is-on .kb-state-dot { background: var(--success-color, #27ae60); }
.kb-state-value.is-off .kb-state-dot { background: var(--danger-color, #e74c3c); }
.kb-state-value.is-unknown .kb-state-dot { background: var(--text-muted, #bbb); }
.kb-notice { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin: 0 0 12px; padding: 9px 12px; border: 1px solid rgba(231, 76, 60, .28); border-radius: 6px; background: rgba(231, 76, 60, .08); color: var(--danger-color, #c0392b); font-size: 12px; line-height: 1.5; }
.kb-retry { flex: 0 0 auto; padding: 0; border: 0; background: transparent; color: inherit; font: inherit; font-weight: 600; text-decoration: underline; cursor: pointer; }
.kb-reindex { display: flex; flex-wrap: wrap; align-items: center; gap: 10px 16px; margin-top: 16px; padding-top: 14px; border-top: 1px solid var(--border-color, #e8e8e8); }
.kb-reindex-copy { display: flex; flex: 1 1 300px; flex-direction: column; gap: 3px; min-width: 0; }
.kb-reindex-title { color: var(--text-primary, #333); font-size: 12.5px; font-weight: 600; }
.kb-reindex-hint { color: var(--text-muted, #888); font-size: 11.5px; line-height: 1.6; }
.kb-reindex-form { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.kb-input { height: 32px; padding: 0 10px; border: 1px solid var(--border-color, #d9d9d9); border-radius: 4px; background: var(--card-bg, #fff); color: var(--text-primary, #333); font-family: inherit; font-size: 12.5px; outline: none; transition: border-color .16s, box-shadow .16s; }
.kb-input:focus { border-color: var(--accent-color, #3498db); box-shadow: 0 0 0 3px rgba(52, 152, 219, .12); }
.kb-input-group { width: 168px; }
.kb-limit-label { display: inline-flex; align-items: center; gap: 5px; color: var(--text-secondary, #666); font-size: 12px; white-space: nowrap; }
.kb-input-limit { width: 72px; padding: 0 6px; text-align: center; font-variant-numeric: tabular-nums; }
.kb-reindex-btn { height: 32px; padding: 0 14px; border: 1px solid var(--accent-color, #3498db); border-radius: 4px; background: var(--accent-color, #3498db); color: #fff; font-family: inherit; font-size: 12.5px; font-weight: 600; cursor: pointer; transition: opacity .16s, background .16s; }
.kb-reindex-btn:hover:not(:disabled) { opacity: .9; }
.kb-reindex-btn:disabled { opacity: .5; cursor: not-allowed; }
.kb-reindex-feedback { flex-basis: 100%; margin: -2px 0 0; color: var(--text-secondary, #666); font-size: 12px; line-height: 1.6; }
.kb-reindex-feedback.is-error { color: var(--danger-color, #c0392b); }
@media (max-width: 960px) { .kb-metrics-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 600px) { .kb-metrics-grid { grid-template-columns: 1fr; } }
</style>
