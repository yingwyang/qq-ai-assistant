export function analysisDisplay(raw) {
  const text = String(raw ?? '').trim();
  if (/^(LLM 响应错误|All chat models failed|AuthenticationError|RateLimitError|usage limit reached|未找到指定的提供商|Insufficient Balance|Token is invalid)/i.test(text)) {
    return '上次生成失败，请检查模型配置或额度后重新生成。';
  }
  if (text.startsWith('{') && text.includes('"warnings"')) {
    try {
      const result = JSON.parse(text);
      if (result.warnings && !result.summary?.trim?.()) return '上次未生成有效摘要，请重新生成。';
    } catch {
      if (/^\{\s*"warnings"\s*:/.test(text)) return '上次未生成有效摘要，请重新生成。';
    }
  }
  return raw;
}

export function displayDigest(item) {
  const summary = analysisDisplay(item.summary);
  const invalid = !String(summary ?? '').trim() || summary !== item.summary;
  return { ...item, summary: summary || '速览内容为空，请重新生成。', invalid };
}
