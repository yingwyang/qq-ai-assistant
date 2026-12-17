<template>
  <Teleport to="body">
    <div v-if="visible" class="user-menu-overlay" @click.self="handleOverlayClick">
      <div 
        ref="popoverEl"
        class="user-menu-popover" 
        :class="'theme-' + (theme || 'light')"
      >
        <!-- 用户信息头部 -->
        <div v-if="userInfo" class="menu-user-header">
          <div class="menu-user-avatar">
            <img :src="userAvatarUrl" alt="avatar" @error="handleAvatarError" />
          </div>
          <div class="menu-user-details">
            <div class="menu-user-name">{{ userInfo.nickname || userInfo.username }}</div>
            <div class="menu-user-role">{{ userInfo.role === 'ADMIN' ? '管理员' : '用户' }}</div>
          </div>
        </div>

        <!-- 积分行：余额 + 升级 + 签到 -->
        <div v-if="userInfo" class="menu-credits-row">
          <div class="credits-balance" @click="goToCredits">
            <span class="credits-gem"><Icon name="diamond" :size="14" /></span>
            <span class="credits-num">{{ formatNumber(balance) }}</span>
            <span class="credits-unit">积分</span>
          </div>
          <div class="credits-actions">
            <button class="credits-btn upgrade" @click="goToUpgrade">
              <Icon name="layers" :size="12" />
              升级
            </button>
            <button
              v-if="todaySigned"
              class="credits-btn signed"
              disabled
            >
              <Icon name="check" :size="12" />
              今日已签
            </button>
            <button
              v-else
              class="credits-btn sign-in"
              :disabled="todaySigned || isSigningIn"
              @click="handleSignIn"
            >
              <Icon v-if="!isSigningIn" name="sparkles" :size="12" />
              <Icon v-else name="loader" :size="12" class="spin" />
              {{ isSigningIn ? '签到中' : '立即签到' }}
            </button>
          </div>
        </div>

        <div class="menu-list">
          <div class="menu-item" @click="$emit('open-user-center')">
            <Icon name="user" :size="18" />
            <span class="menu-label">个人中心</span>
          </div>
          <div v-if="userInfo?.role === 'ADMIN'" class="menu-item" @click="$emit('open-admin')">
            <Icon name="settings" :size="18" />
            <span class="menu-label">系统管理</span>
          </div>

          <!-- QQ 登录二维码：所有登录用户可见（普通用户也要能扫码登录 QQ），匿名仍拿不到 -->
          <div class="menu-item has-submenu" @click="toggleSubmenu($event, 'qq-login')">
            <Icon name="message-circle" :size="18" />
            <span class="menu-label">机器人接入</span>
            <span class="menu-arrow" :class="{ expanded: activeSubmenu === 'qq-login' }">›</span>
          </div>
          <div v-show="activeSubmenu === 'qq-login'" class="submenu qq-login-submenu">
          <div v-if="imAdmission.type === 'vnc'" class="qq-login-content">
            <div class="qq-qr-header"><span class="qq-qr-title">{{ imAdmission.title || 'SnowLuma 登录' }}</span></div>
            <p class="qq-qr-tip">{{ imAdmission.instructions }}</p>
            <p v-if="imAdmission.loginState === 'online'" class="qq-vnc-state is-online" role="status">OneBot 已在线</p>
            <p v-else class="qq-vnc-state" role="status">等待 OneBot 上线…</p>
            <a :href="imAdmission.actionUrl" target="_blank" rel="noopener" class="qq-mini-btn">打开远程登录</a>
            </div>
            <div v-else-if="imAdmission.type === 'none'" class="qq-login-content">
              <div class="qq-qr-empty">
                <Icon name="alert-circle" :size="32" />
                <div>{{ imAdmission.title || '当前渠道无登录入口' }}</div>
                <div class="qq-qr-hint">{{ imAdmission.instructions }}</div>
              </div>
            </div>
            <div v-else-if="imAdmission.provider === 'official'" class="qq-login-content">
              <div class="qq-qr-header"><span class="qq-qr-title">{{ imAdmission.title || '添加官方机器人' }}</span></div>
              <div v-if="qrCode" class="qq-qr-wrapper">
                <img v-if="isImageUrl(qrCode)" :src="qrCode" class="qq-qr-image" alt="添加官方机器人二维码" />
                <a v-else :href="qrCode" target="_blank" rel="noopener" class="qq-mini-btn">打开添加机器人页面</a>
              </div>
              <div v-else class="qq-qr-loading">官方机器人二维码未配置，请先到个人中心配置</div>
              <div class="qq-qr-tip">{{ imAdmission.instructions }}</div>
            </div>
            <div v-else class="qq-login-content">
              <div v-if="!componentStatus.napcat?.running" class="qq-qr-empty">
                <Icon name="alert-circle" :size="32" />
                <div>NapCat 未启动</div>
                <div class="qq-qr-hint">请先启动 NapCat 服务</div>
                <button class="qq-mini-btn" type="button" :disabled="pending.napcat === 'starting'" @click.stop="startNapCatFromPanel">
                  {{ pending.napcat === 'starting' ? '启动中...' : '启动 NapCat' }}
                </button>
              </div>
              <div v-else-if="napCatLogin.loggedIn" class="qq-login-ok">
                <div class="qq-login-ok-icon"><Icon name="check-circle" :size="34" /></div>
                <div class="qq-login-ok-title">已登录 {{ napCatLogin.nickname || 'QQ' }}</div>
                <div v-if="napCatLogin.qq" class="qq-login-ok-qq">QQ {{ napCatLogin.qq }}</div>
                <div class="qq-login-ok-hint">当前 QQ 已在线。需要换号或登录异常时，重启 NapCat 后重新扫码。</div>
                <button class="qq-mini-btn warn" type="button" :disabled="pending.napcat === 'restarting'" @click.stop="restartNapCat">
                  {{ pending.napcat === 'restarting' ? '重启中...' : '重启 NapCat' }}
                </button>
              </div>
              <div v-else class="qq-qr-section">
                <div class="qq-qr-header">
                  <span class="qq-qr-title">NapCat 扫码登录</span>
                  <span class="qq-qr-refresh" @click.stop="refreshQrCode" title="刷新二维码">
                    <Icon name="refresh" :size="14" />
                  </span>
                </div>
                <div class="qq-qr-wrapper">
                  <img v-if="qrCode" :src="qrCode" class="qq-qr-image" alt="QQ登录二维码" />
                  <div v-else class="qq-qr-loading">
                    <Icon name="loader" :size="24" class="spin" />
                    <span>加载中...</span>
                  </div>
                </div>
                <div class="qq-qr-tip">{{ napCatLogin.checked ? '等待手机 QQ 扫码确认…' : '正在检查登录状态…' }}</div>
                <div class="qq-qr-secondary">
                  <span class="qq-mini-link" @click.stop="restartNapCat">登录一直不成功？重启 NapCat</span>
                </div>
              </div>
              <p v-if="componentErrors.napcat" class="qq-login-error">{{ componentErrors.napcat }}</p>
            </div>
          </div>

          <!-- 外观设置：浅色 / 深色 / 跟随系统 -->
          <div
            class="menu-item has-submenu"
            data-test="appearance-toggle"
            :aria-expanded="activeSubmenu === 'appearance'"
            @click="toggleSubmenu($event, 'appearance')"
          >
            <Icon name="palette" :size="18" />
            <span class="menu-label">外观设置</span>
            <span class="menu-current-theme" data-test="appearance-current">{{ themeModeLabel }}</span>
            <span class="menu-arrow" :class="{ expanded: activeSubmenu === 'appearance' }">›</span>
          </div>
          <div v-show="activeSubmenu === 'appearance'" class="submenu appearance-submenu" data-test="appearance-panel">
            <div class="skin-setting">
              <span class="skin-setting-label">界面风格</span>
              <div class="skin-options" role="radiogroup" aria-label="界面风格">
                <button
                  v-for="item in skinOptions"
                  :key="item.value"
                  type="button"
                  class="skin-option"
                  :class="{ active: skin === item.value }"
                  :data-test="'skin-option-' + item.value"
                  role="radio"
                  :aria-checked="skin === item.value"
                  @click.stop="chooseSkin(item.value)"
                >{{ item.label }}</button>
              </div>
            </div>
            <div class="theme-options" role="radiogroup" aria-label="外观主题">
              <button
                v-for="opt in themeOptions"
                :key="opt.value"
                type="button"
                class="theme-option"
                :class="{ active: themeMode === opt.value }"
                :data-test="'theme-option-' + opt.value"
                role="radio"
                :aria-checked="themeMode === opt.value"
                @click.stop="chooseTheme(opt.value)"
              >
                <Icon :name="opt.icon" :size="16" />
                <span>{{ opt.label }}</span>
              </button>
            </div>
            <p class="theme-hint" data-test="appearance-hint">
              {{ themeMode === 'system' ? '随设备自动切换' : (themeMode === 'dark' ? '深色模式' : '浅色模式') }} · 当前{{ theme === 'dark' ? '深色' : '浅色' }} · {{ skin === 'claude' ? '暖砂' : '经典蓝' }}
            </p>
          </div>
          <div class="menu-item" @click="$emit('open-docs')">
            <Icon name="book" :size="18" />
            <span class="menu-label">帮助与文档</span>
            <span class="menu-arrow">›</span>
          </div>

          <div class="menu-divider"></div>

          <div class="menu-item logout-item" @click="$emit('logout')">
            <Icon name="logout" :size="18" />
            <span class="menu-label">退出登录</span>
          </div>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script>
import { ref, computed, watch, onMounted, onBeforeUnmount, nextTick } from 'vue';
import { useRouter } from 'vue-router';
import Icon from './Icon.vue';
import { useComponentControl } from '../composables/useComponentControl';
import { isImageUrl } from '../utils/mediaUrl';
import { showConfirm } from './ConfirmDialog.vue';
import { useUserCreditsStore } from '../composables/useUserCreditsStore';
import { useTheme } from '../composables/useTheme';

export default {
  name: 'UserMenuPopover',
  components: { Icon },
  props: {
    visible: { type: Boolean, required: true },
    userInfo: { type: Object, default: null },
    userAvatarUrl: { type: String, default: '' }
  },
  emits: ['close', 'open-user-center', 'open-admin', 'open-docs', 'logout'],
  setup(props, { emit }) {
    const router = useRouter();
    const activeSubmenu = ref('');
    const popoverEl = ref(null);

    // 主题（弹层被 Teleport 到 body，拿不到 .theme-* 的 CSS 变量，
    // 所以把主题类挂到弹层自身上，见模板 :class）
    const { theme, themeMode, skin, setTheme, setSkin } = useTheme();
    const skinOptions = [
      { value: 'claude', label: '暖砂' },
      { value: 'classic', label: '经典蓝' }
    ];
    const chooseSkin = (value) => {
      setSkin(value);
      nextTick(() => positionPopover());
    };
    const themeOptions = [
      { value: 'light', label: '浅色', icon: 'sun' },
      { value: 'dark', label: '深色', icon: 'moon' },
      { value: 'system', label: '跟随系统', icon: 'palette' }
    ];
    const themeModeLabel = computed(() => {
      if (themeMode.value === 'light') return '浅色';
      if (themeMode.value === 'dark') return '深色';
      return '跟随系统';
    });
    const chooseTheme = (mode) => {
      setTheme(mode);
      nextTick(() => positionPopover());
    };

    // 全局共享积分状态（与 Sidebar / UserCenter 引用同一份 ref）
    const { balance, todaySigned, isSigningIn, signIn, reload: reloadCredits } = useUserCreditsStore();

    const formatNumber = (n) => {
      if (n === null || n === undefined) return '0';
      return Number(n).toLocaleString('zh-CN');
    };

    const close = () => emit('close');

    const goToUpgrade = () => {
      close();
      router.push('/user-center?tab=subscription&openUpgrade=1');
    };

    const goToCredits = () => {
      close();
      router.push('/user-center?tab=credits');
    };

    const handleSignIn = async () => {
      if (todaySigned.value || isSigningIn.value) return;
      try {
        await signIn();
      } catch (error) {
        // store.signIn() 已按 errorCode 显示友好提示，这里只做 UI 兜底
        if (error?.errorCode === 'ALREADY_SIGNED_IN') {
          todaySigned.value = true;
        }
      }
    };

    // 弹窗可见时刷新积分余额
    watch(() => props.visible, (v) => {
      if (v) reloadCredits();
    });

    const {
      componentStatus,
      imAdmission,
      qrCode,
      napCatLogin,
      componentErrors,
      pending,
      refreshQrCode,
      refreshNapCatLoginStatus,
      restartComponent,
      startNapCat,
      getComponentStatus,
      loadImAdmission,
      startPolling,
      stopPolling,
    } = useComponentControl();

    let napCatPollTimer = null;
    let vncPollTimer = null;
    let vncPollBusy = false;
    const stopVncStatusPolling = () => {
      if (vncPollTimer) {
        clearInterval(vncPollTimer);
        vncPollTimer = null;
      }
    };
    const startVncStatusPolling = () => {
      stopVncStatusPolling();
      vncPollTimer = setInterval(async () => {
        if (!props.visible || activeSubmenu.value !== 'qq-login' || imAdmission.value.provider !== 'snowluma') {
          stopVncStatusPolling();
          return;
        }
        if (vncPollBusy) return;
        vncPollBusy = true;
        try {
          await loadImAdmission();
        } finally {
          vncPollBusy = false;
        }
      }, 3000);
    };
    const stopNapCatStatusPolling = () => {
      if (napCatPollTimer) {
        clearInterval(napCatPollTimer);
        napCatPollTimer = null;
      }
    };
    const startNapCatStatusPolling = () => {
      stopNapCatStatusPolling();
      napCatPollTimer = setInterval(async () => {
        const state = await refreshNapCatLoginStatus();
        if (state.loggedIn) stopNapCatStatusPolling();
      }, 5000);
    };

    const restartNapCat = async () => {
      const confirmed = await showConfirm({
        title: '重启 NapCat',
        message: '重启会结束当前 QQ 进程并断开登录，需要重新扫码。确定继续吗？',
        type: 'warning',
        confirmText: '重启',
      });
      if (!confirmed) return;
      await restartComponent('napcat');
      await refreshNapCatLoginStatus();
      if (!napCatLogin.value.loggedIn) {
        refreshQrCode();
        startNapCatStatusPolling();
      }
    };

    const startNapCatFromPanel = async () => {
      await startNapCat();
      await refreshNapCatLoginStatus();
      if (!napCatLogin.value.loggedIn) {
        refreshQrCode();
        startNapCatStatusPolling();
      }
    };

    const positionPopover = () => {
      const trigger = document.querySelector('.footer-user-info');
      if (!trigger || !popoverEl.value) return;
      const rect = trigger.getBoundingClientRect();
      const popHeight = popoverEl.value.offsetHeight;
      const popWidth = popoverEl.value.offsetWidth || 260;
      popoverEl.value.style.position = 'fixed';
      popoverEl.value.style.bottom = 'auto';
      popoverEl.value.style.left = Math.round(rect.left) + 'px';
      // 优先放上方，空间不足则放下方
      const spaceAbove = rect.top - 10;
      const spaceBelow = window.innerHeight - rect.bottom - 10;
      if (spaceAbove >= popHeight || spaceAbove >= spaceBelow) {
        popoverEl.value.style.top = Math.max(10, rect.top - popHeight - 8) + 'px';
      } else {
        popoverEl.value.style.top = Math.min(window.innerHeight - popHeight - 10, rect.bottom + 8) + 'px';
      }
      // 水平方向不超出屏幕
      const maxLeft = window.innerWidth - popWidth - 10;
      if (rect.left > maxLeft) {
        popoverEl.value.style.left = Math.max(10, maxLeft) + 'px';
      }
    };

    const toggleSubmenu = async (event, name) => {
      event.stopPropagation();
      if (name === 'qq-login' && activeSubmenu.value !== 'qq-login') {
        await getComponentStatus();
        await loadImAdmission();
        if (imAdmission.value.provider === 'official' || imAdmission.value.type === 'vnc' || imAdmission.value.type === 'none') {
          stopNapCatStatusPolling();
          if (imAdmission.value.provider === 'snowluma') startVncStatusPolling();
        } else if (componentStatus.value.napcat?.running) {
          const state = await refreshNapCatLoginStatus();
          if (!state.loggedIn) {
            refreshQrCode();
            startNapCatStatusPolling();
          }
        } else {
          stopNapCatStatusPolling();
        }
      } else if (name === 'qq-login') {
        stopNapCatStatusPolling();
        stopVncStatusPolling();
      }
      activeSubmenu.value = activeSubmenu.value === name ? '' : name;
      // 展开/收起后重新定位
      await nextTick();
      positionPopover();
    };

    const handleOverlayClick = () => {
      emit('close');
    };

    const handleAvatarError = (e) => {
      e.target.src = '/images/default-avatar.svg';
    };

    const handleKeydown = (e) => {
      if (e.key === 'Escape' && props.visible) {
        emit('close');
      }
    };

    onMounted(() => {
      document.addEventListener('keydown', handleKeydown);
      startPolling();
    });

    onBeforeUnmount(() => {
      document.removeEventListener('keydown', handleKeydown);
      stopNapCatStatusPolling();
      stopVncStatusPolling();
      stopPolling();
    });

    watch(() => props.visible, async (val) => {
      if (val) {
        await nextTick();
        positionPopover();
        getComponentStatus();
      } else {
        activeSubmenu.value = '';
        stopNapCatStatusPolling();
        stopVncStatusPolling();
      }
    });

    return {
      activeSubmenu,
      popoverEl,
      componentStatus,
      imAdmission,
      isImageUrl,
      qrCode,
      napCatLogin,
      componentErrors,
      pending,
      toggleSubmenu,
      restartNapCat,
      startNapCatFromPanel,
      handleOverlayClick,
      handleAvatarError,
      refreshQrCode,
      balance,
      todaySigned,
      isSigningIn,
      formatNumber,
      goToUpgrade,
      goToCredits,
      handleSignIn,
      theme,
      themeMode,
      skin,
      skinOptions,
      chooseSkin,
      setTheme,
      themeOptions,
      themeModeLabel,
      chooseTheme,
    };
  }
};
</script>

<style scoped>
.user-menu-overlay {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 9999;
  display: flex;
  align-items: flex-start;
  justify-content: flex-start;
  pointer-events: auto;
}

.user-menu-popover {
  position: fixed;
  width: 280px;
  max-height: calc(100vh - 20px);
  background: var(--card-bg, #fff);
  border-radius: 12px;
  box-shadow: 0 8px 32px var(--card-shadow, rgba(0,0,0,0.15));
  overflow-y: auto;
  overflow-x: hidden;
  animation: popIn 0.2s ease-out;
  border: 1px solid var(--border-color, #e0e0e0);
}

@keyframes popIn {
  from { opacity: 0; transform: translateY(10px); }
  to { opacity: 1; transform: translateY(0); }
}

.menu-list { padding: 8px 0; }

.menu-user-header {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 16px;
  border-bottom: 1px solid var(--border-color, #eee);
}
.menu-user-avatar {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  overflow: hidden;
  flex-shrink: 0;
}
.menu-user-avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.menu-user-details { flex: 1; min-width: 0; }
.menu-user-name {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary, #333);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.menu-user-role {
  font-size: 12px;
  color: var(--text-muted, #999);
  margin-top: 2px;
}

/* 积分行 */
.menu-credits-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 16px;
  border-bottom: 1px solid var(--border-color, #eee);
  background: var(--bg-tertiary, #f8f9fa);
}
.credits-balance {
  display: flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
  min-width: 0;
}
.credits-balance:hover .credits-num {
  color: var(--accent-color, #3498db);
}
.credits-gem {
  font-size: 14px;
  line-height: 1;
}
.credits-num {
  font-size: 15px;
  font-weight: 700;
  color: var(--text-primary, #333);
  transition: color 0.15s;
}
.credits-unit {
  font-size: 11px;
  color: var(--text-muted, #999);
}
.credits-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}
.credits-btn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 4px 10px;
  border: none;
  border-radius: 5px;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.15s;
  line-height: 1.4;
}
.credits-btn.upgrade {
  background: linear-gradient(135deg, #9b59b6, #8e44ad);
  color: #fff;
}
.credits-btn.upgrade:hover {
  transform: translateY(-1px);
  box-shadow: 0 2px 6px rgba(155, 89, 182, 0.35);
}
.credits-btn.sign-in {
  background: linear-gradient(135deg, #3498db, #2980b9);
  color: #fff;
}
.credits-btn.sign-in:hover:not(:disabled) {
  transform: translateY(-1px);
  box-shadow: 0 2px 6px rgba(52, 152, 219, 0.35);
}
.credits-btn.signed,
.credits-btn:disabled {
  background: #bdc3c7;
  color: #fff;
  cursor: not-allowed;
  opacity: 0.85;
}
.credits-btn .spin {
  animation: creditsSpin 1s linear infinite;
}
@keyframes creditsSpin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.menu-item {
  display: flex;
  align-items: center;
  padding: 12px 16px;
  cursor: pointer;
  transition: background 0.15s;
  color: var(--text-primary, #333);
  font-size: 14px;
  gap: 12px;
}
.menu-item:hover { background: var(--bg-tertiary, #f0f0f0); }
.menu-item .menu-label { flex: 1; }
.menu-item .menu-arrow {
  color: var(--text-muted, #999);
  font-size: 16px;
  transition: transform 0.2s;
}
.menu-item.has-submenu .menu-arrow.expanded {  transform: rotate(90deg);
}

/* 主题切换开关 */
.menu-switch {
  width: 34px; height: 18px; border-radius: 999px; flex-shrink: 0;
  background: var(--border-color, #d0d0d0);
  position: relative; transition: background 0.2s;
}
.menu-switch.on { background: var(--accent-color, #3498db); }
.menu-switch .knob {
  position: absolute; top: 2px; left: 2px;
  width: 14px; height: 14px; border-radius: 50%;
  background: var(--card-bg, #fff); box-shadow: 0 1px 3px rgba(0, 0, 0, 0.3);
  transition: transform 0.2s;
}
.menu-switch.on .knob { transform: translateX(16px); }
.menu-current-theme {
  font-size: 12px;
  color: var(--text-muted, #999);
  margin-right: 6px;
  flex-shrink: 0;
}
.appearance-submenu {
  padding: 10px 14px 12px;
  background: var(--bg-tertiary, #f8f9fa);
}
.skin-setting {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--border-color, #e0e0e0);
}
.skin-setting-label {
  font-size: 12px;
  color: var(--text-secondary, #666);
  flex-shrink: 0;
}
.skin-options {
  display: flex;
  gap: 2px;
  padding: 2px;
  border-radius: 8px;
  background: var(--bg-primary, #f5f5f5);
}
.skin-option {
  border: 0;
  background: transparent;
  color: var(--text-secondary, #666);
  font-size: 12px;
  line-height: 1;
  padding: 6px 10px;
  border-radius: 6px;
  cursor: pointer;
  transition: background 0.15s, color 0.15s;
}
.skin-option:hover { color: var(--text-primary, #333); }
.skin-option.active {
  background: var(--card-bg, #fff);
  color: var(--text-primary, #333);
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.06);
}
.skin-option:focus-visible {
  outline: 2px solid var(--accent-color, #3498db);
  outline-offset: 1px;
}
.theme-options {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}
.theme-option {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 5px;
  padding: 10px 4px;
  border: 1px solid var(--border-color, #e0e0e0);
  border-radius: 8px;
  background: var(--card-bg, #fff);
  color: var(--text-primary, #333);
  font-size: 12px;
  line-height: 1.2;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s, color 0.15s;
}
.theme-option:hover {
  border-color: var(--accent-color, #3498db);
}
.theme-option:focus-visible {
  outline: 2px solid var(--accent-color, #3498db);
  outline-offset: 2px;
}
.theme-option.active {
  border-color: var(--accent-color, #3498db);
  background: color-mix(in srgb, var(--accent-color, #3498db) 14%, var(--card-bg, #fff));
  color: var(--accent-color, #3498db);
  font-weight: 600;
}
.theme-hint {
  margin: 9px 2px 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-secondary, #666);
}

.submenu {
  background: var(--bg-tertiary, #f8f9fa);
  padding: 4px 0;
}
.submenu-item {
  display: flex;
  align-items: center;
  padding: 10px 16px 10px 48px;
  cursor: pointer;
  font-size: 13px;
  color: var(--text-secondary, #666);
  gap: 10px;
  transition: background 0.15s;
}
.submenu-item:hover { background: var(--bg-secondary, #fff); color: var(--text-primary, #333); }
.submenu-item.active { color: var(--accent-color, #3498db); font-weight: 500; }

.menu-divider {
  height: 1px;
  background: var(--border-color, #eee);
  margin: 4px 0;
}

.logout-item { color: var(--danger-color, #e74c3c); }
.logout-item:hover { background: rgba(231, 76, 60, 0.1); }

/* QQ Login Submenu */
.qq-login-submenu {
  background: var(--bg-tertiary, #f8f9fa);
  padding: 8px;
}
.qq-login-content {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.qq-qr-section {
  background: var(--card-bg, #fff);
  border-radius: 8px;
  padding: 12px;
  border: 1px solid var(--border-color, #e0e0e0);
}
.qq-qr-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.qq-qr-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-primary, #333);
}
.qq-qr-refresh {
  cursor: pointer;
  color: var(--text-muted, #999);
  padding: 4px;
  border-radius: 4px;
  transition: all 0.15s;
}
.qq-qr-refresh:hover {
  color: var(--accent-color, #3498db);
  background: var(--bg-tertiary, #f0f0f0);
}
.qq-qr-wrapper {
  display: flex;
  justify-content: center;
  align-items: center;
  min-height: 180px;
  background: var(--card-bg, #fff);
  border-radius: 6px;
  padding: 12px;
}
.qq-qr-image {
  width: 160px;
  height: 160px;
  object-fit: contain;
  image-rendering: pixelated;
}
.qq-qr-loading {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  color: var(--text-muted, #999);
  font-size: 12px;
}
.qq-qr-loading .spin {
  animation: spin 1s linear infinite;
}
@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}
.qq-qr-tip {
  text-align: center;
  font-size: 11px;
  color: var(--text-muted, #888);
  margin-top: 8px;
}
.qq-vnc-state {
  text-align: center;
  font-size: 12px;
  color: var(--text-muted, #888);
  margin: 0;
}
.qq-vnc-state.is-online {
  color: var(--success-color, #1e7e4a);
  font-weight: 600;
}
.qq-qr-secondary {
  text-align: center;
  margin-top: 8px;
}
.qq-mini-link {
  font-size: 11px;
  color: var(--accent-color, #3498db);
  cursor: pointer;
}
.qq-mini-link:hover { text-decoration: underline; }
.qq-mini-btn {
  margin-top: 10px;
  padding: 6px 14px;
  border: 1px solid var(--accent-color, #3498db);
  background: transparent;
  color: var(--accent-color, #3498db);
  border-radius: 6px;
  font-size: 12px;
  cursor: pointer;
}
.qq-mini-btn:disabled { opacity: 0.6; cursor: not-allowed; }
.qq-mini-btn.warn { border-color: #e67e22; color: #e67e22; }
.qq-login-ok {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 8px;
  padding: 18px 14px;
  background: var(--card-bg, #fff);
  border: 1px solid var(--border-color, #e0e0e0);
  border-radius: 8px;
}
.qq-login-ok-icon { color: #27ae60; }
.qq-login-ok-title { font-size: 14px; font-weight: 600; color: var(--text-primary, #333); }
.qq-login-ok-qq { font-size: 12px; color: var(--accent-color, #3498db); font-family: ui-monospace, monospace; }
.qq-login-ok-hint { font-size: 11px; line-height: 1.6; color: var(--text-muted, #888); }
.qq-login-error { margin: 6px 2px 0; font-size: 11px; color: #e74c3c; word-break: break-all; }
.qq-qr-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  padding: 16px;
  color: var(--text-muted, #888);
  font-size: 12px;
}
.qq-qr-empty svg {
  color: var(--warning-color, #f39c12);
}
.qq-qr-hint {
  font-size: 11px;
  color: var(--text-muted, #aaa);
}
</style>
