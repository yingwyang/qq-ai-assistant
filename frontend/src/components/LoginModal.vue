<template>
  <div v-if="visible" class="modal-overlay" @click="closeModal">
    <div class="modal-content" @click.stop>
      <div class="modal-header">
        <h2>{{ admission.title || "NapCat 登录" }}</h2>
        <button class="close-btn" @click="closeModal">×</button>
      </div>
      <div class="modal-body">
        <!-- 组件启停仍是管理员操作（后端 /api/system/start-* | stop-* 为 ADMIN-only）；
             机器人登录二维码对所有登录用户开放 —— 普通用户也要能扫码登录 QQ。 -->
        <div v-if="!canManage" class="admin-only-notice">
          <h3>组件启停需要管理员</h3>
          <p>启动 / 停止 AstrBot、NapCat、GPT-SoVITS 属于管理员操作，请前往
            <b>系统管理中心 → 组件控制</b>。下方扫码登录 QQ 不受影响。</p>
        </div>
        <!-- 系统控制模块（仅管理员） -->
        <div v-else class="system-control-section">
          <h3>系统控制</h3>
          
          <!-- 分别启动各组件 -->
          <div class="component-buttons">
            <div class="component-row">
              <span class="component-name">AstrBot</span>
              <button 
                @click="startAstrBot" 
                class="btn-component btn-start" 
                :disabled="isStartingAstrBot"
              >
                <span v-if="isStartingAstrBot">启动中...</span>
                <span v-else>启动</span>
              </button>
              <button 
                @click="stopAstrBot" 
                class="btn-component btn-stop" 
                :disabled="isStoppingAstrBot"
              >
                <span v-if="isStoppingAstrBot">停止中...</span>
                <span v-else>停止</span>
              </button>
            </div>
            <div class="component-row">
              <span class="component-name">NapCat</span>
              <button 
                @click="startNapCat" 
                class="btn-component btn-start" 
                :disabled="isStartingNapCat"
              >
                <span v-if="isStartingNapCat">启动中...</span>
                <span v-else>启动</span>
              </button>
              <button 
                @click="stopNapCat" 
                class="btn-component btn-stop" 
                :disabled="isStoppingNapCat"
              >
                <span v-if="isStoppingNapCat">停止中...</span>
                <span v-else>停止</span>
              </button>
            </div>
            <div class="component-row">
              <span class="component-name">GPT-SoVITS</span>
              <button 
                @click="startGptSovits" 
                class="btn-component btn-start" 
                :disabled="isStartingGptSovits"
              >
                <span v-if="isStartingGptSovits">启动中...</span>
                <span v-else>启动</span>
              </button>
              <button 
                @click="stopGptSovits" 
                class="btn-component btn-stop" 
                :disabled="isStoppingGptSovits"
              >
                <span v-if="isStoppingGptSovits">停止中...</span>
                <span v-else>停止</span>
              </button>
            </div>
          </div>
          <div v-if="systemMessage" class="system-message" :class="{ success: systemMessageType === 'success', error: systemMessageType === 'error' }">
            {{ systemMessage }}
          </div>
        </div>

        <!-- 统一接入入口：NapCat=二维码；SnowLuma=noVNC；官方=添加机器人二维码 -->
        <div class="login-section">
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
              <p>{{ admission.instructions || '请使用QQ扫码登录' }}</p>
              <button v-if="isImageUrl(qrCode)" @click="refreshQrCode" class="btn-refresh">刷新二维码</button>
            </div>
            <div v-else class="loading">
              <p>{{ admission.provider === 'official' ? '官方机器人二维码未配置，请先到「个人中心 → 官方机器人」配置' : '获取登录二维码中...' }}</p>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script>
import { ref, computed, onMounted, onUnmounted, watch } from 'vue';
import { systemApi } from '../services/api';
import { isImageUrl } from '../utils/mediaUrl';
import logger from '../utils/logger';

export default {
  name: 'LoginModal',
  props: {
    visible: {
      type: Boolean,
      default: false
    },
    /** 父组件已知角色时直接传入；未传时回退到登录时缓存的 user_role（与 ChatInterface 一致） */
    isAdmin: {
      type: Boolean,
      default: false
    }
  },
  emits: ['update:visible', 'login-status-changed'],
  setup(props, { emit }) {
    // 组件启停仅管理员可用（后端 start-*/stop-* 为 ADMIN-only），非管理员只给指路；
    // QQ 登录二维码对所有登录用户渲染（普通用户也要能扫码登录 QQ）。
    const canManage = computed(() => props.isAdmin || (localStorage.getItem('user_role') || '') === 'ADMIN');
    const qrCode = ref('');
    const admission = ref({});
    const isLoggedIn = ref(false);
    const serviceAvailable = ref(false);
    const isStarting = ref(false);
    const isStopping = ref(false);
    const systemMessage = ref('');
    const systemMessageType = ref('');
    const qrCodeError = ref(false);
    
    // 组件状态
    const componentStatus = ref({
      astrbot: { running: false },
      napcat: { running: false },
      gptsovits: { running: false }
    });
    
    // 分别控制的状态
    const isStartingAstrBot = ref(false);
    const isStoppingAstrBot = ref(false);
    const isStartingNapCat = ref(false);
    const isStoppingNapCat = ref(false);
    const isStartingGptSovits = ref(false);
    const isStoppingGptSovits = ref(false);
    
    let checkStatusInterval = null;

    const getQrCode = async () => {
      try {
        qrCodeError.value = false;
        const data = await systemApi.getImAdmission();
        admission.value = data || {};
        if (data && data.imageUrl) {
          const sep = data.imageUrl.includes('?') ? '&' : '?';
          qrCode.value = `${data.imageUrl}${sep}timestamp=${Date.now()}`;
        } else {
          qrCode.value = '';
        }
        if (data && data.loginState === 'online') {
          isLoggedIn.value = true;
        }
      } catch (error) {
        logger.error('获取接入入口失败:', error);
        qrCodeError.value = true;
        // 只有 NapCat 渠道才回退旧二维码入口；SnowLuma/官方渠道没有这个接口
        if (admission.value?.provider === 'napcat' || !admission.value?.provider) {
          qrCode.value = `http://localhost:8081/api/system/napcat/qrcode-image?timestamp=${Date.now()}`;
        } else {
          qrCode.value = '';
        }
      }
    };

    const onQrCodeError = () => {
      qrCodeError.value = true;
    };

    const checkServiceHealth = async () => {
      try {
        const response = await systemApi.healthCheck();
        serviceAvailable.value = response.napcat === 'available';
        return serviceAvailable.value;
      } catch (error) {
        logger.error('健康检查失败:', error);
        serviceAvailable.value = false;
        return false;
      }
    };

    const checkLoginStatus = async () => {
      if (admission.value.provider === 'official') {
        isLoggedIn.value = admission.value.loginState === 'online';
        return;
      }
      try {
        const isHealthy = await checkServiceHealth();
        if (!isHealthy) {
          return;
        }

        const response = await systemApi.checkNapCatLoginStatus();
        if (response.loggedIn !== isLoggedIn.value) {
          isLoggedIn.value = response.loggedIn;
          emit('login-status-changed', isLoggedIn.value);
          if (response.loggedIn && admission.value.provider !== 'snowluma' && admission.value.provider !== 'official') {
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

    const startAllComponents = async () => {
      isStarting.value = true;
      systemMessage.value = '';
      try {
        const response = await systemApi.startAllComponents();
        systemMessage.value = '启动成功: ' + JSON.stringify(response);
        systemMessageType.value = 'success';
        
        // 等待组件启动
        setTimeout(() => {
          checkServiceHealth();
          getQrCode();
        }, 50000);
      } catch (error) {
        systemMessage.value = '启动失败: ' + error.message;
        systemMessageType.value = 'error';
      } finally {
        isStarting.value = false;
      }
    };

    const stopAllComponents = async () => {
      isStopping.value = true;
      systemMessage.value = '';
      try {
        const response = await systemApi.stopAllComponents();
        systemMessage.value = '停止成功: ' + JSON.stringify(response);
        systemMessageType.value = 'success';
        isLoggedIn.value = false;
        emit('login-status-changed', false);
        await getComponentStatus();
      } catch (error) {
        systemMessage.value = '停止失败: ' + error.message;
        systemMessageType.value = 'error';
      } finally {
        isStopping.value = false;
      }
    };

    // 获取组件状态
    const getComponentStatus = async () => {
      try {
        const response = await systemApi.getComponentStatus();
        componentStatus.value = response;
      } catch (error) {
        logger.error('获取组件状态失败:', error);
      }
    };

    // 分别控制各个组件
    const startAstrBot = async () => {
      isStartingAstrBot.value = true;
      systemMessage.value = '';
      try {
        const response = await systemApi.startAstrBot();
        systemMessage.value = response.message || 'AstrBot 启动成功';
        systemMessageType.value = 'success';
        await getComponentStatus();
      } catch (error) {
        systemMessage.value = 'AstrBot 启动失败: ' + error.message;
        systemMessageType.value = 'error';
      } finally {
        isStartingAstrBot.value = false;
      }
    };

    const stopAstrBot = async () => {
      isStoppingAstrBot.value = true;
      systemMessage.value = '';
      try {
        const response = await systemApi.stopAstrBot();
        systemMessage.value = response.message || 'AstrBot 停止成功';
        systemMessageType.value = 'success';
        await getComponentStatus();
      } catch (error) {
        systemMessage.value = 'AstrBot 停止失败: ' + error.message;
        systemMessageType.value = 'error';
      } finally {
        isStoppingAstrBot.value = false;
      }
    };

    const startNapCat = async () => {
      isStartingNapCat.value = true;
      systemMessage.value = '';
      try {
        const response = await systemApi.startNapCat();
        systemMessage.value = response.message || 'NapCat 启动成功';
        systemMessageType.value = 'success';
        await getComponentStatus();
        setTimeout(() => {
          checkServiceHealth();
          getQrCode();
        }, 3000);
      } catch (error) {
        systemMessage.value = 'NapCat 启动失败: ' + error.message;
        systemMessageType.value = 'error';
      } finally {
        isStartingNapCat.value = false;
      }
    };

    const stopNapCat = async () => {
      isStoppingNapCat.value = true;
      systemMessage.value = '';
      try {
        const response = await systemApi.stopNapCat();
        systemMessage.value = response.message || 'NapCat 停止成功';
        systemMessageType.value = 'success';
        isLoggedIn.value = false;
        emit('login-status-changed', false);
        await getComponentStatus();
      } catch (error) {
        systemMessage.value = 'NapCat 停止失败: ' + error.message;
        systemMessageType.value = 'error';
      } finally {
        isStoppingNapCat.value = false;
      }
    };

    const startGptSovits = async () => {
      isStartingGptSovits.value = true;
      systemMessage.value = '';
      try {
        const response = await systemApi.startGptSovits();
        systemMessage.value = response.message || 'GPT-SoVITS 启动成功';
        systemMessageType.value = 'success';
        await getComponentStatus();
      } catch (error) {
        systemMessage.value = 'GPT-SoVITS 启动失败: ' + error.message;
        systemMessageType.value = 'error';
      } finally {
        isStartingGptSovits.value = false;
      }
    };

    const stopGptSovits = async () => {
      isStoppingGptSovits.value = true;
      systemMessage.value = '';
      try {
        const response = await systemApi.stopGptSovits();
        systemMessage.value = response.message || 'GPT-SoVITS 停止成功';
        systemMessageType.value = 'success';
        await getComponentStatus();
      } catch (error) {
        systemMessage.value = 'GPT-SoVITS 停止失败: ' + error.message;
        systemMessageType.value = 'error';
      } finally {
        isStoppingGptSovits.value = false;
      }
    };

    const closeModal = () => {
      emit('update:visible', false);
    };

    const initModal = async () => {
      if (props.visible) {
        await getComponentStatus();
        await checkServiceHealth();
        await getQrCode();
        if (serviceAvailable.value) {
          await checkLoginStatus();
        }
      }
    };

    watch(() => props.visible, (newValue) => {
      if (newValue) {
        initModal();
      }
    });

    onMounted(() => {
      if (props.visible) {
        initModal();
      }
      
      checkStatusInterval = setInterval(() => {
        if (props.visible) {
          checkLoginStatus();
        }
      }, 3000);
    });

    onUnmounted(() => {
      if (checkStatusInterval) {
        clearInterval(checkStatusInterval);
      }
    });

    return {
      canManage,
      admission,
      isImageUrl,
      qrCode,
      isLoggedIn,
      serviceAvailable,
      isStarting,
      isStopping,
      systemMessage,
      systemMessageType,
      qrCodeError,
      componentStatus,
      isStartingAstrBot,
      isStoppingAstrBot,
      isStartingNapCat,
      isStoppingNapCat,
      isStartingGptSovits,
      isStoppingGptSovits,
      refreshQrCode,
      onQrCodeError,
      startAllComponents,
      stopAllComponents,
      startAstrBot,
      stopAstrBot,
      startNapCat,
      stopNapCat,
      startGptSovits,
      stopGptSovits,
      closeModal
    };
  }
};
</script>

<style scoped>
.modal-overlay {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  bottom: 0;
  background-color: rgba(0, 0, 0, 0.5);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 2000;
}

.modal-content {
  background-color: var(--card-bg, white);
  border-radius: 8px;
  box-shadow: 0 4px 6px rgba(0, 0, 0, 0.1);
  width: 90%;
  max-width: 500px;
  max-height: 80vh;
  overflow-y: auto;
}

.modal-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 20px;
  border-bottom: 1px solid var(--border-color, #e0e0e0);
}

.modal-header h2 {
  margin: 0;
  color: var(--text-primary, #2c3e50);
  font-size: 18px;
}

.close-btn {
  background: none;
  border: none;
  font-size: 24px;
  cursor: pointer;
  color: #95a5a6;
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
  background-color: var(--border-color, #f0f0f0);
}

.modal-body {
  padding: 20px;
}

/* 非管理员的指路提示：只针对「组件启停」这一段，二维码区仍然渲染给所有人 */
.admin-only-notice {
  padding: 24px 20px;
  text-align: center;
  color: var(--text-secondary, #666);
}
.admin-only-notice h3 {
  margin: 0 0 10px;
  font-size: 15px;
  color: var(--text-primary, #333);
}
.admin-only-notice p {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
}
.admin-only-notice b {
  color: var(--accent-color, #3498db);
}

.system-control-section,
.login-section {
  margin-bottom: 30px;
}

.system-control-section h3,
.login-section h3 {
  margin: 0 0 15px 0;
  color: var(--text-primary, #2c3e50);
  font-size: 16px;
  border-bottom: 1px solid var(--border-color, #e0e0e0);
  padding-bottom: 8px;
}

.component-buttons {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 15px;
}

.component-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  background-color: var(--bg-tertiary, #f8f9fa);
  border-radius: 6px;
}

.component-name {
  flex: 1;
  font-size: 14px;
  font-weight: 500;
  color: var(--text-primary, #2c3e50);
}

.btn-component {
  padding: 6px 14px;
  border: none;
  border-radius: 4px;
  cursor: pointer;
  font-size: 13px;
  font-weight: 500;
  transition: all 0.2s;
  min-width: 60px;
}

.btn-component.btn-start:not(:disabled) {
  background-color: #3498db;
  color: white;
}

.btn-component.btn-start:not(:disabled):hover {
  background-color: #2980b9;
}

.btn-component.btn-stop:not(:disabled) {
  background-color: #e74c3c;
  color: white;
}

.btn-component.btn-stop:not(:disabled):hover {
  background-color: #c0392b;
}

.btn-component:disabled {
  background-color: #bdc3c7;
  color: #7f8c8d;
  cursor: not-allowed;
}

.system-message {
  padding: 10px;
  border-radius: 4px;
  font-size: 14px;
  margin-top: 10px;
}

.system-message.success {
  background-color: #d4edda;
  color: #155724;
  border: 1px solid #c3e6cb;
}

.system-message.error {
  background-color: #f8d7da;
  color: #721c24;
  border: 1px solid #f5c6cb;
}

.login-container {
  text-align: center;
}

.qr-link-panel { display: flex; flex-direction: column; align-items: center; gap: 8px; }
.qr-link-panel p { margin: 0; font-size: 12px; color: var(--text-muted, #888); }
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
.vnc-btn { display: inline-flex; align-items: center; justify-content: center; text-decoration: none; }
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
  padding: 40px 0;
  color: var(--text-secondary, #666);
}

.btn-refresh {
  margin-top: 15px;
  padding: 8px 16px;
  background-color: var(--bg-tertiary, #f8f9fa);
  border: 1px solid #dee2e6;
  border-radius: 4px;
  cursor: pointer;
  font-size: 14px;
  transition: all 0.2s;
}

.btn-refresh:hover {
  background-color: var(--bg-tertiary, #e9ecef);
}

.logged-in {
  text-align: center;
  padding: 40px 0;
}

.logged-in p {
  margin-bottom: 20px;
  font-size: 16px;
  color: #27ae60;
}

.btn-confirm {
  padding: 10px 20px;
  background-color: #27ae60;
  color: white;
  border: none;
  border-radius: 4px;
  cursor: pointer;
  font-size: 14px;
  transition: background-color 0.2s;
}

.btn-confirm:hover {
  background-color: #219a52;
}

/* 组件状态显示 */
.component-status {
  display: flex;
  gap: 15px;
  margin-bottom: 15px;
  padding: 10px;
  background-color: var(--bg-tertiary, #f8f9fa);
  border-radius: 4px;
}

.status-item {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--text-secondary, #666);
}

.status-item.active {
  color: #27ae60;
}

.status-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background-color: #e74c3c;
}

.status-item.active .status-dot {
  background-color: #27ae60;
}

.status-text {
  font-size: 12px;
  color: var(--text-muted, #999);
}

.status-item.active .status-text {
  color: #27ae60;
}

/* 分别控制按钮 */
.component-buttons {
  margin-bottom: 20px;
}

.component-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
  padding: 8px;
  background-color: var(--bg-tertiary, #f8f9fa);
  border-radius: 4px;
}

.component-name {
  flex: 1;
  font-size: 14px;
  font-weight: 500;
  color: var(--text-primary, #2c3e50);
}

.btn-component {
  padding: 6px 12px;
  border: none;
  border-radius: 4px;
  cursor: pointer;
  font-size: 12px;
  font-weight: 500;
  transition: all 0.2s;
  min-width: 60px;
}

.btn-component:not(:disabled) {
  background-color: #3498db;
  color: white;
}

.btn-component:not(:disabled):hover {
  background-color: #2980b9;
}

.btn-component.btn-stop:not(:disabled) {
  background-color: #e74c3c;
}

.btn-component.btn-stop:not(:disabled):hover {
  background-color: #c0392b;
}

.btn-component:disabled {
  background-color: #bdc3c7;
  color: #7f8c8d;
  cursor: not-allowed;
}
</style>
