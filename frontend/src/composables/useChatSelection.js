import { ref, computed } from 'vue';
import { messageApi } from '../services/api';
import { showToast } from '../components/Toast.vue';
import { showConfirm } from '../components/ConfirmDialog.vue';
import { extractForwardMessages } from '../utils/messageParser';
import { officialTranscript } from '../utils/officialTranscript';
import logger from '../utils/logger';

/**
 * 消息选择模式、合并转发、批量删除与 AI 融入分析请求。
 * 只读取消息数组并按数据库 id 发出分析请求；prompt 由后端模板生成。
 */
export function useChatSelection({ props, groupId, messages, qqNicknameMap, capabilities, prepareShare, emit }) {
  const isSelectionMode = ref(false);
  const isMultiSelect = ref(false);
  const selectedMessageIds = ref(new Set());
  const quickSelectCount = ref('');
  const showAnalysisPicker = ref(false);
  const analysisUserPrompt = ref('');

  const selectedMessages = computed(() => Array.from(selectedMessageIds.value));
  const selectedMessagesData = computed(() =>
    messages.value.filter(msg => selectedMessageIds.value.has(msg.id))
  );

  const GROUP_TYPE_LABELS = {
    GAME: '游戏群', STUDY: '学习群', WORK: '工作群',
    HOBBY: '兴趣群', LIFE: '生活群', SOCIAL: '社交群',
    OTHER: '其他群'
  };
  const GROUP_TYPE_RECOMMEND = {
    GAME: ['meme-dictionary', 'integration-guide', 'summary'],
    STUDY: ['summary', 'topic-trend', 'integration-guide'],
    WORK: ['summary', 'integration-guide', 'social-graph'],
    HOBBY: ['meme-dictionary', 'persona-match', 'summary'],
    LIFE: ['integration-guide', 'topic-trend', 'summary'],
    SOCIAL: ['social-graph', 'persona-match', 'integration-guide'],
    OTHER: ['summary', 'integration-guide']
  };
  const groupType = computed(() => {
    const gt = props.group?.groupType;
    return gt && GROUP_TYPE_RECOMMEND[gt] ? gt : 'OTHER';
  });
  const groupTypeLabel = computed(() => GROUP_TYPE_LABELS[groupType.value] || '其他群');
  const analysisTypeOptions = computed(() => {
    const recommended = new Set(GROUP_TYPE_RECOMMEND[groupType.value] || GROUP_TYPE_RECOMMEND.OTHER);
    const list = [
      { value: 'summary', label: '群聊速览', desc: '群主题 / 氛围 / 近期热点，快速了解群在聊什么', iconName: 'chart' },
      { value: 'social-graph', label: '社交图谱', desc: '活跃人物 / 意见领袖 / 话题带动者，知道谁是关键人', iconName: 'network' },
      { value: 'topic-trend', label: '话题趋势', desc: '上升 / 稳定 / 衰退话题，把握参与时机', iconName: 'trending' },
      { value: 'integration-guide', label: '融入指南', desc: '参与建议 / 共同兴趣 / 避雷提示（核心维度）', iconName: 'compass', recommendedBadge: true },
      { value: 'meme-dictionary', label: '梗词典', desc: '群内特有梗 / 缩写 / 表情含义，看懂黑话', iconName: 'book-open' },
      { value: 'persona-match', label: '人格匹配', desc: '形象定位建议 / 发言风格参考，塑造清晰的表达人格', iconName: 'theater' }
    ];
    return list.map(o => ({ ...o, recommended: recommended.has(o.value) }));
  });

  const openAnalysisPicker = () => {
    if (selectedMessages.value.length === 0) {
      showToast('请先选择要分析的消息', 'warning');
      return;
    }
    analysisUserPrompt.value = '';
    showAnalysisPicker.value = true;
  };
  const closeAnalysisPicker = () => { showAnalysisPicker.value = false; };

  const toggleSelectionMode = () => {
    isSelectionMode.value = !isSelectionMode.value;
    if (!isSelectionMode.value) clearSelection();
  };

  const toggleMessageSelection = (messageId) => {
    if (!isMultiSelect.value) {
      if (selectedMessageIds.value.has(messageId)) {
        selectedMessageIds.value.clear();
      } else {
        selectedMessageIds.value.clear();
        selectedMessageIds.value.add(messageId);
      }
    } else {
      if (selectedMessageIds.value.has(messageId)) {
        selectedMessageIds.value.delete(messageId);
      } else {
        selectedMessageIds.value.add(messageId);
      }
    }
  };

  const isSelected = (messageId) => selectedMessageIds.value.has(messageId);
  const clearSelection = () => { selectedMessageIds.value.clear(); };

  /** 官方群只准备可编辑草稿，发出前由用户核对。 */
  const shareSelected = () => {
    if (!props.group?.official) return;
    try {
      if (selectedMessagesData.value.length !== selectedMessages.value.length) throw new Error('请重新选择当前群的消息');
      prepareShare(officialTranscript(selectedMessagesData.value, groupId.value));
      toggleSelectionMode();
      showToast('已放入输入框，请核对后发送到本群。附件和链接仅显示占位文字', 'success');
    } catch (e) {
      showToast(e.message, 'warning');
    }
  };

  const forwardSelected = async () => {
    if (selectedMessages.value.length === 0) return;
    if (!capabilities.value.forwardSend) {
      showToast('当前渠道不支持合并转发', 'warning');
      return;
    }
    const ok = await showConfirm({
      title: '合并转发',
      message: `将把选中的 ${selectedMessages.value.length} 条消息合并转发到本群，发送后不可撤回。`,
      confirmText: '转发',
      type: 'warning',
    });
    if (!ok) return;
    try {
      const res = await messageApi.sendGroupForward(groupId.value, selectedMessages.value);
      showToast(`已合并转发 ${res?.count || selectedMessages.value.length} 条消息`, 'success');
      clearSelection();
    } catch (e) {
      showToast(e?.message || '合并转发失败', 'error');
    }
  };

  const selectRecentMessages = () => {
    const count = parseInt(quickSelectCount.value);
    if (isNaN(count) || count <= 0) {
      showToast('请输入有效的数量', 'warning');
      return;
    }
    const sortedMessages = [...messages.value].sort((a, b) => {
      const timeA = new Date(a.sendTime || a.timestamp || 0);
      const timeB = new Date(b.sendTime || b.timestamp || 0);
      return timeB - timeA;
    });
    selectedMessageIds.value.clear();
    const recentMessages = sortedMessages.slice(0, count);
    recentMessages.forEach(msg => { selectedMessageIds.value.add(msg.id); });
    showToast(`已选择最近 ${recentMessages.length} 条消息`, 'success');
  };

  const cleanMessageText = (text) => {
    if (!text) return '[无内容]';
    return text
      .replace(/\[CQ:image[^\]]*\]/g, '[图片]')
      .replace(/\[CQ:video[^\]]*\]/g, '[视频]')
      .replace(/\[CQ:(?:record|voice)[^\]]*\]/g, '[语音]')
      .replace(/\[CQ:face[^\]]*\]/g, '[表情]')
      .replace(/\[CQ:file[^\]]*\]/g, '[文件]')
      .replace(/\[CQ:at,qq=([^,\]]+)\]/g, (match, qq) => {
        const nickname = qqNicknameMap.value.get(String(qq));
        return nickname ? `@${nickname}` : `@${qq}`;
      })
      .replace(/\[CQ:reply[^\]]*\]/g, '')
      .replace(/\[CQ:forward[^\]]*\]/g, '[聊天记录]')
      .replace(/\[CQ:[^\]]+\]/g, '')
      .trim() || '[无内容]';
  };

  const formatMessageForAnalysis = (msg) => {
    const type = (msg.messageType || 'TEXT').toUpperCase();
    if (type === 'FORWARD') {
      const children = extractForwardMessages(msg);
      if (children.length === 0) return '[聊天记录]';
      const lines = children.map(child => {
        const childType = (child.messageType || 'TEXT').toUpperCase();
        const childText = childType === 'FORWARD'
          ? formatMessageForAnalysis(child)
          : cleanMessageText(child.content);
        return `${child.userNickname || child.userName || '未知用户'}: ${childText}`;
      });
      return `[聊天记录]\n${lines.join('\n')}`;
    }
    if (type === 'IMAGE') return '[图片]';
    if (type === 'VIDEO') return '[视频]';
    if (type === 'VOICE' || type === 'AUDIO') return '[语音]';
    return cleanMessageText(msg.content);
  };

  const analyzeWithType = (analysisType) => {
    if (selectedMessages.value.length === 0) {
      showToast('请先选择要分析的消息', 'warning');
      return;
    }
    const selectedData = selectedMessagesData.value.map(msg => ({
      user: msg.userNickname || msg.userName || '未知用户',
      content: formatMessageForAnalysis(msg)
    }));
    closeAnalysisPicker();
    emit('analysis-result', {
      type: 'request',
      analysisType: analysisType || 'summary',
      messageIds: Array.from(selectedMessageIds.value),
      groupId: groupId.value,
      userPrompt: analysisUserPrompt.value || '',
      messages: selectedData
    });
    isSelectionMode.value = false;
    clearSelection();
  };

  const analyzeSelected = () => analyzeWithType('summary');

  const deleteSelected = async () => {
    if (selectedMessages.value.length === 0) {
      showToast('请先选择要删除的消息', 'warning');
      return;
    }
    const hasMedia = messages.value.some(m => {
      if (!selectedMessages.value.includes(m.id)) return false;
      const type = (m.messageType || 'TEXT').toUpperCase();
      return ['IMAGE', 'VIDEO', 'VOICE', 'AUDIO'].includes(type)
        || (m.content && /^\s*\[CQ:(image|video|record)\b/i.test(m.content))
        || (m.content && String(m.content).startsWith('/images/'));
    });

    const first = await showConfirm({
      title: '删除消息',
      message: hasMedia
        ? `确定要删除选中的 ${selectedMessages.value.length} 条消息吗？删除后无法恢复。`
        : `确定要删除选中的 ${selectedMessages.value.length} 条消息吗？`,
      type: 'warning',
      confirmText: '下一步',
    });
    if (!first) return;

    let deleteMedia = false;
    if (hasMedia) {
      deleteMedia = await showConfirm({
        title: '同时删除媒体文件？',
        message: '选中的消息里包含图片/视频/语音。\n确认：同时删除磁盘上的媒体文件（不可恢复）；\n取消：仅软删除消息记录，媒体文件保留。',
        type: 'warning',
        confirmText: '同时删除媒体',
        cancelText: '仅删除消息',
      });
    }

    try {
      const result = await messageApi.deleteMessagesBatch(selectedMessages.value, deleteMedia);
      const deletedIds = new Set(selectedMessages.value);
      messages.value = messages.value.filter(msg => !deletedIds.has(msg.id));
      showToast(`成功删除 ${result.deletedCount || selectedMessages.value.length} 条消息${deleteMedia ? '（媒体文件已清理）' : ''}`, 'success');
      clearSelection();
      isSelectionMode.value = false;
    } catch (error) {
      logger.error('删除消息失败:', error);
      showToast(`删除失败: ${error.message}`, 'error');
    }
  };

  return {
    isSelectionMode,
    isMultiSelect,
    selectedMessages,
    selectedMessagesData,
    quickSelectCount,
    showAnalysisPicker,
    analysisUserPrompt,
    analysisTypeOptions,
    groupTypeLabel,
    openAnalysisPicker,
    closeAnalysisPicker,
    toggleSelectionMode,
    toggleMessageSelection,
    isSelected,
    clearSelection,
    forwardSelected,
    shareSelected,
    selectRecentMessages,
    analyzeWithType,
    analyzeSelected,
    deleteSelected
  };
}
