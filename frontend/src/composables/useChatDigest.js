import { displayDigest } from '../utils/analysisDisplay';
import { ref, computed } from 'vue';
import { messageApi } from '../services/api';
import { showToast } from '../components/Toast.vue';
import logger from '../utils/logger';

/**
 * 群聊「今日速览」：最新日报、生成/重新生成、历史分页、Markdown 导出与管理员手动推送。
 * 只依赖 groupId；没有日报或无权限时静默降级，不影响消息浏览。
 */
export function useChatDigest(groupId, selfQq) {
  const currentSelfQq = () => String(selfQq?.value ?? selfQq ?? '').trim();
  const contextKey = () => `${groupId.value || ''}\u0000${currentSelfQq()}`;
  let digestLoadSeq = 0;
  let historySeq = 0;
  const groupDigest = ref(null);
  const digestGenerating = ref(false);
  const digestExpanded = ref(false);
  const digestHistory = ref([]);
  const historyPanelOpen = ref(false);
  const digestHistoryLoading = ref(false);
  const digestHistoryLimit = ref(30);
  const digestExporting = ref(false);
  const pushConfirmOpen = ref(false);
  const digestPushing = ref(false);

  const DIGEST_SENTIMENT_LABELS = { positive: '积极', neutral: '中性', negative: '消极' };
  const digestSentimentLabel = computed(() => DIGEST_SENTIMENT_LABELS[groupDigest.value?.sentiment] || '');
  const digestTags = computed(() => {
    const raw = groupDigest.value?.tags;
    if (Array.isArray(raw)) return raw.filter(Boolean).map(String);
    return (typeof raw === 'string' && raw)
      ? raw.split(',').map(s => s.trim()).filter(Boolean)
      : [];
  });

  const viewHistoryDigest = (item) => {
    if (!item) return;
    groupDigest.value = item;
  };

  /** 兼容「data 里直接是日报对象」与「data 被省略（无日报）」两种响应形态 */
  const normalizeDigest = (res) => {
    if (!res || typeof res !== 'object') return null;
    if (res.summary || res.digestDate || res.tags) return displayDigest(res);
    const inner = res.data;
    if (inner && (inner.summary || inner.digestDate || inner.tags)) return displayDigest(inner);
    return null;
  };

  const fetchDigestHistory = async (gid, limit) => {
    if (!gid || !currentSelfQq()) return [];
    const res = await messageApi.getGroupDigests(gid, currentSelfQq(), limit);
    const arr = Array.isArray(res) ? res : (Array.isArray(res?.data) ? res.data : []);
    return arr.filter(Boolean).map(displayDigest);
  };

  const toggleHistoryPanel = async () => {
    historyPanelOpen.value = !historyPanelOpen.value;
    if (!historyPanelOpen.value || !groupId.value) return;
    digestHistoryLoading.value = true;
    const seq = ++historySeq;
    const key = contextKey();
    try {
      const list = await fetchDigestHistory(groupId.value, digestHistoryLimit.value);
      if (seq !== historySeq || key !== contextKey()) return;
      digestHistory.value = list;
    } catch (e) {
      if (seq === historySeq && key === contextKey()) showToast(e?.message || '加载历史速览失败', 'error');
    } finally {
      if (seq === historySeq) digestHistoryLoading.value = false;
    }
  };

  const loadMoreHistory = async () => {
    if (!groupId.value) return;
    const next = Math.min(digestHistoryLimit.value + 30, 200);
    digestHistoryLoading.value = true;
    const seq = ++historySeq;
    const key = contextKey();
    try {
      const list = await fetchDigestHistory(groupId.value, next);
      if (seq !== historySeq || key !== contextKey()) return;
      digestHistory.value = list;
      digestHistoryLimit.value = next;
    } catch (e) {
      if (seq === historySeq && key === contextKey()) showToast(e?.message || '加载更多失败', 'error');
    } finally {
      if (seq === historySeq) digestHistoryLoading.value = false;
    }
  };

  /** 与后端 push 接口拼装口径保持一致，用于发送前预览 */
  const pushPreviewText = computed(() => {
    const d = groupDigest.value;
    if (!d) return '';
    const lines = [`【今日速览】${d.digestDate || ''}`, d.summary || ''];
    if (digestTags.value.length) lines.push('标签：' + digestTags.value.join('、'));
    lines.push('—— 由 AI 生成');
    return lines.join('\n');
  });

  const openPushConfirm = () => {
    if (!groupDigest.value || groupDigest.value.invalid) {
      showToast('当前没有可推送的速览', 'warning');
      return;
    }
    pushConfirmOpen.value = true;
  };

  const confirmPush = async () => {
    if (!pushConfirmOpen.value || digestPushing.value || !groupId.value || !currentSelfQq()
        || !groupDigest.value || groupDigest.value.invalid) return;
    digestPushing.value = true;
    const key = contextKey();
    try {
      const res = await messageApi.pushGroupDigest(groupId.value, currentSelfQq(), groupDigest.value.digestDate);
      if (key !== contextKey()) return;
      pushConfirmOpen.value = false;
      showToast(res?.pushed ? '已推送到群' : '推送完成', 'success');
    } catch (e) {
      if (key === contextKey()) showToast(e?.message || '推送失败', 'error');
    } finally {
      if (key === contextKey()) digestPushing.value = false;
    }
  };

  /** 拉取该群最新一期日报；没有日报时静默置空，不打扰用户 */
  const loadGroupDigest = async (gid) => {
    const seq = ++digestLoadSeq;
    historySeq += 1;
    const key = `${gid || ''}\u0000${currentSelfQq()}`;
    // 切换群/接收账号时先清空旧展示，慢响应回来也不得覆盖新作用域。
    groupDigest.value = null;
    digestHistory.value = [];
    digestExpanded.value = false;
    digestHistoryLoading.value = false;
    digestGenerating.value = false;
    digestPushing.value = false;
    digestExporting.value = false;
    if (!gid || !currentSelfQq()) {
      return;
    }
    try {
      const latest = normalizeDigest(await messageApi.getLatestGroupDigest(gid, currentSelfQq()));
      if (seq !== digestLoadSeq || key !== contextKey()) return;
      groupDigest.value = latest;
      digestExpanded.value = false;
    } catch (error) {
      if (seq !== digestLoadSeq || key !== contextKey()) return;
      groupDigest.value = null;
      logger.warn('[digest] 加载今日速览失败:', error);
    }
    try {
      const list = await messageApi.getGroupDigests(gid, currentSelfQq(), 10);
      if (seq !== digestLoadSeq || key !== contextKey()) return;
      const arr = Array.isArray(list) ? list : (Array.isArray(list?.data) ? list.data : []);
      digestHistory.value = arr.filter(Boolean).map(displayDigest);
    } catch (e) {
      if (seq !== digestLoadSeq || key !== contextKey()) return;
      digestHistory.value = [];
    }
  };

  /**
   * 首次生成 force=false（后端幂等）；已有速览时按钮含义是重新生成，force=true。
   */
  const generateDigest = async () => {
    if (digestGenerating.value || !groupId.value || !currentSelfQq()) return;
    const hadDigest = !!groupDigest.value;
    digestGenerating.value = true;
    const seq = digestLoadSeq;
    const key = contextKey();
    try {
      const view = normalizeDigest(await messageApi.generateGroupDigest(groupId.value, currentSelfQq(), null, hadDigest));
      if (seq !== digestLoadSeq || key !== contextKey()) return;
      if (!view || view.invalid) {
        showToast('未生成有效速览，请稍后重试', 'warning');
        return;
      }
      groupDigest.value = view;
      digestExpanded.value = true;
      showToast(hadDigest ? '今日速览已重新生成' : '今日速览生成完成', 'success');
    } catch (error) {
      if (seq !== digestLoadSeq || key !== contextKey()) return;
      logger.warn('[digest] 生成今日速览失败:', error);
      showToast(error?.message || '生成今日速览失败', 'error');
    } finally {
      if (seq === digestLoadSeq && key === contextKey()) digestGenerating.value = false;
    }
  };

  const toggleDigestExpand = () => { digestExpanded.value = !digestExpanded.value; };

  const resetDigest = () => {
    digestLoadSeq += 1;
    historySeq += 1;
    groupDigest.value = null;
    digestHistory.value = [];
    digestExpanded.value = false;
    digestHistoryLoading.value = false;
    digestGenerating.value = false;
    digestPushing.value = false;
    digestExporting.value = false;
    historyPanelOpen.value = false;
    pushConfirmOpen.value = false;
  };

  /** 导出为 Markdown（纯前端拼装 + Blob 下载，不新增后端接口） */
  const exportDigests = async () => {
    if (!groupId.value || !currentSelfQq() || digestExporting.value) return;
    digestExporting.value = true;
    const key = contextKey();
    try {
      const list = await fetchDigestHistory(groupId.value, 200);
      if (key !== contextKey()) return;
      if (!list.length) {
        showToast('该群还没有速览可以导出', 'warning');
        return;
      }
      const SENT = { positive: '积极', neutral: '中性', negative: '消极' };
      const lines = [
        `# 群 ${groupId.value} 群日报`,
        '',
        `> 导出时间：${new Date().toLocaleString('zh-CN')} · 共 ${list.length} 期`,
        ''
      ];
      list.forEach(d => {
        lines.push(`## ${d.digestDate}（${d.messageCount ?? '-'} 条消息${d.sentiment ? ' · ' + (SENT[d.sentiment] || d.sentiment) : ''}）`);
        lines.push('');
        lines.push(d.summary || '');
        const tags = Array.isArray(d.tags) ? d.tags : String(d.tags || '').split(',').filter(Boolean);
        if (tags.length) {
          lines.push('');
          lines.push('标签：' + tags.map(t => String(t).trim()).filter(Boolean).join('、'));
        }
        lines.push('');
      });
      const blob = new Blob([lines.join('\n')], { type: 'text/markdown;charset=utf-8' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `群日报-${groupId.value}-${new Date().toISOString().slice(0, 10)}.md`;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
      showToast(`已导出 ${list.length} 期速览`, 'success');
    } catch (e) {
      if (key === contextKey()) showToast(e?.message || '导出失败', 'error');
    } finally {
      if (key === contextKey()) digestExporting.value = false;
    }
  };

  return {
    groupDigest,
    digestGenerating,
    digestExpanded,
    digestHistory,
    historyPanelOpen,
    digestHistoryLoading,
    digestHistoryLimit,
    digestExporting,
    pushConfirmOpen,
    digestPushing,
    digestSentimentLabel,
    digestTags,
    pushPreviewText,
    viewHistoryDigest,
    toggleHistoryPanel,
    loadMoreHistory,
    openPushConfirm,
    confirmPush,
    loadGroupDigest,
    generateDigest,
    toggleDigestExpand,
    resetDigest,
    exportDigests
  };
}
