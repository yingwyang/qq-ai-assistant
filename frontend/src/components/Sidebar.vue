<template>
  <div class="sidebar" :class="{ collapsed: isCollapsed }">
    <div class="sidebar-header">
      <button class="toggle-btn" @click="toggleSidebar">
        <Icon v-if="isCollapsed" name="menu" :size="16" />
        <Icon v-else name="close" :size="16" />
      </button>
      <h3 v-if="!isCollapsed" class="sidebar-title">铃音QQ对话</h3>
    </div>
    
    
    
    <nav v-if="isLoggedIn" class="sidebar-nav">
      <div class="nav-section">
        <ul class="nav-list">
          <li class="nav-item" :class="{ active: activeTab === 'recent' }" @click="toggleRecentGroups">
            <span class="nav-icon"><Icon name="chat" :size="16" /></span>
            <span v-if="!isCollapsed" class="nav-text">对话</span>
            <span v-if="!isCollapsed" class="expand-icon"><Icon :name="isRecentExpanded ? 'expand' : 'collapse'" :size="12" /></span>
          </li>
          
          <!-- 最近对话列表 - 按QQ绑定分组显示；官方群单独一组 -->
          <template v-if="isLoggedIn && isRecentExpanded">
            <template v-for="binding in qqBindings" :key="binding.id">
              <!-- 该QQ下有群才显示分组 -->
              <template v-if="getGroupsByQq(binding.qqNumber).length > 0">
                <li class="nav-item qq-binding-header" @click="toggleQqBindingGroups(binding.qqNumber)">
                  <div class="qq-binding-avatar">
                    <img 
                      :src="binding.avatar || 'https://q.qlogo.cn/headimg_dl?dst_uin=' + binding.qqNumber + '&spec=100'" 
                      :alt="binding.nickname"
                      @error="handleAvatarError"
                    />
                  </div>
                  <div v-if="!isCollapsed" class="qq-binding-info">
                    <div class="qq-binding-name">{{ binding.nickname || binding.qqNumber }}</div>
                    <div class="qq-binding-number">{{ binding.qqNumber }}</div>
                    <span v-if="binding.isDefault" class="default-badge">默认</span>
                  </div>
                  <span v-if="!isCollapsed" class="expand-icon">
                    <Icon :name="isQqBindingExpanded(binding.qqNumber) ? 'expand' : 'collapse'" :size="12" />
                  </span>
                </li>
                <li
                  v-show="isQqBindingExpanded(binding.qqNumber)"
                  v-for="group in getGroupsByQq(binding.qqNumber)"
                  :key="`${group.groupId}_${group.ownerQq}`"
                  class="nav-item group-item"
                  :class="{ active: isGroupActive(group), pinned: group.pinned }"
                  @click="selectGroup(group)"
                  @contextmenu.prevent="showContextMenu($event, group)"
                >
                  <div class="group-avatar">
                    <img 
                      :src="getGroupAvatar(group)" 
                      :alt="group.groupName"
                      @error="handleAvatarError"
                    />
                    <span
                      v-if="!isCollapsed && group.groupType && group.groupType !== 'OTHER'"
                      :class="['gt-badge', `gt-badge-${group.groupType}`]"
                      :title="GT_MAP[group.groupType]?.label || group.groupType"
                    ><Icon :name="GT_MAP[group.groupType]?.iconName || 'tag'" :size="12" /></span>
                  </div>
                  <div v-if="!isCollapsed" class="group-info">
                    <div class="group-name">
                      {{ group.groupName || '群聊 ' + group.groupId }}
                      <span
                        v-if="group.groupType && group.groupType !== 'OTHER' && GT_MAP[group.groupType]"
                        :class="['gt-mini', `gt-mini-${group.groupType}`]"
                        :title="GT_MAP[group.groupType].desc"
                      >{{ GT_MAP[group.groupType].label }}</span>
                    </div>
                    <div class="group-id">{{ group.groupId }}</div>
                  </div>
                  <button
                    v-if="!isCollapsed"
                    type="button"
                    class="pin-btn"
                    :class="{ pinned: group.pinned }"
                    :title="group.pinned ? '取消置顶' : '置顶群聊'"
                    :aria-label="group.pinned ? '取消置顶' : '置顶群聊'"
                    @click.stop="togglePin(group)"
                  >
                    <Icon name="pin" :size="12" />
                  </button>
                  <span v-if="!isCollapsed && group.unreadCount && group.unreadCount > 0" class="unread-badge">
                    {{ group.unreadCount > 99 ? '99+' : group.unreadCount }}
                  </span>
                </li>
              </template>
            </template>

            <!-- 官方机器人绑定群：ownerQq 是 AppID，不属于任何 QQ 绑定 -->
            <template v-if="officialGroups.length > 0">
              <li class="nav-item qq-binding-header" @click="officialGroupExpanded = !officialGroupExpanded">
                <div class="qq-binding-avatar official-binding-avatar"><Icon name="robot" :size="18" /></div>
                <div v-if="!isCollapsed" class="qq-binding-info">
                  <div class="qq-binding-name">官方机器人</div>
                  <div class="qq-binding-number">{{ officialGroups.length }} 个官方群</div>
                </div>
                <span v-if="!isCollapsed" class="expand-icon">
                  <Icon :name="officialGroupExpanded ? 'expand' : 'collapse'" :size="12" />
                </span>
              </li>
              <li
                v-show="officialGroupExpanded"
                v-for="group in officialGroups"
                :key="'official_' + group.groupId"
                class="nav-item group-item"
                :class="{ active: isGroupActive(group), pinned: group.pinned }"
                @click="selectGroup(group)"
                @contextmenu.prevent="showContextMenu($event, group)"
              >
                <div class="group-avatar">
                  <img :src="getGroupAvatar(group)" :alt="group.groupName" @error="handleAvatarError" />
                </div>
                <div v-if="!isCollapsed" class="group-info">
                  <div class="group-name">{{ group.groupName || '官方群 ' + group.groupId }}</div>
                  <div class="group-id">{{ group.groupId }}</div>
                </div>
                <button
                  v-if="!isCollapsed"
                  type="button"
                  class="pin-btn"
                  :class="{ pinned: group.pinned }"
                  :title="group.pinned ? '取消置顶' : '置顶群聊'"
                  :aria-label="group.pinned ? '取消置顶' : '置顶群聊'"
                  @click.stop="togglePin(group)"
                >
                  <Icon name="pin" :size="12" />
                </button>
              </li>
            </template>
          </template>
        </ul>
      </div>
      
    </nav>
    
    <button
      v-if="isLoggedIn && !isCollapsed"
      type="button"
      class="guide-entry"
      title="不会用？看这里"
      @click="$emit('open-guide')"
    >
      <Icon name="book" :size="15" /><span>新手指南</span>
    </button>

    <div class="sidebar-footer">
      <div v-if="isLoggedIn && userInfo" class="user-info footer-user-info" @click="showMenu = true">
        <div class="user-avatar">
          <img :src="userAvatarUrl" alt="avatar" @error="handleAvatarError" />
        </div>
        <div v-if="!isCollapsed" class="user-name-footer">{{ userInfo.nickname || userInfo.username }}</div>
        <div v-if="!isCollapsed" class="profile-arrow">›</div>
      </div>

      <!-- 积分徽章：点击跳转用量管理 -->
      <div
        v-if="isLoggedIn && userInfo && !isCollapsed"
        class="credits-badge"
        @click="goToCreditsCenter"
        title="查看用量管理"
      >
        <span class="credits-badge-gem"><Icon name="diamond" :size="14" /></span>
        <span class="credits-badge-num">{{ formatCreditsNumber(balance) }}</span>
        <span class="credits-badge-label">积分</span>
      </div>

      <button v-if="!isLoggedIn" class="nav-item login-btn" @click="openLoginModal">
        <span class="nav-icon"><Icon name="lock" :size="16" /></span>
        <span v-if="!isCollapsed" class="nav-text">登录</span>
      </button>
    </div>

    <UserMenuPopover
      :visible="showMenu"
      :user-info="userInfo"
      :user-avatar-url="userAvatarUrl"
      @close="showMenu = false"
      @open-user-center="handleOpenUserCenter"
      @open-admin="handleOpenAdmin"
      @open-docs="handleOpenDocs"
      @open-guide="$emit('open-guide')"
      @logout="handleLogout"
    />

    <!-- 群类型设置弹窗 -->
    <GroupTypeSelector
      v-model:visible="groupTypeSelectorVisible"
      :group-id="groupTypeTarget?.groupId ?? null"
      :owner-qq="groupTypeTarget?.ownerQq ?? null"
      :group-name="groupTypeTarget?.groupName ?? null"
      :initial-group-type="computedTargetGroupType"
      @save="handleGroupTypeSaved"
      @close="closeGroupTypeSelector"
    />

    <!-- 右键删除菜单 -->
    <div
      v-if="contextMenuVisible"
      class="context-menu"
      :style="{ top: contextMenuPosition.top + 'px', left: contextMenuPosition.left + 'px' }"
      @click.stop
    >
      <div class="context-menu-header">{{ contextMenuGroup?.groupName ? (contextMenuGroup.groupName.length > 14 ? contextMenuGroup.groupName.slice(0,14)+'…' : contextMenuGroup.groupName) : '群聊操作' }}</div>
      <div class="context-menu-item" @click="togglePinFromMenu">
        <span class="context-menu-icon"><Icon name="pin" :size="14" /></span>
        {{ contextMenuGroup?.pinned ? '取消置顶' : '置顶群聊' }}
      </div>
      <div class="context-menu-item" @click="openGroupTypeSelector">
        <span class="context-menu-icon"><Icon name="tag" :size="14" /></span>
        设置群类型（AI 融入）
      </div>
      <div class="context-menu-divider"></div>
      <div class="context-menu-header">一键删除群消息</div>
      <div class="context-menu-item" @click="deleteMessagesByType('IMAGE')">
        <span class="context-menu-icon"><Icon name="image" :size="14" /></span>
        删除图片消息
      </div>
      <div class="context-menu-item" @click="deleteMessagesByType('VIDEO')">
        <span class="context-menu-icon"><Icon name="video" :size="14" /></span>
        删除视频消息
      </div>
      <div class="context-menu-item" @click="deleteMessagesByType('AUDIO')">
        <span class="context-menu-icon"><Icon name="audio" :size="14" /></span>
        删除音频/语音消息
      </div>
      <div class="context-menu-item" @click="deleteMessagesByType('TEXT')">
        <span class="context-menu-icon"><Icon name="text" :size="14" /></span>
        删除文本消息
      </div>
      <div class="context-menu-item" @click="deleteMessagesByType('FORWARD')">
        <span class="context-menu-icon"><Icon name="forward" :size="14" /></span>
        删除聊天记录
      </div>
      <div class="context-menu-divider"></div>
      <div class="context-menu-item danger" @click="deleteMessagesByType('ALL')">
        <span class="context-menu-icon"><Icon name="delete" :size="14" /></span>
        删除所有消息
      </div>
      <div class="context-menu-divider"></div>
      <div class="context-menu-item danger" @click="deleteGroupConversation">
        <span class="context-menu-icon"><Icon name="delete" :size="14" /></span>
        删除群聊
      </div>
    </div>
  </div>
</template>

<script>
import { ref, onMounted, onUnmounted, watch, computed } from 'vue';
import { useMessageWebSocket } from '../composables/useMessageWebSocket';
import { useRouter } from 'vue-router';
import { messageApi, userApi } from '../services/api';
import Icon from './Icon.vue';
import { showToast } from './Toast.vue';
import { showConfirm } from './ConfirmDialog.vue';
import { useUserCreditsStore } from '../composables/useUserCreditsStore';
import UserMenuPopover from './UserMenuPopover.vue';
import GroupTypeSelector from './GroupTypeSelector.vue';
import logger from '../utils/logger';

// 群类型元数据（与后端/其他组件保持一致）
const GT_MAP = {
  GAME:   { label: '游戏群', iconName: 'gamepad', color: '#6366f1' },
  STUDY:  { label: '学习群', iconName: 'book', color: '#10b981' },
  WORK:   { label: '工作群', iconName: 'briefcase', color: '#f59e0b' },
  HOBBY:  { label: '兴趣群', iconName: 'palette', color: '#ec4899' },
  LIFE:   { label: '生活群', iconName: 'home', color: '#14b8a6' },
  SOCIAL: { label: '社交群', iconName: 'chat', color: '#3b82f6' },
  OTHER:  { label: '其他群', iconName: 'tag', color: '#6b7280' }
};

export default {
    name: 'Sidebar',
    components: { Icon, UserMenuPopover, GroupTypeSelector },
  props: {
    isLoggedIn: {
      type: Boolean,
      default: false
    },
    userInfo: {
      type: Object,
      default: null
    },
    isCollapsed: {
      type: Boolean,
      default: false
    }
  },
  emits: ['tab-change', 'logout', 'open-login-modal', 'open-system-modal', 'open-user-profile', 'select-group', 'toggle-sidebar', 'show-context-menu', 'navigate-admin', 'navigate-docs', 'open-guide', 'group-type-change'],
  setup(props, { emit }) {
    const router = useRouter();

    // 全局共享积分余额（与 UserMenuPopover / UserCenter 同步）
    const { balance, reload: reloadCredits } = useUserCreditsStore();

    const formatCreditsNumber = (n) => {
      if (n === null || n === undefined) return '0';
      return Number(n).toLocaleString('zh-CN');
    };

    const goToCreditsCenter = () => {
      router.push('/user-center?tab=credits');
    };

    const showMenu = ref(false);
    const activeTab = ref('recent');
    const recentGroups = ref([]);
    const STORAGE_KEY_RECENT = 'sidebar_recent_expanded';
    const STORAGE_KEY_QQ = 'sidebar_qq_expanded';

    const isRecentExpanded = ref(true);
    const qqBindings = ref([]);
    const expandedQqBindings = ref(new Set());
    const selectedGroup = ref(null); // { groupId, ownerQq }
    let refreshInterval = null;

    // 从 localStorage 读取展开状态
    const loadExpandedState = () => {
      try {
        const recent = localStorage.getItem(STORAGE_KEY_RECENT);
        if (recent !== null) isRecentExpanded.value = recent === 'true';

        const qq = localStorage.getItem(STORAGE_KEY_QQ);
        if (qq) expandedQqBindings.value = new Set(JSON.parse(qq));
      } catch (e) {
        logger.error('读取侧边栏展开状态失败:', e);
      }
    };

    const saveRecentExpanded = () => {
      try {
        localStorage.setItem(STORAGE_KEY_RECENT, String(isRecentExpanded.value));
      } catch (e) {
        logger.error('保存最近对话展开状态失败:', e);
      }
    };

    const saveQqExpanded = () => {
      try {
        localStorage.setItem(STORAGE_KEY_QQ, JSON.stringify([...expandedQqBindings.value]));
      } catch (e) {
        logger.error('保存QQ分组展开状态失败:', e);
      }
    };

    // 右键菜单状态
    const groupingPin = ref(false);
    const contextMenuVisible = ref(false);
    const contextMenuPosition = ref({ top: 0, left: 0 });
    const contextMenuGroup = ref(null); // { groupId, ownerQq, groupName, groupType }

    // 群类型选择器状态
    const groupTypeSelectorVisible = ref(false);
    const groupTypeTarget = ref(null); // { groupId, ownerQq, groupName }
    // 取目标群的当前类型（优先从 recentGroups 中取，保证是最新的）
    const computedTargetGroupType = computed(() => {
      const t = groupTypeTarget.value;
      if (!t) return null;
      const g = recentGroups.value.find(
        r => r.groupId === t.groupId && r.ownerQq === t.ownerQq
      );
      return (g && g.groupType) ? g.groupType : null;
    });

    const openGroupTypeSelector = () => {
      const g = contextMenuGroup.value;
      hideContextMenu();
      if (!g) return;
      groupTypeTarget.value = {
        groupId: g.groupId,
        ownerQq: g.ownerQq,
        groupName: g.groupName || null
      };
      groupTypeSelectorVisible.value = true;
    };

    const closeGroupTypeSelector = () => {
      groupTypeSelectorVisible.value = false;
      groupTypeTarget.value = null;
    };

    // 保存群类型后：更新 recentGroups 中的对应群，并且如果当前选中的是这个群，通知父组件（父组件通知 ChatInterface 更新展示）
    const handleGroupTypeSaved = ({ groupType, groupId, ownerQq }) => {
      const g = recentGroups.value.find(r => r.groupId === groupId && r.ownerQq === ownerQq);
      if (g) g.groupType = groupType;
      // 如果当前选中群就是这个群，emit 通知父组件
      if (selectedGroup.value && selectedGroup.value.groupId === groupId && selectedGroup.value.ownerQq === ownerQq) {
        emit('group-type-change', { groupId, ownerQq, groupType, groupName: g?.groupName });
      }
      closeGroupTypeSelector();
    };

    // 暴露给父组件的方法
    const refreshGroups = () => {
      loadRecentGroups();
      loadQqBindings();
    };

    // 全局订阅：任意群有新消息时刷新侧边栏，及时更新未读红点
    const globalWs = useMessageWebSocket(() => {
      if (props.isLoggedIn) refreshGroups();
    });
    
    // 使用 computed 确保响应式
    const isLoggedInComputed = computed(() => props.isLoggedIn);
    
    // 合并外部传入的 isCollapsed 和本地状态
    // 折叠状态完全由 HomeView 控制（响应式断点 + 手动折叠），组件内不再持有本地副本
    const isCollapsed = computed(() => !!props.isCollapsed);

    const toggleSidebar = () => {
      // 折叠状态统一由外层 HomeView 持有，避免组件重建后内外宽度不一致
      emit('toggle-sidebar', !isCollapsed.value);
    };

    const toggleRecentGroups = () => {
      isRecentExpanded.value = !isRecentExpanded.value;
      saveRecentExpanded();
      // 同时触发 tab 切换
      activeTab.value = 'recent';
      emit('tab-change', 'recent');
      // 刷新群聊列表
      loadRecentGroups();
    };

    const selectTab = (tab) => {
      activeTab.value = tab;
      emit('tab-change', tab);
    };

    const logout = async () => {
      const confirmed = await showConfirm({
        title: '确认退出',
        message: '确定要退出登录吗？',
        confirmText: '确认',
        cancelText: '取消'
      });
      if (confirmed) {
        emit('logout');
      }
    };

    const openLoginModal = () => {
      emit('open-login-modal');
    };

    const openSystemModal = () => {
      emit('open-system-modal');
    };

    const openUserProfile = () => {
      emit('open-user-profile');
    };

    const openAdminDashboard = () => {
      const targetPath = props.userInfo?.role === 'ADMIN' ? '/admin' : '/user-center';
      if (router.currentRoute.value.path === targetPath) {
        window.dispatchEvent(new CustomEvent('app:refresh'));
      } else {
        router.push(targetPath);
      }
    };

    const openHelpPage = () => {
      window.open('https://www.touchgal.ink/doc/notice/feedback', '_blank');
    };

    const handleOpenUserCenter = () => {
      showMenu.value = false;
      const targetPath = '/user-center';
      if (router.currentRoute.value.path === targetPath) {
        window.dispatchEvent(new CustomEvent('app:refresh'));
      } else {
        router.push(targetPath);
      }
    };

    const handleOpenAdmin = () => {
      showMenu.value = false;
      openAdminDashboard();
    };

    const handleOpenDocs = () => {
      showMenu.value = false;
      emit('navigate-docs');
    };

    const handleGoHome = () => {
      showMenu.value = false;
      if (router.currentRoute.value.path === '/') {
        window.dispatchEvent(new CustomEvent('app:refresh'));
      } else {
        router.push('/');
      }
    };

    const handleLogout = () => {
      showMenu.value = false;
      logout();
    };

    const selectGroup = async (group) => {
      selectedGroup.value = {
        groupId: group.groupId,
        ownerQq: group.ownerQq
      };

      // 已读不在这里触发：由 ChatInterface 在滚动到聊天框底部时发 app:group-read 事件
      emit('select-group', { groupId: group.groupId, ownerQq: group.ownerQq, groupName: group.groupName, official: !!group.official });
    };

    /** 置顶状态切换：列表项与右键菜单共用 */
    const togglePin = async (group) => {
      if (!group || groupingPin.value) return;
      // 右键菜单传的是快照对象，必须回到 recentGroups 里改真正的那一条
      const target = recentGroups.value.find(r =>
        String(r.groupId) === String(group.groupId) &&
        String(r.ownerQq || '') === String(group.ownerQq || '')
      ) || group;
      const next = !target.pinned;
      groupingPin.value = true;
      try {
        const res = await messageApi.pinGroup(target.groupId, {
          ownerQq: target.ownerQq || '',
          pinned: next
        });
        target.pinned = res?.pinned ?? next;
        target.pinnedAt = res?.pinnedAt ?? (next ? new Date().toISOString() : null);
        // 替换数组引用触发重排（sortGroups 在渲染时求值）
        recentGroups.value = [...recentGroups.value];
        showToast(next ? '已置顶' : '已取消置顶', 'success');
      } catch (error) {
        logger.error('置顶操作失败:', error);
        showToast('置顶操作失败，请稍后重试', 'error');
      } finally {
        groupingPin.value = false;
      }
    };

    const togglePinFromMenu = () => {
      const group = contextMenuGroup.value;
      hideContextMenu();
      if (group) togglePin(group);
    };

    const showContextMenu = (event, group) => {
      contextMenuGroup.value = {
        groupId: group.groupId,
        ownerQq: group.ownerQq,
        groupName: group.groupName || null,
        groupType: group.groupType || null,
        pinned: !!group.pinned
      };
      contextMenuPosition.value = {
        top: event.clientY,
        left: event.clientX
      };
      contextMenuVisible.value = true;
    };

    const hideContextMenu = () => {
      contextMenuVisible.value = false;
      contextMenuGroup.value = null;
    };

    const deleteMessagesByType = async (type) => {
      const group = contextMenuGroup.value;
      hideContextMenu();
      if (!group) return;

      const typeMap = {
        IMAGE: { types: ['IMAGE'], label: '图片消息', hasMedia: true },
        VIDEO: { types: ['VIDEO'], label: '视频消息', hasMedia: true },
        AUDIO: { types: ['AUDIO', 'VOICE'], label: '音频/语音消息', hasMedia: true },
        TEXT: { types: ['TEXT'], label: '文本消息', hasMedia: false },
        FORWARD: { types: ['FORWARD'], label: '聊天记录', hasMedia: false },
        ALL: { types: ['TEXT', 'IMAGE', 'VIDEO', 'AUDIO', 'VOICE', 'FILE', 'FORWARD', 'AT', 'REPLY'], label: '所有消息', hasMedia: true }
      };
      const config = typeMap[type];
      if (!config) return;

      const confirmed = await showConfirm({
        title: `确认删除${config.label}`,
        message: `确定要删除该群聊的${config.label}吗？此操作不可恢复。`,
        confirmText: '删除',
        cancelText: '取消'
      });
      if (!confirmed) return;

      try {
        const result = await messageApi.deleteMessagesByTypes(group.groupId, config.types, config.hasMedia);
        if (result && typeof result.deletedCount === 'number') {
          showToast(`已删除 ${result.deletedCount} 条${config.label}`, 'success');
          // 立即刷新群聊列表（最后消息时间、未读数等）
          loadRecentGroups();
          // 通知父组件重新加载当前群聊消息
          emit('select-group', { groupId: group.groupId, ownerQq: group.ownerQq, groupName: group.groupName, official: !!group.official });
        } else {
          showToast(result?.message || '删除失败', 'error');
        }
      } catch (error) {
        logger.error('删除消息失败:', error);
        showToast('删除失败: ' + error.message, 'error');
      }
    };

    const deleteGroupConversation = async () => {
      const group = contextMenuGroup.value;
      hideContextMenu();
      if (!group) return;

      const displayName = group.groupName || ('群聊 ' + group.groupId);
      const confirmed = await showConfirm({
        title: '确认删除群聊',
        message: `确定要彻底删除群聊「${displayName}」吗？\n将删除该QQ下此群的所有消息、图片、视频、音频及群记录，操作不可恢复！`,
        confirmText: '彻底删除',
        cancelText: '取消'
      });
      if (!confirmed) return;

      try {
        const result = await messageApi.deleteGroupConversation(group.groupId, group.ownerQq);
        showToast(result?.message || '群聊已删除', 'success');
        // 刷新群聊列表（被删除的群会从列表中消失）
        loadRecentGroups();
        // 通知父组件清空当前聊天视图
        emit('select-group', null);
      } catch (error) {
        logger.error('删除群聊失败:', error);
        showToast('删除群聊失败: ' + error.message, 'error');
      }
    };

    /** 最近消息时间转可比较数值（后端给的是 LocalDateTime 字符串） */
    const groupTimeValue = (group) => {
      const raw = group?.lastMessageTime;
      if (!raw) return 0;
      const ts = Date.parse(String(raw));
      return Number.isFinite(ts) ? ts : 0;
    };

    /** 置顶优先（最近置顶在前），其余按最后消息时间倒序 */
    const sortGroups = (list) => [...list].sort((a, b) => {
      const pa = a?.pinned ? 1 : 0;
      const pb = b?.pinned ? 1 : 0;
      if (pa !== pb) return pb - pa;
      if (pa && pb) {
        const byPin = String(b.pinnedAt || '').localeCompare(String(a.pinnedAt || ''));
        if (byPin !== 0) return byPin;
      }
      return groupTimeValue(b) - groupTimeValue(a);
    });

    const getGroupsByQq = (qqNumber) => {
      return sortGroups(recentGroups.value.filter(g => String(g.ownerQq) === String(qqNumber)));
    };

    const officialGroupExpanded = ref(true);
    const officialGroups = computed(() =>
      sortGroups(recentGroups.value.filter(g => g.official === true))
    );

    const isQqBindingExpanded = (qqNumber) => {
      return expandedQqBindings.value.has(String(qqNumber));
    };

    const toggleQqBindingGroups = (qqNumber) => {
      const qq = String(qqNumber);
      if (expandedQqBindings.value.has(qq)) {
        expandedQqBindings.value.delete(qq);
      } else {
        expandedQqBindings.value.add(qq);
      }
      saveQqExpanded();
    };

    const loadQqBindings = async () => {
      if (!props.isLoggedIn) {
        qqBindings.value = [];
        return;
      }
      try {
        const bindings = await userApi.getQqBindings();
        // 只清理已不存在的QQ号，保留用户手动的展开/折叠状态，不再自动展开所有新QQ号
        const validQqs = new Set(bindings.map(b => String(b.qqNumber)));
        [...expandedQqBindings.value].forEach(qq => {
          if (!validQqs.has(qq)) {
            expandedQqBindings.value.delete(qq);
          }
        });
        qqBindings.value = bindings;
        saveQqExpanded();
      } catch (error) {
        logger.error('加载QQ绑定失败:', error);
        qqBindings.value = [];
      }
    };

    const handleAvatarError = (e) => {
      // 头像加载失败时使用本地默认头像
      e.target.src = '/default-avatar.svg';
    };

    // 用户头像完整 URL（优先本地文件，失败时走 handleAvatarError 兜底）
    const userAvatarUrl = computed(() => {
      if (!props.userInfo || !props.userInfo.avatar) return '/default-avatar.svg';
      const avatar = props.userInfo.avatar;
      if (avatar.startsWith('http')) return avatar;
      // 兼容相对路径是否带前导斜杠
      const normalized = avatar.startsWith('/') ? avatar : '/' + avatar;
      return `http://localhost:8081${normalized}`;
    });

    const getGroupAvatar = (group) => {
      // 优先使用后端返回的 avatar 字段（本地存储路径）
      if (group && group.avatar) {
        // 如果 avatar 已经是完整 URL，直接返回
        if (group.avatar.startsWith('http')) {
          return group.avatar;
        }
        // 如果 avatar 是相对路径，添加 API 基础 URL
        if (group.avatar.startsWith('/images/') || group.avatar.startsWith('/uploads/avatars/')) {
          return `http://localhost:8081${group.avatar}`;
        }
        return group.avatar;
      }
      // 如果没有 avatar，使用 QQ 群头像 API（正确的群头像地址）
      if (group && group.groupId) {
        return `https://p.qlogo.cn/gh/${group.groupId}/${group.groupId}/100`;
      }
      return 'https://p.qlogo.cn/gh/0/0/100';
    };

    const loadRecentGroups = async () => {
      // 仅在登录状态下加载群聊列表
      if (!props.isLoggedIn) {
        recentGroups.value = [];
        return;
      }

      try {
        // 从 API 获取最近对话的群聊（后端从 JWT 自动获取用户ID，按 group_read_state 计算未读）
        const res = await messageApi.getRecentGroups();
        recentGroups.value = Array.isArray(res) ? res : [];
      } catch (error) {
        logger.error('加载最近对话失败:', error);
        // 清空数据，确保只显示真实数据
        recentGroups.value = [];
      }
    };

    const syncExpandedState = (e) => {
      if (e.key === STORAGE_KEY_RECENT) {
        isRecentExpanded.value = e.newValue === 'true';
      } else if (e.key === STORAGE_KEY_QQ) {
        try {
          expandedQqBindings.value = e.newValue ? new Set(JSON.parse(e.newValue)) : new Set();
        } catch (err) {
          logger.error('同步QQ展开状态失败:', err);
        }
      }
    };

    // 聊天框滚到底后由 ChatInterface 派发，清掉该群红点（点击群聊不再直接清）
    const handleGroupReadEvent = (e) => {
      const gid = String(e?.detail?.groupId || '');
      const owner = e?.detail?.ownerQq ? String(e.detail.ownerQq) : '';
      if (!gid) return;
      recentGroups.value.forEach((g) => {
        if (String(g.groupId) !== gid) return;
        // 同名群可能同时绑定了多个 QQ：带 ownerQq 时只清对应账号的红点
        if (owner && g.ownerQq && String(g.ownerQq) !== owner) return;
        g.unreadCount = 0;
      });
    };

    onMounted(() => {
      window.addEventListener('app:group-read', handleGroupReadEvent);
      loadExpandedState();
      loadRecentGroups();
      loadQqBindings();
      if (props.isLoggedIn) {
        globalWs.connect();
        globalWs.subscribeAll();
      }

      // 每5秒自动刷新群聊列表，确保收到新消息的群能及时移至顶层
      refreshInterval = setInterval(() => {
        if (props.isLoggedIn) {
          loadRecentGroups();
          loadQqBindings();
        }
      }, 5000);

      // 监听 localStorage 变化，实现同一浏览器多个标签页同步
      window.addEventListener('storage', syncExpandedState);

      // 点击页面其他区域关闭右键菜单
      document.addEventListener('click', hideContextMenu);
      document.addEventListener('scroll', hideContextMenu, true);
    });

    // 组件卸载时清除定时器
    onUnmounted(() => {
      globalWs.disconnect();
      if (refreshInterval) {
        clearInterval(refreshInterval);
      }
      window.removeEventListener('storage', syncExpandedState);
      window.removeEventListener('app:group-read', handleGroupReadEvent);
      document.removeEventListener('click', hideContextMenu);
      document.removeEventListener('scroll', hideContextMenu, true);
    });

    // 监听登录状态变化，当登录状态改变时重新加载群聊列表和QQ绑定
    watch(() => props.isLoggedIn, (newValue) => {
      logger.debug('登录状态变化:', newValue);
      if (newValue) {
        loadRecentGroups();
        loadQqBindings();
        reloadCredits();
        globalWs.connect();
        globalWs.subscribeAll();
      } else {
        recentGroups.value = [];
        qqBindings.value = [];
        globalWs.disconnect();
      }
    });

    const isGroupActive = (group) => {
      if (!selectedGroup.value) return false;
      return (
        selectedGroup.value.groupId === group.groupId &&
        selectedGroup.value.ownerQq === group.ownerQq
      );
    };

    return {
      isCollapsed,
      activeTab,
      recentGroups,
      isRecentExpanded,
      qqBindings,
      officialGroups,
      officialGroupExpanded,
      selectedGroup,
      isLoggedIn: isLoggedInComputed,
      toggleSidebar,
      toggleRecentGroups,
      selectTab,
      logout,
      openLoginModal,
      openSystemModal,
      openUserProfile,
      openAdminDashboard,
      openHelpPage,
      showMenu,
      handleOpenUserCenter,
      handleOpenAdmin,
      handleOpenDocs,
      handleGoHome,
      handleLogout,
      selectGroup,
      getGroupsByQq,
      togglePin,
      togglePinFromMenu,
      isQqBindingExpanded,
      toggleQqBindingGroups,
      isGroupActive,
      handleAvatarError,
      getGroupAvatar,
      refreshGroups,
      userAvatarUrl,
      contextMenuVisible,
      contextMenuPosition,
      contextMenuGroup,
      showContextMenu,
      hideContextMenu,
      deleteMessagesByType,
      deleteGroupConversation,
      balance,
      formatCreditsNumber,
      goToCreditsCenter,
      // 群类型设置相关
      GT_MAP,
      groupTypeSelectorVisible,
      groupTypeTarget,
      computedTargetGroupType,
      openGroupTypeSelector,
      closeGroupTypeSelector,
      handleGroupTypeSaved
    };
  }
};
</script>

<style scoped>
.sidebar {
  /* 宽度由外层 .sidebar-shell 控制（可拖拽），这里只负责占满 */
  width: 100%;
  height: 100vh;
  background-color: #2c3e50;
  color: #ecf0f1;
  display: flex;
  flex-direction: column;
  transition: none;
  flex-shrink: 0;
  overflow-y: auto;
}

.sidebar.collapsed {
  width: 100%;
  /* 收起后隐藏滚动条，避免滚动条占用内容宽度导致头像/图标看起来不居中 */
  scrollbar-width: none;
  -ms-overflow-style: none;
}

.sidebar.collapsed::-webkit-scrollbar {
  display: none;
}

.sidebar-header {
  padding: 20px;
  display: flex;
  align-items: center;
  gap: 10px;
  border-bottom: 1px solid #34495e;
}

.toggle-btn {
  background: none;
  border: none;
  color: #ecf0f1;
  font-size: 20px;
  cursor: pointer;
  padding: 5px;
  border-radius: 4px;
  transition: background-color 0.2s;
}

.toggle-btn:hover {
  background-color: #34495e;
}

.sidebar-title {
  margin: 0;
  font-size: 20px;
  font-weight: bold;
  white-space: nowrap;
  overflow: hidden;
  font-family: 'Georgia', 'Times New Roman', serif;
  background: linear-gradient(135deg, #ff6b6b, #feca57, #48dbfb, #ff9ff3);
  -webkit-background-clip: text;
  -webkit-text-fill-color: transparent;
  background-clip: text;
  text-shadow: 2px 2px 4px rgba(0, 0, 0, 0.1);
  letter-spacing: 2px;
}

/* 用户信息区域 */
.user-info {
  padding: 12px 16px;
  display: flex;
  align-items: center;
  gap: 12px;
  background-color: transparent;
  cursor: pointer;
  transition: background-color 0.2s;
  border-bottom: none;
}

.user-info:hover {
  background-color: var(--sidebar-hover, #34495e);
}

.profile-arrow {
  font-size: 20px;
  color: #95a5a6;
  margin-left: auto;
  transition: transform 0.2s;
}

.user-info:hover .profile-arrow {
  transform: translateX(4px);
  color: #ecf0f1;
}

.user-avatar {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  overflow: hidden;
  flex-shrink: 0;
  background-color: #2c3e50;
}

.user-avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

/* 侧边栏收起时，顶部用户头像居中显示 */
.sidebar.collapsed .user-info {
  width: 60px;
  justify-content: center;
  padding: 15px 0;
  gap: 0;
}

.sidebar.collapsed .profile-arrow {
  display: none;
}

/* 收起后所有导航项的图标/头像也水平居中 */
.sidebar.collapsed .nav-item {
  justify-content: center;
  padding-left: 0;
  padding-right: 0;
}

.sidebar.collapsed .nav-item .nav-icon {
  min-width: auto;
}

.sidebar.collapsed .group-item,
.sidebar.collapsed .qq-binding-header {
  padding-left: 0;
  padding-right: 0;
  justify-content: center;
}

.user-details {
  flex: 1;
  min-width: 0;
}

.user-nickname {
  font-size: 14px;
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  color: #ecf0f1;
}

.user-role {
  font-size: 12px;
  color: #95a5a6;
  margin-top: 2px;
}

.sidebar-nav {
  flex: 1;
  padding: 20px 0;
}

.nav-section {
  margin-bottom: 20px;
}

.nav-section-title {
  padding: 0 20px;
  font-size: 12px;
  text-transform: uppercase;
  color: #95a5a6;
  margin-bottom: 10px;
  letter-spacing: 1px;
}

.nav-list {
  list-style: none;
  padding: 0;
  margin: 0;
}

.nav-item {
  display: flex;
  align-items: center;
  padding: 8px 20px;
  cursor: pointer;
  transition: all 0.2s;
  gap: 12px;
}

.nav-item:hover {
  background-color: #34495e;
}

.nav-link {
  display: flex;
  align-items: center;
  gap: 12px;
  color: inherit;
  text-decoration: none;
  flex: 1;
}

.nav-item.active {
  background-color: #3498db;
  border-right: 3px solid #ecf0f1;
}

.nav-icon {
  font-size: 16px;
  min-width: 20px;
  text-align: center;
  display: flex;
  align-items: center;
  justify-content: center;
}

.nav-text {
  white-space: nowrap;
  overflow: hidden;
  font-size: 14px;
  flex: 1;
}

.expand-icon {
  font-size: 12px;
  color: #95a5a6;
  margin-left: auto;
  transition: transform 0.2s;
}

/* 群聊项样式 */
.group-item {
  padding: 6px 20px;
}

/* 置顶后整行加一点底色，和普通群区分 */
.group-item.pinned {
  background-color: rgba(241, 196, 15, 0.08);
}

.group-item.pinned:hover {
  background-color: rgba(241, 196, 15, 0.14);
}

/* 置顶按钮：默认只在 hover 时出现，已置顶常显 */
.pin-btn {
  flex-shrink: 0;
  margin-left: auto;
  width: 20px;
  height: 20px;
  padding: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  border: none;
  border-radius: 4px;
  background: transparent;
  color: #95a5a6;
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.15s, color 0.15s, background-color 0.15s;
}

.group-item:hover .pin-btn,
.pin-btn.pinned,
.pin-btn:focus-visible {
  opacity: 1;
}

.pin-btn.pinned {
  color: #f1c40f;
}

.pin-btn:hover {
  background-color: rgba(255, 255, 255, 0.14);
  color: #ecf0f1;
}

/* 置顶按钮和未读红点并排时，别让红点又被 auto 撑开 */
.pin-btn + .unread-badge {
  margin-left: 6px;
}

.group-avatar {
  width: 24px;
  height: 24px;
  border-radius: 50%;
  overflow: hidden;
  flex-shrink: 0;
  background-color: #34495e;
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
}

.group-avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.group-info {
  flex: 1;
  min-width: 0;
}

.group-name {
  font-size: 14px;
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  margin-bottom: 2px;
}

.group-id {
  font-size: 12px;
  color: #95a5a6;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.unread-badge {
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  background-color: #ff3b30;
  color: white;
  font-size: 11px;
  font-weight: bold;
  border-radius: 9px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-left: auto;
  flex-shrink: 0;
}

/* QQ绑定分组标题样式 */
.qq-binding-header {
  padding: 8px 20px;
  background-color: #263545;
  border-top: 1px solid #34495e;
  cursor: pointer;
  display: flex;
  align-items: center;
  gap: 10px;
}

.qq-binding-header:hover {
  background-color: #2c3e50;
}

.qq-binding-header .expand-icon {
  margin-left: auto;
  flex-shrink: 0;
}

.qq-binding-avatar {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  overflow: hidden;
  flex-shrink: 0;
  background-color: #34495e;
  display: flex;
  align-items: center;
  justify-content: center;
}

.qq-binding-avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.qq-binding-info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
  position: relative;
}

.qq-binding-name {
  font-size: 13px;
  font-weight: 600;
  color: #ecf0f1;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.qq-binding-number {
  font-size: 11px;
  color: #95a5a6;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.qq-binding-header .default-badge {
  position: absolute;
  right: 0;
  top: 2px;
  font-size: 10px;
  padding: 1px 5px;
  border-radius: 3px;
  background-color: #3498db;
  color: white;
}

.sidebar-footer {
  padding: 20px 0;
  border-top: 1px solid #34495e;
}

.footer-user-info {
  border-bottom: 1px solid var(--border-color, #34495e);
  margin-bottom: 8px;
  display: flex;
  align-items: center;
  gap: 8px;
}

/* 积分徽章 */
.credits-badge {
  display: flex;
  align-items: center;
  gap: 5px;
  margin: 0 16px 10px;
  padding: 6px 12px;
  background: linear-gradient(135deg, rgba(52, 152, 219, 0.18), rgba(155, 89, 182, 0.18));
  border: 1px solid rgba(52, 152, 219, 0.35);
  border-radius: 8px;
  cursor: pointer;
  transition: all 0.2s;
  user-select: none;
}
.credits-badge:hover {
  background: linear-gradient(135deg, rgba(52, 152, 219, 0.32), rgba(155, 89, 182, 0.32));
  border-color: rgba(52, 152, 219, 0.6);
  transform: translateY(-1px);
}
.credits-badge-gem {
  font-size: 13px;
  line-height: 1;
}
.credits-badge-num {
  font-size: 13px;
  font-weight: 700;
  color: #ecf0f1;
}
.credits-badge-label {
  font-size: 11px;
  color: #95a5a6;
  margin-left: 1px;
}

.user-name-footer {
  flex: 1;
  color: #ecf0f1;
  font-size: 13px;
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.login-btn {
  width: 100%;
  background: none;
  border: none;
  color: #ecf0f1;
  font-size: 14px;
  margin-bottom: 10px;
}

.login-btn:hover {
  background-color: #3498db;
}

.system-btn {
  width: 100%;
  background: none;
  border: none;
  color: #ecf0f1;
  font-size: 14px;
  margin-bottom: 10px;
}

.system-btn:hover {
  background-color: #27ae60;
}

.logout-btn {
  width: 100%;
  background: none;
  border: none;
  color: #ecf0f1;
  font-size: 14px;
}

.logout-btn:hover {
  background-color: #e74c3c;
}

/* 滚动条样式 */
.sidebar::-webkit-scrollbar {
  width: 6px;
}

.sidebar::-webkit-scrollbar-track {
  background: #2c3e50;
}

.sidebar::-webkit-scrollbar-thumb {
  background: #34495e;
  border-radius: 3px;
}

.sidebar::-webkit-scrollbar-thumb:hover {
  background: #4a637a;
}

/* 右键菜单 */
.context-menu {
  position: fixed;
  background: var(--card-bg, white);
  border-radius: 8px;
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.15);
  min-width: 160px;
  z-index: 2000;
  padding: 6px 0;
  font-size: 13px;
  color: var(--text-primary, #2c3e50);
}

.context-menu-header {
  padding: 6px 14px;
  font-weight: 600;
  color: #7f8c8d;
  border-bottom: 1px solid var(--border-color, #eee);
  margin-bottom: 4px;
}

.context-menu-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 14px;
  cursor: pointer;
  transition: background-color 0.15s;
}

.context-menu-item:hover {
  background-color: var(--bg-tertiary, #f5f5f5);
}

.context-menu-item.danger {
  color: #e74c3c;
}

.context-menu-item.danger:hover {
  background-color: #ffebee;
}

.context-menu-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  color: #7f8c8d;
}

.context-menu-divider {
  height: 1px;
  background-color: #eee;
  margin: 4px 0;
}

/* 群类型展示：头像右下角徽章 + 群名旁迷你标签 */
.gt-badge {
  position: absolute;
  right: -3px;
  bottom: -3px;
  width: 14px;
  height: 14px;
  border-radius: 50%;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 9px;
  color: white;
  border: 2px solid #2c3e50;
  box-shadow: 0 0 0 1px rgba(0,0,0,0.1);
  line-height: 1;
}
.gt-badge-GAME   { background: #6366f1; }
.gt-badge-STUDY  { background: #10b981; }
.gt-badge-WORK   { background: #f59e0b; }
.gt-badge-HOBBY  { background: #ec4899; }
.gt-badge-LIFE   { background: #14b8a6; }
.gt-badge-SOCIAL { background: #3b82f6; }
.gt-badge-OTHER  { background: #6b7280; }

.gt-mini {
  display: inline-block;
  margin-left: 5px;
  padding: 0 5px;
  font-size: 10px;
  font-weight: 600;
  line-height: 16px;
  border-radius: 4px;
  color: white;
  vertical-align: middle;
  transform: translateY(-1px);
}
.gt-mini-GAME   { background: #6366f1; }
.gt-mini-STUDY  { background: #10b981; }
.gt-mini-WORK   { background: #f59e0b; }
.gt-mini-HOBBY  { background: #ec4899; }
.gt-mini-LIFE   { background: #14b8a6; }
.gt-mini-SOCIAL { background: #3b82f6; }
.gt-mini-OTHER  { background: #6b7280; }

/* 新手指南入口：放在侧边栏底部，小白一眼能看到 */
.guide-entry {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  margin: 0 10px 8px 10px;
  padding: 7px 8px;
  border: 1px dashed var(--border-color, #cbd5e1);
  border-radius: 8px;
  background: transparent;
  color: var(--text-secondary, #64748b);
  font-size: 12px;
  cursor: pointer;
}
.guide-entry:hover {
  color: var(--text-primary, #334155);
  border-color: var(--accent-color, #4f46e5);
}
</style>
