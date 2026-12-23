// API 服务层 — 统一 fetch 封装
import { showToast } from '../components/Toast.vue';
const API_BASE_URL = '/api';

// 防止短时间内多个 401 响应重复触发登出事件导致闪屏
let _unauthorizedHandled = false;

function handleUnauthorized() {
  // 如果已经处理过登出，不再重复触发（避免多个并发请求同时返回 401 时重复 dispatch 事件）
  if (_unauthorizedHandled) return;
  _unauthorizedHandled = true;

  // 通知后端清除 HttpOnly Cookie（fire-and-forget，不 await，不重试）
  fetch('/api/auth/logout', {
    method: 'POST',
    keepalive: true,
  }).catch((e) => {
    // 登出通知失败不影响本地清理流程，但要留痕（原先静默吞掉）
    console.warn('[api] 通知后端登出失败（本地登录态已清理）:', e);
  });

  // 只清理 localStorage 中的非敏感缓存（auth_token 已不再使用 HttpOnly Cookie 方案）
  localStorage.removeItem('user_role');
  localStorage.removeItem('user_info');
  window.dispatchEvent(new CustomEvent('auth:logout'));

  // 1 秒后重置标志，允许后续登录态失效时再次触发
  setTimeout(() => { _unauthorizedHandled = false; }, 1000);
}

async function parseResponse(response, skipUnauthorizedHandling = false) {
  // 读取响应体文本
  const responseText = await response.text();

  // 解析 JSON（如果可能）
  let parsed = null;
  if (responseText) {
    try {
      parsed = JSON.parse(responseText);
    } catch {
      parsed = null;
    }
  }

  // 401 = 未认证/登录过期 → 默认清除登录状态；skipUnauthorizedHandling=true 时仅抛错，不触发全局登出
  if (response.status === 401) {
    if (!skipUnauthorizedHandling) {
      handleUnauthorized();
    }
    const msg = parsed?.error || parsed?.message || '登录已过期，请重新登录';
    const err = new Error(msg);
    err.status = 401;
    if (parsed?.errorCode) err.errorCode = parsed.errorCode;
    if (parsed?.details) err.details = parsed.details;
    throw err;
  }

  // 403 = 已登录但权限不足 → 不清除登录状态
  if (response.status === 403) {
    const msg = parsed?.error || parsed?.message || '权限不足，无法执行此操作';
    const err = new Error(msg);
    err.status = 403;
    if (parsed?.errorCode) err.errorCode = parsed.errorCode;
    if (parsed?.details) err.details = parsed.details;
    throw err;
  }

  // 其他错误状态码
  if (!response.ok || (typeof parsed?.code === 'number' && (parsed.status === 'error' || parsed.code >= 400))) {
    const msg = parsed?.error || parsed?.message || `请求失败（${parsed?.code || response.status}）`;
    const err = new Error(msg);
    err.status = response.ok ? parsed.code : response.status;
    if (parsed?.errorCode) err.errorCode = parsed.errorCode;
    if (parsed?.details) err.details = parsed.details;
    throw err;
  }

  // 空响应体
  if (!parsed) return null;

  // 标准 ApiResponse 格式（有 code 字段且有 data 字段）→ 返回 data
  // 否则（如 AstrBot 控制器自定义格式 {status,data,cost,balance,conversationId,...}）→ 返回整个响应对象
  const hasStandardCode = typeof parsed.code === 'number';
  const hasDataField = parsed.data !== undefined;
  if (hasStandardCode && hasDataField) {
    return parsed.data;
  }
  return parsed;
}

async function request(endpoint, options = {}) {
  const url = `${API_BASE_URL}${endpoint}`;
  const { skipUnauthorizedHandling, ...restOptions } = options;

  const headers = {
    'Content-Type': 'application/json; charset=UTF-8',
    'Accept': 'application/json; charset=UTF-8',
    ...restOptions.headers,
  };

  try {
    const response = await fetch(url, { ...restOptions, headers });
    return await parseResponse(response, skipUnauthorizedHandling);
  } catch (error) {
    // 处理网络错误（服务未启动等情况）
    if (error.name === 'TypeError' && error.message === 'Failed to fetch') {
      throw new Error('服务暂时不可用，请检查后端服务是否已启动');
    }
    // 处理连接被拒绝错误
    if (error.message && error.message.includes('Connection refused')) {
      throw new Error('无法连接到服务器，请检查后端服务是否运行');
    }
    // 隐藏技术堆栈，显示友好提示
    if (error.message && error.message.includes('getsockopt')) {
      throw new Error('服务暂时不可用，请稍后重试');
    }
    if (error.message !== '登录已过期，请重新登录') {
      showToast(error.message || '请求失败', 'error');
    }
    throw error;
  }
}

async function uploadRequest(endpoint, formData) {
  const url = `${API_BASE_URL}${endpoint}`;

  try {
    const response = await fetch(url, {
      method: 'POST',
      body: formData,
    });
    return await parseResponse(response);
  } catch (error) {
    showToast(error.message || '上传失败', 'error');
    if (error.name === 'TypeError' && error.message === 'Failed to fetch') {
      throw new Error('无法连接到服务器，请检查后端服务是否运行');
    }
    throw error;
  }
}

// 带鉴权的文件下载（用于积分流水/订单导出等返回文件流的接口）
// endpoint 已包含 query string；fallbackName 用于响应头无 Content-Disposition 时
async function downloadWithAuth(endpoint, fallbackName = 'download.json') {
  const url = `${API_BASE_URL}${endpoint}`;
  const headers = {
    'Accept': 'application/json, text/plain, */*',
  };
  let response;
  try {
    response = await fetch(url, { headers });
  } catch (error) {
    if (error.name === 'TypeError' && error.message === 'Failed to fetch') {
      throw new Error('服务暂时不可用，请检查后端服务是否已启动');
    }
    throw error;
  }
  if (response.status === 401) {
    handleUnauthorized();
    throw new Error('登录已过期，请重新登录');
  }
  if (response.status === 403) {
    throw new Error('权限不足，无法执行此操作');
  }
  if (!response.ok) {
    let msg = `HTTP error! status: ${response.status}`;
    try {
      const text = await response.text();
      const parsed = text ? JSON.parse(text) : null;
      msg = parsed?.error || parsed?.message || msg;
    } catch (e) {
      // 错误体不是 JSON（网关 HTML 等）时保留原始 HTTP 文案，仅记调试日志
      console.debug('[api] 解析错误响应体失败，使用默认文案:', e);
    }
    throw new Error(msg);
  }
  const blob = await response.blob();
  const cd = response.headers.get('Content-Disposition') || '';
  let filename = fallbackName;
  const star = cd.match(/filename\*=UTF-8''([^;]+)/i);
  const plain = cd.match(/filename="?([^";]+)"?/i);
  if (star) {
    try { filename = decodeURIComponent(star[1]); } catch { filename = star[1]; }
  } else if (plain) {
    filename = plain[1];
  }
  const objectUrl = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = objectUrl;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  URL.revokeObjectURL(objectUrl);
}

export const messageApi = {
  createMessage: (message) => request('/messages', {
    method: 'POST',
    body: JSON.stringify(message),
  }),

  getMessagesByGroupId: (groupId, selfQq) => {
    const params = new URLSearchParams();
    if (selfQq) params.append('selfQq', selfQq);
    const qs = params.toString();
    return request(`/messages/group/${groupId}${qs ? '?' + qs : ''}`);
  },

  getMessagesByGroupIdPaged: (groupId, page = 0, size = 50, selfQq) => {
    const params = new URLSearchParams();
    params.append('page', page);
    params.append('size', size);
    if (selfQq) params.append('selfQq', selfQq);
    return request(`/messages/group/${groupId}/paged?${params.toString()}`);
  },

  // keyset 分页：传当前最旧一条的 serverRecvMs 与 id
  getMessagesBefore: (groupId, beforeRecvMs, beforeId, size = 50, selfQq) => {
    const params = new URLSearchParams();
    params.append('beforeRecvMs', beforeRecvMs);
    params.append('beforeId', beforeId);
    params.append('size', size);
    if (selfQq) params.append('selfQq', selfQq);
    return request(`/messages/group/${encodeURIComponent(groupId)}/before?${params.toString()}`);
  },

  getMessagesSince: (groupId, afterId, selfQq) => {
    const params = new URLSearchParams();
    params.append('afterId', afterId);
    if (selfQq) params.append('selfQq', selfQq);
    return request(`/messages/group/${groupId}/since?${params.toString()}`);
  },

  getEvidence: (groupId, selfQq, messageId) =>
    request('/kb/evidence?' + new URLSearchParams({ groupId, selfQq, messageId })),

  getGroupMembers: (groupId, selfQq) => {
    const query = selfQq ? '?selfQq=' + encodeURIComponent(selfQq) : '';
    return request(`/messages/group/${encodeURIComponent(groupId)}/members${query}`);
  },

  processAllMessages: () => request('/messages/process', { method: 'POST' }),

  /**
   * 单条按需 AI 摘要（阶段 1）
   * @param {number} messageId 消息 id
   * @param {boolean} force 已有摘要时是否强制重新生成（默认 false → 命中缓存直接返回）
   * @returns {Promise<{status:string, cached:boolean, summary:{tags:string[],summary:string,sentiment:string}}>}
   */
  summarize: (messageId, force = false) =>
    request(`/messages/${messageId}/summarize?force=${force ? 'true' : 'false'}`, { method: 'POST' }),

  // ===== AI 摘要阶段 2：批量补摘要（管理后台「数据维护 → AI 摘要」）=====
  /** 批量投递摘要任务；参数：{ groupId?, start?, end?, limit?, minLength?, onlyText? } */
  batchSummarize: (params) => request('/messages/process', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(params || {})
  }),
  /** 批量任务状态：{ queueDepth, processing, doneToday, totalPending, running, config } */
  batchSummarizeStatus: () => request('/messages/process/status'),
  /** 停止批量任务（清空 ai.analysis.queue，保留 DLQ） */
  batchSummarizeStop: () => request('/messages/process/stop', { method: 'POST' }),

  // ===== AI 摘要阶段 3：群日报 =====
  /** 生成/获取指定日期群日报（幂等：当天已有则直接返回；force=true 才重新调用大模型生成） */
  generateGroupDigest: (groupId, selfQq, date, force = false) => {
    const qs = [];
    if (selfQq) qs.push(`selfQq=${encodeURIComponent(selfQq)}`);
    if (date) qs.push(`date=${date}`);
    if (force) qs.push('force=true');
    return request(`/groups/${encodeURIComponent(groupId)}/digest${qs.length ? `?${qs.join('&')}` : ''}`, { method: 'POST' });
  },
  /** 最新一期群日报 */
  getLatestGroupDigest: (groupId, selfQq) =>
    request(`/groups/${encodeURIComponent(groupId)}/digest/latest?selfQq=${encodeURIComponent(selfQq || '')}`),
  /** 历史群日报列表 */
  getGroupDigests: (groupId, selfQq, limit = 30) =>
    request(`/groups/${encodeURIComponent(groupId)}/digests?limit=${limit}&selfQq=${encodeURIComponent(selfQq || '')}`),
  /**
   * 手动把某期日报推送到该 QQ 群（仅管理员；后端不隐式生成，当天没有日报会返回 400）
   * @returns {Promise<{pushed:boolean, groupId:string, digestDate:string, text:string, napcatMessageId:any}>}
   */
  pushGroupDigest: (groupId, selfQq, date) => {
    const qs = [`selfQq=${encodeURIComponent(selfQq || '')}`];
    if (date) qs.push(`date=${date}`);
    return request(`/groups/${encodeURIComponent(groupId)}/digest/push?${qs.join('&')}`, { method: 'POST' });
  },

  /**
   * 按标签 / 关键词搜索群内消息（tag 与 keyword 至少给一个）
   * @returns {Promise<Array<{id,groupId,sendTime,userNickname,userQq,messageType,contentSnippet,aiTags,aiSummaryShort,aiSentiment}>>}
   */
  searchMessages: ({ groupId, tag = '', keyword = '', limit = 50 }) => {
    const qs = new URLSearchParams();
    qs.append('groupId', groupId);
    if (tag) qs.append('tag', tag);
    if (keyword) qs.append('keyword', keyword);
    qs.append('limit', limit);
    return request(`/messages/search?${qs.toString()}`);
  },

  uploadFile: (file, fileType) => {
    const formData = new FormData();
    formData.append('file', file);
    formData.append('fileType', fileType);
    return uploadRequest('/messages/upload', formData);
  },

  sendMessageWithFile: (params) => {
    const formData = new FormData();
    formData.append('groupId', params.groupId);
    formData.append('userQq', params.userQq);
    formData.append('userNickname', params.userNickname);
    formData.append('content', params.content || '');
    formData.append('messageType', params.messageType);
    if (params.file) formData.append('file', params.file);
    return uploadRequest('/messages/send-with-file', formData);
  },

  getFileInfo: (fileId) => request(`/messages/file/${fileId}`),
  deleteFile: (fileId) => request(`/messages/file/${fileId}`, { method: 'DELETE' }),
  deleteMessage: (messageId) => request(`/messages/${messageId}`, { method: 'DELETE' }),
  deleteMessagesBatch: (messageIds, deleteMedia) => request('/messages/delete-batch', {
    method: 'POST',
    body: JSON.stringify({ messageIds, deleteMedia: !!deleteMedia }),
  }),
  deleteMessagesByTypes: (groupId, types, deleteMedia) =>
    request(`/messages/group/${encodeURIComponent(groupId)}/delete-by-types`, {
      method: 'POST',
      body: JSON.stringify({ types, deleteMedia: !!deleteMedia }),
    }),
  deleteGroupConversation: (groupId, ownerQq) =>
    request(`/messages/group/${encodeURIComponent(groupId)}/delete-conversation`, {
      method: 'POST',
      body: JSON.stringify({ ownerQq }),
    }),
  purgeMedia: (types) => request('/messages/purge-media', {
    method: 'POST',
    body: JSON.stringify({ types }),
  }),
  manualArchive: (daysBefore = 90) => request(`/messages/archive?daysBefore=${daysBefore}`, { method: 'POST' }),

  /**
   * 分页扫描本地媒体文件。
   * @param {object|string} options 兼容旧签名（字符串 type）；推荐传对象：
   *        { type, kw, from, to, sort, page, size }
   */
  getMediaFiles: (options = {}, page = 0, size = 20) => {
    const params = typeof options === 'string'
      ? { type: options, page, size }
      : options;
    const query = new URLSearchParams();
    query.append('type', params.type || 'ALL');
    if (params.kw) query.append('kw', params.kw);
    if (params.from) query.append('from', params.from);
    if (params.to) query.append('to', params.to);
    if (params.sort) query.append('sort', params.sort);
    query.append('page', params.page != null ? params.page : 0);
    query.append('size', params.size != null ? params.size : 20);
    return request(`/messages/media-files?${query.toString()}`);
  },

  /** 各类型媒体文件的数量与占用体积（清理预览） */
  getMediaSummary: () => request('/messages/media-files/summary'),

  deleteMediaFiles: (ids) => request('/messages/delete-media-files', {
    method: 'POST',
    body: JSON.stringify({ ids }),
  }),

  getRecentGroups: (sinceTime) => {
    // sinceTime 参数已弃用，现由后端根据 group_read_state 计算未读
    return request('/messages/recent-groups');
  },

  /** 置顶/取消置顶某个群（按用户 + 群 + 所属账号） */
  pinGroup: (groupId, payload) => request(`/messages/pin/${encodeURIComponent(groupId)}`, {
    method: 'POST',
    ...(payload ? { body: JSON.stringify(payload) } : {}),
  }),

  // 滚到聊天框底部才上报；payload 带上最后一条消息作为「上次看到」锚点
  markGroupAsRead: (groupId, payload) => request(`/messages/read/${encodeURIComponent(groupId)}`, {
    method: 'POST',
    ...(payload ? { body: JSON.stringify(payload) } : {}),
  }),

  /** 只清红点：刷新已读时间，保留「上次看到」锚点（进群停在最新一条时调用） */
  markGroupSeen: (groupId) => request(`/messages/seen/${encodeURIComponent(groupId)}`, {
    method: 'POST',
  }),

  /** 读取「上次看到」锚点与最后阅读时间 */
  getGroupReadState: (groupId) => request(`/messages/read/${encodeURIComponent(groupId)}`),

  /** 「上次看到」之后还有多少条没看；selfQq 用来只数当前接收账号的消息 */
  getUnreadCount: (groupId, selfQq) => {
    const qs = selfQq ? `?selfQq=${encodeURIComponent(selfQq)}` : '';
    return request(`/messages/unread/${encodeURIComponent(groupId)}${qs}`);
  },

  /** 官方群 TTS：文本 -> GPT-SoVITS -> 官方语音消息 */
  sendOfficialTts: (groupId, payload) => request(`/groups/${encodeURIComponent(groupId)}/send-tts`, {
    method: 'POST',
    body: JSON.stringify(payload || {}),
  }),
  markAllAsRead: () => request('/messages/read-all', { method: 'POST' }),

  // 群类型管理（走 /api/groups/**）
  getGroupType: (groupId) => request(`/groups/${encodeURIComponent(groupId)}/type`),

  /**
   * 从网页以「机器人账号」身份向该群发送一条文本消息。
   * 有群可见性的用户都能发；限流 10 次/分钟、长度 ≤2000 字；NapCat 未登录 → 503。
   * 本地不插入记录，消息由 NapCat 回传后正常入库（避免重复）。
   * @param {string} groupId
   * @param {string|{text?:string, replyToId?:number, atQqs?:string[]}} payload 传字符串等价于 {text}
   */
  sendGroupText: (groupId, payload) => {
    const body = (typeof payload === 'string') ? { text: payload } : (payload || {});
    return request(`/groups/${encodeURIComponent(groupId)}/send`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        text: body.text || '',
        replyToId: body.replyToId || null,
        atQqs: Array.isArray(body.atQqs) ? body.atQqs : []
      })
    });
  },

  recallGroupText: (groupId, receipt) =>
    request(`/groups/${encodeURIComponent(groupId)}/recall-text`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ receipt })
    }),

  /**
   * 向该群发送图片或文件（multipart）。
   * 图片 ≤4MB 走 base64 图片段，更大的图片与其它文件走 NapCat upload_group_file；上限 20MB。
   * @param {string} groupId
   * @param {{file:File, text?:string, replyToId?:number, atQqs?:string[]}} params
   */
  sendGroupMedia: (groupId, params) => {
    const formData = new FormData();
    formData.append('file', params.file);
    if (params.text) formData.append('text', params.text);
    if (params.replyToId) formData.append('replyToId', String(params.replyToId));
    if (Array.isArray(params.atQqs) && params.atQqs.length) formData.append('atQqs', params.atQqs.join(','));
    return uploadRequest(`/groups/${encodeURIComponent(groupId)}/send-media`, formData);
  },
  // 群内戳一戳
  sendPoke: (groupId, userQq) =>
    request(`/groups/${encodeURIComponent(groupId)}/poke`, {
      method: 'POST',
      body: JSON.stringify({ userQq })
    }),
  // 表情回应：set=true 贴，false 取消
  setMessageReaction: (groupId, messageDbId, emojiId, set) =>
    request(`/groups/${encodeURIComponent(groupId)}/messages/${messageDbId}/reaction`, {
      method: 'POST',
      body: JSON.stringify({ emojiId, set })
    }),
  // 合并转发：传数据库自增 id 数组（最多 20 条）
  sendGroupForward: (groupId, messageIds) => {
    return request(`/groups/${encodeURIComponent(groupId)}/send-forward`, {
      method: 'POST',
      body: JSON.stringify({ messageIds })
    });
  },
  setGroupType: (groupId, groupType) =>
    request(`/groups/${encodeURIComponent(groupId)}/type`, {
      method: 'PUT',
      body: JSON.stringify({ groupType }),
    }),
  recognizeGroupType: (groupId, selfQq, force = false) => {
    const qs = new URLSearchParams();
    if (selfQq) qs.set('selfQq', selfQq);
    if (force) qs.set('forceRefresh', 'true');
    const query = qs.toString();
    return request(`/groups/${encodeURIComponent(groupId)}/recognize-type${query ? `?${query}` : ''}`, { method: 'POST' });
  },
};

// 系统控制类接口：失败时仅抛错给调用方显示 toast，不触发全局 401 登出/清存储/跳转
const systemRequest = (endpoint, options = {}) =>
  request(endpoint, { ...options, skipUnauthorizedHandling: true });

export const systemApi = {
  startAllComponents: () => systemRequest('/system/start-all', { method: 'POST' }),
  stopAllComponents: () => systemRequest('/system/stop-all', { method: 'POST' }),
  startAstrBot: () => systemRequest('/system/start-astrbot', { method: 'POST' }),
  stopAstrBot: () => systemRequest('/system/stop-astrbot', { method: 'POST' }),
  startNapCat: () => systemRequest('/system/start-napcat', { method: 'POST' }),
  stopNapCat: () => systemRequest('/system/stop-napcat', { method: 'POST' }),
  autoConfigureNapCat: () => systemRequest('/system/napcat/auto-configure', { method: 'POST' }),
  startGptSovits: () => systemRequest('/system/start-gptsovits', { method: 'POST' }),
  stopGptSovits: () => systemRequest('/system/stop-gptsovits', { method: 'POST' }),
  generateVoice: (text, character = null) => systemRequest('/system/tts', {
    method: 'POST',
    body: JSON.stringify({ text, character }),
  }),
  getTtsCharacters: () => systemRequest('/system/tts/characters', { method: 'GET' }),
  switchTtsCharacter: (character) => systemRequest('/system/tts/switch-character', {
    method: 'POST',
    body: JSON.stringify({ character }),
  }),
  convertVoice: (path) => systemRequest('/system/convert-voice', {
    method: 'POST',
    body: JSON.stringify({ path }),
  }),
  getComponentStatus: () => systemRequest('/system/component-status'),
  // 统一组件 API（组件中心数据驱动）
  getComponents: () => systemRequest('/system/components'),
  startComponent: (id) => systemRequest('/system/components/' + encodeURIComponent(id) + '/start', { method: 'POST' }),
  restartComponent: (id) => systemRequest('/system/components/' + encodeURIComponent(id) + '/restart', { method: 'POST' }),
  stopComponent: (id, body = {}) => systemRequest('/system/components/' + encodeURIComponent(id) + '/stop', {
    method: 'POST',
    body: JSON.stringify(body),
  }),
  getImStatus: () => systemRequest('/system/im/status'),
  getImAdmission: () => systemRequest('/system/im/admission'),
  getNapCatWebUiUrl: () => systemRequest('/system/napcat/webui-url'),
  getNapCatQrCode: () => systemRequest('/system/napcat/qrcode'),
  getNapCatQrCodePath: () => systemRequest('/system/napcat/qrcode-path'),
  checkNapCatLoginStatus: () => systemRequest('/system/napcat/login-status'),
  healthCheck: () => systemRequest('/system/health'),
  getDiskUsage: () => systemRequest('/system/disk-usage'),
};

export const astrBotApi = {
  sendMessage: (params) => request('/astrbot/send', {
    method: 'POST',
    body: JSON.stringify(params),
  }),

  /**
   * 带图提问：图片字节直接交给后端（落到 uploads/chat-tmp/ 再交 AstrBot 转 attachment）。
   * 刻意不走 /messages/upload —— 那条链路依赖 MinIO，本机未启动时会 "Failed to connect to /127.0.0.1:9000"。
   */
  sendMessageWithImage: (params) => {
    const formData = new FormData();
    formData.append('file', params.file);
    formData.append('message', params.message || '');
    if (params.conversationId) formData.append('conversationId', params.conversationId);
    if (params.groupId) formData.append('groupId', params.groupId);
    if (params.useKb) formData.append('useKb', 'true');
    if (params.selfQq) formData.append('selfQq', params.selfQq);
    if (params.userQq) formData.append('userQq', params.userQq);
    if (params.userNickname) formData.append('userNickname', params.userNickname);
    formData.append('model', params.model || 'default');
    return uploadRequest('/astrbot/send-with-image', formData);
  },
  analyzeGroup: (groupId, messageCount = 50, type = 'summary', selfQq = '') => request('/astrbot/analyze', {
    method: 'POST',
    body: JSON.stringify({ groupId, messageCount, type, ...(selfQq ? { selfQq } : {}) }),
  }),
  // 分析前端选中的消息（按 analysisType 定制模板（6 种融入导向分析）
  analyzeSelected: (params) => request('/astrbot/analyze-selected', {
    method: 'POST',
    body: JSON.stringify(params),
  }),
  getStatus: () => request('/astrbot/status'),

  /**
   * 双层提示词「人层」：可选人格列表 + 当前用户的选择。
   * 返回 { data: { personas: [{personaId, preview, isDefault, cloneReady}], selection: {...} } }
   */
  getPersonas: () => request('/astrbot/personas'),

  /** 选择人格（personaId 传空 = 恢复默认，不指定人格）。首次选中会返回 restarted:true */
  selectPersona: (personaId) => request('/astrbot/persona', {
    method: 'POST',
    body: JSON.stringify({ personaId }),
  }),
  getConversations: (params = {}) => {
    const queryParams = new URLSearchParams();
    if (params.groupId) queryParams.append('groupId', params.groupId);
    if (params.selfQq) queryParams.append('selfQq', params.selfQq);
    if (params.userQq) queryParams.append('userQq', params.userQq);
    if (params.page) queryParams.append('page', params.page);
    if (params.size) queryParams.append('size', params.size);
    const query = queryParams.toString();
    return request(`/astrbot/conversations${query ? '?' + query : ''}`);
  },
  getConversation: (conversationId, selfQq) =>
    request(`/astrbot/conversations/${conversationId}${selfQq ? `?selfQq=${encodeURIComponent(selfQq)}` : ''}`),
  getConversationMessages: (conversationId, page = 0, size = 50, selfQq) =>
    request(`/astrbot/conversations/${conversationId}/messages?page=${page}&size=${size}${selfQq ? `&selfQq=${encodeURIComponent(selfQq)}` : ''}`),
  createConversation: (params) => request('/astrbot/conversations', {
    method: 'POST',
    body: JSON.stringify(params),
  }),
  updateConversationTitle: (conversationId, title, selfQq) =>
    request(`/astrbot/conversations/${conversationId}/title`, {
      method: 'PUT',
      body: JSON.stringify({ title, selfQq }),
    }),
  archiveConversation: (conversationId, selfQq) =>
    request(`/astrbot/conversations/${conversationId}/archive${selfQq ? `?selfQq=${encodeURIComponent(selfQq)}` : ''}`, { method: 'POST' }),
  deleteConversation: (conversationId, selfQq) =>
    request(`/astrbot/conversations/${conversationId}${selfQq ? `?selfQq=${encodeURIComponent(selfQq)}` : ''}`, { method: 'DELETE' }),
  getConversationStats: (conversationId, selfQq) =>
    request(`/astrbot/conversations/${conversationId}/stats${selfQq ? `?selfQq=${encodeURIComponent(selfQq)}` : ''}`),
  // 模型管理
  getModels: () => request('/astrbot/models'),
  setModel: (model) => request('/astrbot/set-model', {
    method: 'POST',
    body: JSON.stringify({ model }),
  }),
};

const directPath = '/user/official-bot/direct';
export const officialInboxApi = {
  list: page => request(directPath + '?page=' + page),
  history: (id, before) => request(directPath + '/' + id + (before ? '?before=' + before : '')),
  autoReply: (id, enabled) => request(directPath + '/' + id + '/auto-reply?enabled=' + enabled, { method: 'PUT' }),
  draft: id => request(directPath + '/' + id + '/draft', { method: 'POST' }),
  send: (id, payload) => request(directPath + '/' + id + '/messages', {
    method: 'POST', body: JSON.stringify(payload)
  }),
  media: (id, file, active) => {
    const form = new FormData();
    form.append('file', file);
    form.append('active', String(active));
    return uploadRequest(directPath + '/' + id + '/media', form);
  },
};

export const userApi = {
  // 官方机器人：每个用户自己的 AppID/Secret/添加二维码
  getOfficialBot: () => request('/user/official-bot'),
  saveOfficialBot: (data) => request('/user/official-bot', {
    method: 'PUT',
    body: JSON.stringify(data || {}),
  }),
  activateOfficialBot: () => request('/user/official-bot/activate', { method: 'POST' }),
  generateOfficialBindCode: () => request('/user/official-bindings/code', { method: 'POST' }),
  getOfficialBindings: () => request('/user/official-bindings'),

  getSettings: (userId) => request(`/user/settings?userId=${userId}`),
  fetchProviderModels: provider => request('/user/provider-models/fetch', {
    method: 'POST', body: JSON.stringify({ provider }),
  }),
  saveSettings: (params) => request('/user/settings', {
    method: 'POST',
    body: JSON.stringify(params),
  }),
  // 把面板里的提供商真正写进 AstrBot（provider_sources + 可选模型），否则模型列表里永远没有它
  injectProvider: (payload) => request('/user/providers/inject', {
    method: 'POST',
    body: JSON.stringify(payload),
  }),
  getProfile: () => request('/user/profile'),
  updateProfile: (params) => request('/user/profile', {
    method: 'PUT',
    body: JSON.stringify(params),
  }),
  uploadAvatar: (file, type = 'user') => {
    const formData = new FormData();
    formData.append('file', file);
    // 用户头像走 /api/user/avatar（普通用户可用）；群头像等管理员场景走 /api/avatar/upload
    if (type === 'group' || type === 'bot') {
      formData.append('type', type);
      return uploadRequest('/avatar/upload', formData);
    }
    return uploadRequest('/user/avatar', formData);
  },
  getQqBindings: () => request('/user/qq-bindings'),
  sendQqBindingCode: (qqNumber) => request('/user/qq-bindings/send-code', {
    method: 'POST',
    body: JSON.stringify({ qqNumber }),
  }),
  bindQq: (params) => request('/user/qq-bindings', {
    method: 'POST',
    body: JSON.stringify(params),
  }),
  unbindQq: (bindingId) => request(`/user/qq-bindings/${bindingId}`, { method: 'DELETE' }),
  setDefaultQq: (bindingId) => request(`/user/qq-bindings/${bindingId}/default`, { method: 'PUT' }),
  getDefaultQq: () => request('/user/qq-bindings/default'),
};

export const dashboardApi = {
  getStats: () => request('/dashboard/stats'),
  getMessageTrend: (days = 7, interval = 'day') => request(`/dashboard/message-trend?days=${days}&interval=${interval}`),
  getGroupRanking: () => request('/dashboard/group-ranking'),
  getQQRanking: () => request('/dashboard/qq-ranking'),
  getMessageTypeDistribution: () => request('/dashboard/message-type-distribution'),
  getHourlyDistribution: () => request('/dashboard/hourly-distribution'),
  getAiTrend: () => request('/dashboard/ai-trend'),
};

export const userDashboardApi = {
  getStats: () => request('/user/dashboard/stats'),
  getMessageTrend: (days, interval) => request(`/user/dashboard/message-trend?days=${days}&interval=${interval}`),
  getGroupRanking: () => request('/user/dashboard/group-ranking'),
  getMessageTypeDistribution: () => request('/user/dashboard/message-type-distribution'),
  getAiTrend: () => request('/user/dashboard/ai-trend'),
};

export const creditsApi = {
  /** GET /api/credits/balance → { balance, totalEarned, totalSpent, subscriptionTier, subscriptionExpiresAt, ... } */
  getBalance: () => request('/credits/balance'),
  /** POST /api/credits/sign-in → { points, streakDays, newBalance } */
  signIn: () => request('/credits/sign-in', { method: 'POST' }),
  /** @deprecated 使用 signIn() */
  doSignIn: () => request('/credits/sign-in', { method: 'POST' }),
  /** GET /api/credits/sign-in/status?range= → { todayDone, streakDays, calendar } */
  getSignInStatus: (range = 7) =>
    request(`/credits/sign-in/status?range=${encodeURIComponent(range)}`),
  /** GET /api/credits/rewards → 奖励列表 */
  getRewards: () => request('/credits/rewards'),
  /**
   * GET /api/credits/transactions
   * 支持 { type, direction, start, end, page, size, relatedId }
   * 兼容旧字段 startDate/endDate
   */
  getTransactions: (params = {}) => {
    const qs = new URLSearchParams();
    if (params.page !== undefined) qs.append('page', params.page);
    if (params.size !== undefined) qs.append('size', params.size);
    if (params.direction) qs.append('direction', params.direction);
    if (params.type) qs.append('type', params.type);
    const start = params.start || params.startDate;
    const end = params.end || params.endDate;
    if (start) qs.append('start', start);
    if (end) qs.append('end', end);
    if (params.relatedId) qs.append('relatedId', params.relatedId);
    const query = qs.toString();
    return request(`/credits/transactions${query ? '?' + query : ''}`);
  },
  /** GET /api/credits/trend?days= → { series: [{ date, earned, spent, net }] } */
  getTrend: (days = 7) => request(`/credits/trend?days=${days}`),
};

export const personaApi = {
  list: () => request('/persona/list'),
  get: (id) => request(`/persona/${id}`),
  create: (params) => request('/persona', { method: 'POST', body: JSON.stringify(params) }),
  update: (id, params) => request(`/persona/${id}`, { method: 'PUT', body: JSON.stringify(params) }),
  delete: (id) => request(`/persona/${id}`, { method: 'DELETE' }),
  setDefault: (personaId) => request('/persona/set-default', {
    method: 'POST',
    body: JSON.stringify({ personaId }),
  }),
  getDefault: () => request('/persona/default'),
};

export const authApi = {
  // rememberMe=true 时后端签发更长有效期（默认 30 天）的 Cookie
  login: (username, password, rememberMe = false) => request('/auth/login', {
    method: 'POST',
    body: JSON.stringify({ username, password, rememberMe }),
  }),
  register: (username, password, nickname, inviteCode) => request('/auth/register', {
    method: 'POST',
    // inviteCode 为可选（注册门禁开启时必填）；留空不提交该字段，保持原有请求体形状
    body: JSON.stringify({ username, password, nickname, ...(inviteCode ? { inviteCode } : {}) }),
  }),
  requestPasswordReset: (email) => request('/auth/password-reset/request', {
    method: 'POST',
    body: JSON.stringify({ email }),
  }),
  confirmPasswordReset: (email, code, newPassword) => request('/auth/password-reset/confirm', {
    method: 'POST',
    body: JSON.stringify({ email, code, newPassword }),
  }),
  getCurrentUser: () => request('/auth/me'),
  updateProfile: (nickname, email) => request('/auth/profile', {
    method: 'PUT',
    body: JSON.stringify({ nickname, email }),
  }),
  changePassword: (oldPassword, newPassword) => request('/auth/change-password', {
    method: 'POST',
    body: JSON.stringify({ oldPassword, newPassword }),
  }),
  logout: () => request('/auth/logout', {
    method: 'POST',
    body: JSON.stringify({}),
  }),
};

// ===== QQ AI 自动回复配置（普通登录用户可用，用户中心「AI 自动回复」页）=====
// 字段：{ enabled, privateEnabled, groupEnabled, groupWhitelist, groupBlacklist, userWhitelist, userBlacklist }
export const aiReplyApi = {
  getConfig: () => request('/ai-reply/config'),
  updateConfig: (data) => request('/ai-reply/config', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data || {}),
  }),
};

export const adminApi = {
  // 邀请码管理（注册门禁开启时使用）
  listInviteCodes: () => request('/admin/invite-codes'),
  createInviteCode: (payload) => request('/admin/invite-codes', {
    method: 'POST',
    body: JSON.stringify(payload),
  }),
  revokeInviteCode: (id) => request(`/admin/invite-codes/${id}/revoke`, { method: 'POST' }),
  // 业务指标摘要（进程启动以来的 AI/入站/回复 成功率与耗时）
  getMetricsSummary: () => request('/admin/metrics/summary'),
  getKbStatus: (groupId) => request('/kb/status' + (groupId ? `?groupId=${encodeURIComponent(groupId)}` : '')),
  reindexKb: (groupId, limit = 1000) => request(
    `/kb/reindex?groupId=${encodeURIComponent(groupId)}&limit=${encodeURIComponent(limit)}`,
    { method: 'POST' },
  ),

  getUsers: (params = {}) => {
    const queryParams = new URLSearchParams();
    if (params.page !== undefined) queryParams.append('page', params.page);
    if (params.size !== undefined) queryParams.append('size', params.size);
    if (params.keyword) queryParams.append('keyword', params.keyword);
    if (params.role) queryParams.append('role', params.role);
    if (params.active !== undefined && params.active !== '') queryParams.append('active', params.active);
    if (params.sort) queryParams.append('sort', params.sort);
    if (params.order) queryParams.append('order', params.order);
    const query = queryParams.toString();
    return request(`/admin/users${query ? '?' + query : ''}`);
  },
  /** 导出用户 CSV 直链（沿用列表页的筛选与排序；服务端上限 10 万行） */
  exportUsersUrl: (params = {}) => {
    const queryParams = new URLSearchParams();
    if (params.keyword) queryParams.append('keyword', params.keyword);
    if (params.role) queryParams.append('role', params.role);
    if (params.active !== undefined && params.active !== '') queryParams.append('active', params.active);
    if (params.sort) queryParams.append('sort', params.sort);
    if (params.order) queryParams.append('order', params.order);
    const query = queryParams.toString();
    return `${API_BASE_URL}/admin/users/export${query ? '?' + query : ''}`;
  },
  updateUserRole: (id, role) => request(`/admin/users/${id}/role`, {
    method: 'PUT',
    body: JSON.stringify({ role }),
  }),
  updateUserActive: (id, active) => request(`/admin/users/${id}/active`, {
    method: 'PUT',
    body: JSON.stringify({ active }),
  }),
  deleteUser: (id) => request(`/admin/users/${id}`, { method: 'DELETE' }),
  // 管理员重置用户密码（用户忘记密码时使用），重置后该用户登录态立即失效
  resetUserPassword: (id, newPassword) => request(`/admin/users/${id}/reset-password`, {
    method: 'POST',
    body: JSON.stringify({ newPassword }),
  }),
  // ===== IM 接入渠道（NapCat / SnowLuma / 官方机器人）=====
  getImConfig: () => request('/admin/im/config'),
  updateImConfig: (data) => request('/admin/im/config', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data || {}),
  }),
  testImConfig: () => request('/admin/im/test', { method: 'POST' }),
  getOfficialBots: () => request('/admin/im/official-bots'),
  activateOfficialBot: (userId) => request('/admin/im/official-bots/' + encodeURIComponent(userId) + '/activate', { method: 'POST' }),
  // ===== AI 摘要配置（阶段 2/3 收尾：后台可视化设置，值运行时生效）=====
  // 字段：{ enabled, dailyLimit, minLength, maxInputChars, groupWhitelist, digestCron, digestGroups }
  getAiSummaryConfig: () => request('/admin/ai-summary/config'),
  updateAiSummaryConfig: (data) => request('/admin/ai-summary/config', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data || {}),
  }),
  // ===== 媒体保留策略（超过 N 天自动删除；运行时开关 + dry-run 预检）=====
  // 字段：{ enabled, days, types }。默认关闭，必须由管理员显式打开。
  getMediaRetentionConfig: () => request('/admin/media-retention/config'),
  updateMediaRetentionConfig: (data) => request('/admin/media-retention/config', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data || {}),
  }),
  /** 保留策略清理预检：只统计影响面，不删除任何文件（与 previewArchive 同款 dry-run） */
  previewMediaRetention: (days) => request('/admin/media-retention/preview'
    + (days != null ? '?days=' + encodeURIComponent(days) : '')),
  /** 立即执行一次保留清理（一次性，不影响已保存的开关设置） */
  runMediaRetention: (days) => request('/admin/media-retention/run'
    + (days != null ? '?days=' + encodeURIComponent(days) : ''), { method: 'POST' }),
  getConfig: () => request('/admin/config'),
  updateConfig: (data) => request('/admin/config', {
    method: 'PUT',
    body: JSON.stringify(data),  }),
  // ===== AstrBot 配置（provider_sources / providers / config-profiles）=====
  // 直连 AstrBot 4.28 的全局配置；写成功时 data 带 { ok, message } 或更新后的对象，
  // 失败为 400/403 + { code, message }（request() 已统一解出 data 并 toast 错误）。
  getAstrBotConfig: () => request('/admin/astrbot/config'),
  /** 保存摘要模型：model 传空字符串 = 清除（回落到 AstrBot 默认），返回更新后的 summary */
  updateAstrBotSummary: (model) => request('/admin/astrbot/config/summary', {
    method: 'PUT',
    body: JSON.stringify({ model: model == null ? '' : String(model) }),
  }),
  /** 新增提供商来源：{ id, type?, apiBase, apiKey?, enable?, timeout? } */
  createAstrBotSource: (payload) => request('/admin/astrbot/config/sources', {
    method: 'POST',
    body: JSON.stringify(payload || {}),
  }),
  /** 更新提供商来源：{ id, apiBase?, apiKey?, enable?, timeout? }（apiKey 留空/不传 = 不修改） */
  updateAstrBotSource: (payload) => request('/admin/astrbot/config/sources', {
    method: 'PUT',
    body: JSON.stringify(payload || {}),
  }),
  deleteAstrBotSource: (id) => request(
    '/admin/astrbot/config/sources?id=' + encodeURIComponent(id),
    { method: 'DELETE' }
  ),
  /** 新增模型：{ sourceId, model, modalities?: [], enable? } */
  createAstrBotProvider: (payload) => request('/admin/astrbot/config/providers', {
    method: 'POST',
    body: JSON.stringify(payload || {}),
  }),
  /** 启用/停用模型：PATCH { id, enable } */
  patchAstrBotProvider: (id, enable) => request('/admin/astrbot/config/providers', {
    method: 'PATCH',
    body: JSON.stringify({ id, enable: !!enable }),
  }),
  deleteAstrBotProvider: (id) => request(
    '/admin/astrbot/config/providers?id=' + encodeURIComponent(id),
    { method: 'DELETE' }
  ),
  /**
   * 把全局提供商同步进配置档案。
   * apply=false 只预检（不写入）；apply=true 真正写入。
   * @returns {Promise<{applied:boolean, items:Array<{name,mainModelBefore,mainModelAfter,providerCountBefore,providerCountAfter}>}>}
   */
  syncAstrBotProfiles: (payload) => request('/admin/astrbot/config/profiles/sync', {
    method: 'POST',
    body: JSON.stringify(payload || { apply: false }),
  }),
  deleteAstrBotProfile: (id) => request(
    '/admin/astrbot/config/profiles?id=' + encodeURIComponent(id),
    { method: 'DELETE' }
  ),
  triggerBackup: () => request('/admin/backup', { method: 'POST' }),
  getBackupList: () => request('/admin/backup/list'),
  downloadBackupUrl: (fileName) => {
    return `${API_BASE_URL}/admin/backup/${encodeURIComponent(fileName)}/download`;
  },
  deleteBackup: (fileName) => request(`/admin/backup/${encodeURIComponent(fileName)}`, { method: 'DELETE' }),
  /** 归档预检：只统计影响面，不执行归档 */
  previewArchive: (days) => request(`/admin/archive/preview?days=${days}`),
  triggerArchive: (days) => request(`/admin/archive?days=${days}`, { method: 'POST' }),
  /** 物理冷归档：把「已逻辑归档」且超过保留期的热表行搬到 messages_archive（下架链第二段） */
  coldArchiveStats: () => request('/messages/archive/cold/stats'),
  triggerColdArchive: (days) => request(`/messages/archive/cold?days=${days}`, { method: 'POST' }),
  getLogs: (params = {}) => {
    const query = new URLSearchParams();
    if (params.level) query.append('level', params.level);
    if (params.keyword) query.append('keyword', params.keyword);
    if (params.from) query.append('from', params.from);
    if (params.to) query.append('to', params.to);
    if (params.page != null) query.append('page', params.page);
    if (params.size != null) query.append('size', params.size);
    const qs = query.toString();
    return request(`/admin/logs${qs ? '?' + qs : ''}`);
  },
  /** 应用日志导出直链（浏览器下载，沿用 /logs 的过滤条件） */
  exportLogsUrl: (params = {}) => {
    const query = new URLSearchParams();
    if (params.level) query.append('level', params.level);
    if (params.keyword) query.append('keyword', params.keyword);
    if (params.from) query.append('from', params.from);
    if (params.to) query.append('to', params.to);
    const qs = query.toString();
    return `${API_BASE_URL}/admin/logs/export${qs ? '?' + qs : ''}`;
  },
  getAuditLogs: (params = {}) => {
    const query = new URLSearchParams();
    if (params.keyword) query.append('keyword', params.keyword);
    if (params.action) query.append('action', params.action);
    if (params.target) query.append('target', params.target);
    if (params.result) query.append('result', params.result);
    if (params.from) query.append('from', params.from);
    if (params.to) query.append('to', params.to);
    if (params.page != null) query.append('page', params.page);
    if (params.size != null) query.append('size', params.size);
    const qs = query.toString();
    return request(`/admin/audit-logs${qs ? '?' + qs : ''}`);
  },
  /** 审计日志导出直链（CSV，服务端上限 20000 行） */
  exportAuditLogsUrl: (params = {}) => {
    const query = new URLSearchParams();
    if (params.keyword) query.append('keyword', params.keyword);
    if (params.action) query.append('action', params.action);
    if (params.target) query.append('target', params.target);
    if (params.result) query.append('result', params.result);
    if (params.from) query.append('from', params.from);
    if (params.to) query.append('to', params.to);
    const qs = query.toString();
    return `${API_BASE_URL}/admin/audit-logs/export${qs ? '?' + qs : ''}`;
  },
};

export const subscriptionApi = {
  /** GET /api/subscriptions/plans → [{ planCode, planName, priceYuan, pointsGranted, durationDays, tier, benefits }] */
  getPlans: () => request('/subscriptions/plans'),
  /** @deprecated 后端未提供 /current，改用 creditsApi.getBalance 获取 tier */
  getCurrentPlan: () => request('/subscriptions/current'),
  /**
   * POST /api/subscriptions/purchase
   * 入参 { planCode, paymentMethod='MANUAL' }
   * 返回 { orderNo, status, newBalance, expiresAt, pointsGranted }
   */
  purchase: (params) => {
    const body = typeof params === 'string'
      ? { planCode: params, paymentMethod: 'MANUAL' }
      : { planCode: params?.planCode, paymentMethod: params?.paymentMethod || 'MANUAL' };
    return request('/subscriptions/purchase', {
      method: 'POST',
      body: JSON.stringify(body),
    });
  },
  /** GET /api/subscriptions/orders → { content, totalElements, totalPages, ... } */
  getMyOrders: (params = {}) => {
    const query = new URLSearchParams();
    if (params.page !== undefined) query.append('page', params.page);
    if (params.size !== undefined) query.append('size', params.size);
    if (params.status) query.append('status', params.status);
    const qs = query.toString();
    return request(`/subscriptions/orders${qs ? '?' + qs : ''}`);
  },
  /** @deprecated 使用 getMyOrders() */
  getOrders: (params = {}) => {
    const query = new URLSearchParams();
    if (params.page !== undefined) query.append('page', params.page);
    if (params.size !== undefined) query.append('size', params.size);
    if (params.status) query.append('status', params.status);
    const qs = query.toString();
    return request(`/subscriptions/orders${qs ? '?' + qs : ''}`);
  },
  /** GET /api/subscriptions/orders/{orderNo} → 订单详情 + relatedTransactions */
  getOrderDetail: (orderNo) => request(`/subscriptions/orders/${orderNo}`),
  /** POST /api/subscriptions/orders/{orderNo}/cancel，body 可选 { reason } */
  cancelOrder: (orderNo, reason) => request(`/subscriptions/orders/${orderNo}/cancel`, {
    method: 'POST',
    body: JSON.stringify(reason ? { reason } : {}),
  }),
  /** POST /api/subscriptions/orders/{orderNo}/refund-request，body { reason } */
  /** POST /api/subscriptions/orders/{orderNo}/dispute，body { reason } — 用户申诉 */
  disputeOrder: (orderNo, reason) => request(`/subscriptions/orders/${orderNo}/dispute`, {
      method: "POST",
      body: JSON.stringify({ reason }),
    }),
  refundRequest: (orderNo, reason) => request(`/subscriptions/orders/${orderNo}/refund-request`, {
    method: 'POST',
    body: JSON.stringify({ reason }),
  }),
  /** @deprecated 使用 refundRequest()，旧 URL /refund 已废弃 */
  requestRefund: (orderNo, reason) => request(`/subscriptions/orders/${orderNo}/refund-request`, {
    method: 'POST',
    body: JSON.stringify({ reason }),
  }),
  /** 关联流水：后端在 orderDetail 中一并返回 relatedTransactions，这里做兼容封装 */
  getRelatedTransactions: (orderNo) =>
    request(`/subscriptions/orders/${orderNo}`).then((data) => {
      if (data && Array.isArray(data.relatedTransactions)) return data.relatedTransactions;
      return [];
    }).catch(() => []),
};

/** 任务规范命名（带 s），与 subscriptionApi 同义 */
export const subscriptionsApi = subscriptionApi;

/** 管理员积分管理 API — 走 /api/credits/admin/* 前缀（后端 SecurityConfig hasRole ADMIN） */
export const adminCreditsApi = {
  /** GET /api/credits/admin/rule → CreditRule 完整规则 */
  getRule: () => request('/credits/admin/rule'),
  /** GET /api/credits/admin/rule/defaults → 出厂默认规则（「恢复默认值」用，不落库） */
  getRuleDefaults: () => request('/credits/admin/rule/defaults'),
  /** PUT /api/credits/admin/rule → 保存规则（立即生效） */
  updateRule: (data) => request('/credits/admin/rule', {
    method: 'PUT',
    body: JSON.stringify(data),
  }),
  /** GET /api/credits/admin/user-credits?keyword=&page=&size= → 分页用户积分视图 */
  getUserCredits: (params = {}) => {
    const qs = new URLSearchParams();
    if (params.keyword) qs.append('keyword', params.keyword);
    if (params.tier) qs.append('tier', params.tier);
    if (params.min !== undefined && params.min !== '') qs.append('min', params.min);
    if (params.max !== undefined && params.max !== '') qs.append('max', params.max);
    if (params.sort) qs.append('sort', params.sort);
    if (params.order) qs.append('order', params.order);
    if (params.page !== undefined) qs.append('page', params.page);
    if (params.size !== undefined) qs.append('size', params.size);
    const query = qs.toString();
    return request(`/credits/admin/user-credits${query ? '?' + query : ''}`);
  },
  /** 导出用户积分 CSV 直链（沿用列表页筛选与排序） */
  exportUserCreditsUrl: (params = {}) => {
    const qs = new URLSearchParams();
    if (params.keyword) qs.append('keyword', params.keyword);
    if (params.tier) qs.append('tier', params.tier);
    if (params.min !== undefined && params.min !== '') qs.append('min', params.min);
    if (params.max !== undefined && params.max !== '') qs.append('max', params.max);
    if (params.sort) qs.append('sort', params.sort);
    if (params.order) qs.append('order', params.order);
    const query = qs.toString();
    return `${API_BASE_URL}/credits/admin/user-credits/export${query ? '?' + query : ''}`;
  },
  /** POST /api/credits/admin/adjust { userId, amount, reason } → 调账结果 */
  adjust: ({ userId, amount, reason }) => request('/credits/admin/adjust', {
    method: 'POST',
    body: JSON.stringify({ userId, amount, reason }),
  }),
  /**
   * GET /api/credits/admin/transactions
   * 支持 { userId, type, direction, start, end, min, max, page, size, relatedId, export: 1 }
   * 当 export 为真时触发文件下载
   */
  getTransactions: (params = {}) => {
    const qs = new URLSearchParams();
    if (params.userId !== undefined && params.userId !== null && params.userId !== '')
      qs.append('userId', params.userId);
    if (params.type) qs.append('type', params.type);
    if (params.direction) qs.append('direction', params.direction);
    if (params.start) qs.append('start', params.start);
    if (params.end) qs.append('end', params.end);
    if (params.min !== undefined && params.min !== null && params.min !== '')
      qs.append('min', params.min);
    if (params.max !== undefined && params.max !== null && params.max !== '')
      qs.append('max', params.max);
    if (params.page !== undefined) qs.append('page', params.page);
    if (params.size !== undefined) qs.append('size', params.size);
    if (params.relatedId) qs.append('relatedId', params.relatedId);
    if (params.export) qs.append('export', '1');
    // format=csv 导出与页面表格同列的 CSV（含模拟现金列与类别），默认 json
    const format = params.format === 'csv' ? 'csv' : 'json';
    if (params.export) qs.append('format', format);
    const query = qs.toString();
    const endpoint = `/credits/admin/transactions${query ? '?' + query : ''}`;
    if (params.export) {
      const ext = format === 'csv' ? 'csv' : 'json';
      return downloadWithAuth(endpoint, `credit-transactions-${new Date().toISOString().slice(0, 10)}.${ext}`);
    }
    return request(endpoint);
  },
  /**
   * GET /api/credits/admin/cash/summary?start=&end=&days=
   * 模拟现金账汇总：{ income, expense, net, pointsIn, pointsOut, series[], byCategory[], byType[] }
   */
  getCashSummary: (params = {}) => {
    const qs = new URLSearchParams();
    if (params.start) qs.append('start', params.start);
    if (params.end) qs.append('end', params.end);
    if (params.days) qs.append('days', params.days);
    const query = qs.toString();
    return request(`/credits/admin/cash/summary${query ? '?' + query : ''}`);
  },
  /** GET /api/credits/admin/risk/summary?userId= → 今日平台吸收、赠送成本、在途冻结与熔断状态 */
  getCreditRiskSummary: (userId) => {
    const qs = new URLSearchParams();
    if (userId !== undefined && userId !== null && userId !== '') qs.append('userId', userId);
    const query = qs.toString();
    return request(`/credits/admin/risk/summary${query ? '?' + query : ''}`);
  },
  /**
   * GET /api/credits/admin/risk/incidents?from=&to=&userId=&page=&size=
   * 已落账、实际成本高于实收积分的付费预授权事件（分批明细分页）。
   */
  getCreditRiskIncidents: (params = {}) => {
    const qs = new URLSearchParams();
    if (params.from) qs.append('from', params.from);
    if (params.to) qs.append('to', params.to);
    if (params.userId !== undefined && params.userId !== null && params.userId !== '') {
      qs.append('userId', params.userId);
    }
    if (params.page !== undefined) qs.append('page', params.page);
    if (params.size !== undefined) qs.append('size', params.size);
    const query = qs.toString();
    return request(`/credits/admin/risk/incidents${query ? '?' + query : ''}`);
  },
  /**
   * POST /api/credits/admin/cash —— 手工记一笔现金收支（模拟）。
   * @param {{direction:'IN'|'OUT', amount:number|string, category?:string, remark?:string, userId?:number|string}} payload
   */
  createCashEntry: (payload) => request('/credits/admin/cash', {
    method: 'POST',
    body: JSON.stringify(payload),
  }),
};

/** 管理员订单管理 API — 走 /api/credits/admin/orders/* 前缀 */
export const adminOrdersApi = {
  /** GET /api/credits/admin/orders?orderNo=&keyword=&status=&start=&end=&minPrice=&maxPrice=&page=&size= */
  list: (params = {}) => {
    const qs = new URLSearchParams();
    if (params.orderNo) qs.append('orderNo', params.orderNo);
    if (params.keyword) qs.append('keyword', params.keyword);
    if (params.status) qs.append('status', params.status);
    if (params.start) qs.append('start', params.start);
    if (params.end) qs.append('end', params.end);
    if (params.minPrice !== undefined && params.minPrice !== null && params.minPrice !== '')
      qs.append('minPrice', params.minPrice);
    if (params.maxPrice !== undefined && params.maxPrice !== null && params.maxPrice !== '')
      qs.append('maxPrice', params.maxPrice);
    if (params.page !== undefined) qs.append('page', params.page);
    if (params.size !== undefined) qs.append('size', params.size);
    const query = qs.toString();
    return request(`/credits/admin/orders${query ? '?' + query : ''}`);
  },
  /** GET /api/credits/admin/orders/export?... → 下载 JSON 文件 */
  export: (filters = {}) => {
    const qs = new URLSearchParams();
    if (filters.orderNo) qs.append('orderNo', filters.orderNo);
    if (filters.keyword) qs.append('keyword', filters.keyword);
    if (filters.status) qs.append('status', filters.status);
    if (filters.start) qs.append('start', filters.start);
    if (filters.end) qs.append('end', filters.end);
    if (filters.minPrice !== undefined && filters.minPrice !== null && filters.minPrice !== '')
      qs.append('minPrice', filters.minPrice);
    if (filters.maxPrice !== undefined && filters.maxPrice !== null && filters.maxPrice !== '')
      qs.append('maxPrice', filters.maxPrice);
    const query = qs.toString();
    const endpoint = `/credits/admin/orders/export${query ? '?' + query : ''}`;
    return downloadWithAuth(endpoint, `subscription-orders-${new Date().toISOString().slice(0, 10)}.json`);
  },
  /** GET /api/credits/admin/orders/{orderNo} → 订单详情 + relatedTransactions */
  detail: (orderNo) => request(`/credits/admin/orders/${encodeURIComponent(orderNo)}`),
  /** POST /api/credits/admin/orders/manual-create → 直接创建 PAID 订单 */
  manualCreate: ({ userId, planCode, priceCents, pointsGranted, durationDays, orderNo, remark }) =>
    request('/credits/admin/orders/manual-create', {
      method: 'POST',
      body: JSON.stringify({
        userId, planCode, priceCents, pointsGranted, durationDays, orderNo, remark,
      }),
    }),
  /** POST /api/credits/admin/orders/{orderNo}/cancel { reason } */
  cancel: (orderNo, reason) => request(`/credits/admin/orders/${encodeURIComponent(orderNo)}/cancel`, {
    method: 'POST',
    body: JSON.stringify(reason ? { reason } : {}),
  }),
  /** POST /api/credits/admin/orders/{orderNo}/resolve-dispute { agree, reason } — 处理纠纷 */
  resolveDispute: (orderNo, { agree, reason } = {}) =>
    request(`/credits/admin/orders/${encodeURIComponent(orderNo)}/resolve-dispute`, {
      method: "POST",
      body: JSON.stringify({ agree, reason }),
    }),
  /** POST /api/credits/admin/orders/{orderNo}/refund { reason, refundRatio } */
  refund: (orderNo, { reason, refundRatio } = {}) =>
    request(`/credits/admin/orders/${encodeURIComponent(orderNo)}/refund`, {
      method: 'POST',
      body: JSON.stringify({
        reason: reason || '管理员强制退款',
        refundRatio: typeof refundRatio === 'number' ? refundRatio : 1.0,
      }),
    }),
  // POST /api/credits/admin/orders/{orderNo}/approve-refund
  approveRefund: (orderNo, reason = '') => request(`/credits/admin/orders/${encodeURIComponent(orderNo)}/approve-refund`, {
    method: 'POST',
    body: JSON.stringify({ reason }),
  }),
  // POST /api/credits/admin/orders/{orderNo}/reject-refund
  rejectRefund: (orderNo, reason = '') => request(`/credits/admin/orders/${encodeURIComponent(orderNo)}/reject-refund`, {
    method: 'POST',
    body: JSON.stringify({ reason }),
  }),
  // POST /api/credits/admin/orders/{orderNo}/approve-payment
  approvePayment: (orderNo) => request(`/credits/admin/orders/${encodeURIComponent(orderNo)}/approve-payment`, {
    method: 'POST',
  }),
  // GET /api/credits/admin/orders/pending-count
  getPendingCount: () => request('/credits/admin/orders/pending-count'),
};

export async function logout() {
  const res = await request('/auth/logout', {
    method: 'POST',
    body: JSON.stringify({}),
  });
  return res;
}

export const detectFileType = (file) => {
  const mimeType = file.type;
  if (mimeType.startsWith('image/')) return 'IMAGE';
  if (mimeType.startsWith('video/')) return 'VIDEO';
  if (mimeType.startsWith('audio/')) return 'AUDIO';
  return 'FILE';
};

export const formatFileSize = (bytes) => {
  if (bytes === 0) return '0 B';
  const k = 1024;
  const sizes = ['B', 'KB', 'MB', 'GB'];
  const i = Math.floor(Math.log(bytes) / Math.log(k));
  return `${parseFloat((bytes / Math.pow(k, i)).toFixed(2))} ${sizes[i]}`;
};

export { handleUnauthorized };
