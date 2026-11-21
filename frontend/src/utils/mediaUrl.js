export function isImageUrl(url) {
  if (!url || typeof url !== 'string') return false;
  const value = url.trim();
  if (!value) return false;
  if (value.startsWith('data:image/') || value.startsWith('blob:')) return true;
  if (/\/api\/system\/.*qrcode/i.test(value)) return true;
  const clean = value.split('#')[0].split('?')[0];
  return /\.(png|jpe?g|gif|webp|bmp|svg)$/i.test(clean) || /\/uploads\//i.test(clean);
}
