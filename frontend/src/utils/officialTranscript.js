const labels = { IMAGE: '图片', VIDEO: '视频', VOICE: '语音', FILE: '文件', FORWARD: '合并记录' };

function clean(text) {
  return String(text || '')
    .replace(/\[CQ:[^\]]*\]|<@!?[^>]*>/gi, '[消息元素]')
    .replace(/(?:https?:\/\/|\/\/|\/api\/|\/media\/)\S+/gi, '[链接]')
    .replace(/@/g, '＠')
    .replace(/\s+/g, ' ').trim();
}

function sentAt(m) {
  const time = new Date(m.sendTime || m.timestamp || 0).getTime();
  return Number.isFinite(time) ? time : 0;
}

export function officialTranscript(messages, groupId) {
  if (!messages.length || messages.length > 20) throw new Error('请选择 1 至 20 条记录');
  if (!groupId || messages.some(m => String(m.groupId) !== String(groupId) ||
    (m.selfQq && m.selfQq !== 'official') || m.deleted || m.recalled || m.isRecalled)) {
    throw new Error('所选记录已失效，请重新选择当前群的消息');
  }
  const lines = [...messages].sort((a, b) => sentAt(a) - sentAt(b)).map(m => {
    const name = clean(m.userNickname || m.userName).slice(0, 32);
    const sender = name && name !== m.userQq ? name : '群成员';
    const time = sentAt(m) ? new Date(sentAt(m)).toLocaleTimeString('zh-CN', {
      hour: '2-digit', minute: '2-digit', hour12: false
    }) + ' ' : '';
    const label = labels[m.messageType];
    const body = label ? '[' + label + ']' : clean(m.content) || '[非文字消息]';
    return time + sender + '：' + body;
  });
  const text = '【群聊记录 · ' + lines.length + ' 条】\n' + lines.join('\n');
  if (text.length > 2000) throw new Error('合并后超过 2000 字，请减少选择条数');
  return text;
}
