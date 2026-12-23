import { ref, onUnmounted } from 'vue';
import logger from '../utils/logger';

function getWebSocketUrl() {
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  return `${protocol}//${window.location.host}/ws/messages`;
}

export function useMessageWebSocket(onMessage) {
  const connected = ref(false);
  let ws = null;
  let reconnectTimer = null;
  let subscribedGroupId = null;
  let subscribeAllEnabled = false;
  let retryCount = 0;

  const connect = () => {
    if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) {
      return;
    }

    if (reconnectTimer) {
      clearTimeout(reconnectTimer);
      reconnectTimer = null;
    }
    const socket = new WebSocket(getWebSocketUrl());
    ws = socket;

    ws.onopen = () => {
      if (socket !== ws) return;
      connected.value = true;
      retryCount = 0; // 连接成功，重置退避计数
      if (subscribedGroupId) {
        subscribe(subscribedGroupId);
      }
      if (subscribeAllEnabled) {
        ws.send(JSON.stringify({ action: 'subscribe_all' }));
      }
    };

    ws.onmessage = (event) => {
      if (socket !== ws) return;
      try {
        const data = JSON.parse(event.data);
        if (data.type === 'subscribed') return;
        onMessage?.(data);
      } catch (e) {
        logger.warn('WebSocket 消息解析失败:', e);
      }
    };

    ws.onclose = () => {
      if (socket !== ws) return;
      ws = null;
      connected.value = false;
      // 指数退避重连：delay = min(1000 * 2^retryCount, 30000)
      const delay = Math.min(1000 * Math.pow(2, retryCount), 30000);
      retryCount++;
      reconnectTimer = setTimeout(connect, delay);
    };

    ws.onerror = () => {
      socket.close();
    };
  };

  const subscribe = (groupId) => {
    subscribedGroupId = groupId;
    if (ws?.readyState === WebSocket.OPEN && groupId) {
      ws.send(JSON.stringify({ action: 'subscribe', groupId }));
    }
  };

  const unsubscribe = (groupId) => {
    if (ws?.readyState === WebSocket.OPEN && groupId) {
      ws.send(JSON.stringify({ action: 'unsubscribe', groupId }));
    }
    if (subscribedGroupId === groupId) {
      subscribedGroupId = null;
    }
  };

  const subscribeAll = () => {
    subscribeAllEnabled = true;
    if (ws?.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify({ action: 'subscribe_all' }));
    }
  };

  const disconnect = () => {
    if (reconnectTimer) {
      clearTimeout(reconnectTimer);
      reconnectTimer = null;
    }
    const socket = ws;
    ws = null;
    socket?.close();
    connected.value = false;
  };

  onUnmounted(disconnect);

  return { connected, connect, subscribe, subscribeAll, unsubscribe, disconnect };
}
