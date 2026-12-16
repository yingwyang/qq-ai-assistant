/**
 * 公开组件状态投影：把后端组件清单转为页面统一的状态行。
 * 后端新增组件键时保留并追加显示，避免登录页/弹窗又退回固定三件套。
 */
export const KNOWN_COMPONENTS = [
  { key: 'napcat', name: 'NapCat（QQ 渠道）' },
  { key: 'snowluma', name: 'SnowLuma（QQ 渠道）' },
  { key: 'astrbot', name: 'AstrBot（对话与分析）' },
  { key: 'gptsovits', name: 'GPT-SoVITS（语音合成）' },
  { key: 'embedding', name: 'Embedding（知识库检索）' }
];

export function componentStatusView(key, item, name) {
  const raw = String(item?.status || '').toLowerCase();
  const state = raw === 'degraded' ? '降级'
    : raw === 'failed' ? '失败'
      : raw === 'starting' ? '启动中'
        : raw === 'stopping' ? '停止中'
          : raw === 'running' || item?.running ? '运行中'
            : raw === 'stopped' ? '未运行'
              : item ? raw || '状态未知' : '状态未知';
  const tone = state === '运行中' ? 'ok'
    : ['降级', '启动中', '停止中', '状态未知'].includes(state) ? 'warn' : 'bad';
  return { key, name: name || key, state, tone };
}

export function buildComponentStatusItems(data, { includeBackend = false } = {}) {
  const items = includeBackend
    ? [{ key: 'backend', name: '平台后端', state: '运行中', tone: 'ok' }]
    : [];
  const safeData = data && typeof data === 'object' ? data : {};
  const knownKeys = new Set(KNOWN_COMPONENTS.map((item) => item.key));
  items.push(...KNOWN_COMPONENTS.map((item) => componentStatusView(item.key, safeData[item.key], item.name)));
  items.push(...Object.keys(safeData)
    .filter((key) => !knownKeys.has(key) && safeData[key] && typeof safeData[key] === 'object')
    .map((key) => componentStatusView(key, safeData[key])));
  return items;
}
