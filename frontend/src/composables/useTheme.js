import { ref, onMounted } from 'vue';

const THEME_KEY = 'app_theme';
const SKIN_KEY = 'app_skin';
const VALID_MODES = ['light', 'dark', 'system'];
const VALID_SKINS = ['claude', 'classic'];

/**
 * 主题偏好状态是**模块级单例**：
 * - themeMode：用户偏好，'light' | 'dark' | 'system'（跟随系统）；
 * - theme：实际生效的外观，'light' | 'dark'（由偏好与系统外观推导）。
 *
 * 之前每个组件调用 useTheme() 都会新建一个 ref('light')，导致在用户菜单里切换主题时
 * 只有菜单自己那份状态变了，App.vue 根节点仍挂着 theme-light。现在所有消费者共享同一份状态。
 * 存储值仍用 app_theme，兼容历史写入的 'light' / 'dark'；没有存储时默认跟随系统。
 */
const themeMode = ref('system');
const theme = ref('light');
const skin = ref('claude');
let initialized = false;
let systemWatcherBound = false;
let storageWatcherBound = false;

function systemPrefersDark() {
  return typeof window !== 'undefined'
    && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-color-scheme: dark)').matches;
}

function normalizeMode(mode) {
  return VALID_MODES.includes(mode) ? mode : 'system';
}

function normalizeSkin(value) {
  return VALID_SKINS.includes(value) ? value : 'claude';
}

function resolveTheme(mode) {
  if (mode === 'light' || mode === 'dark') return mode;
  return systemPrefersDark() ? 'dark' : 'light';
}

function applyDomTheme(effective) {
  if (typeof document === 'undefined') return;
  const root = document.documentElement;
  root.classList.remove('theme-light', 'theme-dark');
  root.classList.add('theme-' + effective);
  root.style.colorScheme = effective === 'dark' ? 'dark' : 'light';
}

function applyTheme(mode) {
  const normalized = normalizeMode(mode);
  const effective = resolveTheme(normalized);
  themeMode.value = normalized;
  theme.value = effective;
  applyDomTheme(effective);
  if (typeof document !== 'undefined') {
    document.documentElement.setAttribute('data-skin', normalizeSkin(skin.value));
  }
}

export function useTheme() {
  const initTheme = () => {
    const saved = typeof localStorage !== 'undefined' ? localStorage.getItem(THEME_KEY) : null;
    let savedSkin = null;
    try {
      savedSkin = localStorage.getItem(SKIN_KEY);
    } catch (e) {
      savedSkin = null;
    }
    skin.value = normalizeSkin(savedSkin);
    applyTheme(saved && VALID_MODES.includes(saved) ? saved : 'system');
  };

  const setTheme = mode => {
    const normalized = normalizeMode(mode);
    applyTheme(normalized);
    try {
      localStorage.setItem(THEME_KEY, normalized);
    } catch (e) {
      // 隐私模式等场景 localStorage 不可写：仅本次会话生效
    }
  };

  // 兼容旧入口（管理后台 / 文档页的切换按钮）：基于当前实际外观切到明确的反色
  const toggleTheme = () => {
    setTheme(theme.value === 'dark' ? 'light' : 'dark');
  };

  // 外观风格：claude=暖砂（默认），classic=原经典蓝皮肤（保留对照/回退）
  const setSkin = mode => {
    const normalized = normalizeSkin(mode);
    skin.value = normalized;
    try {
      localStorage.setItem(SKIN_KEY, normalized);
    } catch (e) {
      // 存储不可用时仅本次会话生效
    }
    applyTheme(themeMode.value);
  };

  const watchSystemTheme = () => {
    if (systemWatcherBound || typeof window === 'undefined' || typeof window.matchMedia !== 'function') return;
    systemWatcherBound = true;
    const mql = window.matchMedia('(prefers-color-scheme: dark)');
    const onChange = e => {
      if (themeMode.value === 'system') {
        applyTheme('system');
      }
    };
    if (typeof mql.addEventListener === 'function') {
      mql.addEventListener('change', onChange);
    } else if (typeof mql.addListener === 'function') {
      mql.addListener(onChange);
    }
  };

  const watchCrossTabTheme = () => {
    if (storageWatcherBound || typeof window === 'undefined') return;
    storageWatcherBound = true;
    window.addEventListener('storage', event => {
      if (event.key === SKIN_KEY) {
        skin.value = normalizeSkin(event.newValue);
        applyTheme(themeMode.value);
        return;
      }
      if (event.key !== THEME_KEY) return;
      applyTheme(event.newValue && VALID_MODES.includes(event.newValue) ? event.newValue : 'system');
    });
  };

  onMounted(() => {
    // 只初始化一次：第一个挂载的组件负责读取本地存储/系统偏好
    if (!initialized) {
      initialized = true;
      initTheme();
    } else {
      applyTheme(themeMode.value);   // 后续组件挂载时把 class 同步回来（例如刷新后）
    }
    watchSystemTheme();
    watchCrossTabTheme();
  });

  return {
    theme,
    themeMode,
    skin,
    setTheme,
    setSkin,
    toggleTheme,
    initTheme
  };
}
