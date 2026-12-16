<template>
  <div v-if="visible" class="modal-overlay" @click="closeModal">
    <div class="modal-content" @click.stop>
      <div class="modal-header">
        <h2>机器人接入</h2>
        <button class="close-btn" @click="closeModal" aria-label="关闭登录弹窗">×</button>
      </div>
      <div class="modal-body">
        <!-- 只读状态摘要：启停统一在系统管理中心的组件控制页，避免这里维护第二套组件清单。 -->
        <section class="component-status-section">
          <h3>组件状态</h3>
          <p class="status-intro">
            {{ canManage
              ? '组件启停由管理员在「系统管理中心 → 组件控制」操作；本窗口只显示状态。'
              : '组件启停由管理员在「系统管理中心 → 组件控制」操作；下方 QQ 扫码登录不受影响。' }}
          </p>
          <p v-if="statusLoading" class="status-loading">读取组件状态中…</p>
          <ul v-else class="component-status-list">
            <li v-for="s in statusItems" :key="s.key">
              <span class="status-dot" :class="s.tone"></span>
              <span class="status-name">{{ s.name }}</span>
              <span class="status-value">{{ s.state }}</span>
            </li>
          </ul>
          <p v-if="statusError" class="status-error">组件状态暂时读取失败，可稍后刷新或到组件控制页查看。</p>
          <p class="status-note">运行中只表示组件探测可达，不代表 QQ 已登录、模型可用或索引已就绪。</p>
          <router-link v-if="canManage" :to="{ path: '/admin', query: { tab: 'components' } }" class="status-link">
            打开组件控制
          </router-link>
        </section>

        <!-- 统一接入入口：NapCat=二维码；SnowLuma=noVNC；官方=添加机器人二维码 -->
        <section class="login-section">
          <h3>{{ admission.title || 'NapCat 登录' }}</h3>
          <div v-if="admission.type === 'vnc'" class="vnc-login">
            <p class="vnc-tip">{{ admission.instructions }}</p>
            <a :href="admission.actionUrl" target="_blank" rel="noopener" class="btn-refresh vnc-btn">
              {{ admission.loginMode === 'webui' ? '打开 SnowLuma 控制台（进程注入）' : '打开 SnowLuma 远程登录' }}
            </a>
            <p v-if="admission.loginState === 'online'" class="vnc-online">OneBot 已在线</p>
          </div>
          <div v-else-if="admission.type === 'none'" class="loading">
            <p>{{ admission.instructions || '当前渠道没有可用的登录入口' }}</p>
          </div>
          <div v-else class="login-container">
            <div v-if="qrCode" class="qrcode-container">
              <img v-if="isImageUrl(qrCode)" :src="qrCode" alt="接入二维码" class="qrcode" />
              <div v-else class="qr-link-panel">
                <a :href="qrCode" target="_blank" rel="noopener" class="btn-refresh">打开添加机器人页面</a>
                <p>这是 QQ 官方分享页，不是图片；打开后扫码。</p>
              </div>
              <p>{{ admission.instructions || '请使用 QQ 扫码登录' }}</p>
              <button v-if="isImageUrl(qrCode)" @click="refreshQrCode" class="btn-refresh">刷新二维码</button>
            </div>
            <div v-else class="loading">
              <p>{{ admission.provider === 'official' ? '官方机器人二维码未配置，请先到「个人中心 → 官方机器人」配置' : '获取登录二维码中...' }}</p>
            </div>
          </div>
          <p v-if="systemMessage" class="system-message" :class="systemMessageType">{{ systemMessage }}</p>
        </section>
      </div>
    </div>
  </div>
</template>

<script>
import { ref, computed, onMounted, onUnmounted, watch } from 'vue';
import { systemApi } from '../services/api';
import { isImageUrl } from '../utils/mediaUrl';
import { buildComponentStatusItems } from '../utils/componentStatus';
import logger from '../utils/logger';

export default {
  name: 'LoginModal',
  props: {
    visible: {
      type: Boolean,
      default: false
    },
    /** 父组件已知角色时直接传入；未传时回退到登录时缓存的 user_role */
    isAdmin: {
      type: Boolean,
      default: false
    }
  },
  emits: ['update:visible', 'login-status-changed'],
  setup(props, { emit }) {
    const canManage = computed(() => props.isAdmin || (localStorage.getItem('user_role') || '') === 'ADMIN');
    const qrCode = ref('');
    const admission = ref({});
    const isLoggedIn = ref(false);
    const systemMessage = ref('');
    const systemMessageType = ref('');
    const statusItems = ref([]);
    const statusLoading = ref(false);
    const statusError = ref(false);

    let checkStatusInterval = null;

    const setLoggedIn = (next) => {
      const value = !!next;
      if (value === isLoggedIn.value) return;
      isLoggedIn.value = value;
      emit('login-status-changed', value);
    };

    const getQrCode = async () => {
      try {
        const data = await systemApi.getImAdmission();
        admission.value = data || {};
        if (data && data.imageUrl) {
          const sep = data.imageUrl.includes('?') ? '&' : '?';
          qrCode.value = `${data.imageUrl}${sep}timestamp=${Date.now()}`;
        } else {
          qrCode.value = '';
        }
        if (data && data.loginState === 'online') {
          setLoggedIn(true);
        }
      } catch (error) {
        logger.error('获取接入入口失败:', error);
        // 只有 NapCat 渠道才回退旧二维码入口；SnowLuma/官方渠道没有这个接口
        if (admission.value?.provider === 'napcat' || !admission.value?.provider) {
          qrCode.value = `/api/system/napcat/qrcode-image?timestamp=${Date.now()}`;
        } else {
          qrCode.value = '';
        }
      }
    };

    const checkLoginStatus = async () => {
      if (!props.visible) return;
      if (admission.value.provider === 'official' || admission.value.provider === 'snowluma') {
        setLoggedIn(admission.value.loginState === 'online');
        return;
      }
      try {
        const response = await systemApi.checkNapCatLoginStatus();
        const next = !!response?.loggedIn;
        if (next !== isLoggedIn.value) {
          setLoggedIn(next);
          if (next && admission.value.provider !== 'snowluma' && admission.value.provider !== 'official') {
            try {
              await systemApi.autoConfigureNapCat();
              systemMessage.value = '登录成功，已自动配置 NapCat';
              systemMessageType.value = 'success';
            } catch (e) {
              logger.error('自动配置 NapCat 失败:', e);
            }
          }
        }
      } catch (error) {
        logger.error('检查登录状态失败:', error);
      }
    };

    const refreshQrCode = () => {
      getQrCode();
    };

    // 获取全部组件状态（公开兼容接口已按服务端注册清单返回）
    const loadComponentStatus = async () => {
      statusLoading.value = true;
      statusError.value = false;
      try {
        const response = await systemApi.getComponentStatus();
        statusItems.value = buildComponentStatusItems(response);
      } catch (error) {
        logger.error('获取组件状态失败:', error);
        statusItems.value = buildComponentStatusItems(null);
        statusError.value = true;
      } finally {
        statusLoading.value = false;
      }
    };

    const closeModal = () => {
      emit('update:visible', false);
    };

    const initModal = async () => {
      if (!props.visible) return;
      await Promise.all([loadComponentStatus(), getQrCode()]);
      await checkLoginStatus();
    };

    watch(() => props.visible, (newValue) => {
      if (newValue) initModal();
    });

    onMounted(() => {
      if (props.visible) initModal();
      checkStatusInterval = setInterval(() => {
        if (props.visible) checkLoginStatus();
      }, 3000);
    });

    onUnmounted(() => {
      if (checkStatusInterval) clearInterval(checkStatusInterval);
    });

    return {
      canManage,
      admission,
      isImageUrl,
      qrCode,
      isLoggedIn,
      systemMessage,
      systemMessageType,
      statusItems,
      statusLoading,
      statusError,
      refreshQrCode,
      loadComponentStatus,
      closeModal
    };
  }
};
</script>

<style scoped>
.modal-overlay {
  position: fixed;
  inset: 0;
  background-color: rgba(0, 0, 0, 0.5);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 2000;
}

.modal-content {
  background-color: var(--card-bg, white);
  color: var(--text-primary, #2c3e50);
  border-radius: 10px;
  box-shadow: 0 4px 20px rgba(0, 0, 0, 0.16);
  width: 90%;
  max-width: 500px;
  max-height: 86vh;
  overflow-y: auto;
}

.modal-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 18px 22px;
  border-bottom: 1px solid var(--border-color, #e0e0e0);
}

.modal-header h2 {
  margin: 0;
  font-size: 18px;
}

.close-btn {
  background: none;
  border: none;
  font-size: 24px;
  line-height: 1;
  cursor: pointer;
  color: var(--text-secondary, #7f8c8d);
  padding: 0;
  width: 30px;
  height: 30px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 4px;
  transition: background-color 0.2s;
}

.close-btn:hover {
  background-color: var(--bg-tertiary, #f0f0f0);
}

.modal-body {
  padding: 20px 22px;
}

.component-status-section {
  margin-bottom: 24px;
  padding: 14px 16px;
  border: 1px solid var(--border-color, #e0e0e0);
  border-radius: 8px;
  background-color: var(--bg-tertiary, #f8f9fa);
}

.component-status-section h3,
.login-section h3 {
  margin: 0 0 10px;
  font-size: 15px;
  color: var(--text-primary, #2c3e50);
}

.status-intro,
.status-note {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.65;
  color: var(--text-secondary, #666);
}

.status-loading {
  margin: 10px 0 0;
  font-size: 13px;
  color: var(--text-secondary, #666);
}

.component-status-list {
  list-style: none;
  margin: 12px 0;
  padding: 0;
  display: grid;
  gap: 7px;
}

.component-status-list li {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.status-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
  background-color: #cbd5e1;
}

.status-dot.ok { background-color: #27ae60; }
.status-dot.warn { background-color: #d97706; }
.status-dot.bad { background-color: #e74c3c; }

.status-name {
  flex: 1;
  color: var(--text-primary, #2c3e50);
}

.status-value {
  color: var(--text-secondary, #666);
  font-size: 12.5px;
}

.status-error {
  margin: 8px 0 0;
  font-size: 12.5px;
  color: #c0392b;
}

.status-note {
  margin-top: 8px;
  color: var(--text-muted, #7f8c8d);
}

.status-link {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-top: 10px;
  padding: 6px 12px;
  border-radius: 6px;
  font-size: 12.5px;
  text-decoration: none;
  color: var(--accent-color, #3498db);
  border: 1px solid var(--border-color, #e0e0e0);
  background-color: var(--card-bg, #fff);
}

.status-link:hover {
  border-color: var(--accent-color, #3498db);
}

.login-container {
  text-align: center;
}

.login-section h3 {
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border-color, #e0e0e0);
}

.qr-link-panel {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.qr-link-panel p {
  margin: 0;
  font-size: 12px;
  color: var(--text-muted, #888);
}

.vnc-login {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 18px 12px;
}

.vnc-tip {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--text-secondary, #666);
  text-align: center;
}

.vnc-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  text-decoration: none;
}

.vnc-online { margin: 0; font-size: 12px; color: #27ae60; }

.qrcode-container {
  display: flex;
  flex-direction: column;
  align-items: center;
}

.qrcode {
  width: 200px;
  height: 200px;
  margin: 20px auto;
  display: block;
  border: 1px solid var(--border-color, #e0e0e0);
  border-radius: 4px;
}

.loading {
  padding: 28px 0;
  text-align: center;
  color: var(--text-secondary, #666);
  font-size: 13px;
  line-height: 1.7;
}

.btn-refresh {
  margin-top: 12px;
  padding: 8px 16px;
  background-color: var(--bg-tertiary, #f8f9fa);
  border: 1px solid var(--border-color, #dee2e6);
  border-radius: 4px;
  cursor: pointer;
  font-size: 14px;
  color: var(--text-primary, #2c3e50);
  transition: background-color 0.2s;
}

.btn-refresh:hover {
  background-color: var(--bg-tertiary, #e9ecef);
}

.system-message {
  padding: 10px;
  border-radius: 4px;
  font-size: 13px;
  margin-top: 10px;
}

.system-message.success {
  background-color: var(--status-success-bg, #d4edda);
  color: var(--status-success-text, #155724);
  border: 1px solid var(--border-color, #c3e6cb);
}

.system-message.error {
  background-color: var(--status-danger-bg, #f8d7da);
  color: var(--status-danger-text, #721c24);
  border: 1px solid var(--border-color, #f5c6cb);
}
</style>
