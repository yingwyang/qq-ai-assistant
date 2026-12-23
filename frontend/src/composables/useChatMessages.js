import { analysisDisplay } from '../utils/analysisDisplay';
import { ref, computed, nextTick, watch, onMounted, onUnmounted } from 'vue';
import { messageApi } from '../services/api';
import { showToast } from '../components/Toast.vue';
import { useMessageWebSocket } from './useMessageWebSocket';
import { extractImageUrl } from '../utils/messageParser';
import logger from '../utils/logger';

const PAGE_SIZE = 50;
const FALLBACK_POLL_MS = 10000;

/**
 * 聊天消息核心：首屏/历史分页、WS 增量与轮询兜底、滚动位置、未读/已读锚点、
 * 单条 AI 摘要与渲染视图。群切换只认最后一次异步响应，避免快速切群串数据。
 */
export function useChatMessages({ props, emit, groupId, selfQq, loadDigest, resetDigest }) {
  const messages = ref([]);
  const isLoading = ref(false);
  const lastSeenMessageId = ref(null);
  const lastSeenRecvMs = ref(null);
  const unseenCount = ref(0);
  let traversingUnread = false;
  let jumpingToAnchor = false;
  const USER_INPUT_WINDOW_MS = 1500;
  let lastUserScrollInputAt = 0;
  let leftBottomByUser = false;
  const markUserScrollInput = () => { lastUserScrollInputAt = Date.now(); };
  const atBottomState = ref(true);
  const chatImageGallery = computed(() =>
    (messages.value || []).map((msg, index) => {
      const url = extractImageUrl(msg);
      if (!url) return null;
      // 带稳定键：同一张图被重复发送、或缩略图回退到远端链接时，仍能定位到被点击的那一条。
      const key = msg.id != null ? `message:${msg.id}` : (msg.messageId ? `remote:${msg.messageId}` : `index:${index}`);
      return { key, url };
    }).filter(Boolean)
  );

  const lastSeenIndex = computed(() => {
    const seenId = Number(lastSeenMessageId.value || 0);
    const list = messages.value || [];
    if (!seenId || list.length === 0) return -1;
    if (seenId < Number(list[0].id)) return -1;
    for (let i = 0; i < list.length; i++) {
      if (Number(list[i].id) > seenId) return i;
    }
    return -1;
  });
  const lastSeenAnchorId = computed(() =>
    lastSeenIndex.value >= 0 ? messages.value[lastSeenIndex.value]?.id : null
  );
  const anchorOlderThanWindow = computed(() => {
    const seenId = Number(lastSeenMessageId.value || 0);
    const list = messages.value || [];
    if (!seenId || list.length === 0) return false;
    return Number(list[0].id) > seenId;
  });
  const unreadSinceMarkerCount = computed(() => {
    const seenId = Number(lastSeenMessageId.value || 0);
    if (!seenId) return 0;
    if (lastSeenIndex.value >= 0) return messages.value.length - lastSeenIndex.value;
    return anchorOlderThanWindow.value ? messages.value.length : 0;
  });
  const hasUnreadBeforeView = computed(() =>
    anchorOlderThanWindow.value
    || (lastSeenAnchorId.value != null && lastSeenIndex.value < messages.value.length - 1)
  );
  const unseenLabel = computed(() =>
    unseenCount.value > 0 ? `↑ 有 ${unseenCount.value} 条信息未看` : '↑ 上次看到'
  );

  const SENTIMENT_LABELS = { positive: '积极', neutral: '中性', negative: '消极' };

  /**
   * 结构化摘要视图模型：优先后端字段，老数据兼容解析 aiSummary 原始 JSON。
   */
  const buildSummaryView = (message) => {
    const tagsOf = raw => (typeof raw === 'string' && raw ? raw.split(',').map(s => s.trim()).filter(Boolean) : []);
    const withLabel = view => ({
      ...view,
      text: analysisDisplay(view.text),
      sentimentLabel: SENTIMENT_LABELS[view.sentiment] || ''
    });

    if (message.aiSummaryShort || message.aiTags || message.aiSentiment) {
      return withLabel({
        tags: tagsOf(message.aiTags),
        sentiment: message.aiSentiment || '',
        text: message.aiSummaryShort || ''
      });
    }
    const raw = message.aiSummary;
    if (!raw) return null;
    let text = String(raw).trim().replace(/^```[a-zA-Z]*\s*/, '').replace(/\s*```$/, '');
    try {
      const obj = JSON.parse(text);
      return withLabel({
        tags: Array.isArray(obj?.tags) ? obj.tags.filter(Boolean).map(String) : [],
        sentiment: obj?.sentiment || '',
        text: obj?.summary || text
      });
    } catch (e) {
      return withLabel({ tags: [], sentiment: '', text });
    }
  };

  const renderMessages = computed(() =>
    (messages.value || []).map(m => ({ ...m, aiSummaryView: buildSummaryView(m) }))
  );

  const summarizingIds = ref(new Set());
  const isSummarizing = id => summarizingIds.value.has(id);

  const summarizeOne = async (message) => {
    if (!message || isSummarizing(message.id)) return;
    const seq = loadSeq;
    const force = !!message.aiSummaryView;
    const mark = (set, id) => { const n = new Set(set); n.add(id); return n; };
    const unmark = (set, id) => { const n = new Set(set); n.delete(id); return n; };
    summarizingIds.value = mark(summarizingIds.value, message.id);
    try {
      const res = await messageApi.summarize(message.id, force);
      if (seq !== loadSeq) return;
      const original = messages.value.find(item => item.id === message.id);
      if (!original) return;
      const view = res?.summary;
      if (!view) {
        showToast('摘要返回为空，请稍后重试', 'warning');
        return;
      }
      original.aiSummary = JSON.stringify(view);
      original.aiSummaryShort = view.summary || '';
      original.aiSentiment = view.sentiment || '';
      original.aiTags = Array.isArray(view.tags) ? view.tags.join(',') : '';
      showToast(res?.cached ? '已使用已有摘要' : '摘要生成完成', 'success');
    } catch (err) {
      if (seq !== loadSeq) return;
      const msg = err?.message || '摘要生成失败';
      showToast(msg, 'error');
      logger.warn('[summarize] 失败 messageId=', message.id, msg);
    } finally {
      if (seq === loadSeq) summarizingIds.value = unmark(summarizingIds.value, message.id);
    }
  };

  // 改名后旧消息仍带旧群名。标题和发送提示都以当前选中的群为准。
  const currentGroupName = computed(() => {
    if (!groupId.value) return '';
    return props.group?.groupName?.trim() || messages.value.at(-1)?.groupName || `群聊 ${groupId.value}`;
  });
  const messagesContainer = ref(null);
  const currentPage = ref(0);
  const totalMessages = ref(0);
  const hasMore = ref(true);
  const isLoadingMore = ref(false);
  const highlightedMessageId = ref(null);
  let fallbackPollInterval = null;
  let highlightTimer = null;
  const currentUserId = 'current_user';

  const groupMemberMap = ref(new Map());
  const qqNicknameMap = computed(() => {
    const map = new Map(groupMemberMap.value);
    messages.value.forEach(msg => {
      if (msg.userQq && msg.userNickname) {
        map.set(String(msg.userQq), msg.userNickname);
      }
    });
    return map;
  });

  const loadGroupMembers = async (gid, account, seq) => {
    try {
      const members = await messageApi.getGroupMembers(gid, account);
      if (seq !== loadSeq || gid !== groupId.value || account !== selfQq.value) return;
      const map = new Map();
      (members || []).forEach(m => {
        if (m.qq) {
          map.set(String(m.qq), m.nickname || m.qq);
        }
      });
      groupMemberMap.value = map;
    } catch (error) {
      logger.warn('加载群成员昵称映射失败:', error);
    }
  };

  const sortMessagesAsc = (list) => [...list].sort((a, b) => {
    return new Date(a.sendTime || a.timestamp) - new Date(b.sendTime || b.timestamp);
  });

  const mergeMessage = (incoming) => {
    if (incoming.deleted) {
      messages.value = messages.value.filter(m => m.id !== incoming.id);
      return;
    }
    const idx = messages.value.findIndex(m => m.id === incoming.id);
    if (idx >= 0) {
      messages.value[idx] = { ...messages.value[idx], ...incoming };
    } else {
      messages.value.push(incoming);
      messages.value = sortMessagesAsc(messages.value);
    }
  };

  const getLastMessageId = () => {
    if (messages.value.length === 0) return 0;
    return Math.max(...messages.value.map(m => m.id || 0));
  };

  const resolveGroup = () => {
    if (props.group?.groupId) return props.group;
    return null;
  };

  let loadSeq = 0;
  let pendingScroll = false;
  let initializing = false;
  const loadMessages = async (showLoading = true, scrollToBottomFlag = true) => {
    const seq = ++loadSeq;
    const requestGroup = props.group?.groupId || '';
    const requestAccount = props.group?.official ? 'official' : (props.group?.ownerQq || '');
    const scopeMatches = () => seq === loadSeq
      && String(requestGroup) === String(groupId.value || '')
      && String(requestAccount) === String(selfQq.value || '');
    initializing = true;
    atBottomState.value = false;
    isLoadingMore.value = false;
    // 群或接收账号切换时先清空旧可见消息与日报；慢响应只认当前作用域。
    messages.value = [];
    summarizingIds.value = new Set();
    resetDigest();
    try {
      const g = resolveGroup();
      if (!g) {
        initializing = false;
        return;
      }
      const gid = g.groupId;
      const sq = selfQq.value;

      if (showLoading) isLoading.value = true;
      currentPage.value = 0;
      hasMore.value = true;
      lastSeenMessageId.value = null;
      lastSeenRecvMs.value = null;
      unseenCount.value = 0;
      traversingUnread = false;
      leftBottomByUser = false;
      lastUserScrollInputAt = 0;
      lastReadNotifyAt = 0;
      lastSeenNotifyAt = 0;

      const [response, readState] = await Promise.all([
        messageApi.getMessagesByGroupIdPaged(gid, 0, PAGE_SIZE, sq),
        messageApi.getGroupReadState(gid).catch(() => null),
      ]);
      if (!scopeMatches()) return;
      const list = sortMessagesAsc(response.messages || []);
      messages.value = list;
      lastSeenMessageId.value = readState?.lastSeenMessageId ?? null;
      lastSeenRecvMs.value = readState?.lastSeenRecvMs ?? null;
      refreshUnseenCount();

      loadGroupMembers(gid, sq, seq);
      loadDigest(gid);
      totalMessages.value = response.total || list.length;
      hasMore.value = response.hasMore === true
        || (response.total != null && list.length < response.total);
      wsSubscribe(gid);
      wsConnect();

      if (scrollToBottomFlag) pendingScroll = true;
    } catch (error) {
      if (!scopeMatches()) return;
      logger.error('加载消息失败:', error);
      if (showLoading) showToast(`加载消息失败: ${error.message}`, 'error');
    } finally {
      if (scopeMatches()) {
        if (showLoading) isLoading.value = false;
        const release = () => setTimeout(() => {
          if (scopeMatches()) initializing = false;
        }, 400);
        if (pendingScroll) {
          pendingScroll = false;
          await nextTick();
          requestAnimationFrame(() => requestAnimationFrame(() => {
            if (!scopeMatches()) return;
            scrollToBottom(false);
            release();
          }));
        } else {
          release();
        }
      }
    }
  };

  const loadMoreMessages = async () => {
    if (!hasMore.value || isLoadingMore.value || !groupId.value || !selfQq.value) return;
    const seq = loadSeq;
    const requestGroup = groupId.value;
    const requestAccount = selfQq.value;
    const scopeMatches = () => seq === loadSeq
      && String(requestGroup) === String(groupId.value || '')
      && String(requestAccount) === String(selfQq.value || '');
    isLoadingMore.value = true;
    const container = messagesContainer.value;
    const prevScrollHeight = container?.scrollHeight || 0;

    try {
      const oldest = messages.value[0];
      if (!oldest || oldest.serverRecvMs == null || oldest.id == null) {
        currentPage.value += 1;
        const legacy = await messageApi.getMessagesByGroupIdPaged(
          groupId.value, currentPage.value, PAGE_SIZE, selfQq.value
        );
        if (!scopeMatches()) return;
        const legacyOlder = sortMessagesAsc(legacy.messages || []);
        const existing = new Set(messages.value.map(m => m.id));
        messages.value = [...legacyOlder.filter(m => !existing.has(m.id)), ...messages.value];
        hasMore.value = legacy.hasMore === true
          || (legacy.total != null && messages.value.length < legacy.total);
        return;
      }
      const response = await messageApi.getMessagesBefore(
        groupId.value, oldest.serverRecvMs, oldest.id, PAGE_SIZE, selfQq.value
      );
      if (!scopeMatches()) return;
      const older = sortMessagesAsc(response.messages || []);
      if (older.length === 0) {
        hasMore.value = false;
        return;
      }
      const existingIds = new Set(messages.value.map(m => m.id));
      const unique = older.filter(m => !existingIds.has(m.id));
      messages.value = [...unique, ...messages.value];
      hasMore.value = response.hasMore === true;

      nextTick(() => {
        if (container) {
          container.scrollTop = container.scrollHeight - prevScrollHeight;
        }
      });
    } catch (error) {
      if (scopeMatches()) {
        logger.error('加载更多消息失败:', error);
        currentPage.value -= 1;
      }
    } finally {
      if (scopeMatches()) isLoadingMore.value = false;
    }
  };

  const fetchIncremental = async () => {
    if (!groupId.value || !selfQq.value || messages.value.length === 0) return;
    const seq = loadSeq;
    const requestGroup = groupId.value;
    const requestAccount = selfQq.value;
    const scopeMatches = () => seq === loadSeq
      && String(requestGroup) === String(groupId.value || '')
      && String(requestAccount) === String(selfQq.value || '');
    try {
      const afterId = getLastMessageId();
      const newMessages = await messageApi.getMessagesSince(groupId.value, afterId, selfQq.value);
      if (!scopeMatches()) return;
      if (!newMessages?.length) return;
      const wasAtBottom = !initializing && isAtBottom();
      newMessages.forEach(mergeMessage);
      if (wasAtBottom) nextTick(() => scrollToBottom(!hasUnreadBeforeView.value));
      if (!wasAtBottom) refreshUnseenCount();
      emit('new-message-arrived');
    } catch (error) {
      if (scopeMatches()) logger.warn('增量拉取失败:', error);
    }
  };

  const markMessageRecalled = (messageId) => {
    if (!messageId) return;
    const target = messages.value.find(m => String(m.messageId) === String(messageId));
    if (target) target.recalled = true;
  };

  const handleWebSocketMessage = (data) => {
    if (!groupId.value || String(data?.groupId) !== String(groupId.value)) return;
    const account = data.message?.selfQq ?? data.selfQq;
    if (selfQq.value && String(account) !== String(selfQq.value)) return;
    if (data?.type === 'message_poke') {
      const from = qqNicknameMap.value.get(String(data.fromQq)) || data.fromQq || '有人';
      const to = qqNicknameMap.value.get(String(data.targetQq)) || data.targetQq || '某人';
      showToast(`${from} 拍了拍 ${to}`, 'info');
      return;
    }
    if (data?.type === 'message_reaction') {
      const target = messages.value.find(m => m.id === data.messageDbId);
      if (target) target.reactions = data.reactions || [];
      return;
    }
    if (data?.type === 'message_recalled') {
      markMessageRecalled(data.messageId);
      return;
    }
    if (!data.message) return;
    const wasAtBottom = !initializing && isAtBottom();
    if (data.type === 'new_message') {
      mergeMessage(data.message);
      if (wasAtBottom) nextTick(() => scrollToBottom(!hasUnreadBeforeView.value));
      if (!wasAtBottom) refreshUnseenCount();
      emit('new-message-arrived');
    } else if (data.type === 'message_update') {
      mergeMessage(data.message);
    }
  };

  const { connect: wsConnect, subscribe: wsSubscribe, unsubscribe: wsUnsubscribe, disconnect: wsDisconnect, connected: wsConnected } =
    useMessageWebSocket(handleWebSocketMessage);

  const startFallbackPoll = () => {
    stopFallbackPoll();
    fallbackPollInterval = setInterval(fetchIncremental, FALLBACK_POLL_MS);
  };

  const stopFallbackPoll = () => {
    if (fallbackPollInterval) {
      clearInterval(fallbackPollInterval);
      fallbackPollInterval = null;
    }
  };

  watch(wsConnected, (isConnected) => {
    if (isConnected) {
      stopFallbackPoll();
    } else {
      startFallbackPoll();
    }
  });

  const handleScroll = () => {
    if (!messagesContainer.value || isLoadingMore.value) return;
    atBottomState.value = isAtBottom();
    if (Date.now() - lastUserScrollInputAt < USER_INPUT_WINDOW_MS) {
      if (!atBottomState.value) {
        leftBottomByUser = true;
      } else if (leftBottomByUser) {
        leftBottomByUser = false;
        traversingUnread = true;
      }
    }
    if (initializing) return;
    if (messagesContainer.value.scrollTop < 80 && hasMore.value) {
      loadMoreMessages();
    }
    notifySeenIfAtBottom();
    notifyReadIfAtBottom();
  };

  const isSelfMessage = (message) => {
    if (message.userQq && message.selfQq) {
      return message.userQq === message.selfQq;
    }
    if (message.isSelfMessage !== undefined) {
      return message.isSelfMessage;
    }
    return message.userId === currentUserId || message.userName === '我' || message.userNickname === '我';
  };

  const getAvatar = (userQq) => {
    if (userQq) {
      return `https://q.qlogo.cn/headimg_dl?dst_uin=${userQq}&spec=100`;
    }
    return 'https://q.qlogo.cn/headimg_dl?dst_uin=0&spec=100';
  };

  const handleAvatarError = (e) => {
    e.target.src = 'https://q.qlogo.cn/headimg_dl?dst_uin=0&spec=100';
  };

  const scrollToBottom = (notify = true, force = false) => {
    if (!messagesContainer.value) return;
    const container = messagesContainer.value;
    container.scrollTop = container.scrollHeight;
    atBottomState.value = true;
    notifySeenIfAtBottom(true);
    if (notify) notifyReadIfAtBottom(force);
    requestAnimationFrame(() => {
      setTimeout(() => {
        if (messagesContainer.value) {
          messagesContainer.value.scrollTop = messagesContainer.value.scrollHeight;
          if (notify) notifyReadIfAtBottom(force);
        }
      }, 100);
    });
  };

  const isAtBottom = () => {
    if (!messagesContainer.value) return false;
    const container = messagesContainer.value;
    return container.scrollHeight - container.scrollTop - container.clientHeight <= 10;
  };

  const MAX_ANCHOR_PAGES = 8;
  const scrollToLastSeen = async (smooth = true) => {
    if (!Number(lastSeenMessageId.value || 0)) return;
    let pages = 0;
    while (lastSeenAnchorId.value == null && anchorOlderThanWindow.value
        && hasMore.value && pages < MAX_ANCHOR_PAGES) {
      const before = messages.value.length;
      await loadMoreMessages();
      pages += 1;
      if (messages.value.length === before) break;
      await nextTick();
    }
    let anchorId = lastSeenAnchorId.value;
    if (anchorId == null) {
      if (anchorOlderThanWindow.value) {
        const first = messages.value[0];
        const el = first ? document.getElementById('msg-' + first.id) : null;
        atBottomState.value = false;
        traversingUnread = true;
        if (el) {
          jumpingToAnchor = true;
          setTimeout(() => { jumpingToAnchor = false; }, 800);
          el.scrollIntoView({ behavior: smooth ? 'smooth' : 'auto', block: 'start' });
        }
      }
      return;
    }
    if (lastSeenIndex.value <= 1 && hasMore.value) {
      const before = messages.value.length;
      await loadMoreMessages();
      if (messages.value.length > before) await nextTick();
      anchorId = lastSeenAnchorId.value;
    }
    const el = document.getElementById('msg-' + anchorId);
    if (!el) return;
    atBottomState.value = false;
    traversingUnread = true;
    jumpingToAnchor = true;
    setTimeout(() => { jumpingToAnchor = false; }, 800);
    el.scrollIntoView({ behavior: smooth ? 'smooth' : 'auto', block: 'center' });
    startAnchorAlign(anchorId);
  };

  let anchorAlignTimer = null;
  let anchorAlignStop = null;
  const stopAnchorAlign = () => {
    if (anchorAlignTimer) {
      clearInterval(anchorAlignTimer);
      anchorAlignTimer = null;
    }
    if (anchorAlignStop) {
      anchorAlignStop();
      anchorAlignStop = null;
    }
  };
  const startAnchorAlign = (anchorId) => {
    stopAnchorAlign();
    const container = messagesContainer.value;
    if (!container) return;
    const stop = () => stopAnchorAlign();
    ['wheel', 'touchstart', 'keydown', 'pointerdown'].forEach(ev =>
      container.addEventListener(ev, stop, { once: true, passive: true })
    );
    anchorAlignStop = () => {
      ['wheel', 'touchstart', 'keydown', 'pointerdown'].forEach(ev =>
        container.removeEventListener(ev, stop)
      );
    };
    const startedAt = Date.now();
    anchorAlignTimer = setInterval(() => {
      if (Date.now() - startedAt > 1500) { stopAnchorAlign(); return; }
      const el = document.getElementById('msg-' + anchorId);
      if (!el) { stopAnchorAlign(); return; }
      const cr = container.getBoundingClientRect();
      const r = el.getBoundingClientRect();
      const delta = (r.top + r.height / 2) - (cr.top + cr.height / 2);
      if (Math.abs(delta) > 2) container.scrollTop += delta;
    }, 120);
  };

  let unseenTimer = null;
  const refreshUnseenCount = () => {
    const gid = groupId.value;
    if (!gid) { unseenCount.value = 0; return; }
    if (unseenTimer) clearTimeout(unseenTimer);
    unseenTimer = setTimeout(async () => {
      unseenTimer = null;
      const currentAccount = () => (props.group?.official ? '' : (props.group?.ownerQq || ''));
      const account = currentAccount();
      try {
        const res = await messageApi.getUnreadCount(gid, account);
        if (String(gid) !== String(groupId.value || '') || account !== currentAccount()) return;
        unseenCount.value = Number(res?.count) || 0;
      } catch (e) {
        logger.warn('统计未读条数失败:', e);
      }
    }, 250);
  };

  const SEEN_NOTIFY_INTERVAL = 1500;
  let lastSeenNotifyAt = 0;
  const notifySeenIfAtBottom = (force = false) => {
    const gid = groupId.value;
    if (!gid) return;
    if (!force && initializing) return;
    if (!isAtBottom()) return;
    const now = Date.now();
    if (now - lastSeenNotifyAt < SEEN_NOTIFY_INTERVAL) return;
    lastSeenNotifyAt = now;
    emit('seen', {
      groupId: String(gid),
      ownerQq: selfQq.value ? String(selfQq.value) : undefined,
    });
  };

  const READ_NOTIFY_INTERVAL = 1200;
  let lastReadNotifyAt = 0;
  const notifyReadIfAtBottom = (force = false) => {
    const gid = groupId.value;
    if (!gid) return;
    if (jumpingToAnchor) return;
    if (!force && hasUnreadBeforeView.value && !traversingUnread) return;
    if (!isAtBottom()) return;
    const now = Date.now();
    if (now - lastReadNotifyAt < READ_NOTIFY_INTERVAL) return;
    lastReadNotifyAt = now;
    const last = messages.value[messages.value.length - 1] || null;
    const seenId = last ? last.id : lastSeenMessageId.value;
    const seenMs = last ? (last.serverRecvMs ?? lastSeenRecvMs.value) : lastSeenRecvMs.value;
    lastSeenMessageId.value = seenId;
    lastSeenRecvMs.value = seenMs;
    atBottomState.value = true;
    traversingUnread = false;
    unseenCount.value = 0;
    emit('read', {
      groupId: String(gid),
      ownerQq: selfQq.value ? String(selfQq.value) : undefined,
      lastSeenMessageId: seenId ?? null,
      lastSeenRecvMs: seenMs ?? null,
    });
  };

  const handleNavigateToMessage = (messageId) => {
    const target = messages.value.find(m => m.id === messageId || String(m.id) === String(messageId));
    if (!target) {
      showToast('原消息不在当前视图中，请加载更多消息', 'warning');
      return;
    }
    const el = document.getElementById(`msg-${target.id}`);
    if (el) {
      el.scrollIntoView({ behavior: 'smooth', block: 'center' });
      highlightedMessageId.value = target.id;
      if (highlightTimer) clearTimeout(highlightTimer);
      highlightTimer = setTimeout(() => {
        highlightedMessageId.value = null;
      }, 3000);
    } else {
      showToast('原消息不在当前视图中，请加载更多消息', 'warning');
    }
  };

  watch([groupId, selfQq], ([newGid], [oldGid]) => {
    if (oldGid) wsUnsubscribe(oldGid);
    groupMemberMap.value = new Map();
    if (newGid) {
      if (!wsConnected.value) startFallbackPoll();
      loadMessages();
    } else {
      loadSeq++;
      isLoading.value = false;
      summarizingIds.value = new Set();
      stopFallbackPoll();
      messages.value = [];
      resetDigest();
    }
  }, { immediate: true });

  const USER_SCROLL_EVENTS = ['wheel', 'touchstart', 'keydown', 'pointerdown'];
  const bindUserScrollTracking = () => {
    const box = messagesContainer.value;
    if (!box) return;
    USER_SCROLL_EVENTS.forEach(ev => box.addEventListener(ev, markUserScrollInput, { passive: true }));
  };

  onMounted(() => {
    bindUserScrollTracking();
  });

  onUnmounted(() => {
    loadSeq++;
    resetDigest();
    const box = messagesContainer.value;
    if (box) {
      USER_SCROLL_EVENTS.forEach(ev => box.removeEventListener(ev, markUserScrollInput));
    }
    stopFallbackPoll();
    stopAnchorAlign();
    if (unseenTimer) { clearTimeout(unseenTimer); unseenTimer = null; }
    wsDisconnect();
    if (highlightTimer) {
      clearTimeout(highlightTimer);
      highlightTimer = null;
    }
  });

  return {
    messages,
    isLoading,
    isLoadingMore,
    atBottomState,
    chatImageGallery,
    renderMessages,
    isSummarizing,
    summarizeOne,
    currentGroupName,
    messagesContainer,
    highlightedMessageId,
    qqNicknameMap,
    loadMessages,
    handleScroll,
    isSelfMessage,
    getAvatar,
    handleAvatarError,
    lastSeenAnchorId,
    lastSeenMessageId,
    hasUnreadBeforeView,
    unseenCount,
    unseenLabel,
    unreadSinceMarkerCount,
    scrollToLastSeen,
    scrollToBottom,
    handleNavigateToMessage
  };
}
