/**
 * 复制文本到剪贴板：优先 Clipboard API，不可用或被拒绝时回退 execCommand。
 * 回退路径兼容局域网 HTTP 等非安全上下文（navigator.clipboard 不可用）。
 */
export async function copyTextToClipboard(text) {
  if (navigator.clipboard && navigator.clipboard.writeText) {
    try {
      await navigator.clipboard.writeText(text);
      return;
    } catch (e) {
      // 权限被拒/非安全上下文时继续走 execCommand 回退
    }
  }
  const textarea = document.createElement('textarea');
  textarea.value = String(text);
  textarea.setAttribute('readonly', '');
  textarea.style.position = 'fixed';
  textarea.style.top = '-1000px';
  textarea.style.opacity = '0';
  document.body.appendChild(textarea);
  textarea.select();
  textarea.setSelectionRange(0, textarea.value.length);
  let ok = false;
  try {
    ok = document.execCommand('copy');
  } finally {
    document.body.removeChild(textarea);
  }
  if (!ok) {
    throw new Error('复制失败');
  }
}
