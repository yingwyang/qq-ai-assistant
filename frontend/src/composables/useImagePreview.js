import { ref } from 'vue';
import { toMediaUrl } from '../utils/mediaUrl';

// 模块级单例状态 —— 所有组件共享同一份预览窗口
const visible = ref(false);
const currentUrl = ref('');
const imageList = ref([]); // Array<{url, alt?}> 或 Array<string>
const currentIndex = ref(0);
let bodyLocked = false;
let previousBodyOverflow = '';

const normalizeUrl = (item) => {
  if (typeof item === 'string') return item;
  return item?.url || item?.src || item?.fileUrl || '';
};

// 键盘处理函数引用（模块级，用于注册/移除）
let keyHandler = null;

const createKeyHandler = () => {
  return (e) => {
    if (!visible.value) return;
    if (e.key === 'Escape') {
      e.preventDefault();
      close();
    } else if (e.key === 'ArrowLeft') {
      e.preventDefault();
      goPrev();
    } else if (e.key === 'ArrowRight') {
      e.preventDefault();
      goNext();
    }
  };
};

const open = (target, list, options) => {
  const url = toMediaUrl(normalizeUrl(target));
  if (!url) return;
  const entries = (Array.isArray(list) ? list : []).map((item) => {
    const itemUrl = toMediaUrl(normalizeUrl(item));
    if (!itemUrl) return null;
    const rawKey = item && typeof item === 'object' ? (item.key ?? item.messageId ?? item.id) : null;
    return { url: itemUrl, key: rawKey == null ? null : String(rawKey) };
  }).filter(Boolean);

  let idx = -1;
  const wantedKey = options && options.key != null ? String(options.key) : null;
  if (wantedKey !== null) idx = entries.findIndex((entry) => entry.key === wantedKey);
  if (idx < 0) idx = entries.findIndex((entry) => entry.url === url);
  if (idx >= 0) {
    // 同一消息的缩略图回退到远端地址时，本次预览会话也用这个已验证可展示的地址。
    entries[idx].url = url;
  } else {
    entries.push({ url, key: wantedKey });
    idx = entries.length - 1;
  }
  imageList.value = entries.map((entry) => entry.url);
  currentIndex.value = idx;
  currentUrl.value = url;
  visible.value = true;
  if (!bodyLocked) {
    previousBodyOverflow = document.body.style.overflow;
    bodyLocked = true;
  }
  document.body.style.overflow = 'hidden';

  // 注册键盘监听（先移除旧监听防重复）
  if (keyHandler) {
    window.removeEventListener('keydown', keyHandler);
  }
  keyHandler = createKeyHandler();
  window.addEventListener('keydown', keyHandler);
};

const close = () => {
  visible.value = false;
  currentUrl.value = '';
  imageList.value = [];
  currentIndex.value = 0;
  if (bodyLocked) {
    document.body.style.overflow = previousBodyOverflow;
    bodyLocked = false;
  } else {
    document.body.style.overflow = '';
  }

  // 移除键盘监听
  if (keyHandler) {
    window.removeEventListener('keydown', keyHandler);
    keyHandler = null;
  }
};

const goPrev = () => {
  if (imageList.value.length <= 1) return;
  currentIndex.value = (currentIndex.value - 1 + imageList.value.length) % imageList.value.length;
  currentUrl.value = imageList.value[currentIndex.value];
};

const goNext = () => {
  if (imageList.value.length <= 1) return;
  currentIndex.value = (currentIndex.value + 1) % imageList.value.length;
  currentUrl.value = imageList.value[currentIndex.value];
};

export function useImagePreview() {
  return {
    visible,
    currentUrl,
    imageList,
    currentIndex,
    open,
    close,
    goPrev,
    goNext,
    hasMultiple: () => imageList.value.length > 1,
  };
}
