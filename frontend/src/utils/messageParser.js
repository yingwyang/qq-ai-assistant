// 消息内容解析工具 — 提取合并转发消息/XML 标题等
import { toMediaUrl } from './mediaUrl';

export { toMediaUrl };

/**
 * 从 XML 字符串中提取所有 <item> 下的 <title> 文本
 * @param {string} xmlStr - 原始 XML 字符串（可能含 HTML 实体）
 * @returns {string[]} 标题数组
 */
export function extractForwardXmlTitles(xmlStr) {
  if (!xmlStr || !xmlStr.includes('<msg')) return [];
  const msgMatch = xmlStr.match(/<msg[\s\S]*?<\/msg>/);
  if (!msgMatch) return [];
  let xml = msgMatch[0]
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&amp;/g, '&')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'");
  try {
    const parser = new DOMParser();
    const doc = parser.parseFromString(xml, 'text/xml');
    return Array.from(doc.querySelectorAll('item title')).map(t => t.textContent || '');
  } catch (e) {
    return [];
  }
}

/**
 * 解析嵌套的转发消息列表
 * @param {object} msg - 消息对象（含 message.content / message.forwardMessages）
 * @returns {Array} 子消息数组
 */
export function extractForwardMessages(msg) {
  if (!msg) return [];
  if (Array.isArray(msg.forwardMessages)) {
    return msg.forwardMessages;
  }
  const c = (msg.content || '').trim();
  if (!c) return [];

  // 尝试从内容中解析 JSON 数组或对象
  try {
    const jsonMatch = c.match(/(\{[\s\S]*\}|\[[\s\S]*\])/);
    if (jsonMatch) {
      const parsed = JSON.parse(jsonMatch[1]);
      if (Array.isArray(parsed)) return parsed;
      if (parsed.messages && Array.isArray(parsed.messages)) return parsed.messages;
      if (parsed.content && Array.isArray(parsed.content)) return parsed.content;
      if (parsed.xmlContent && typeof parsed.xmlContent === 'string') {
        const titles = extractForwardXmlTitles(parsed.xmlContent);
        return titles.slice(1).map((text, index) => ({
          id: `forward-${msg.id}-${index}`,
          userNickname: '',
          content: text,
          messageType: 'TEXT'
        }));
      }
    }
  } catch (e) {
    // 解析失败则忽略
  }

  // 尝试直接解析 XML 内容
  if (c.includes('<msg') && c.includes('</msg>')) {
    const titles = extractForwardXmlTitles(c);
    return titles.slice(1).map((text, index) => ({
      id: `forward-${msg.id}-${index}`,
      userNickname: '',
      content: text,
      messageType: 'TEXT'
    }));
  }

  return [];
}

const NON_IMAGE_TYPES = new Set(['VIDEO', 'VOICE', 'AUDIO', 'RECORD', 'FILE', 'FORWARD', 'APP', 'REPLY']);
const IMAGE_PATH_RE = /^\/images\/(?:images\/|[^/]+\.(?:jpg|jpeg|png|gif|webp|bmp)(?:[?#].*)?$)|\/uploads\/.*\.(?:jpg|jpeg|png|gif|webp|bmp)(?:[?#].*)?$/i;

/**
 * 从消息提取可进入预览的图片 URL。聊天缩略图与图片图库共用这一份规则，
 * 避免两边分别生成 localhost 绝对地址和同源相对地址后匹配失败。
 */
export function extractImageUrl(msg) {
  if (!msg || msg.recalled || msg.deleted || msg.mediaPending) return '';
  const type = String(msg.messageType || '').toUpperCase();
  const content = typeof msg.content === 'string' ? msg.content.trim() : '';
  const cqImage = content.includes('[CQ:image');
  const cqReplyOrForward = content.includes('[CQ:reply') || content.includes('[CQ:forward');

  // 语音、视频、文件等消息也可能带 /images 或 /uploads 路径；不能只按路径前缀判断。
  if (NON_IMAGE_TYPES.has(type)) return '';
  if (cqReplyOrForward) return '';

  if (msg.localUrl) return toMediaUrl(msg.localUrl);
  if (!content) return '';

  const declaredImage = type === 'IMAGE' || cqImage;
  if (declaredImage) {
    // QQ 官方图片可带前置文字及多条附件，整段 content 不能直接用作 src。
    if (type === 'IMAGE' && content.includes('\n')) {
      const paths = content.split(/\r?\n/).map(s => s.trim());
      const image = paths.find(s => /^\/(?:images|uploads)\/\S+$/i.test(s))
        || paths.find(s => /^https?:\/\/\S+$/i.test(s));
      if (image) return toMediaUrl(image.replace(/&amp;/g, '&'));
    }
    if (/^\/(?:images|uploads)\//i.test(content)) return toMediaUrl(content);
    if (/^https?:\/\//i.test(content)) return toMediaUrl(content.replace(/&amp;/g, '&'));
  }

  // 历史文本里可能带前置文本/表情，只对图片路径或明确图片消息启用。
  const localMatch = content.match(/(?:^|\s)(\/(?:images|uploads)\/\S+)/);
  if (localMatch && (declaredImage || IMAGE_PATH_RE.test(localMatch[1]))) return toMediaUrl(localMatch[1]);
  if (!declaredImage) return '';

  const backtick = content.match(/url=`([^`]+)`/);
  if (backtick && backtick[1]) return toMediaUrl(backtick[1].replace(/&amp;/g, '&'));
  const urlMatch = content.match(/url=([^,\]]+)/);
  if (urlMatch && urlMatch[1]) return toMediaUrl(urlMatch[1].replace(/&amp;/g, '&'));
  const fileMatch = content.match(/file=([^,\]]+)/);
  if (fileMatch && fileMatch[1]) return toMediaUrl(fileMatch[1].replace(/&amp;/g, '&'));
  return '';
}
