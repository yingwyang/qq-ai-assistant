import { ref, computed, nextTick, watch, onScopeDispose } from 'vue';
import { messageApi, systemApi } from '../services/api';
import { showToast } from '../components/Toast.vue';
import logger from '../utils/logger';

/**
 * 聊天输入区：文本/官方 TTS/附件发送、回复与 @ 目标、拖放读取，以及依赖渠道能力的
 * 表情回应和戳一戳。附件上限由后端 capabilities.maxUploadMb 下发（OneBot 20MB / 官方 5MB）。
 */
export function useChatComposer({ groupId, selfQq, currentGroupName, scrollToBottom, official }) {
  const officialReceiptHint = ref('');
  const composerText = ref('');
  const composerSending = ref(false);
  const recentText = ref(null);
  const recallingText = ref(false);
  let recallTimer;
  let groupVersion = 0;
  const clearReceipt = () => {
    clearTimeout(recallTimer);
    recentText.value = null;
  };
  const drafts = new Map();
  const scopeKey = computed(() => groupId.value ? JSON.stringify([groupId.value, selfQq?.value]) : '');
  const leaveGroup = (next, previous) => {
    groupVersion++;
    officialReceiptHint.value = '';
    clearReceipt();
    if (previous && composerText.value) drafts.set(previous, composerText.value);
    composerText.value = drafts.get(next) || '';
    drafts.delete(next);
    groupMembers.value = [];
    membersLoading.value = false;
    reactionTarget.value = null;
    dropActive.value = false;
    resetComposerExtras();
  };
  watch(scopeKey, leaveGroup, { flush: 'sync' });
  onScopeDispose(() => { groupVersion++; clearReceipt(); drafts.clear(); });

  const recallRecentText = async () => {
    const item = recentText.value;
    if (!item || item.groupId !== groupId.value || recallingText.value) return;
    const version = groupVersion;
    recallingText.value = true;
    try {
      const result = await messageApi.recallGroupText(item.groupId, item.id);
      if (version !== groupVersion) return;
      if (!result?.recalled) throw new Error('未收到撤回确认，请在 QQ 群内核实');
      showToast('已撤回这条群消息', 'success');
    } catch (e) {
      if (version === groupVersion) showToast(e?.message || '撤回未确认，请在 QQ 群内核实', 'error');
    } finally {
      if (recentText.value === item) clearReceipt();
      recallingText.value = false;
    }
  };
  const ttsSending = ref(false);
  const composerRef = ref(null);
  const replyTarget = ref(null);
  const atTargets = ref([]);
  const showAtPicker = ref(false);
  const atSearch = ref('');
  const groupMembers = ref([]);
  const membersLoading = ref(false);
  const attachUploading = ref(false);
  const readingDrop = ref(false);
  const sendBusy = computed(() => composerSending.value || ttsSending.value || attachUploading.value || readingDrop.value);
  const fileInputRef = ref(null);
  const dropActive = ref(false);
  const capabilities = ref({});

  const composerPlaceholder = computed(() => {
    const name = currentGroupName.value || groupId.value;
    const prefix = replyTarget.value ? `回复 ${replyTarget.value.userNickname || replyTarget.value.userQq}：` : '';
    return `${prefix}发送到「${name}」… Enter 发送`;
  });

  const replyPreview = computed(() => {
    const m = replyTarget.value;
    if (!m) return '';
    const raw = m.aiSummaryShort || m.content || '';
    const text = String(raw).replace(/\[CQ:[^\]]*\]/g, '').replace(/\s+/g, ' ').trim();
    return text.length > 36 ? text.slice(0, 36) + '…' : text;
  });

  const filteredMembers = computed(() => {
    const kw = atSearch.value.trim().toLowerCase();
    const list = groupMembers.value || [];
    if (!kw) return list.slice(0, 60);
    return list
      .filter(m => String(m.nickname || '').toLowerCase().includes(kw) || String(m.qq || '').includes(kw))
      .slice(0, 60);
  });

  const loadAtMembers = async () => {
    if (!groupId.value || membersLoading.value) return;
    const version = groupVersion;
    membersLoading.value = true;
    try {
      const res = await messageApi.getGroupMembers(groupId.value, selfQq?.value);
      if (version !== groupVersion) return;
      const arr = Array.isArray(res) ? res : (Array.isArray(res?.data) ? res.data : []);
      groupMembers.value = arr.filter(m => m && m.qq);
    } catch (e) {
      if (version !== groupVersion) return;
      showToast(e?.message || '获取群成员失败', 'error');
      groupMembers.value = [];
    } finally {
      if (version === groupVersion) membersLoading.value = false;
    }
  };

  const toggleAtPicker = async () => {
    showAtPicker.value = !showAtPicker.value;
    atSearch.value = '';
    if (showAtPicker.value && groupMembers.value.length === 0) await loadAtMembers();
  };

  const addAtTarget = (m) => {
    if (!m || !m.qq) return;
    if (!atTargets.value.some(t => t.qq === m.qq)) {
      atTargets.value = [...atTargets.value, { qq: m.qq, nickname: m.nickname || m.qq }];
    }
    showAtPicker.value = false;
    atSearch.value = '';
    nextTick(() => composerRef.value?.focus());
  };

  const removeAtTarget = (qq) => {
    atTargets.value = atTargets.value.filter(t => t.qq !== qq);
  };

  const startReply = (message) => {
    if (!message) return;
    replyTarget.value = message;
    nextTick(() => composerRef.value?.focus());
  };

  const cancelReply = () => { replyTarget.value = null; };

  /** 清空回复/@ 状态（发送成功后调用） */
  const resetComposerExtras = () => {
    replyTarget.value = null;
    atTargets.value = [];
    showAtPicker.value = false;
    atSearch.value = '';
  };

  /** 输入框随内容自动增高（最高 120px） */
  const autoGrowComposer = () => {
    const el = composerRef.value;
    if (!el) return;
    el.style.height = 'auto';
    el.style.height = Math.min(el.scrollHeight, 120) + 'px';
  };

  const prepareShare = (text) => {
    if (composerText.value || replyTarget.value || atTargets.value.length || sendBusy.value) {
      throw new Error('请先处理输入框中的草稿、引用或附件');
    }
    composerText.value = text;
    nextTick(() => {
      autoGrowComposer();
      composerRef.value?.focus();
    });
  };

  // 只清除已确认发送的草稿，避免慢回执把切群后或新输入的内容抹掉。
  const captureDraft = () => {
    const key = scopeKey.value;
    const original = composerText.value;
    const reply = replyTarget.value;
    const targets = atTargets.value;
    return () => {
      if (scopeKey.value !== key) {
        if (drafts.get(key) === original) drafts.delete(key);
        return false;
      }
      if (composerText.value === original) composerText.value = '';
      if (replyTarget.value === reply) replyTarget.value = null;
      if (atTargets.value === targets) atTargets.value = [];
      return true;
    };
  };

  const sendComposerText = async () => {
    const text = composerText.value.trim();
    if ((!text && atTargets.value.length === 0) || sendBusy.value || !groupId.value) return;
    if (text.length > 2000) {
      showToast('消息过长，最多 2000 字', 'warning');
      return;
    }
    composerSending.value = true;
    const version = groupVersion;
    const targetGroup = groupId.value;
    const complete = captureDraft();
    try {
      const result = await messageApi.sendGroupText(targetGroup, {
        text,
        replyToId: replyTarget.value?.id || null,
        atQqs: atTargets.value.map(t => t.qq)
      });
      if (!result?.sent) throw new Error('未收到发送确认，请先到 QQ 核实');
      if (!complete()) return;
      clearReceipt();
      const receipt = result?.textRecall;
      officialReceiptHint.value = official?.value && !receipt?.id ? 'QQ 未返回可撤回的消息 ID，本次无法撤回' : '';
      if (receipt?.id && receipt.validForSeconds > 0) {
        recentText.value = { groupId: targetGroup, id: receipt.id, preview: text.slice(0, 80) || '@群成员' };
        recallTimer = setTimeout(clearReceipt, receipt.validForSeconds * 1000);
      }
      await nextTick();
      if (version !== groupVersion) return;
      autoGrowComposer();
      scrollToBottom();
      showToast('已发送（发送身份：机器人账号）', 'success');
    } catch (e) {
      if (version === groupVersion) showToast(e?.message || '发送失败', 'error');
    } finally {
      composerSending.value = false;
    }
  };

  const sendOfficialTts = async () => {
    const text = composerText.value.trim();
    if (!text || sendBusy.value || !groupId.value) return;
    if (text.length > 500) {
      showToast('语音文本最多 500 字', 'warning');
      return;
    }
    ttsSending.value = true;
    const complete = captureDraft();
    const version = groupVersion;
    try {
      const result = await messageApi.sendOfficialTts(groupId.value, {
        text,
        replyToId: replyTarget.value?.id || null,
      });
      if (!result?.sent) throw new Error('未收到语音发送确认，请先到 QQ 核实');
      if (!complete()) return;
      await nextTick();
      if (version !== groupVersion) return;
      autoGrowComposer();
      showToast('语音已发送到官方群', 'success');
    } catch (e) {
      if (version === groupVersion) showToast(e?.message || '语音发送失败', 'error');
    } finally {
      ttsSending.value = false;
    }
  };

  const canSendFile = computed(() => capabilities.value?.fileSend === true);
  const maxUploadMb = computed(() => {
    const value = Number(capabilities.value?.maxUploadMb);
    return Number.isFinite(value) && value > 0 ? value : 20;
  });
  const maxUploadBytes = computed(() => Math.round(maxUploadMb.value * 1024 * 1024));

  const loadCapabilities = async () => {
    try {
      const st = await systemApi.getImStatus();
      capabilities.value = st?.capabilities || {};
    } catch (e) {
      capabilities.value = {};
    }
  };

  let pickerVersion;
  const triggerAttach = () => {
    if (sendBusy.value) return;
    pickerVersion = groupVersion;
    fileInputRef.value?.click();
  };

  /** 上传并发送一个文件/图片（选文件与拖放共用） */
  const sendAttachFile = async (file) => {
    if (!file || !groupId.value || sendBusy.value) return;
    if (!canSendFile.value) {
      showToast('当前渠道不支持发送文件', 'warning');
      return;
    }
    if (file.size > maxUploadBytes.value) {
      showToast(`文件过大（${(file.size / 1024 / 1024).toFixed(1)}MB），最大 ${maxUploadMb.value}MB`, 'warning');
      return;
    }
    attachUploading.value = true;
    const complete = captureDraft();
    const version = groupVersion;
    try {
      const result = await messageApi.sendGroupMedia(groupId.value, {
        file,
        text: composerText.value.trim(),
        replyToId: replyTarget.value?.id || null,
        atQqs: atTargets.value.map(t => t.qq)
      });
      if (!result?.sent) throw new Error('未收到附件发送确认，请先到 QQ 核实');
      if (!complete()) return;
      await nextTick();
      if (version !== groupVersion) return;
      autoGrowComposer();
      scrollToBottom();
      showToast(`已发送 ${file.name}`, 'success');
    } catch (err) {
      if (version === groupVersion) showToast(err?.message || '发送失败', 'error');
    } finally {
      attachUploading.value = false;
    }
  };

  const onAttachChange = async (e) => {
    const file = e?.target?.files?.[0];
    if (e?.target) e.target.value = '';
    if (pickerVersion !== undefined && pickerVersion !== groupVersion) return;
    await sendAttachFile(file);
  };

  const onDropDragEnter = () => { dropActive.value = true; };
  const onDropDragLeave = () => { dropActive.value = false; };
  const onDropDragOver = (e) => { if (e && e.dataTransfer) e.dataTransfer.dropEffect = 'copy'; };

  const onDropAttach = async (e) => {
    dropActive.value = false;
    if (sendBusy.value || !groupId.value) return;
    const dt = e && e.dataTransfer;
    if (!dt) return;

    const files = Array.from(dt.files || []);
    if (files.length) {
      await sendAttachFile(files[0]);
      return;
    }

    let url = '';
    const html = dt.getData('text/html');
    if (html) {
      const m = /<img[^>]+src=["']([^"']+)["']/i.exec(html);
      if (m) url = m[1];
    }
    if (!url) {
      url = (dt.getData('text/uri-list') || '')
        .split('\n')
        .map((s) => s.trim())
        .find((s) => s && !s.startsWith('#')) || '';
    }
    if (!url) url = (dt.getData('text/plain') || '').trim();
    if (!url) return;
    if (!url.startsWith('/') && !/^https?:\/\//i.test(url)) {
      showToast('无法读取本地文件路径，请用「图片/文件」按钮选择', 'warning');
      return;
    }

    try {
      const parsed = new URL(url, window.location.origin);
      const isBackend = ['localhost', '127.0.0.1'].includes(parsed.hostname) && parsed.port === '8081';
      if (parsed.origin === window.location.origin || isBackend) {
        url = parsed.pathname + parsed.search;
      }
    } catch {
      // 解析失败按原样试
    }

    const version = groupVersion;
    readingDrop.value = true;
    try {
      const resp = await fetch(url, { credentials: 'same-origin' });
      if (!resp.ok) throw new Error('HTTP ' + resp.status);
      const blob = await resp.blob();
      if (version !== groupVersion) return;
      const type = String(blob.type || '');
      if (!type.startsWith('image/') && !type.startsWith('video/') && !type.startsWith('audio/')) {
        showToast('拖入的内容不是图片/音视频，请改用「图片/文件」按钮选择', 'warning');
        return;
      }
      const ext = (type.split('/')[1] || 'png').replace('jpeg', 'jpg');
      readingDrop.value = false;
      await sendAttachFile(new File([blob], '拖入文件.' + ext, { type }));
    } catch (err) {
      if (version !== groupVersion) return;
      logger.warn('拖入文件读取失败:', err);
      showToast('无法读取拖入的文件（可能受跨域限制），请改用「图片/文件」按钮选择', 'error');
    } finally {
      readingDrop.value = false;
    }
  };

  // ===== 表情回应与戳一戳 =====
  const REACTION_EMOJIS = [
    { id: '128077', char: '👍' },
    { id: '128514', char: '😂' },
    { id: '128536', char: '😍' },
    { id: '128561', char: '😱' },
    { id: '128557', char: '😭' },
    { id: '128545', char: '😡' },
    { id: '128527', char: '😏' },
    { id: '128591', char: '🙏' },
  ];
  const reactionTarget = ref(null);
  const reactionChar = (id) => (REACTION_EMOJIS.find(e => e.id === String(id))?.char || '🙂');
  const openReactionPicker = (message) => {
    if (!capabilities.value.reaction) {
      showToast('当前渠道不支持表情回应', 'warning');
      return;
    }
    reactionTarget.value = message;
  };
  const toggleReaction = async (message, emojiId, set) => {
    try {
      const res = await messageApi.setMessageReaction(groupId.value, message.id, emojiId, set);
      message.reactions = res?.reactions || [];
    } catch (e) {
      showToast(e?.message || '表情回应失败', 'error');
    }
  };
  const pickReaction = (emojiId) => {
    const target = reactionTarget.value;
    reactionTarget.value = null;
    if (target) toggleReaction(target, emojiId, true);
  };

  const pokeUser = async (message) => {
    const target = message?.userQq;
    if (!target) return;
    try {
      await messageApi.sendPoke(groupId.value, String(target));
      showToast('已戳一戳', 'success');
    } catch (e) {
      showToast(e?.message || '戳一戳失败', 'error');
    }
  };

  return {
    composerText,
    prepareShare,
    composerSending,
    sendBusy,
    recentText,
    officialReceiptHint,
    recallingText,
    recallRecentText,
    ttsSending,
    sendOfficialTts,
    composerRef,
    autoGrowComposer,
    sendComposerText,
    replyTarget,
    replyPreview,
    atTargets,
    showAtPicker,
    atSearch,
    membersLoading,
    filteredMembers,
    attachUploading,
    dropActive,
    onDropDragEnter,
    onDropDragOver,
    onDropDragLeave,
    onDropAttach,
    fileInputRef,
    composerPlaceholder,
    startReply,
    cancelReply,
    toggleAtPicker,
    addAtTarget,
    removeAtTarget,
    triggerAttach,
    onAttachChange,
    capabilities,
    canSendFile,
    maxUploadMb,
    loadCapabilities,
    REACTION_EMOJIS,
    reactionTarget,
    reactionChar,
    openReactionPicker,
    pickReaction,
    pokeUser,
    toggleReaction
  };
}
