/**
 * 本地媒体路径 → 前端实际可用的 URL。
 *
 * 页面统一走同源反向代理（开发环境为 Vite），不能拼成 http://localhost:8081：那会同时造成
 * 与 127.0.0.1 页面的 Cookie 域不一致，以及图库 URL 与点击的 <img> URL 不相等。
 * 历史数据里的后端绝对地址也在这里归一为同源相对路径。
 */
export function toMediaUrl(path) {
  if (!path) return '';
  const value = String(path).trim();
  if (!value) return '';
  const localAbsolute = value.match(/^https?:\/\/(?:localhost|127\.0\.0\.1):8081(\/(?:images|uploads)\/.*)$/i);
  if (localAbsolute) return localAbsolute[1];
  return value;
}

export function isImageUrl(url) {
  if (!url || typeof url !== 'string') return false;
  const value = url.trim();
  if (!value) return false;
  if (value.startsWith('data:image/') || value.startsWith('blob:')) return true;
  if (/\/api\/system\/.*qrcode/i.test(value)) return true;
  const clean = value.split('#')[0].split('?')[0];
  return /\.(png|jpe?g|gif|webp|bmp|svg)$/i.test(clean) || /\/uploads\//i.test(clean);
}
