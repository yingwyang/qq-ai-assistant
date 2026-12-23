<template>
  <div class="astrbot-chat">
    <div class="chat-header">
      <!-- 头像 + 在线小圆点：一眼看出「谁在说话」与连接状态 -->
      <div class="header-avatar" :class="{ 'is-online': isOnline }">
        <img :src="botAvatar" alt="bot avatar" @error="handleBotAvatarError" />
        <span class="avatar-status" :class="isOnline ? 'online' : 'offline'"></span>
      </div>

      <div class="header-info">
        <div class="header-title-row">
          <h3 class="header-name" :title="personaName ? `当前人格：${personaName}` : botName">{{ personaName || botName }}</h3>
          <span class="status-pill" :class="isOnline ? 'online' : 'offline'">
            <span class="status-dot"></span>{{ isOnline ? '在线' : '离线' }}
          </span>
          <span v-if="isLoading" class="status-pill busy">
            <svg class="header-loading-icon" width="11" height="11" viewBox="0 0 24 24" fill="none"
                 stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round">
              <path d="M21 12a9 9 0 0 0-9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"></path>
              <path d="M3 3v5h5"></path>
              <path d="M3 12a9 9 0 0 0 9 9 9.75 9.75 0 0 0 6.74-2.74L21 16"></path>
              <path d="M16 21h5v-5"></path>
            </svg>
            生成中
          </span>
        </div>
        <div class="header-subtitle" :title="headerSubtitle">
          <Icon name="chat" :size="12" />
          <span class="header-subtitle-text">{{ headerSubtitle }}</span>
        </div>
      </div>

      <div class="header-actions">
        <!-- TTS 角色选择器 -->
        <div v-if="ttsCharacters.length > 0" class="tts-character-selector" title="语音合成角色">
          <Icon name="audio" :size="13" />
          <select
            v-model="selectedTtsCharacter"
            @change="onTtsCharacterChange"
            class="tts-character-select"
          >
            <option v-for="c in ttsCharacters" :key="c.name" :value="c.name">
              {{ c.label || c.name }}
            </option>
          </select>
        </div>
        <div class="action-group">
          <button class="action-btn" :class="{ active: showConversationList }" @click="toggleConversationList" title="对话历史">
            <Icon name="list" :size="16" />
          </button>
          <span class="action-divider"></span>
          <button class="action-btn" @click="createNewConversation()" title="新对话">
            <Icon name="add" :size="16" />
          </button>
          <!-- 设置入口：提供商配置 + 「人格与状态」（双层提示词的人层） -->
          <button class="action-btn" @click="openSettings" title="设置（新手可以不用改）">
            <Icon name="settings" :size="16" />
          </button>
        </div>
      </div>
    </div>

    <!-- 对话列表面板 -->
    <div v-if="showConversationList" class="conversation-panel">
      <div class="panel-header">
        <h4>对话历史 ({{ conversations.length }})</h4>
        <div class="panel-header-actions">
          <button
            class="toggle-group-btn"
            :class="{ active: showGrouping }"
            @click="toggleGrouping"
            :title="showGrouping ? '取消分组' : '按群分组'"
          >
            <Icon name="group" :size="14" />
          </button>
          <button class="close-btn" @click="showConversationList = false"><Icon name="close" :size="16" /></button>
        </div>
      </div>
      <div class="conversation-list">
        <div v-if="conversationsLoading && conversations.length === 0" class="conversations-state" role="status">
          正在加载对话历史…
        </div>
        <div v-else-if="conversationsError && conversations.length === 0" class="conversations-state is-error" role="alert">
          <span>{{ conversationsError }}</span>
          <button type="button" class="conversations-retry-btn" @click="loadConversations()">重试</button>
        </div>
        <template v-else>
        <div v-if="conversationsError" class="conversation-inline-error" role="alert">
          <span>刷新失败，以下为上次成功加载的记录。</span>
          <button type="button" @click="loadConversations()">重试</button>
        </div>
        <!-- 分组模式 -->
        <template v-if="showGrouping">
          <div
            v-for="group in groupedConversations"
            :key="group.key"
            class="conv-group"
          >
            <div class="conv-group-header" @click="toggleGroup(group.key)">
              <Icon :name="collapsedGroups[group.key] ? 'arrow-right' : 'expand'" :size="14" />
              <Icon v-if="group.iconName" :name="group.iconName" :size="14" style="margin-left:4px" />
              <span class="conv-group-title" :style="group.iconName ? 'margin-left:4px' : ''">{{ group.label }}</span>
              <span class="conv-group-count">{{ group.conversations.length }}</span>
            </div>
            <div v-show="!collapsedGroups[group.key]" class="conv-group-items">
              <div
                v-for="conv in group.conversations"
                :key="conv.conversationId"
                class="conversation-item"
                :class="{ 'active': currentConversationId === conv.conversationId }"
              >
                <div class="conv-content" @click="loadConversation(conv.conversationId)">
                  <div class="conv-title">{{ conv.title || '新对话' }}</div>
                  <div class="conv-meta">
                    <span>{{ conv.messageCount || 0 }} 条消息</span>
                    <span>{{ formatDate(conv.timeUpdated) }}</span>
                  </div>
                </div>
                <button
                  class="delete-btn"
                  @click="(e) => { e.preventDefault(); e.stopPropagation(); showDeleteConfirm(conv.conversationId); }"
                  title="删除"
                >
                  <Icon name="delete" :size="14" />
                </button>
              </div>
            </div>
          </div>
        </template>
        <!-- 扁平模式 -->
        <template v-else>
          <div
            v-for="conv in conversations"
            :key="conv.conversationId"
            class="conversation-item"
            :class="{ 'active': currentConversationId === conv.conversationId }"
          >
            <div class="conv-content" @click="loadConversation(conv.conversationId)">
              <div class="conv-title">{{ conv.title || '新对话' }}</div>
              <div class="conv-meta">
                <span>{{ conv.messageCount || 0 }} 条消息</span>
                <span>{{ formatDate(conv.timeUpdated) }}</span>
              </div>
            </div>
            <button
              class="delete-btn"
              @click="(e) => { e.preventDefault(); e.stopPropagation(); showDeleteConfirm(conv.conversationId); }"
              title="删除"
            >
              <Icon name="delete" :size="14" />
            </button>
          </div>
        </template>
        <div v-if="conversations.length === 0" class="empty-conversations">
          暂无对话历史
        </div>
        </template>
      </div>
    </div>

    <!-- 删除确认弹窗 -->
    <div v-if="showConfirmDialog" class="confirm-dialog-overlay" @click="cancelDelete">
      <div class="confirm-dialog" @click.stop>
        <div class="confirm-dialog-header">
          <span class="confirm-icon"><Icon name="warning" :size="20" /></span>
          <h3>确认删除</h3>
        </div>
        <div class="confirm-dialog-body">
          <p>确定要删除这个对话吗？</p>
          <p class="confirm-hint">此操作不可恢复，删除后将无法找回该对话记录。</p>
        </div>
        <div class="confirm-dialog-footer">
          <button class="btn-cancel" @click="cancelDelete">取消</button>
          <button class="btn-confirm" @click="confirmDelete">确定删除</button>
        </div>
      </div>
    </div>

    <!-- 转发到群聊：把 AI 回复/自己的文字直接发到 QQ 群 -->
    <ForwardToGroupDialog
      :show="showForwardDialog"
      :text="forwardText"
      :default-group-id="groupId || ''"
      :default-group-name="groupName || ''"
      @close="showForwardDialog = false"
      @sent="onForwarded"
    />

    <!-- 设置弹窗 -->
    <div v-if="showSettings" class="settings-dialog-overlay" @click="closeSettings">
      <div class="settings-dialog" @click.stop>
        <div class="settings-dialog-header">
          <span class="settings-icon"><Icon name="settings" :size="22" /></span>
          <h3>AstrBot 设置</h3>
          <button class="close-btn" @click="closeSettings"><Icon name="close" :size="16" /></button>
        </div>
        <!-- 设置面板内容区域 -->
        <div class="settings-panel-body">
          <!-- 左侧提供商列表 -->
          <div class="settings-sidebar">
            <!-- 双层提示词：岗位（后端规则）× 人（AstrBot 人格）两个面板 -->
            <div class="settings-tabs">
              <button
                class="settings-tab"
                :class="{ active: settingsTab === 'provider' }"
                @click="switchSettingsTab('provider')"
              >提供商</button>
              <button
                class="settings-tab"
                :class="{ active: settingsTab === 'persona' }"
                @click="switchSettingsTab('persona')"
              >人格与状态</button>
            </div>
            <template v-if="settingsTab === 'provider'">
            <div class="sidebar-header">
              <span class="sidebar-title">提供商</span>
              <button class="btn-add-provider" :disabled="providerBusy || !!settingsLoadError" @click="showAddProvider = !showAddProvider" title="新增提供商">
                <Icon name="add" :size="14" />
              </button>
            </div>
            <div v-if="showAddProvider" class="provider-add-form">
              <select v-model="newProviderPreset" class="provider-preset-select" @change="onNewProviderPresetChange">
                <option value="">选择常见供应商（自动填地址）…</option>
                <option v-for="p in PROVIDER_PRESETS" :key="p.key" :value="p.key">{{ p.label }}</option>
                <option value="custom">自定义（手填地址）</option>
              </select>
              <input v-model="newProviderName" type="text" placeholder="输入提供商名称" @keyup.enter="addProvider">
              <input v-if="newProviderBaseUrlPreview" :value="newProviderBaseUrlPreview" type="text" readonly class="provider-preset-url">
              <button class="btn-provider-confirm" @click="addProvider">确定</button>
              <button class="btn-provider-cancel" @click="showAddProvider = false; newProviderName = ''; newProviderPreset = ''">取消</button>
            </div>
            <div class="provider-list">
              <div 
                v-for="(provider, index) in providers" 
                :key="index" 
                class="provider-item"
                :class="{ active: currentProviderIndex === index }"
                @click="chooseProvider(index)"
              >
                <div class="provider-icon">
                  <Icon name="robot" :size="14" />
                </div>
                <div class="provider-info">
                  <span class="provider-name">{{ provider.name }}</span>
                  <small class="provider-count">{{ providerOptions(provider).length }} 个已启用模型</small>
                  <span class="provider-url">{{ provider.baseUrl || '未配置' }}</span>
                </div>
                <button class="provider-delete" @click.stop="removeProvider(index)" title="删除">
                  <Icon name="close" :size="12" />
                </button>
              </div>
            </div>
            </template>
            <template v-else>
              <div class="sidebar-header">
                <span class="sidebar-title">我的人格</span>
                <span
                  class="astrbot-status-dot"
                  :class="astrbotStatus.status === 'online' ? 'online' : 'offline'"
                  :title="astrbotStatus.status === 'online' ? 'AstrBot 运行中' : 'AstrBot 未运行'"
                ></span>
              </div>
              <div class="persona-pick-list">
                <div
                  class="persona-pick-item"
                  :class="{ active: !personaSelection?.personaId }"
                  @click="applyPersona('')"
                >
                  <div class="persona-pick-name">不指定（用 AstrBot 默认）</div>
                  <div class="persona-pick-preview">岗位规则照常生效</div>
                </div>
                <div
                  v-for="p in personaOptions"
                  :key="p.personaId"
                  class="persona-pick-item"
                  :class="{ active: personaSelection?.personaId === p.personaId }"
                  @click="applyPersona(p.personaId)"
                >
                  <div class="persona-pick-name">
                    {{ p.personaId }}
                    <span v-if="p.isDefault" class="persona-tag">AstrBot 默认</span>
                    <span v-if="!p.cloneReady" class="persona-tag warn">需同步（会重启）</span>
                    <span
                      class="persona-tag"
                      :class="(p.audit && p.audit.length) ? 'warn' : 'ok'"
                      :title="(p.audit && p.audit.length) ? p.audit.join('；') : '符合人格编写规范'"
                    >{{ (p.audit && p.audit.length) ? ('规范待改进 ' + p.audit.length) : '符合规范' }}</span>
                  </div>
                  <div class="persona-pick-preview">{{ p.preview || '（无人格提示词）' }}</div>
                  <button class="persona-view-btn" @click.stop="viewPersona(p)">
                    <Icon name="list" :size="11" /> 看人格全文
                  </button>
                </div>
                <div v-if="personaOptions.length === 0" class="empty-models">
                  <Icon name="inbox" :size="28" />
                  <p>没有读到 AstrBot 人格</p>
                </div>
              </div>
            </template>
          </div>

          <!-- 右侧配置详情 -->
          <div class="settings-content">
            <!-- 人格与状态：双层提示词（岗位=后端规则，人=AstrBot 人格）+ AstrBot 运行状态 -->
            <div v-if="settingsTab === 'persona'" class="persona-status-panel">
              <div class="provider-header">
                <div class="provider-title-row">
                  <div class="provider-icon-large">
                    <Icon name="robot" :size="20" />
                  </div>
                  <div>
                    <h3 class="provider-display-name">人格与 AstrBot 状态</h3>
                    <span class="provider-url-text">「岗位」由本系统提供（任务规则 / 输出格式），「人」由 AstrBot 人格提供</span>
                  </div>
                </div>
                <button class="btn-save-config" :disabled="personaBusy" @click="restartAstrBot">
                  <Icon name="refresh" :size="14" /> 重启 AstrBot
                </button>
              </div>

              <div class="status-card" :class="astrbotStatus.status === 'online' ? 'ok' : 'bad'">
                <span class="status-dot" :class="astrbotStatus.status === 'online' ? 'online' : 'offline'"></span>
                <div class="status-text">
                  <strong>{{ astrbotStatus.status === 'online' ? 'AstrBot 运行中' : 'AstrBot 未运行' }}</strong>
                  <span v-if="astrbotStatus.message" class="status-sub">{{ astrbotStatus.message }}</span>
                </div>
                <button class="btn-mini" :disabled="personaBusy" @click="refreshAstrBotStatus">
                  <Icon name="refresh" :size="12" /> 刷新
                </button>
              </div>

              <div class="status-card neutral">
                <div class="status-text">
                  <strong>当前人格：{{ personaSelection?.personaId || '未指定（用 AstrBot 默认）' }}</strong>
                  <span class="status-sub">
                    文本档案 {{ personaSelection?.textProfileReady ? '已就绪' : '未就绪' }} ·
                    视觉档案 {{ personaSelection?.imageProfileReady ? '已就绪' : '未就绪' }} ·
                    无工具副本 {{ personaSelection?.cloneReady === null ? '—' : (personaSelection?.cloneReady ? '已就绪' : '未创建') }}
                  </span>
                </div>
              </div>

              <div v-if="personaMessage" class="persona-message" :class="personaMessageKind">{{ personaMessage }}</div>
              <div v-if="personaSelection?.personaId && personaSelection?.cloneReady === false" class="persona-message warn">
                该人格的规则有更新（或尚未准备）：点一次这一项即可同步，会顺带重启 AstrBot。
              </div>
              <div v-if="personaBusy" class="persona-busy">
                <span class="spinner"></span> 处理中，请不要关闭窗口…
              </div>

              <div class="persona-help">
                <p><strong>生效范围：</strong>单条 AI 摘要、批量摘要、群分析、群日报、AI 对话与带图提问全部使用你选择的人格。</p>
                <p><strong>为什么首次要重启：</strong>AstrBot 的人格列表在启动时载入；首次启用某个人格时需要为它生成一份「无工具副本」（避免模型去调工具、把"请稍等片刻"当成回答），所以这一次会自动重启 AstrBot，之后切换即时生效。</p>
                <p><strong>原人格不会被改动：</strong>副本只复制话术（system prompt / 预设对话），工具清空。</p>
              </div>

              <details v-if="personaContract" class="persona-contract">
                <summary>查看叠加在人格之上的「运行契约」（人格与任务的边界规则）</summary>
                <pre>{{ personaContract }}</pre>
              </details>

              <!-- 人格全文：让用户选之前能看清这个人是什么样 -->
              <div v-if="personaDetail" class="persona-detail-mask" @click="personaDetail = null">
                <div class="persona-detail" @click.stop>
                  <div class="persona-detail-head">
                    <strong>{{ personaDetail.personaId }}</strong>
                    <button class="btn-mini" @click="personaDetail = null">
                      <Icon name="close" :size="12" /> 关闭
                    </button>
                  </div>
                  <div
                    class="persona-detail-audit"
                    :class="(personaDetail.audit && personaDetail.audit.length) ? 'warn' : 'ok'"
                  >
                    <template v-if="personaDetail.audit && personaDetail.audit.length">
                      规范自检：{{ personaDetail.audit.join('；') }}
                    </template>
                    <template v-else>规范自检：通过（符合《人格编写规范》）</template>
                  </div>
                  <pre class="persona-detail-body">{{ personaDetail.prompt || '（这个人格没有提示词）' }}</pre>
                  <div class="persona-detail-foot">
                    <span class="persona-detail-hint">人格只决定语气；任务格式、长度由系统按岗位要求下发，并附加运行契约。</span>
                    <button class="btn-mini primary" @click="applyPersona(personaDetail.personaId); personaDetail = null">
                      用这个人格
                    </button>
                  </div>
                </div>
              </div>
            </div>

            <div v-else-if="settingsLoadError" class="provider-config" role="alert">
              <p>{{ settingsLoadError }}</p>
              <button class="btn-save-config" :disabled="providerBusy" @click="loadSettings">重新读取设置</button>
            </div>
            <div v-else-if="currentProvider" class="provider-config">
              <!-- 提供商头部 -->
              <div class="provider-header">
                <div class="provider-title-row">
                  <div class="provider-icon-large">
                    <Icon name="robot" :size="20" />
                  </div>
                  <div>
                    <h3 class="provider-display-name">{{ currentProvider.name }}</h3>
                    <span class="provider-url-text">{{ currentProvider.baseUrl }}</span>
                  </div>
                </div>
                <button v-if="isDeepSeek" class="btn-save-config" :disabled="providerBusy || !currentProvider.apiKey.trim()"
                        @click="enableDeepSeek">保存并启用 DeepSeek Flash</button>
              </div>

              <!-- 配置表单 -->
              <div class="config-form">
                <section class="model-switch">
                  <label class="form-label" for="default-model">默认回复模型</label>
                  <small>网页和本人官方机器人的新回复使用此模型。切换已有模型无需重新填写 API Key。</small>
                  <div class="model-switch-row">
                    <select id="default-model" v-model="pendingModel" class="form-input" :title="pendingModel" :disabled="providerBusy || modelLoading">
                      <option value="" disabled>选择 AstrBot 已启用的模型</option>
                      <option v-for="m in preferredOptions" :key="m.id" :value="m.id">{{ m.id }}</option>
                    </select>
                    <button class="btn-save-config" :disabled="!pendingModel || providerBusy || modelLoading"
                            @click="setAsCurrentModel(pendingModel)">应用模型</button>
                  </div>
                  <small>已保存的默认模型 · {{ llmModel || '跟随 AstrBot 默认配置' }}</small>
                  <small v-if="!providerOptions(currentProvider).length">此提供商暂无已启用模型，可从其他提供商中选择。</small>
                </section>
                <div class="form-section">
                  <div class="form-item">
                    <label class="form-label">ID</label>
                    <span class="form-hint">提供商唯一 ID</span>
                    <input :disabled="providerBusy" v-model="currentProvider.name" type="text" class="form-input" placeholder="输入提供商 ID">
                  </div>

                  <div class="form-item">
                    <label class="form-label">API Key</label>
                    <span class="form-hint">{{ currentProvider.apiKey ? '更换密钥后请先保存配置' : '账号未保存密钥。使用 AstrBot 已有模型无需填写' }}</span>
                    <div class="password-field">
                      <input :disabled="providerBusy" v-model="currentProvider.apiKey" :type="currentProvider.showApiKey ? 'text' : 'password'" class="form-input" placeholder="输入 API Key">
                      <button class="toggle-key-btn" @click="currentProvider.showApiKey = !currentProvider.showApiKey">
                        {{ currentProvider.showApiKey ? '隐藏' : '显示' }}
                      </button>
                    </div>
                  </div>

                  <div class="form-item">
                    <label class="form-label">API Base URL</label>
                    <span class="form-hint">自定义 API 端点 URL</span>
                    <select :disabled="providerBusy" v-model="editPresetKey" class="form-input provider-preset-inline">
                      <option value="">常见供应商（选填，自动填地址）…</option>
                      <option v-for="p in PROVIDER_PRESETS" :key="p.key" :value="p.key">{{ p.label }} · {{ p.baseUrl }}</option>
                    </select>
                    <input :disabled="providerBusy" v-model="currentProvider.baseUrl" type="text" class="form-input" placeholder="输入 API 地址，例如 https://api.openai.com/v1">
                    <p v-if="baseUrlHint" class="provider-url-hint" :class="{ danger: baseUrlHint.startsWith('注意') }">{{ baseUrlHint }}</p>
                  </div>
                  <p class="model-source-note">
                    点「保存配置」会保存账号设置。当前提供商有密钥时，还会同步到 AstrBot，并登记已拉取的模型。
                    之后点「从 AstrBot 刷新」即可在模型列表里选到它们。
                  </p>

                </div>

                <!-- 模型配置 -->
                <div class="model-section">
                  <div class="section-header">
                    <h4 class="section-title">已配置的模型</h4>
                    <div class="section-actions">
                      <input v-model="modelSearch" type="text" class="search-input" placeholder="搜索模型或ID">
                      <button class="btn-get-models" :disabled="modelLoading || providerBusy" @click="refreshAvailableModels">
                        <Icon name="refresh" :size="14" /> {{ modelLoading ? '读取中...' : '从 AstrBot 刷新' }}
                      </button>
                      <button class="btn-get-models" :disabled="providerBusy" @click="fetchModels">
                        <Icon name="download" :size="14" /> 从提供商拉取
                      </button>
                      <button class="btn-custom-model" @click="showCustomModel = !showCustomModel">
                        <Icon name="add" :size="14" /> 自定义模型
                      </button>
                    </div>
                  </div>

                  <p class="model-source-note">
                    {{ modelSourceLabel }}
                    <span class="model-source-hint">· 列表来自 AstrBot 自身配置（模型的开关请在 AstrBot WebUI 调整）</span>
                  </p>

                  <div v-if="showCustomModel" class="custom-model-form">
                    <input v-model="newModelName" type="text" class="form-input" placeholder="输入模型名称，如 gpt-4o" @keyup.enter="addModel">
                    <button class="btn-model-confirm" @click="addModel">确定</button>
                    <button class="btn-model-cancel" @click="showCustomModel = false; newModelName = ''">取消</button>
                  </div>

                  <!-- 按厂商分选项卡：模型列表混排时看不出哪些来自哪个提供商 -->
                  <div v-if="modelProviderTabs.length > 1" class="model-provider-tabs">
                    <button
                      v-for="tab in modelProviderTabs"
                      :key="tab.key"
                      class="model-provider-tab"
                      :class="{ active: modelProviderFilter === tab.key }"
                      @click="modelProviderFilter = tab.key"
                    >
                      {{ tab.label }}<span class="tab-count">{{ tab.count }}</span>
                    </button>
                  </div>

                  <div class="model-config-list">
                    <div 
                      v-for="(model, idx) in visibleModels" 
                      :key="idx" 
                      class="model-config-item"
                      :class="{ 'is-current': model.current }"
                    >
                      <div class="model-info">
                        <span class="model-name" :title="model.fullName">
                          {{ model.name }}
                          <span v-if="model.current" class="model-current-tag">当前</span>
                          <span v-if="model.modalities.includes('image')" class="model-vision-tag">视觉</span>
                        </span>
                        <span class="model-id">{{ model.provider ? model.provider + ' · ' : '' }}{{ model.fullName }}</span>
                      </div>
                      <div class="model-actions">
                        <button class="model-action-btn" @click="copyModelName(model.id)" title="复制模型 ID（provider 前缀 + 模型名）">
                          <Icon name="copy" :size="12" />
                        </button>
                        <button
                          class="model-action-btn"
                          :title="model.current ? '已在使用' : '设为当前模型'"
                          :disabled="providerBusy || (model.current && llmModel === model.id)"
                          @click="setAsCurrentModel(model.id)"
                        >
                          <Icon name="check-circle" :size="12" />
                        </button>
                      </div>
                    </div>
                    <div v-if="visibleModels.length === 0" class="empty-models">
                      <Icon name="inbox" :size="32" />
                      <p v-if="modelError">{{ modelError }}</p>
                      <p v-else-if="modelSearch">没有匹配「{{ modelSearch }}」的模型</p>
                      <p v-else>暂无模型，请先在 AstrBot 中配置并启用模型，然后点「从 AstrBot 刷新」</p>
                    </div>
                  </div>
                </div>
              </div>
            </div>

            <!-- 没有任何提供商时：人格管理（管理员可在此增删改 AstrBot 人格） -->
            <div v-else class="persona-config">
              <PersonaManager :embedded="true" />
            </div>
          </div>
        </div>
        <div class="settings-dialog-footer">
          <div v-if="settingsTab === 'provider' && providerNotice" role="status" class="provider-notice">{{ providerNotice }}</div>
          <button class="btn-cancel" @click="closeSettings" :disabled="providerBusy">取消</button>
          <button v-if="settingsTab === 'provider'" class="btn-confirm" @click="saveSettings()" :disabled="providerBusy || !!settingsLoadError">{{ providerBusy ? '处理中…' : '保存配置' }}</button>
        </div>
      </div>
    </div>

    <div class="chat-messages" ref="messagesContainer">
      <div v-if="conversationError" class="chat-inline-error" role="alert">
        <span>{{ conversationError }}</span>
        <button type="button" class="chat-inline-retry" @click="retryConversationAction()">重试</button>
        <button type="button" class="chat-inline-dismiss" aria-label="关闭提示" @click="dismissConversationError()">×</button>
      </div>
      <div v-if="messages.length === 0" class="empty-chat">
        <div class="empty-icon"><Icon name="chat" :size="48" /></div>
        <p>开始对话</p>
        <p class="empty-hint">对话将自动保存，您可以随时查看历史记录</p>
      </div>

      <div
        v-for="(message, index) in messages"
        :key="index"
        class="message-wrapper"
        :class="{ 
          'message-self': message.isSelf,
          'message-system': message.isSystem 
        }"
      >
        <div 
          class="message-bubble" 
          :class="[
            message.isSelf ? 'message-right' : 'message-left',
            { 'message-system-bubble': message.isSystem }
          ]"
        >
          <div class="message-content">
            <div class="message-header" v-if="!message.isSystem">
              <span class="message-sender">{{ displaySender(message) }}</span>
              <span class="message-time">{{ formatTime(message.time) }}</span>
            </div>
            <!-- 带图提问：气泡里回显发出去的图片 -->
            <img v-if="message.imagePreview" :src="message.imagePreview" class="message-image" alt="已发送图片" />
            <RichTextRenderer
              class="message-text"
              :class="{ 'message-system-text': message.isSystem }"
              :content="message.text"
              :section-mode="!message.isSelf && !message.isSystem"
              :scroll-container="messagesContainer"
            />
            <KbCitations v-if="message.citations?.length" :citations="message.citations"
                         :group-id="groupId" :self-qq="selfQq" />
            <!-- AI 回复操作按钮 -->
            <div v-if="!message.isSelf && !message.isSystem" class="message-actions">
              <button
                class="msg-action-btn copy-btn"
                title="复制内容"
                @click="copyMessageText(message.text)"
              >
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                  <rect x="9" y="9" width="13" height="13" rx="2" ry="2"></rect>
                  <path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"></path>
                </svg>
                <span>复制</span>
              </button>
              <button
                class="msg-action-btn voice-btn"
                :class="{ generating: message.voiceGenerating, playing: message.audioUrl }"
                :title="message.audioUrl ? '播放/隐藏语音' : '生成语音'"
                @click="handleVoiceAction(message)"
                :disabled="message.voiceGenerating"
              >
                <svg v-if="message.voiceGenerating" class="spin-icon" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M21 12a9 9 0 0 0-9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"></path>
                  <path d="M3 3v5h5"></path>
                  <path d="M3 12a9 9 0 0 0 9 9 9.75 9.75 0 0 0 6.74-2.74L21 16"></path>
                  <path d="M16 21h5v-5"></path>
                </svg>
                <svg v-else width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M12 1a3 3 0 0 0-3 3v8a3 3 0 0 0 6 0V4a3 3 0 0 0-3-3z"></path>
                  <path d="M19 10v2a7 7 0 0 1-14 0v-2"></path>
                  <line x1="12" y1="19" x2="12" y2="23"></line>
                  <line x1="8" y1="23" x2="16" y2="23"></line>
                </svg>
                <span>{{ message.voiceGenerating ? '生成中...' : (message.audioUrl ? '播放语音' : '语音生成') }}</span>
              </button>
              <button
                class="msg-action-btn forward-btn"
                title="把这段文字转发到 QQ 群"
                @click="openForward(message.text)"
              >
                <Icon name="share" :size="14" />
                <span>转发到群</span>
              </button>
            </div>
            <!-- 自己发的消息：也可以复制 / 转发到群 -->
            <div v-else-if="message.isSelf && !message.isSystem" class="message-actions self-actions">
              <button class="msg-action-btn copy-btn" title="复制内容" @click="copyMessageText(message.text)">
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                  <rect x="9" y="9" width="13" height="13" rx="2" ry="2"></rect>
                  <path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"></path>
                </svg>
                <span>复制</span>
              </button>
              <button class="msg-action-btn forward-btn" title="把这段文字转发到 QQ 群" @click="openForward(message.text)">
                <Icon name="share" :size="14" />
                <span>转发到群</span>
              </button>
            </div>
            <!-- 语音播放器 -->
            <div v-if="message.audioUrl && message.showAudioPlayer" class="voice-player">
              <audio controls :src="message.audioUrl" @ended="message.showAudioPlayer = false" autoplay></audio>
            </div>
          </div>
        </div>
      </div>

      <div v-if="isLoading" class="loading-indicator">
        <span class="loading-dots">AstrBot 正在思考</span>
      </div>
    </div>

    <!-- 积分不足提示条 -->
    <div v-if="showInsufficientCredits" class="credits-banner insufficient-banner">
      <div class="credits-banner-icon">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <circle cx="12" cy="12" r="10"></circle>
          <line x1="12" y1="8" x2="12" y2="12"></line>
          <line x1="12" y1="16" x2="12.01" y2="16"></line>
        </svg>
      </div>
      <div class="credits-banner-body">
        <div class="credits-banner-title">积分不足（需 {{ insufficientNeed }} 积分，当前 {{ insufficientBalance }}），请升级权益或完成签到</div>
        <div class="credits-banner-actions">
          <button class="banner-btn banner-btn-primary" @click="goToSignIn">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <path d="M9 11l3 3L22 4"></path>
              <path d="M21 12v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11"></path>
            </svg>
            去签到
          </button>
          <button class="banner-btn banner-btn-upgrade" @click="goToUpgrade">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <polygon points="12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26 12 2"></polygon>
            </svg>
            升级权益
          </button>
          <button class="banner-btn banner-btn-close" @click="showInsufficientCredits = false" title="关闭">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <line x1="18" y1="6" x2="6" y2="18"></line>
              <line x1="6" y1="6" x2="18" y2="18"></line>
            </svg>
          </button>
        </div>
      </div>
    </div>

    <!-- 扣费成功轻量提示 -->
    <Transition name="credit-hint">
      <div v-if="showCreditHint" class="credit-hint-toast">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 2v20M17 5H9.5a3.5 3.5 0 0 0 0 7h5a3.5 3.5 0 0 1 0 7H6"></path>
        </svg>
        <span v-if="lastBilling === 'byok'">自带 Key · 本次不扣积分（剩余 {{ lastBalance }}）</span>
        <span v-else>本次消耗 {{ lastCost }} 积分，剩余 {{ lastBalance }}</span>
      </div>
    </Transition>

    <div class="chat-input-area">
      <div class="model-selector-bar">
        <div class="model-selector">
          <Icon name="robot" :size="14" />
          <ModelPicker
            :model-value="currentModel"
            :groups="modelGroups"
            :loading="modelLoading"
            :disabled="isLoading || providerBusy"
            :missing="modelSelectionMissing"
            :missing-label="currentModelLabel"
            @update:model-value="onModelPicked"
          />
          <span v-if="modelLoading" class="model-loading">加载中...</span>
          <Icon v-else-if="modelError" name="warning" :size="14" class="model-error" :title="modelError" />
          <button v-if="!modelLoading" class="model-refresh-btn" @click="refreshAvailableModels" title="刷新模型列表">
            <Icon name="refresh" :size="12" />
          </button>
        </div>
        <div class="model-tip" v-if="currentModel">
          当前会话使用：<b>{{ currentModelLabel }}</b><span v-if="currentModelProvider" class="model-provider-tag">{{ currentModelProvider }}</span>
        </div>
        <div class="model-tip model-empty-tip" v-if="!modelLoading && availableModels.length === 0">
          <span v-if="modelError">模型加载失败，请检查 AstrBot 或点击 <Icon name="refresh" :size="12" /> 重试</span>
          <span v-else>暂无可用模型，请在 AstrBot 中配置后刷新</span>
        </div>
      </div>
      <div
        class="input-wrapper"
        :class="{ 'is-drop-target': dropActive }"
        @dragenter.prevent="onDropDragEnter"
        @dragover.prevent="onDropDragOver"
        @dragleave.prevent="onDropDragLeave"
        @drop.prevent="onDropImage"
      >
        <!-- 待发送图片预览（选图或粘贴后出现） -->
        <div v-if="pendingImage" class="pending-image">
          <img :src="pendingImagePreview" class="pending-image-thumb" alt="待发送图片" />
          <span class="pending-image-name">{{ pendingImage.name }}</span>
          <button class="pending-image-remove" title="移除图片" @click="clearPendingImage"><Icon name="close" :size="14" /></button>
        </div>
        <label v-if="$props.groupId" class="kb-toggle" title="只检索当前群的历史消息，回答会标注引用编号">
          <input type="checkbox" v-model="useKb" :disabled="isLoading" />
          <span>引用群历史</span>
        </label>
        <div class="input-row">
          <button class="attach-btn" :disabled="isLoading || imageUploading" title="发送图片（也可直接粘贴图片）" @click="triggerImagePick">
            <Icon name="image" :size="16" />
          </button>
          <input
            ref="imageInputRef"
            type="file"
            accept="image/*"
            class="image-file-input"
            @change="onImagePicked"
          />
          <input
            ref="inputRef"
            v-model="inputMessage"
            type="text"
            :placeholder="pendingImage ? '描述这张图片，或直接发送…' : '输入你想问的问题，按回车发送…'"
            @keyup.enter="sendMessage"
            @paste="onPasteImage"
            :disabled="isLoading"
          />
          <button class="send-btn" @click="sendMessage" :disabled="(!inputMessage.trim() && !pendingImage) || isLoading">
            {{ isLoading ? '发送中...' : '发送' }}
          </button>
        </div>
      </div>
      <!-- 「当前对话」已移到顶栏副标题，这里不再重复 -->
    </div>
  </div>
</template>

<script>
import { ref, computed, onMounted, onUnmounted, nextTick, watch } from 'vue';
import { useRouter } from 'vue-router';
import Icon from './Icon.vue';
import RichTextRenderer from './RichTextRenderer.vue';
import { astrBotApi, userApi, systemApi, messageApi } from '../services/api';
import { filterToolJson, processAstrBotResponse } from '../utils/messageFilter';
import { showToast } from './Toast.vue';
import PersonaManager from './PersonaManager.vue';
import ForwardToGroupDialog from './ForwardToGroupDialog.vue';
import ModelPicker from './ModelPicker.vue';
import KbCitations from './KbCitations.vue';
import { formatMessageTime } from '../utils/formatTime';
import { toSpeechText } from '../utils/ttsText';
import { markdownToPlain } from '../utils/markdownText';
import logger from '../utils/logger';
export default {
  name: 'AstrBotChat',
  components: { Icon, RichTextRenderer, PersonaManager, ForwardToGroupDialog, ModelPicker, KbCitations },
  props: {
    groupId: { type: String, default: null },
    groupName: { type: String, default: null },
    // 当前选中群所属的登录 QQ（官方群为 official）；用于隔离同群多账号的群历史与上下文
    selfQq: { type: String, default: null },
    userId: { type: String, default: null },
    userNickname: { type: String, default: null }
  },
  setup(props) {
    const messages = ref([]);
    const inputMessage = ref('');
    const messagesContainer = ref(null);
    const inputRef = ref(null);
    const isLoading = ref(false);
    // RAG：是否让本轮回答引用群历史（默认关，避免每次都多一次检索）
    const useKb = ref(false);
    const isOnline = ref(true);
    const botAvatarInput = ref(null);

    // 积分提示相关状态
    const showInsufficientCredits = ref(false);
    const insufficientNeed = ref(0);
    const insufficientBalance = ref(0);
    const showCreditHint = ref(false);
    const lastCost = ref(0);
    const lastBalance = ref(0);
    const lastBilling = ref('platform');
    let _creditHintTimer = null;

    // 路由跳转
    const router = useRouter();

    const goToSignIn = () => {
      showInsufficientCredits.value = false;
      if (router) {
        router.push({ path: '/user-center', query: { tab: 'credits', focus: 'signIn' } });
      } else {
        window.location.href = '/user-center?tab=credits&focus=signIn';
      }
    };

    const goToUpgrade = () => {
      showInsufficientCredits.value = false;
      if (router) {
        router.push({ path: '/user-center', query: { tab: 'subscription', openUpgrade: '1' } });
      } else {
        window.location.href = '/user-center?tab=subscription&openUpgrade=1';
      }
    };

    const showCreditHintBriefly = (cost, balance, billing = 'platform') => {
      lastCost.value = cost;
      lastBalance.value = balance;
      lastBilling.value = billing;
      showCreditHint.value = true;
      if (_creditHintTimer) clearTimeout(_creditHintTimer);
      _creditHintTimer = setTimeout(() => {
        showCreditHint.value = false;
      }, 3000);
    };

    // 使用独立的过滤模块 - 导入自 ../utils/messageFilter

    // 对话管理
    const conversations = ref([]);
    const currentConversationId = ref(null);
    const currentConversationTitle = ref('');
    let conversationScopeEpoch = 0;
    let conversationLoadSeq = 0;
    // 同一登录用户在同一群可绑定多个接收账号；会话状态、当前选中项都必须带账号作用域。
    const conversationScopeKey = () => {
      if (!props.userId) return null;
      return `astrbot_current_conversation_${props.userId}_${props.groupId || 'general'}_${props.selfQq || 'general'}`;
    };
    const conversationScopeIdentity = () => [
      props.userId || '',
      props.groupId || '',
      props.selfQq || ''
    ].join('\u0000');
    const snapshotConversationScope = () => ({
      epoch: conversationScopeEpoch,
      identity: conversationScopeIdentity(),
      storageKey: conversationScopeKey()
    });
    const isConversationScopeCurrent = (scope) => !!scope
      && scope.epoch === conversationScopeEpoch
      && scope.identity === conversationScopeIdentity()
      && scope.storageKey === conversationScopeKey();
    const invalidateConversationScope = () => {
      conversationScopeEpoch += 1;
      conversationLoadSeq += 1;
    };
    const rememberCurrentConversation = (conversationId) => {
      localStorage.removeItem('astrbot_current_conversation');
      const key = conversationScopeKey();
      if (key && conversationId) localStorage.setItem(key, conversationId);
    };
    const forgetCurrentConversation = () => {
      localStorage.removeItem('astrbot_current_conversation');
      const key = conversationScopeKey();
      if (key) localStorage.removeItem(key);
    };
    const showConversationList = ref(false);
    const conversationsLoading = ref(false);
    const conversationsError = ref('');
    let conversationsRequestSeq = 0;
    // 切换/新建失败的提示与可重试动作；原会话内容保持不变，直到目标会话完整加载成功。
    const conversationError = ref('');
    let retryConversationError = null;
    const dismissConversationError = () => {
      conversationError.value = '';
      retryConversationError = null;
    };
    const retryConversationAction = () => {
      const retry = retryConversationError;
      if (retry) retry();
    };

    // 分组相关状态
    const showGrouping = ref(true);
    const collapsedGroups = ref({});

    // 分组计算属性
    const groupedConversations = computed(() => {
      const groups = {};
      for (const conv of conversations.value) {
        const key = conv.groupId || '__nogroup__';
        if (!groups[key]) {
          // 从 title 中提取群名（格式："类型 - 群名"）
          let label = '';
          let iconName = '';
          if (key === '__nogroup__') {
            label = '通用对话';
            iconName = 'chat';
          } else {
            // 如果标题包含 "- "，提取群名部分
            if (conv.title && conv.title.includes(' - ')) {
              label = conv.title.split(' - ').slice(1).join(' - ');
              iconName = 'folder';
            } else {
              label = '群 ' + key;
              iconName = 'group';
            }
          }
          groups[key] = {
            key,
            label,
            iconName,
            conversations: []
          };
        }
        groups[key].conversations.push(conv);
      }
      // 按更新时间排序
      for (const key in groups) {
        groups[key].conversations.sort((a, b) => {
          const ta = a.timeUpdated ? new Date(a.timeUpdated).getTime() : 0;
          const tb = b.timeUpdated ? new Date(b.timeUpdated).getTime() : 0;
          return tb - ta;
        });
      }
      // 分组排序：通用对话放最后
      const result = Object.values(groups);
      result.sort((a, b) => {
        if (a.key === '__nogroup__') return 1;
        if (b.key === '__nogroup__') return -1;
        return b.conversations.length - a.conversations.length;
      });
      return result;
    });

    const toggleGrouping = () => {
      showGrouping.value = !showGrouping.value;
    };

    const toggleGroup = (key) => {
      collapsedGroups.value[key] = !collapsedGroups.value[key];
    };

    // 切换对话列表面板，每次打开都重新加载列表
    const toggleConversationList = () => {
      showConversationList.value = !showConversationList.value;
      if (showConversationList.value) {
        loadConversations();
      }
    };

    // 删除确认弹窗
    const showConfirmDialog = ref(false);
    const conversationToDelete = ref(null);


    const userAvatar = ref('https://q.qlogo.cn/headimg_dl?dst_uin=0&spec=100');
    const botAvatar = ref('https://q.qlogo.cn/headimg_dl?dst_uin=0&spec=100');
    
    // 名称设置
    const botName = ref('AstrBot 助手');

    // API Key 配置
    const astrbotApiKey = ref('');
    const llmModel = ref('');
    const llmModels = ref([]);
    // 每个提供商「自己拉取到的」模型列表：注入 AstrBot 时必须只发自己那份，
    // 否则保存 siliconflow 会把 opencodego 的模型也塞进去（之前就是这么串味的）
    const providerModels = ref({});
    const showAstrbotKey = ref(false);
    const newModelName = ref('');
    const showCustomModel = ref(false);
    const modelSearch = ref('');

    // 聊天界面模型选择器（本次会话覆盖用）
    const currentModel = ref('');
    const availableModels = ref([]); // 数组元素: { id: '完整ID', label: '短名显示', fullName, provider, enabled }
    const modelLoading = ref(false);
    const modelError = ref(''); // 加载错误信息
    /** 模型列表来源（cmd_config.json / config/abconf_*.json / api），用于面板说明 */
    const modelSource = ref('');

    // 根据当前选中的 model id 找到显示用的短名
    const currentModelLabel = computed(() => {
      if (!currentModel.value) return '';
      const found = availableModels.value.find(m => m.id === currentModel.value);
      if (found) return found.label;
      // 找不到时截取最后一段
      if (currentModel.value.includes('/')) {
        const parts = currentModel.value.split('/');
        return parts[parts.length - 1];
      }
      return currentModel.value;
    });

    /** 当前模型的提供商标识（给「当前会话使用」加个来源，避免同名模型分不清） */
    const currentModelProvider = computed(() => {
      if (!currentModel.value) return '';
      const found = availableModels.value.find(m => m.id === currentModel.value);
      if (!found) return '';
      return modelProviderKey(found);
    });

    /**
     * 选中的模型是否不在当前列表里。
     * 旧版本把裸模型名（deepseek-v4.1-flash-ultra-fast）存进 localStorage，
     * 而 AstrBot 注入来源后 id 是 `opencodego/deepseek-v4.1-flash-ultra-fast`；
     * 不补占位 option 的话 select 会渲染成空白（截图里那个小方块）。
     */
    const modelSelectionMissing = computed(() =>
      !!currentModel.value && !availableModels.value.some(m => m.id === currentModel.value));

    /**
     * 下拉框按提供商分组（原生 optgroup）。
     * 之前是一长串扁平 option：GLM-4.5V、deepseek-flash、claude-sonnet-5-5……全混在一起，
     * 用户没法判断哪个属于哪家。分组键沿用设置面板里的 modelProviderKey（provider 字段，
     * 缺失时取完整 id 的第一段），组按模型数降序，组内按显示名排序。
     */
    const modelGroups = computed(() => {
      const groups = new Map();
      for (const m of availableModels.value) {
        const key = modelProviderKey(m);
        if (!groups.has(key)) {
          groups.set(key, { key, label: key, models: [] });
        }
        groups.get(key).models.push(m);
      }
      const list = [...groups.values()];
      list.sort((a, b) => b.models.length - a.models.length || a.key.localeCompare(b.key));
      for (const group of list) {
        group.models.sort((a, b) => String(a.label).localeCompare(String(b.label)));
        group.label = `${group.key}（${group.models.length}）`;
      }
      return list;
    });

    // 设置弹窗
    const showSettings = ref(false);

    // ==================== 双层提示词：人层（AstrBot 人格）+ AstrBot 状态 ====================
    // 「岗位」由后端 prompts.yml 提供（任务规则/输出格式），「人」由 AstrBot 人格提供。
    // 选人格后由后端生成/绑定配置档案；首次选中某人格要先给它建无工具副本 → 需要重启 AstrBot
    // （所以前端要显示"重启中…"并轮询状态），之后再切换是秒切。
    const settingsTab = ref('provider');          // 'provider' | 'persona'
    const personaOptions = ref([]);
    const personaSelection = ref(null);
    const personaBusy = ref(false);
    const personaMessage = ref('');
    const personaMessageKind = ref('info');   // 'info' | 'warn'
    const personaContract = ref('');          // 叠加在人格之上的运行契约（后端 prompts.yml）
    const personaName = ref('');              // 当前选中的 AstrBot 人格名（顶栏显示用）
    const personaDetail = ref(null);          // 「看人设全文」弹层数据
    const astrbotStatus = ref({ status: 'unknown', message: '' });

    const viewPersona = (persona) => {
      personaDetail.value = persona;
    };

    const loadPersonaConfig = async () => {
      try {
        const res = await astrBotApi.getPersonas();
        const data = res?.data || res || {};
        personaOptions.value = data.personas || [];
        personaSelection.value = data.selection || null;
        personaContract.value = data.contract || '';
        // 顶栏跟着显示当前人格名（没选人格时回退到助手名）
        personaName.value = personaSelection.value?.personaName || '';
      } catch (e) {
        personaMessage.value = '读取人格列表失败：' + (e.message || e);
      }
    };

    const refreshAstrBotStatus = async () => {
      try {
        const res = await astrBotApi.getStatus();
        astrbotStatus.value = { status: res?.status || 'unknown', message: res?.message || '' };
        // /status 里的 persona 是轻量视图（只有名字），就绪状态仍由 /personas 提供
        if (res?.persona) personaName.value = res.persona.personaName || '';
      } catch (e) {
        astrbotStatus.value = { status: 'offline', message: e.message || String(e) };
      }
    };

    const applyPersona = async (personaId) => {
      if (personaBusy.value) return;
      personaBusy.value = true;
      const willRestart = !!personaId && personaOptions.value.some(
        p => p.personaId === personaId && !p.cloneReady
      );
      personaMessageKind.value = 'info';
      personaMessage.value = willRestart
        ? '首次启用该人格：正在生成无工具副本并重启 AstrBot，约需 10–60 秒…'
        : '正在应用人格…';
      try {
        const res = await astrBotApi.selectPersona(personaId || '');
        personaSelection.value = res?.data || res?.selection || personaSelection.value;
        await loadPersonaConfig();
        await refreshAstrBotStatus();
        personaMessage.value = personaId
          ? `已启用「${personaId}」，摘要 / 分析 / 对话都会用这个人的说话方式`
          : '已恢复默认：不再指定人格，使用 AstrBot 默认配置';
      } catch (e) {
        personaMessageKind.value = 'warn';
        personaMessage.value = '启用失败：' + (e.message || e);
      } finally {
        personaBusy.value = false;
      }
    };

    const restartAstrBot = async () => {
      if (personaBusy.value) return;
      personaBusy.value = true;
      personaMessage.value = '正在重启 AstrBot…';
      try {
        await systemApi.stopAstrBot();
        await systemApi.startAstrBot();
        // 轮询直到就绪（后端启动 AstrBot 后端口就绪需要几秒到几十秒）
        for (let i = 0; i < 20; i++) {
          await new Promise(r => setTimeout(r, 3000));
          const res = await astrBotApi.getStatus();
          if (res?.status === 'online') break;
        }
        await refreshAstrBotStatus();
        await loadPersonaConfig();
        personaMessage.value = 'AstrBot 已重启完成';
      } catch (e) {
        personaMessage.value = '重启失败：' + (e.message || e);
      } finally {
        personaBusy.value = false;
      }
    };

    // TTS 角色选择
    const ttsCharacters = ref([]);
    const selectedTtsCharacter = ref(localStorage.getItem('tts_character') || '');
    
    // 提供商配置
    const initialProviders = () => [{
      name: 'siliconflow',
      apiKey: '',
      baseUrl: 'https://api.siliconflow.cn/v1',
      showApiKey: false
    }];
    const providers = ref(initialProviders());
    const currentProviderIndex = ref(0);
    const pendingModel = ref('');
    const providerBusy = ref(false);
    const settingsLoadError = ref('');
    let settingsEpoch = 0;
    let modelRequest = 0;
    const sessionModelKey = id => `astrbot_current_model_${props.userId}_${id}`;
    const rememberSessionModel = (model, id = currentConversationId.value) => {
      if (id && props.userId) localStorage.setItem(sessionModelKey(id), model);
    };
    let providerSnapshot = [];
    const rememberProviders = () => {
      providerSnapshot = providers.value.map(p => ({ ...p, showApiKey: false }));
    };
    rememberProviders();
    const providerNotice = ref('');
    // 与后端 AstrBotAdminConfigService.normalizeSourceId 一致。
    const sourceIdFor = name => (name || '').trim().toLowerCase().replace(/[^a-z0-9._-]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 40);
    const providerOptions = provider => {
      const id = sourceIdFor(provider?.name);
      return availableModels.value.filter(m => id && (m.id.toLowerCase().startsWith(id + '/') || m.provider?.toLowerCase() === id));
    };
    const preferredOptions = computed(() => {
      const first = providerOptions(currentProvider.value);
      return [...first, ...availableModels.value.filter(m => !first.includes(m))];
    });
    const chooseProvider = index => {
      if (providerBusy.value) return;
      currentProviderIndex.value = Math.max(0, Math.min(index, providers.value.length - 1));
      const options = providerOptions(currentProvider.value);
      pendingModel.value = options.find(m => m.id === llmModel.value)?.id || options[0]?.id || '';
      modelProviderFilter.value = options.length ? modelProviderKey(options[0]) : 'all';
      modelSearch.value = '';
      providerNotice.value = '';
    };
    const showAddProvider = ref(false);
    const newProviderName = ref('');
    
    // 当前选中的提供商
    const currentProvider = computed(() => {
      return providers.value[currentProviderIndex.value] || null;
    });

    /**
     * 过滤后的模型列表 —— 数据来自 AstrBot 自身配置（availableModels），而不是用户手输的清单。
     *
     * 改造前这里渲染的是 llmModels：它只在点击「获取模型列表」、且**必须在本对话框里填过
     * 提供商 API Key** 时才会被填充。于是 AstrBot 明明配了 27 个模型，面板却显示
     * 「暂无模型，请添加或获取模型列表」——AstrBot 4.28 升级后尤其容易被误判成"模型全丢了"。
     */
    const filteredModels = computed(() => {
      const keyword = modelSearch.value.trim().toLowerCase();
      const list = availableModels.value.map(m => ({
        id: m.id,
        name: m.label || m.id,
        fullName: m.fullName || m.id,
        provider: m.provider || '',
        modalities: m.modalities || [],
        astrbotEnabled: m.enabled !== false,
        // 「当前」标记：聊天选择器里正在用的模型
        current: currentModel.value === m.id,
      }));
      if (!keyword) return list;
      return list.filter(m =>
        (m.name || '').toLowerCase().includes(keyword)
        || (m.id || '').toLowerCase().includes(keyword)
        || (m.provider || '').toLowerCase().includes(keyword));
    });

    /** 当前选中的厂商选项卡（'all' = 全部） */
    const modelProviderFilter = ref('all');

    /** 模型的厂商 key：优先用后端给的 provider，其次取完整 ID 的第一段 */
    const modelProviderKey = (m) => {
      const raw = (m.provider || (m.fullName || '').split('/')[0] || '其他').toString().trim();
      return raw.toLowerCase();
    };

    /** 厂商选项卡：全部 + 各厂商（按数量降序） */
    const modelProviderTabs = computed(() => {
      const counts = new Map();
      for (const m of filteredModels.value) {
        const key = modelProviderKey(m);
        counts.set(key, (counts.get(key) || 0) + 1);
      }
      const tabs = [{ key: 'all', label: '全部', count: filteredModels.value.length }];
      for (const [key, count] of [...counts.entries()].sort((a, b) => b[1] - a[1])) {
        tabs.push({ key, label: key, count });
      }
      return tabs;
    });

    /** 当前厂商选项卡下的模型 */
    const visibleModels = computed(() => {
      if (modelProviderFilter.value === 'all') return filteredModels.value;
      return filteredModels.value.filter((m) => modelProviderKey(m) === modelProviderFilter.value);
    });

    // 搜索时回到「全部」，否则在某厂商页签下搜别的厂商会显示空
    watch(modelSearch, () => {
      if (modelProviderFilter.value !== 'all') modelProviderFilter.value = 'all';
    });

    /** 面板头部说明：数据来源与启用数量，避免"看不到模型"时无从判断 */
    const modelSourceLabel = computed(() => {
      if (modelLoading.value) return '读取中...';
      if (availableModels.value.length === 0) return 'AstrBot 未返回模型';
      const enabled = availableModels.value.filter(m => m.enabled !== false).length;
      return `${modelSource.value || 'AstrBot 配置'}：${availableModels.value.length} 个模型（已启用 ${enabled} 个）`;
    });

    // 添加提供商
    /**
     * 常见供应商预设：选一下就填 name + Base URL，避免手打地址填错。
     * 地址都按各家官方文档的「OpenAI 兼容」前缀写；OpenCode 的 Go/Console 是两个不同端点，
     * 填错就是 402/401（本会话真实踩过），所以单独列两项并在备注里写清楚。
     */
    const PROVIDER_PRESETS = [
      { key: 'opencode-go', label: 'OpenCode Go（$10/月订阅）', name: 'opencodego', baseUrl: 'https://opencode.ai/inference/go/v1',
        note: 'Go 订阅专用：聊天走 /go/v1/chat/completions，模型列表在 /go/v1/models。不要填 Console 的 /inference/openai/v1，那是按量付费余额，会报 402。' },
      { key: 'opencode-console', label: 'OpenCode Console（按量付费）', name: 'opencode', baseUrl: 'https://opencode.ai/inference/openai/v1',
        note: '按量付费（用 Console 余额）。订的是 Go 却填这个地址会 402（余额为空），Go 请选上一项。' },
      { key: 'deepseek', label: 'DeepSeek', name: 'deepseek', baseUrl: 'https://api.deepseek.com/v1' },
      { key: 'siliconflow', label: '硅基流动 SiliconFlow', name: 'siliconflow', baseUrl: 'https://api.siliconflow.cn/v1' },
      { key: 'openai', label: 'OpenAI', name: 'openai', baseUrl: 'https://api.openai.com/v1' },
      { key: 'openrouter', label: 'OpenRouter', name: 'openrouter', baseUrl: 'https://openrouter.ai/api/v1' },
      { key: 'moonshot', label: '月之暗面 Kimi', name: 'moonshot', baseUrl: 'https://api.moonshot.cn/v1' },
      { key: 'zhipu', label: '智谱 GLM', name: 'zhipu', baseUrl: 'https://open.bigmodel.cn/api/paas/v4' },
      { key: 'dashscope', label: '阿里百炼 Qwen', name: 'dashscope', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1' },
      { key: 'volcengine', label: '火山方舟', name: 'volcengine', baseUrl: 'https://ark.cn-beijing.volces.com/api/v3' },
      { key: 'hunyuan', label: '腾讯混元', name: 'hunyuan', baseUrl: 'https://api.hunyuan.cloud.tencent.com/v1' },
      { key: 'qianfan', label: '百度千帆', name: 'qianfan', baseUrl: 'https://qianfan.baidubce.com/v2' },
      { key: 'spark', label: '讯飞星火', name: 'spark', baseUrl: 'https://spark-api-open.xf-yun.com/v1' },
      { key: 'groq', label: 'Groq', name: 'groq', baseUrl: 'https://api.groq.com/openai/v1' },
      { key: 'xai', label: 'xAI Grok', name: 'xai', baseUrl: 'https://api.x.ai/v1' },
      { key: 'mistral', label: 'Mistral', name: 'mistral', baseUrl: 'https://api.mistral.ai/v1' },
      { key: 'gemini-openai', label: 'Gemini（OpenAI 兼容）', name: 'gemini', baseUrl: 'https://generativelanguage.googleapis.com/v1beta/openai' },
      { key: 'ollama', label: '本机 Ollama', name: 'ollama', baseUrl: 'http://127.0.0.1:11434/v1',
        note: 'AstrBot 与 Ollama 在同一台机器时可用；内网其它机器请填它的 http://IP:11434/v1。' }
    ];

    const newProviderPreset = ref('');
    const newProviderBaseUrl = ref('');
    const newProviderBaseUrlPreview = computed(() => newProviderBaseUrl.value || '');
    const onNewProviderPresetChange = () => {
      const preset = PROVIDER_PRESETS.find(p => p.key === newProviderPreset.value);
      if (!preset) return;
      newProviderName.value = preset.name;
      newProviderBaseUrl.value = preset.baseUrl;
    };

    /** 编辑区：按当前 Base URL 反查预设，供下拉回显 */
    const editPreset = computed(() => {
      const url = (currentProvider.value && currentProvider.value.baseUrl || '').trim().replace(/\/+$/, '');
      return PROVIDER_PRESETS.find(p => p.baseUrl.replace(/\/+$/, '') === url) || null;
    });
    const editPresetKey = computed({
      get: () => (editPreset.value ? editPreset.value.key : ''),
      set: (key) => {
        const preset = PROVIDER_PRESETS.find(p => p.key === key);
        const target = currentProvider.value;
        if (!preset || !target) return;
        target.baseUrl = preset.baseUrl;
        if (!target.name) target.name = preset.name;
      }
    });
    const baseUrlHint = computed(() => {
      const provider = currentProvider.value || {};
      const url = String(provider.baseUrl || '');
      if (/opencode\.ai\/inference\/openai\/v1/.test(url) && /go/i.test(provider.name || '')) {
        return '注意：这是 OpenCode Console（按量付费）地址，Go 订阅会 402；请改成 https://opencode.ai/inference/go/v1';
      }
      if (editPreset.value && editPreset.value.note) return editPreset.value.note;
      return '';
    });

    const addProvider = () => {
      if (providerBusy.value) return;
      const name = newProviderName.value.trim();
      if (!name) return;
      const duplicate = providers.value.findIndex(p => sourceIdFor(p.name) === sourceIdFor(name));
      if (duplicate >= 0) {
        chooseProvider(duplicate);
        showToast('该提供商已存在，已切换到对应配置', 'warning');
        return;
      }
      providers.value.push({
        name,
        apiKey: '',
        baseUrl: newProviderBaseUrl.value || '',
        showApiKey: false
      });
      chooseProvider(providers.value.length - 1);
      newProviderName.value = '';
      newProviderBaseUrl.value = '';
      newProviderPreset.value = '';
      showAddProvider.value = false;
    };

    // 删除提供商
    const removeProvider = (index) => {
      if (providerBusy.value) return;
      if (providers.value.length <= 1) {
        showToast('至少保留一个提供商', 'error');
        return;
      }
      const active = currentProvider.value;
      delete providerModels.value[providers.value[index].name];
      providers.value.splice(index, 1);
      chooseProvider(active && providers.value.includes(active) ? providers.value.indexOf(active) : index);
    };

    // 合并 AstrBot API 和用户设置面板中已配置的模型
    const mergeModels = (apiModels, configuredModels) => {
      const set = new Set();
      for (const m of apiModels) {
        if (m) set.add(m);
      }
      for (const m of configuredModels) {
        if (m) set.add(m);
      }
      return Array.from(set);
    };

    /** 没有有效选择时的兜底：优先 llmModel（仍在列表里），否则第一个启用模型 */
    const applyDefaultModel = (models) => {
      const preferred = (llmModel.value && models.find(m => m.id === llmModel.value))
        ? llmModel.value
        : (models[0] ? models[0].id : '');
      if (preferred && currentModel.value !== preferred) {
        logger.info('模型回退:', currentModel.value || '(空', '→', preferred);
        currentModel.value = preferred;
        rememberSessionModel(preferred);
      }
    };

    // 从后端 /api/astrbot/models 获取模型列表（后端优先读 cmd_config.json）
    const loadAvailableModels = async () => {
      const request = ++modelRequest;
      modelLoading.value = true;
      modelError.value = '';
      try {
        // 后端返回: { status, models, count, source?, message? }
        //   models 元素: { id(完整provider_id), name(友好显示名), enabled, provider, modalities?, maxContextTokens? }
        let astrbotModels = [];
        try {
          const res = await astrBotApi.getModels();
          if (request !== modelRequest) return;
          if (res && res.status === 'error') {
            const msg = res.message || 'AstrBot 返回错误';
            throw new Error(msg);
          }
          const models = res && Array.isArray(res.models) ? res.models : [];
          modelSource.value = res && res.source ? res.source : '';

          // 只取 enabled=true 的模型，和 AstrBot WebUI 表现一致
          const enabledModels = models.filter(m => m?.id && m.enabled !== false);

          // 转成前端下拉框需要的 { id, label, modalities, maxContextTokens } 格式
          astrbotModels = enabledModels.map(m => {
            if (!m || !m.id) return null;
            const label = m.name || m.id;
            return {
              id: m.id,
              label,
              fullName: m.fullName || m.id,
              modalities: m.modalities || [],
              maxContextTokens: m.maxContextTokens || 0,
              provider: m.provider || '',
              enabled: m.enabled !== false
            };
          }).filter(Boolean);

          if (astrbotModels.length === 0) {
            modelError.value = 'AstrBot 中未启用任何模型，请先在 AstrBot WebUI 开启模型';
          } else {
            // ========== 默认选中策略 ==========
            // 优先级：1) 已恢复的 currentModel（必须在可用列表中才有效）
            //         2) 用户已保存的 llmModel（必须在可用列表中才有效）
            //         3) 第一个已启用的模型

            const currentInList = currentModel.value && astrbotModels.find(m => m.id === currentModel.value);

            if (currentInList) {
              // 情况1：已恢复的模型在可用列表中 → 保持不变
              // 无需操作
            } else if (currentModel.value) {
              // 情况2：只存了裸模型名（旧版 localStorage 的写法），而 AstrBot 注入来源后
              // id 变成 `<source>/<model>` —— 先按后缀/显示名找回来，别直接换成"第一个模型"，
              // 那会让用户明明选了 A 却悄悄开始用 B。
              const suffixMatch = astrbotModels.find(m =>
                m.id.endsWith('/' + currentModel.value) || m.label === currentModel.value);
              if (suffixMatch) {
                logger.info('模型 id 归一化:', currentModel.value, '→', suffixMatch.id);
                currentModel.value = suffixMatch.id;
                rememberSessionModel(suffixMatch.id);
              } else {
                applyDefaultModel(astrbotModels);
              }
            } else {
              // 情况3：没有任何选择 → 用 llmModel 或第一个启用模型
              applyDefaultModel(astrbotModels);
            }
          }
        } catch (e) {
          if (request !== modelRequest) return;
          logger.warn('AstrBot 模型接口请求失败:', e.message);
          const raw = (e.message || '未知错误').toString();
          let tip = raw;
          if (/401|403|未授权|Unauthorized/i.test(raw)) {
            tip = 'AstrBot API Key 无效，请在「设置」→「AstrBot API Key」填写正确的 Key';
          } else if (/Connection refused|ECONNREFUSED|无法连接|Not Found|404/i.test(raw)) {
            tip = 'AstrBot 未启动或端口 6185 不可达，请先启动 AstrBot';
          } else if (/timeout|超时/i.test(raw)) {
            tip = 'AstrBot 请求超时，请检查 AstrBot 是否正常运行';
          } else {
            tip = raw.replace(/^获取模型列表失败:\s*/, '');
          }
          modelError.value = tip;
        }

        availableModels.value = astrbotModels;
        if (!astrbotModels.some(m => m.id === pendingModel.value)) {
          const options = providerOptions(currentProvider.value);
          pendingModel.value = options.find(m => m.id === llmModel.value)?.id || options[0]?.id || '';
        }
      } finally {
        if (request === modelRequest) modelLoading.value = false;
      }
    };

    // 刷新模型：仅重新调 AstrBot API
    const refreshAvailableModels = async () => {
      await loadAvailableModels();
    };

    // 切换当前模型：同步保存到后端作为默认模型（持久化）
    const onCurrentModelChange = async (m = currentModel.value) => {
      if (!m || providerBusy.value) return;
      const epoch = settingsEpoch;
      const conversation = currentConversationId.value;
      providerBusy.value = true;
      try {
        const res = await astrBotApi.setModel(m);
        if (epoch !== settingsEpoch) return;
        if (res?.status !== 'ok') throw new Error(res?.message || '默认模型未保存');
        llmModel.value = pendingModel.value = m;
        if (conversation === currentConversationId.value) currentModel.value = m;
        rememberSessionModel(m, conversation);
        providerNotice.value = '默认模型已保存 · ' + m;
        showToast(providerNotice.value, 'success');
      } catch (e) {
        if (epoch !== settingsEpoch) return;
        providerNotice.value = e.message || '保存模型选择失败';
        showToast(providerNotice.value, 'error');
      } finally {
        if (epoch === settingsEpoch) providerBusy.value = false;
      }
    };

    const onModelPicked = async modelId => {
      if (modelId) return onCurrentModelChange(modelId);
      currentModel.value = '';
      if (currentConversationId.value) localStorage.removeItem(sessionModelKey(currentConversationId.value));
    };

    // 从提供商拉取模型列表：必须走服务端。
    // 前端只拿到掩码后的 apiKey（sk-4****100e），拿它当 Bearer 必然 401——
    // 这就是「刷新后获取不到模型」的根因；真实密钥只在服务端，且拉取结果要持久化。
    const fetchModels = async () => {
      const provider = currentProvider.value;
      if (!provider || providerBusy.value) return;
      if (!provider.apiKey?.trim() || !provider.baseUrl?.trim()) {
        providerNotice.value = '此处未保存提供商密钥。可直接应用上方已有模型，或填写密钥并保存配置后再拉取。';
        showToast(providerNotice.value, 'warning');
        return;
      }
      if (provider.name !== provider.savedName || provider.baseUrl !== provider.savedUrl || provider.apiKey !== provider.savedMask) {
        providerNotice.value = '请先点击保存配置，再拉取该提供商的模型。';
        showToast(providerNotice.value, 'warning');
        return;
      }
      const epoch = settingsEpoch;
      providerBusy.value = true;
      try {
        const result = await userApi.fetchProviderModels(provider.name);
        if (epoch !== settingsEpoch) return;
        if (result?.status !== 'ok') throw new Error(result?.message || '拉取失败');
        const models = result.models || [];
        // 上游原始模型 ID 尚未在 AstrBot 登记，不加入聊天选择器。
        providerModels.value = { ...providerModels.value, [provider.name]: { url: provider.baseUrl, models } };
        providerNotice.value = models.length
          ? '已拉取 ' + models.length + ' 个模型。点击保存配置同步到 AstrBot，然后选择默认模型。'
          : '提供商没有返回模型，请核对地址及列表权限。';
        showToast(providerNotice.value, models.length ? 'success' : 'warning');
      } catch (e) {
        if (epoch !== settingsEpoch) return;
        providerNotice.value = e.message || '拉取失败';
        showToast(providerNotice.value, 'error');
      } finally {
        if (epoch === settingsEpoch) providerBusy.value = false;
      }
    };

    // 复制模型名称
    const copyModelName = async (name) => {
      try {
        await navigator.clipboard.writeText(name);
        showToast('已复制到剪贴板', 'success');
      } catch (error) {
        showToast('复制失败', 'error');
      }
    };

    /**
     * 设为当前模型：同时更新「本次会话的选择」与「默认模型」，
     * 否则点了按钮聊天选择器不会跟着变（面板显示的和实际用的会不一致）。
     */
    const setAsCurrentModel = modelId => onCurrentModelChange(modelId);

    // 加载设置 - 只从后端获取（掩码值填入输入框，提交时原样返回后端判断是否更新）
    const loadSettings = async () => {
      const epoch = settingsEpoch;
      providerBusy.value = true;
      try {
        const response = await userApi.getSettings(props.userId);
        if (epoch !== settingsEpoch) return;
        if (!response || response.status === 'error') throw new Error(response?.message || '读取设置失败');
        const data = response.data || response;
        if (!Array.isArray(data.providers)) throw new Error('未读到提供商列表，请重试');
        const retry = !!settingsLoadError.value;
        settingsLoadError.value = '';
        botName.value = data.botName || 'AstrBot 助手';
        astrbotApiKey.value = data.astrbotApiKey || '';
        llmModel.value = data.llmModel || '';
        llmModels.value = Array.isArray(data.llmModels) ? data.llmModels : [];
        providers.value = data.providers.length ? data.providers.map(p => ({
          name: p.name || 'default',
          apiKey: p.apiKey || '',
          savedName: p.name || 'default',
          savedUrl: p.baseUrl || '',
          savedMask: p.apiKey || '',
          baseUrl: p.baseUrl || '',
          showApiKey: false
        })) : initialProviders();
        rememberProviders();
        if (retry && !currentConversationId.value) applyDefaultModel(availableModels.value);
      } catch (error) {
        if (epoch !== settingsEpoch) return;
        settingsLoadError.value = error.message || '读取设置失败';
        logger.error('加载用户设置失败:', error);
      } finally {
        if (epoch === settingsEpoch) {
          providerBusy.value = false;
          const selected = providers.value.findIndex(p => providerOptions(p).some(m => m.id === llmModel.value));
          chooseProvider(Math.max(0, selected));
        }
      }
    };
    
    // 保存设置 - 保存到后端
    const isDeepSeek = computed(() => currentProvider.value?.name.trim().toLowerCase() === 'deepseek'
      && /^https:\/\/api\.deepseek\.com(?:\/v1)?\/?$/i.test(currentProvider.value?.baseUrl.trim()));
    const enableDeepSeek = async () => {
      if (!isDeepSeek.value || !currentProvider.value.apiKey.trim()) return;
      const epoch = settingsEpoch;
      if (!await saveSettings(['deepseek-flash']) || epoch !== settingsEpoch) return;
      const id = 'deepseek/deepseek-flash';
      if (!availableModels.value.some(m => m.id === id)) {
        providerNotice.value = '已同步配置，暂未发现启用的 DeepSeek Flash。请在 AstrBot 启用模型后刷新。';
        return;
      }
      await setAsCurrentModel(id);
    };
    const saveSettings = async (requestedModels = null) => {
      if (providerBusy.value || settingsLoadError.value) return;
      const epoch = settingsEpoch;
      let savedLocally = false;
      providerBusy.value = true;
      try {
        const names = new Set();
        const entries = providers.value.map(p => {
          const name = p.name.trim();
          const baseUrl = p.baseUrl.trim();
          const apiKey = p.apiKey.trim();
          const sourceId = sourceIdFor(name);
          if (!sourceId || names.has(sourceId)) throw new Error('请填写可区分的提供商 ID，建议使用英文或数字');
          names.add(sourceId);
          if (apiKey && !baseUrl) throw new Error('请填写 ' + name + ' 的 API 地址');
          if (p.savedMask && (apiKey === p.savedMask || !apiKey) && (name !== p.savedName || baseUrl !== p.savedUrl)) {
            throw new Error('更换提供商 ID 或地址后，请重新填写对应的 API Key');
          }
          return { name, apiKey: apiKey || p.savedMask || '', baseUrl };
        });
        const entry = entries[currentProviderIndex.value];
        const res = await userApi.saveSettings({ botName: botName.value, providers: entries });
        if (epoch !== settingsEpoch) return;
        if (res?.status !== 'ok' || !res.data) throw new Error(res?.message || '账号设置保存失败');
        const savedEntries = res.data.providers;
        if (!Array.isArray(savedEntries) || savedEntries.length !== entries.length ||
            entries.some((p, i) => p.name !== savedEntries[i]?.name || p.baseUrl !== savedEntries[i]?.baseUrl)) {
          throw new Error('返回的提供商配置与提交内容不一致，请重新读取设置后核实');
        }
        savedLocally = true;
        for (const [i, p] of providers.value.entries()) {
          const saved = savedEntries[i];
          if (entries[i].apiKey && entries[i].apiKey !== p.savedMask) {
            p.needsSync = true;
            delete providerModels.value[p.savedName];
          }
          Object.assign(p, { savedMask: saved.apiKey || '', savedName: saved.name, savedUrl: saved.baseUrl,
            name: saved.name, apiKey: saved.apiKey || '', baseUrl: saved.baseUrl, showApiKey: false });
        }
        rememberProviders();
        const pending = entry && providerModels.value[entry.name];
        const models = requestedModels || (pending?.url === entry?.baseUrl ? pending?.models || [] : []);
        let notice = '账号设置已保存。未填写密钥，AstrBot 原有配置保持不变。';
        if (entry?.baseUrl && entry.apiKey) {
          providerNotice.value = '账号设置已保存，正在同步到 AstrBot…';
          currentProvider.value.needsSync = true;
          if (requestedModels) providerModels.value[entry.name] = { url: entry.baseUrl, models };
          rememberProviders();
          const sync = await userApi.injectProvider({
            provider: { id: entry.name, baseUrl: entry.baseUrl }, models
          });
          if (epoch !== settingsEpoch) return;
          if (sync?.status !== 'ok' || !sync?.data?.id) throw new Error(sync?.message || '请检查连接');
          currentProvider.value.needsSync = false;
          rememberProviders();
          delete providerModels.value[entry.name];
          notice = '账号设置已保存，已同步到 AstrBot，新增 ' + (sync.data.modelsAdded?.length || 0) + ' 个模型';
          await loadAvailableModels();
          if (epoch !== settingsEpoch) return;
          if (modelError.value) notice += '。模型列表未更新，请从 AstrBot 刷新';
        }
        const pendingNames = providers.value.filter(p => p.needsSync || providerModels.value[p.name]?.models?.length).map(p => p.name);
        if (pendingNames.length) notice += '。请切换到 ' + pendingNames.join('、') + ' 并点击「保存配置」完成同步';
        providerNotice.value = notice;
        showToast(notice, pendingNames.length ? 'warning' : 'success');
        return true;
      } catch (error) {
        if (epoch !== settingsEpoch) return;
        providerNotice.value = (savedLocally ? '账号设置已保存，AstrBot 同步失败。点击「保存配置」可重试。' : '') + (error.message || '保存失败');
        showToast(providerNotice.value, 'error');
      } finally {
        if (epoch === settingsEpoch) providerBusy.value = false;
      }
    };

    /**
     * 自定义模型：AstrBot 配置里没有、但想临时指定的模型名。
     * 只加进当前会话的可用列表并设为当前模型，不写回 AstrBot 配置。
     */
    const addModel = () => {
      const name = newModelName.value.trim();
      if (!name) return;
      if (availableModels.value.some(m => m.id === name || m.fullName === name)) {
        showToast('该模型已在列表中', 'error');
        return;
      }
      availableModels.value.push({ id: name, label: name, fullName: name, provider: '自定义', enabled: true });
      currentModel.value = name;
      newModelName.value = '';
      showCustomModel.value = false;
      showToast(`已添加并切换为 ${name}（仅本次会话可用，未写入 AstrBot 配置）`, 'success');
    };

    // 删除模型
    /**
     * 从列表里移除：只可能是「自定义模型」加进来的临时项
     * （AstrBot 配置里的模型只能去 AstrBot WebUI 增删）。
     * 目前面板已不再提供删除按钮，这里保留给自定义项使用。
     */
    const removeModel = (model) => {
      availableModels.value = availableModels.value.filter(
        m => m.id !== model && m.fullName !== model);
      if (currentModel.value === model) {
        currentModel.value = availableModels.value[0]?.id || '';
      }
    };
    
    // 关闭设置
    const closeSettings = () => {
      if (providerBusy.value) return;
      providers.value = providerSnapshot.map(p => ({ ...p }));
      providerModels.value = {};
      showAddProvider.value = false;
      chooseProvider(currentProviderIndex.value);
      showSettings.value = false;
    };

    // 打开设置时按当前标签页刷新数据（人格页要拉 AstrBot 状态与人格列表）
    const openSettings = async () => {
      showSettings.value = true;
      const index = providers.value.findIndex(p => providerOptions(p).some(m => m.id === llmModel.value));
      chooseProvider(index < 0 ? currentProviderIndex.value : index);
      if (settingsTab.value === 'persona') {
        await loadPersonaConfig();
        await refreshAstrBotStatus();
      }
    };

    const switchSettingsTab = async (tab) => {
      settingsTab.value = tab;
      if (tab === 'persona') {
        await loadPersonaConfig();
        await refreshAstrBotStatus();
      }
    };
    
    // 头像加载错误处理
    const handleBotAvatarError = () => {
      botAvatar.value = 'https://q.qlogo.cn/headimg_dl?dst_uin=0&spec=100';
    };
    
    // 头像文件上传处理
    const handleBotAvatarUpload = async (event) => {
      const file = event.target.files[0];
      if (file) {
        try {
          const response = await userApi.uploadAvatar(file, 'bot');
          const avatarUrl = response?.url || response?.avatarUrl;
          if (avatarUrl) {
            botAvatar.value = avatarUrl;
          } else {
            logger.error('头像上传失败:', response?.message || '未知错误');
            // 降级为本地预览
            const reader = new FileReader();
            reader.onload = (e) => {
              botAvatar.value = e.target.result;
            };
            reader.readAsDataURL(file);
          }
        } catch (error) {
          logger.error('头像上传失败:', error);
          // 降级为本地预览
          const reader = new FileReader();
          reader.onload = (e) => {
            botAvatar.value = e.target.result;
          };
          reader.readAsDataURL(file);
        }
      }
    };

    // AstrBot 旧接口允许 HTTP 200 携带业务错误，只有成功的内容才能更新当前对话。
    const conversationData = response => {
      if (!response || response.status === 'error') throw new Error(response?.message || '未收到对话数据');
      return response.data !== undefined ? response.data : response;
    };

    // 加载对话列表
    const loadConversations = async () => {
      const seq = ++conversationsRequestSeq;
      const scope = snapshotConversationScope();
      conversationsLoading.value = true;
      conversationsError.value = '';
      try {
        const query = {};
        if (props.groupId) {
          query.groupId = props.groupId;
          query.selfQq = props.selfQq || '';
        }
        const response = await astrBotApi.getConversations(query);
        // 兼容多种响应结构：直接数组、{ data: [...] }、{ status: 'ok', data: [...] }
        const list = conversationData(response);
        if (!Array.isArray(list)) throw new Error('对话列表格式异常');
        if (seq !== conversationsRequestSeq || !isConversationScopeCurrent(scope)) return;
        conversations.value = list;
      } catch (error) {
        if (seq !== conversationsRequestSeq || !isConversationScopeCurrent(scope)) return;
        logger.error('加载对话列表失败:', error);
        // 初次失败：显示错误态而不是空态；已有成功列表：保留旧记录并明确标注刷新失败。
        conversationsError.value = '对话历史加载失败，请检查网络后重试。';
      } finally {
        if (seq === conversationsRequestSeq && isConversationScopeCurrent(scope)) {
          conversationsLoading.value = false;
        }
      }
    };

    // 加载特定对话的消息
    const loadConversation = async (conversationId, expectedScope = null) => {
      const scope = expectedScope || snapshotConversationScope();
      if (!isConversationScopeCurrent(scope)) return false;
      const loadSeq = ++conversationLoadSeq;
      const active = () => loadSeq === conversationLoadSeq && isConversationScopeCurrent(scope);
      if (!conversationId || conversationId === 'null' || conversationId === 'undefined') {
        if (!active()) return false;
        currentConversationId.value = null;
        currentConversationTitle.value = '';
        messages.value = [];
        forgetCurrentConversation();
        isLoading.value = false;
        showToast('请选择或新建一个对话', 'warning');
        return false;
      }
      dismissConversationError();
      // 选中会话后先收起历史浮层：即使读取失败，主消息区的错误与重试也不会被浮层遮住。
      showConversationList.value = false;
      try {
        isLoading.value = true;

        const convData = await astrBotApi.getConversation(conversationId, props.groupId ? props.selfQq : undefined);
        if (!active()) return false;
        const conv = conversationData(convData);
        if (!conv?.conversationId || conv.conversationId !== conversationId) throw new Error('对话与请求不一致');
        const nextTitle = conv.title || '新对话';

        const msgData = await astrBotApi.getConversationMessages(conversationId, 0, 50, props.groupId ? props.selfQq : undefined);
        if (!active()) return false;
        const msgList = conversationData(msgData);
        if (!Array.isArray(msgList)) throw new Error('对话消息格式异常');
        const nextMessages = msgList.map(msg => ({
          text: msg.content,
          sender: msg.role === 'USER' ? (props.userNickname || '我') : 'AstrBot',
          isSelf: msg.role === 'USER',
          time: new Date(msg.timeCreated)
        }));

        currentConversationTitle.value = nextTitle;
        messages.value = nextMessages;
        currentConversationId.value = conversationId;
        rememberCurrentConversation(conversationId);
        showConversationList.value = false;

        // ========== 会话级模型恢复 ==========
        // 切换会话时，恢复该会话上次使用的模型
        const sessionSavedModel = localStorage.getItem(sessionModelKey(conversationId));
        const candidateModel = sessionSavedModel || llmModel.value;

        if (candidateModel) {
          // 检查候选模型是否在可用列表中（避免恢复到已禁用的模型）
          const inList = availableModels.value.length > 0
            ? availableModels.value.find(m => m.id === candidateModel)
            : true; // 列表还没加载完，先恢复，等 loadAvailableModels 再校验
          if (inList || availableModels.value.length === 0) {
            currentModel.value = candidateModel;
          } else {
            applyDefaultModel(availableModels.value);
          }
        }

        nextTick(() => {
          if (active()) scrollToBottom();
        });
        return true;
      } catch (error) {
        if (!active()) return false;
        const msg = error?.message || '';
        if (msg.includes('对话不存在') && (!currentConversationId.value || currentConversationId.value === conversationId)) {
          // 对话已失效，清空当前对话并提示用户新建
          logger.warn('当前对话已失效:', conversationId);
          currentConversationId.value = null;
          currentConversationTitle.value = '';
          messages.value = [];
          forgetCurrentConversation();
          showToast('当前对话已失效，请新建对话', 'warning');
        } else {
          logger.error('加载对话失败:', error);
          // 在两次读取都成功前不会覆盖当前标题/消息，因此这里只需保留现场并给出可重试入口。
          conversationError.value = '对话加载失败，已保留当前对话。请检查网络后重试。';
          retryConversationError = () => loadConversation(conversationId);
        }
        return false;
      } finally {
        if (active()) isLoading.value = false;
      }
    };

    // 创建新对话（可选传入自定义标题，用于 AI 分析场景带群名）
    const createNewConversation = async (titleOverride = null, expectedScope = null) => {
      const scope = expectedScope || snapshotConversationScope();
      if (!isConversationScopeCurrent(scope)) return null;
      // 模板按钮不传参；若收到 DOM 事件等非字符串值，不能把它当作标题序列化进请求体。
      const customTitle = typeof titleOverride === 'string' && titleOverride.trim() ? titleOverride.trim() : null;
      dismissConversationError();
      try {
        const request = {};
        if (props.groupId) request.groupId = props.groupId;
        if (props.groupId && props.selfQq) request.selfQq = props.selfQq;
        if (props.userId) request.userId = props.userId;
        if (props.userNickname) request.userNickname = props.userNickname;
        if (customTitle) request.title = customTitle;

        const response = await astrBotApi.createConversation(request);
        if (!isConversationScopeCurrent(scope)) return null;
        const newConv = conversationData(response);
        if (newConv?.conversationId) {
          conversations.value.unshift(newConv);
          currentConversationId.value = newConv.conversationId;
          if (availableModels.value.length) applyDefaultModel(availableModels.value);
          currentConversationTitle.value = String(newConv.title || customTitle || '新对话');
          messages.value = [];
          rememberCurrentConversation(newConv.conversationId);
          return newConv;
        } else {
          throw new Error('服务端未返回新对话信息');
        }
      } catch (error) {
        if (!isConversationScopeCurrent(scope)) return null;
        logger.error('创建新对话失败:', error);
        conversationError.value = '新建对话失败，当前页面内容未变。请检查网络后重试。';
        retryConversationError = () => createNewConversation(customTitle);
        return null;
      }
    };

    // 显示删除确认弹窗
    const showDeleteConfirm = (conversationId) => {
      conversationToDelete.value = conversationId;
      showConfirmDialog.value = true;
    };

    // 取消删除
    const cancelDelete = () => {
      showConfirmDialog.value = false;
      conversationToDelete.value = null;
    };

    // 确认删除
    const confirmDelete = async () => {
      const conversationId = conversationToDelete.value;
      if (!conversationId) return;
      const scope = snapshotConversationScope();
      if (!isConversationScopeCurrent(scope)) return;

      showConfirmDialog.value = false;
      isLoading.value = true;

      try {
        const response = await astrBotApi.deleteConversation(conversationId, props.groupId ? props.selfQq : undefined);
        if (!isConversationScopeCurrent(scope)) return;

        if (response?.status === 'ok' || response?.deleted === true) {
          // 从列表中移除
          const index = conversations.value.findIndex(c => c.conversationId === conversationId);
          if (index > -1) {
            conversations.value.splice(index, 1);
          }
          // 如果删除的是当前对话，清空当前对话
          if (currentConversationId.value === conversationId) {
            currentConversationId.value = null;
            currentConversationTitle.value = '';
            messages.value = [];
            forgetCurrentConversation();
          }
        } else {
          logger.error('API 返回错误:', response);
          showToast('删除失败: ' + (response?.message || '未知错误'), 'error');
        }
      } catch (error) {
        if (!isConversationScopeCurrent(scope)) return;
        logger.error('删除对话失败:', error);
        showToast('删除对话失败: ' + error.message, 'error');
      } finally {
        if (isConversationScopeCurrent(scope)) {
          isLoading.value = false;
          conversationToDelete.value = null;
        }
      }
    };

    // ===== 图片输入（选图 / 粘贴 → 带图提问）=====
    const pendingImage = ref(null);          // 待发送的图片 File
    const pendingImagePreview = ref('');     // 本地预览地址（objectURL）
    const imageInputRef = ref(null);
    const imageUploading = ref(false);
    const MAX_CHAT_IMAGE_BYTES = 10 * 1024 * 1024;

    const clearPendingImage = () => {
      if (pendingImagePreview.value) URL.revokeObjectURL(pendingImagePreview.value);
      pendingImagePreview.value = '';
      pendingImage.value = null;
    };

    const setPendingImage = (file) => {
      if (!file) return;
      if (!String(file.type || '').startsWith('image/')) {
        showToast('只能发送图片文件', 'warning');
        return;
      }
      if (file.size > MAX_CHAT_IMAGE_BYTES) {
        showToast(`图片过大（${(file.size / 1024 / 1024).toFixed(1)}MB），最大 10MB`, 'warning');
        return;
      }
      clearPendingImage();
      pendingImage.value = file;
      pendingImagePreview.value = URL.createObjectURL(file);
    };

    // ===== 拖放图片进输入区 =====
    // 此前输入区没有 drop 处理，浏览器默认行为是把 <img> 的 src 当文本插入，
    // 结果发出去的是「图片路径」，bot 既分析不了、又把文件地址留在对话里。
    const dropActive = ref(false);

    const onDropDragEnter = () => { dropActive.value = true; };
    const onDropDragLeave = () => { dropActive.value = false; };
    const onDropDragOver = (e) => { if (e && e.dataTransfer) e.dataTransfer.dropEffect = 'copy'; };

    const onDropImage = async (e) => {
      dropActive.value = false;
      if (isLoading.value || imageUploading.value) return;
      const dt = e && e.dataTransfer;
      if (!dt) return;

      // 1) 从系统拖入的真实文件
      const file = Array.from(dt.files || []).find((f) => String(f.type || '').startsWith('image/'));
      if (file) {
        setPendingImage(file);
        return;
      }

      // 2) 从页面/其它应用拖来的图片链接：text/html 里的 <img src>、uri-list 或纯文本
      let url = '';
      const html = dt.getData('text/html');
      if (html) {
        const m = /<img[^>]+src=["']([^"']+)["']/i.exec(html);
        if (m) url = m[1];
      }
      if (!url) {
        url = (dt.getData('text/uri-list') || '')
          .split('\n')
          .map((s) => s.trim())
          .find((s) => s && !s.startsWith('#')) || '';
      }
      if (!url) url = (dt.getData('text/plain') || '').trim();
      if (!url) return;

      if (!url.startsWith('/') && !/^https?:\/\//i.test(url)) {
        // 本地磁盘路径（file:// 或 D:/...）浏览器不让读，明确提示比默默插入路径好
        showToast('无法读取本地文件路径，请用「图片」按钮选择，或从页面中拖动图片', 'warning');
        return;
      }

      // 页面跑在 5173，而群聊图片地址是 http://localhost:8081/images/...
      // 直接 fetch 属于跨域，会被 CORS 拦掉。这里把「指向后端的绝对地址」还原成
      // 相对路径，交给 Vite 的 /images、/uploads 代理（生产环境同源，同样成立）。
      try {
        const parsed = new URL(url, window.location.origin);
        const backendHosts = ['localhost', '127.0.0.1'];
        const isBackend = backendHosts.includes(parsed.hostname) && parsed.port === '8081';
        if (parsed.origin === window.location.origin || isBackend) {
          url = parsed.pathname + parsed.search;
        }
      } catch {
        // URL 解析失败就按原样试
      }

      try {
        const resp = await fetch(url, { credentials: 'include' });
        if (!resp.ok) throw new Error('HTTP ' + resp.status);
        const blob = await resp.blob();
        if (!String(blob.type || '').startsWith('image/')) {
          showToast('拖入的内容不是图片', 'warning');
          return;
        }
        const ext = (blob.type.split('/')[1] || 'png').replace('jpeg', 'jpg');
        setPendingImage(new File([blob], '拖入图片.' + ext, { type: blob.type }));
      } catch (err) {
        logger.warn('拖入图片读取失败:', err);
        showToast('无法读取拖入的图片（可能受跨域限制），请改用「图片」按钮选择', 'error');
      }
    };

    const triggerImagePick = () => {
      if (isLoading.value || imageUploading.value) return;
      imageInputRef.value?.click();
    };

    const onImagePicked = (e) => {
      const file = e?.target?.files?.[0];
      if (e?.target) e.target.value = '';   // 允许重复选同一张
      if (file) setPendingImage(file);
    };

    /** 直接粘贴图片（Ctrl+V） */
    const onPasteImage = (e) => {
      const items = e?.clipboardData?.items;
      if (!items) return;
      for (const it of items) {
        if (it.kind === 'file' && String(it.type || '').startsWith('image/')) {
          const file = it.getAsFile();
          if (file) {
            e.preventDefault();
            setPendingImage(file);
            return;
          }
        }
      }
    };

    // 发送消息
    const sendMessage = async () => {
      const text = inputMessage.value.trim();
      if ((!text && !pendingImage.value) || isLoading.value) return;
      const scope = snapshotConversationScope();
      if (!isConversationScopeCurrent(scope)) return;
      const userMessage = text || '（图片）';
      const imageFile = pendingImage.value;
      const imagePreview = pendingImagePreview.value;

      messages.value.push({
        text: userMessage,
        sender: props.userNickname || '我',
        isSelf: true,
        time: new Date(),
        imagePreview: imagePreview || null   // 预览地址转交给气泡持有
      });

      inputMessage.value = '';
      pendingImage.value = null;
      pendingImagePreview.value = '';
      isLoading.value = true;
      nextTick(() => scrollToBottom());

      try {
        const request = { message: userMessage };
        if (currentConversationId.value) request.conversationId = currentConversationId.value;
        if (props.groupId) request.groupId = props.groupId;
        if (props.selfQq) request.selfQq = props.selfQq;
        if (props.userId) request.userId = props.userId;
        if (props.userNickname) request.userNickname = props.userNickname;
        if (useKb.value && props.groupId) request.useKb = true;
        // 模型选择：本次会话显式选择 -> 使用该模型；否则传 'default' 由后端按用户默认模型处理
        request.model = currentModel.value || 'default';

        // 带图：图片字节直接交给后端（后端落 uploads/chat-tmp/ 后交 AstrBot 转 attachment）
        // 不走 /messages/upload —— 那条链路依赖 MinIO，本机未启动会失败
        let response;
        if (imageFile) {
          imageUploading.value = true;
          try {
            response = await astrBotApi.sendMessageWithImage({
              file: imageFile,
              useKb: request.useKb,
              message: userMessage,
              conversationId: request.conversationId,
              groupId: request.groupId,
              selfQq: request.selfQq,
              userQq: request.userQq,
              userNickname: request.userNickname,
              model: request.model
            });
          } finally {
            if (isConversationScopeCurrent(scope)) imageUploading.value = false;
          }
        } else {
          response = await astrBotApi.sendMessage(request);
        }
        if (!isConversationScopeCurrent(scope)) return;
        if (response) {
          if (response.kbStatus) {
            messages.value.push({ text: response.data, sender: '系统', isSystem: true, isSelf: false, time: new Date() });
            return;
          }
          if (response.conversationId) {
            currentConversationId.value = response.conversationId;
            rememberCurrentConversation(response.conversationId);
          }
          // 后端带图时可能自动切换到支持图片的模型，明确告知用户
          if (response.modelSwitched) {
            showToast(`当前模型不支持图片，已自动改用 ${response.modelUsed}`, 'info');
          }
          // 使用独立的过滤模块处理响应
          const replyText = processAstrBotResponse(response);
          const citations = Array.isArray(response.citations) ? response.citations : [];
          messages.value.push({
            text: replyText,
            sender: 'AstrBot',
            isSelf: false,
            time: new Date(),
            citations
          });
          if (citations.length) {
            showToast(`已引用 ${citations.length} 条群记录`, 'success');
          }
          // 扣费成功：轻量提示
          if (typeof response.cost === 'number' && typeof response.balance === 'number') {
            showCreditHintBriefly(response.cost, response.balance, response.billing);
          }
        }
      } catch (error) {
        if (!isConversationScopeCurrent(scope)) return;
        logger.error('发送消息失败:', error);
        // 积分不足：自定义提示条
        if (error && error.errorCode === 'INSUFFICIENT_CREDITS') {
          const need = (error.details && error.details.need) || 0;
          const balance = (error.details && error.details.balance) || 0;
          insufficientNeed.value = need;
          insufficientBalance.value = balance;
          showInsufficientCredits.value = true;
          // 替换最后一条用户消息为系统说明（保留用户消息，增加系统提示）
          messages.value.push({
            text: `消息发送失败：${error.message || '积分不足'}`,
            sender: '系统',
            isSelf: false,
            isSystem: true,
            time: new Date()
          });
        } else {
          showToast(error?.message || '发送失败，请稍后重试', 'error');
          messages.value.push({
            text: '抱歉，网络错误，请稍后重试。',
            sender: 'AstrBot',
            isSelf: false,
            time: new Date()
          });
        }
      } finally {
        if (isConversationScopeCurrent(scope)) {
          isLoading.value = false;
          nextTick(() => scrollToBottom());
        }
      }
    };

    // 从本地存储恢复对话
    const restoreConversation = async (expectedScope = null) => {
      const scope = expectedScope || snapshotConversationScope();
      if (!isConversationScopeCurrent(scope) || !scope.storageKey) return false;
      const savedConvId = localStorage.getItem(scope.storageKey);
      if (savedConvId) {
        return loadConversation(savedConvId, scope);
      }
      return false;
    };

    // 检查 AstrBot 状态（顺带同步当前人格名，顶栏标题用它）
    const checkStatus = async () => {
      try {
        const response = await astrBotApi.getStatus();
        isOnline.value = response && response.status === 'online';
        if (response?.persona) personaName.value = response.persona.personaName || '';
      } catch (error) {
        isOnline.value = false;
      }
    };

    const scrollToBottom = () => {
      if (messagesContainer.value) {
        messagesContainer.value.scrollTop = messagesContainer.value.scrollHeight;
      }
    };

    // 消息原文（Markdown / 富文本）→ 纯文本，用于复制与转发。
    // 注意：这里必须走 Markdown 渲染再摊平，不能把源码当 HTML 塞进 innerHTML，
    // 否则 '# 标题'、'- 列表' 会原样留在文本里（转发出去就是一堆符号）。
    const htmlToPlainText = (text) => markdownToPlain(text);

    // 复制 AI 回复内容
    const copyMessageText = async (text) => {
      const plainText = htmlToPlainText(text);
      try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
          await navigator.clipboard.writeText(plainText);
        } else {
          const textarea = document.createElement('textarea');
          textarea.value = plainText;
          textarea.style.position = 'fixed';
          textarea.style.opacity = '0';
          document.body.appendChild(textarea);
          textarea.select();
          document.execCommand('copy');
          document.body.removeChild(textarea);
        }
        showToast('已复制到剪贴板', 'success');
      } catch (error) {
        logger.error('复制失败:', error);
        showToast('复制失败', 'error');
      }
    };

    // ==================== 顶栏 ====================
    /**
     * 顶栏副标题：优先当前会话标题（如「群聊速览 - 某某群」），
     * 没有会话时才退回当前群名 —— 两者不要拼在一起，容易张冠李戴。
     */
    const headerSubtitle = computed(() => {
      // 标题可能来自接口（历史数据里出现过非字符串），统一转成字符串再 trim，
      // 否则渲染期抛错会让整个组件白屏、按钮全部点不动。
      const conv = String(currentConversationTitle.value ?? '').trim();
      if (conv && conv !== '新对话') return conv;
      const group = (props.groupName || '').trim();
      return group || '新对话';
    });

    /** 气泡上的说话人：AI 一律显示当前人格名（历史消息里存的是 'AstrBot'） */
    const displaySender = (message) => {
      if (message?.sender === 'AstrBot' && personaName.value) return personaName.value;
      return message?.sender || '';
    };

    // ==================== 转发到群聊 ====================
    // 把 AI 回复（或自己的提问）直接发到某个 QQ 群：走后端 /groups/{id}/send，
    // 权限、限流（10 次/分钟）、长度（2000 字）都由后端把关。
    const showForwardDialog = ref(false);
    const forwardText = ref('');

    const openForward = (text) => {
      // 气泡里的内容是富文本，先转成纯文本再交给转发弹窗
      forwardText.value = htmlToPlainText(text || '');
      if (!forwardText.value.trim()) {
        showToast('这条消息没有可转发的文字', 'warning');
        return;
      }
      showForwardDialog.value = true;
    };

    const onForwarded = ({ groupName, parts }) => {
      showToast(`已转发到「${groupName}」${parts > 1 ? `（${parts} 条）` : ''}`, 'success');
    };

    // 处理语音生成/播放
    const handleVoiceAction = async (message) => {
      if (message.voiceGenerating) return;

      // 如果已有音频，切换播放器显示
      if (message.audioUrl) {
        message.showAudioPlayer = !message.showAudioPlayer;
        return;
      }

      message.voiceGenerating = true;
      try {
        const plainText = toSpeechText(message.text);
        if (!plainText.trim()) {
          showToast('没有可合成的文本内容', 'warning');
          return;
        }
        const result = await systemApi.generateVoice(plainText, selectedTtsCharacter.value || null);
        if (result && result.audioUrl) {
          message.audioUrl = result.audioUrl;
          message.showAudioPlayer = true;
          showToast('语音生成成功', 'success');
        } else {
          showToast(result?.message || '语音生成失败', 'error');
        }
      } catch (error) {
        logger.error('语音生成失败:', error);
        showToast('语音生成失败: ' + (error.message || '未知错误'), 'error');
      } finally {
        message.voiceGenerating = false;
      }
    };

    // formatMessageTime 从 utils/formatTime.js 导入，模板中仍以 formatTime 名称使用
    const formatTime = formatMessageTime;

    // formatDate 改用 formatMessageTime（保留"刚刚/N分钟前/N小时前/今天/昨天/日期"行为）
    const formatDate = (time) => formatMessageTime(time);

    // 处理分析请求
    // — 新链路（有 messageIds）：调用 /api/astrbot/analyze-selected 接口（后端按 messageIds 查 DB + 渲染 prompts.yml 模板）
    // — 旧链路（无 messageIds 但有 prompt）：fallback 到 sendMessage，保持向后兼容
    const handleAnalysisRequest = async (data) => {
      const scope = snapshotConversationScope();
      if (!isConversationScopeCurrent(scope)) return;
      // 简单的 HTML 转义，防止消息内容污染渲染
      const escapeHtml = (text) => {
        if (text == null) return '';
        return String(text)
          .replace(/&/g, '&amp;')
          .replace(/</g, '&lt;')
          .replace(/>/g, '&gt;')
          .replace(/"/g, '&quot;')
          .replace(/'/g, '&#039;');
      };

      // 为 @账号名 添加高亮样式（来自 ChatInterface 的 content 已被转换为 @昵称）
      const formatAtMention = (text) => {
        return text.replace(/@(\S+)/g, '<span class="at-mention">@$1</span>');
      };

      const analysisTypeLabel = ({
        'summary': '群聊速览',
        'social-graph': '社交图谱',
        'topic-trend': '话题趋势',
        'integration-guide': '融入指南',
        'meme-dictionary': '梗词典',
        'persona-match': '人格匹配'
      })[data.analysisType] || 'AI分析';

      // 创建新对话用于分析（标题带上群名称，便于在会话列表中区分来源）
      const analysisTitle = props.groupName
        ? `${analysisTypeLabel} - ${props.groupName}`
        : `${analysisTypeLabel} - 群聊消息`;
      const created = await createNewConversation(analysisTitle, scope);
      if (!created || !isConversationScopeCurrent(scope)) return;

      // 添加系统提示消息，将转发的聊天记录折叠在 <details> 中
      const msgCount = Array.isArray(data.messages) ? data.messages.length : 0;
      const detailsHtml = msgCount > 0
        ? `<details><summary>已选择 ${msgCount} 条消息（点击展开）</summary>\n\n${data.messages.map(m => {
            const user = escapeHtml(m.user || '未知用户');
            const content = formatAtMention(escapeHtml(m.content || '[无内容]'));
            return `<p><strong>${user}:</strong> ${content}</p>`;
          }).join('\n')}\n</details>`
        : '';

      messages.value.push({
        text: `[${analysisTypeLabel}] 已转发 ${msgCount} 条聊天记录\n\n${detailsHtml}`,
        sender: '系统',
        isSelf: false,
        time: new Date(),
        isSystem: true
      });
      
      // 显示分析中提示
      isLoading.value = true;
      nextTick(() => scrollToBottom());
      
      try {
        let result = null;

        // ============ 新链路：传了 messageIds 就走 analyze-selected 接口 ============
        if (Array.isArray(data.messageIds) && data.messageIds.length > 0) {
          const params = {
            messageIds: data.messageIds,
            analysisType: data.analysisType || 'summary',
            model: currentModel.value || 'default',
            userPrompt: data.userPrompt || '',
            selfQq: props.selfQq || ''
          };
          // groupId 优先用请求传的（ChatInterface 已经从 props 带了），fallback 到组件 props
          if (data.groupId || props.groupId) {
            params.groupId = data.groupId || props.groupId;
          }
          // 传递 conversationId 以便后端保存消息
          if (currentConversationId.value) {
            params.conversationId = currentConversationId.value;
          }

          logger.debug('[analyze-selected] 请求参数:', params);
          const raw = await astrBotApi.analyzeSelected(params);
          if (!isConversationScopeCurrent(scope)) return;
          // 兼容两种返回包装：{status, analysis, ...} 或直接返回对象
          result = (raw && raw.status === 'ok') ? raw : (raw || {});

        // ============ 旧链路：没传 messageIds（老版本 ChatInterface）时 fallback 走 sendMessage ============
        } else if (data.prompt) {
          const request = { 
            message: data.prompt,
            type: 'analysis'
          };
          if (currentConversationId.value) request.conversationId = currentConversationId.value;
          if (props.groupId) request.groupId = props.groupId;
          if (props.selfQq) request.selfQq = props.selfQq;
          if (props.userId) request.userId = props.userId;
          if (props.userNickname) request.userNickname = props.userNickname;
          logger.debug('[fallback sendMessage] 分析请求:', request);
          const response = await astrBotApi.sendMessage(request);
          if (!isConversationScopeCurrent(scope)) return;
          result = response || {};
          if (response && response.conversationId) {
            currentConversationId.value = response.conversationId;
            rememberCurrentConversation(response.conversationId);
          }
        } else {
          throw new Error('缺少分析参数（messageIds 或 prompt 至少一个）');
        }

        // 从结果中提取回复文本（新接口在 analysis 字段，sendMessage 走 processAstrBotResponse 过滤）
        let replyText = '';
        if (result && typeof result.analysis === 'string' && result.analysis.trim()) {
          replyText = result.analysis;
        } else {
          replyText = processAstrBotResponse(result);
        }

        if (!replyText || !replyText.trim()) {
          replyText = '抱歉，未收到分析结果。';
        }

        // 将后端返回的推荐分析类型/群类型以小字形式追加到 reply 上方（系统提示）
        let extraHint = '';
        if (result && Array.isArray(result.recommendedAnalysisTypes) && result.recommendedAnalysisTypes.length > 0) {
          const LABELS = {
            'summary': '群聊速览',
            'social-graph': '社交图谱',
            'topic-trend': '话题趋势',
            'integration-guide': '融入指南',
            'meme-dictionary': '梗词典',
            'persona-match': '人格匹配'
          };
          const labels = result.recommendedAnalysisTypes
            .filter(t => t !== data.analysisType)
            .map(t => LABELS[t] || t)
            .filter(Boolean)
            .slice(0, 3);
          if (labels.length > 0) {
            const gtLabel = result.groupTypeLabel ? `（当前群：${result.groupTypeLabel}）` : '';
            extraHint = `<div class="analysis-extra-hint">同类群还推荐尝试：<b>${labels.join(' / ')}</b> ${gtLabel}</div>\n\n`;
          }
        }

        messages.value.push({
          text: extraHint + replyText,
          sender: 'AstrBot',
          isSelf: false,
          time: new Date()
        });

        // 扣费成功：轻量提示
        const cost = typeof result.cost === 'number' ? result.cost : null;
        const balance = typeof result.balance === 'number' ? result.balance : null;
        if (cost !== null && balance !== null) {
          showCreditHintBriefly(cost, balance);
        }
      } catch (error) {
        if (!isConversationScopeCurrent(scope)) return;
        logger.error('分析失败:', error);
        if (error && error.errorCode === 'INSUFFICIENT_CREDITS') {
          const need = (error.details && error.details.need) || 0;
          const balance = (error.details && error.details.balance) || 0;
          insufficientNeed.value = need;
          insufficientBalance.value = balance;
          showInsufficientCredits.value = true;
          messages.value.push({
            text: `分析失败：${error.message || '积分不足'}`,
            sender: '系统',
            isSelf: false,
            isSystem: true,
            time: new Date()
          });
        } else {
          showToast(error?.message || '分析失败，请稍后重试', 'error');
          messages.value.push({
            text: '抱歉，分析过程中出现错误，请稍后重试。',
            sender: 'AstrBot',
            isSelf: false,
            time: new Date()
          });
        }
      } finally {
        if (isConversationScopeCurrent(scope)) {
          isLoading.value = false;
          nextTick(() => scrollToBottom());
        }
      }
    };

    let _statusInterval = null;

    onMounted(async () => {
      const epoch = settingsEpoch;
      _statusInterval = setInterval(checkStatus, 30000);
      await loadSettings();
      if (epoch !== settingsEpoch) return;
      checkStatus();
      const initialScope = snapshotConversationScope();
      loadConversations();
      restoreConversation(initialScope);

      // ========== 先从 localStorage 恢复当前会话的模型选择 ==========
      // 优先读取会话级别的选择，其次是全局选择
      const sessionScopedModel = currentConversationId.value
        ? localStorage.getItem(sessionModelKey(currentConversationId.value))
        : null;
      const savedModel = sessionScopedModel || llmModel.value;
      if (savedModel) {
        currentModel.value = savedModel;
      }

      // 加载用户已配置的模型 + AstrBot 模型
      await loadAvailableModels();
      if (epoch !== settingsEpoch) return;

      // 加载 TTS 角色列表
      try {
        const charData = await systemApi.getTtsCharacters();
        if (epoch !== settingsEpoch) return;
        if (charData && charData.characters) {
          ttsCharacters.value = charData.characters;
          // 恢复选择：localStorage > 后端当前角色 > 第一个角色
          if (charData.current) {
            selectedTtsCharacter.value = charData.current;
            localStorage.setItem('tts_character', charData.current);
          } else if (!selectedTtsCharacter.value && charData.characters.length > 0) {
            selectedTtsCharacter.value = charData.characters[0].name;
          }
        }
      } catch (e) {
        logger.warn('加载 TTS 角色列表失败:', e);
      }
    });

    // TTS 角色切换
    const onTtsCharacterChange = async () => {
      try {
        await systemApi.switchTtsCharacter(selectedTtsCharacter.value);
        localStorage.setItem('tts_character', selectedTtsCharacter.value);
        showToast(`已切换到 ${selectedTtsCharacter.value}`, 'success');
      } catch (e) {
        logger.error('切换 TTS 角色失败:', e);
        showToast('切换角色失败: ' + (e.message || '未知错误'), 'error');
      }
    };

    onUnmounted(() => {
      settingsEpoch++;
      modelRequest++;
      // 清理定时器，防止组件卸载后继续发 API 请求导致 401 闪屏
      if (_statusInterval) {
        clearInterval(_statusInterval);
        _statusInterval = null;
      }
      if (_creditHintTimer) {
        clearTimeout(_creditHintTimer);
        _creditHintTimer = null;
      }
    });

    // llmModels 已废弃（唯一模型数据源为 AstrBot API），不再 watch 同步到聊天选择器

    // 监听 userId 变化，重新加载设置和会话（用户切换账号时）
    watch(() => props.userId, async (newUserId, oldUserId) => {
      if (newUserId !== oldUserId) {
        settingsEpoch++;
        modelRequest++;
        providerBusy.value = modelLoading.value = false;
        showSettings.value = showAddProvider.value = false;
        newProviderName.value = newProviderBaseUrl.value = newProviderPreset.value = '';
        showCustomModel.value = false;
        newModelName.value = '';
        providers.value = initialProviders();
        rememberProviders();
        providerModels.value = {};
        currentProviderIndex.value = 0;
        providerNotice.value = settingsLoadError.value = modelError.value = modelSource.value = '';
        botName.value = 'AstrBot 助手';
        astrbotApiKey.value = llmModel.value = currentModel.value = pendingModel.value = '';
        llmModels.value = [];
        availableModels.value = [];
        // 先推进作用域代次，使所有在途响应立即失效，再清空旧用户的可见数据。
        invalidateConversationScope();
        conversationsRequestSeq += 1;
        localStorage.removeItem('astrbot_current_conversation');
        currentConversationId.value = null;
        currentConversationTitle.value = '';
        messages.value = [];
        conversations.value = [];
        conversationsLoading.value = false;
        isLoading.value = false;
        imageUploading.value = false;
        showConversationList.value = false;
        showConfirmDialog.value = false;
        conversationToDelete.value = null;
        dismissConversationError();
        clearPendingImage();
        const scope = snapshotConversationScope();
        // 重新加载当前用户的数据
        if (!newUserId) return;
        const epoch = settingsEpoch;
        await loadSettings();
        if (epoch !== settingsEpoch) return;
        currentModel.value = llmModel.value;
        loadAvailableModels();
        await loadConversations();
        if (!isConversationScopeCurrent(scope)) return;
        await restoreConversation(scope);
      }
    });

    // 切换群或同一群的接收账号：立即清空旧作用域的可见会话，再按新作用域加载。
    // localStorage 中各自保存的当前会话互不覆盖，切回原账号可恢复原账号的对话。
    watch(() => [props.groupId, props.selfQq], async (next, prev) => {
      if (!props.userId || !prev || (next[0] === prev[0] && next[1] === prev[1])) return;
      // 先推进代次，再清空可见状态；慢响应回来时会因 epoch/作用域不匹配被丢弃。
      invalidateConversationScope();
      conversationsRequestSeq += 1;
      currentConversationId.value = null;
      currentConversationTitle.value = '';
      messages.value = [];
      conversations.value = [];
      conversationsLoading.value = false;
      isLoading.value = false;
      imageUploading.value = false;
      conversationsError.value = '';
      dismissConversationError();
      showConversationList.value = false;
      showConfirmDialog.value = false;
      conversationToDelete.value = null;
      inputMessage.value = '';
      clearPendingImage();
      const scope = snapshotConversationScope();
      await loadConversations();
      if (!isConversationScopeCurrent(scope)) return;
      await restoreConversation(scope);
    });

    return {
      messages,
      inputMessage,
      messagesContainer,
      inputRef,
      // 图片输入（选图 / 粘贴）
      imageInputRef,
      pendingImage,
      pendingImagePreview,
      imageUploading,
      triggerImagePick,
      onImagePicked,
      onPasteImage,
      dropActive,
      onDropDragEnter,
      onDropDragOver,
      onDropDragLeave,
      onDropImage,
      clearPendingImage,
      botAvatarInput,
      isLoading,
      useKb,
      isOnline,
      conversations,
      conversationsLoading,
      conversationsError,
      loadConversations,
      conversationError,
      retryConversationAction,
      dismissConversationError,
      currentConversationId,
      currentConversationTitle,
      showConversationList,
      showGrouping,
      groupedConversations,
      collapsedGroups,
      toggleGrouping,
      toggleGroup,
      toggleConversationList,
      showConfirmDialog,
      userAvatar,
      botAvatar,
      botName,
      astrbotApiKey,
      llmModel,
      llmModels,
      providerModels,
      showAstrbotKey,
      showSettings,
      headerSubtitle,
      personaName,
      displaySender,
      // 双层提示词：人层
      settingsTab,
      personaOptions,
      personaSelection,
      personaBusy,
      personaMessage,
      personaMessageKind,
      personaContract,
      personaDetail,
      viewPersona,
      astrbotStatus,
      loadPersonaConfig,
      refreshAstrBotStatus,
      applyPersona,
      restartAstrBot,
      openSettings,
      switchSettingsTab,
      newModelName,
      showCustomModel,
      modelSearch,
      providers,
      isDeepSeek, enableDeepSeek, currentProviderIndex, pendingModel, providerBusy, providerNotice, providerOptions, preferredOptions, chooseProvider,
      settingsLoadError, loadSettings,
      showAddProvider,
      newProviderName,
      currentProvider,
      filteredModels,
      modelProviderFilter,
      modelProviderTabs,
      visibleModels,
      modelSourceLabel,
      showInsufficientCredits,
      insufficientNeed,
      insufficientBalance,
      showCreditHint,
      lastCost,
      lastBalance,
      lastBilling,
      goToSignIn,
      goToUpgrade,
      sendMessage,
      formatTime,
      formatDate,
      loadConversation,
      createNewConversation,
      showDeleteConfirm,
      cancelDelete,
      confirmDelete,
      handleAnalysisRequest,
      saveSettings,
      closeSettings,
      handleBotAvatarError,
      handleBotAvatarUpload,
      copyMessageText,
      showForwardDialog,
      forwardText,
      openForward,
      onForwarded,
      handleVoiceAction,
      ttsCharacters,
      selectedTtsCharacter,
      onTtsCharacterChange,
      addModel,
      removeModel,
      addProvider,
      removeProvider,
      fetchModels,
      copyModelName,
      setAsCurrentModel,
      currentModel,
      currentModelLabel,
      currentModelProvider,
      modelGroups,
      modelSelectionMissing,
      PROVIDER_PRESETS,
      newProviderPreset,
      newProviderBaseUrlPreview,
      onNewProviderPresetChange,
      editPresetKey,
      baseUrlHint,
      availableModels,
      modelLoading,
      modelError,
      loadAvailableModels,
      refreshAvailableModels,
      onCurrentModelChange,
      onModelPicked
    };
  }
};
</script>

<style scoped>
.astrbot-chat {
  display: flex;
  flex-direction: column;
  height: 100%;
  background-color: var(--bg-tertiary, #f5f5f5);
  position: relative;
}

/* ==================== 顶栏 ==================== */
.chat-header {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  background: linear-gradient(180deg, var(--card-bg, #fff) 0%, var(--bg-tertiary, #f8f9fa) 100%);
  border-bottom: 1px solid var(--border-color, #e0e0e0);
  box-shadow: 0 1px 2px var(--card-shadow, rgba(0, 0, 0, 0.06));
  flex-shrink: 0;
}

/* 头像 + 右下角在线圆点 */
.header-avatar {
  position: relative;
  width: 38px;
  height: 38px;
  flex-shrink: 0;
  border-radius: 50%;
  overflow: visible;
  box-shadow: 0 0 0 2px var(--card-bg, #fff), 0 0 0 3px rgba(52, 152, 219, 0.35);
}

.header-avatar img {
  width: 100%;
  height: 100%;
  border-radius: 50%;
  object-fit: cover;
  display: block;
}

.header-avatar .avatar-status {
  position: absolute;
  right: -1px;
  bottom: -1px;
  width: 11px;
  height: 11px;
  border-radius: 50%;
  border: 2px solid var(--card-bg, #fff);
}

.header-avatar .avatar-status.online { background: var(--success-color, #27ae60); }
.header-avatar .avatar-status.offline { background: var(--danger-color, #e74c3c); }

.header-info {
  flex: 1 1 auto;
  min-width: 96px;   /* 面板被拖窄时优先保住「名字 + 状态」，而不是被右侧控件挤没 */
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.header-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.header-info h3,
.header-name {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.2;
  color: var(--text-primary, #2c3e50);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 状态胶囊：在线 / 离线 / 生成中 */
.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  line-height: 18px;
  white-space: nowrap;
  flex-shrink: 0;
}

.status-pill .status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.status-pill.online {
  color: var(--success-color, #27ae60);
  background: rgba(39, 174, 96, 0.12);
}

.status-pill.offline {
  color: var(--danger-color, #e74c3c);
  background: rgba(231, 76, 60, 0.12);
}

.status-pill.busy {
  color: var(--accent-color, #3498db);
  background: rgba(52, 152, 219, 0.12);
}

.header-subtitle {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  font-size: 12px;
  color: var(--text-secondary, #666);
}

.header-subtitle-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.header-loading-icon {
  color: currentColor;
  animation: astrbot-spin 1s linear infinite;
}

@keyframes astrbot-spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.header-actions {
  display: flex;
  gap: 8px;
  align-items: center;
  flex-shrink: 0;
}

/* 图标按钮组：整块圆角底 + 分隔线，视觉上更整齐 */
.action-group {
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 2px;
  border-radius: 9px;
  background: var(--bg-secondary, #fff);
  border: 1px solid var(--border-color, #e0e0e0);
}

.action-group .action-divider {
  width: 1px;
  height: 16px;
  background: var(--border-color, #e0e0e0);
  margin: 0 2px;
}

.tts-character-selector {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 8px 0 9px;
  height: 32px;
  border-radius: 8px;
  border: 1px solid var(--border-color, #e0e0e0);
  background: var(--bg-secondary, #fff);
  color: var(--text-secondary, #666);
}

.tts-character-selector:hover {
  border-color: rgba(52, 152, 219, 0.5);
}

.tts-character-select {
  border: none;
  background: transparent;
  color: var(--text-primary, #333);
  font-size: 12px;
  cursor: pointer;
  outline: none;
  max-width: 132px;
  padding: 0 2px;
}

.action-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  padding: 0;
  border: none;
  border-radius: 7px;
  background: none;
  color: var(--text-secondary, #666);
  font-size: 20px;
  cursor: pointer;
  transition: background-color 0.18s, color 0.18s;
}

.action-btn:hover {
  background-color: rgba(52, 152, 219, 0.14);
  color: var(--accent-color, #3498db);
}

.action-btn.active {
  background-color: rgba(52, 152, 219, 0.18);
  color: var(--accent-color, #3498db);
}

.action-btn:focus-visible {
  outline: 2px solid var(--accent-color, #3498db);
  outline-offset: 1px;
}

/* 面板很窄时逐级让位：副标题 → 头像 → 语音选择器图标（面板宽度由用户拖动决定，
   所以用容器查询而不是视口媒体查询） */
.astrbot-chat { container-type: inline-size; }

@container (max-width: 470px) {
  .header-subtitle { display: none; }
}

/* 再窄就让语音选择器让位（它比名字次要，需要时把面板拖宽即可） */
@container (max-width: 430px) {
  .tts-character-selector { display: none; }
}

@container (max-width: 380px) {
  .header-avatar { width: 32px; height: 32px; }
  .chat-header { padding: 8px 12px; gap: 9px; }
}

@container (max-width: 320px) {
  .action-btn { width: 26px; height: 26px; }
  .status-pill { padding: 1px 6px; }
  .status-pill .status-dot { display: none; }
  .action-divider { display: none; }
}

@media (max-width: 900px) {
  .header-subtitle { display: none; }
}

.conversation-panel {
  position: absolute;
  top: 70px;
  right: 10px;
  width: 280px;
  max-height: 400px;
  background: var(--card-bg, white);
  border-radius: 8px;
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.15);
  z-index: 100;
  display: flex;
  flex-direction: column;
}

.panel-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-color, #e0e0e0);
}

.panel-header h4 {
  margin: 0;
  font-size: 14px;
  color: var(--text-primary, #2c3e50);
}

.close-btn {
  background: none;
  border: none;
  font-size: 16px;
  cursor: pointer;
  color: #7f8c8d;
}

.conversation-list {
  overflow-y: auto;
  max-height: 350px;
  padding: 8px;
}

.conversation-item {
  display: flex;
  align-items: center;
  padding: 10px 12px;
  border-radius: 6px;
  transition: background-color 0.2s;
  margin-bottom: 4px;
}

.conversation-item:hover {
  background-color: var(--bg-tertiary, #f5f5f5);
}

.conversation-item.active {
  background-color: #e3f2fd;
}

.conv-content {
  flex: 1;
  cursor: pointer;
  min-width: 0;
}

.delete-btn {
  background: none;
  border: none;
  font-size: 14px;
  cursor: pointer;
  padding: 4px 8px;
  border-radius: 4px;
  opacity: 0.6;
  transition: opacity 0.2s, background-color 0.2s;
}

.delete-btn:hover {
  opacity: 1;
  background-color: #ffebee;
}

/* 删除确认弹窗样式 */
.confirm-dialog-overlay {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  bottom: 0;
  background-color: rgba(0, 0, 0, 0.5);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 1000;
}

.confirm-dialog {
  background: var(--card-bg, white);
  border-radius: 12px;
  width: 90%;
  max-width: 400px;
  box-shadow: 0 4px 20px rgba(0, 0, 0, 0.15);
  animation: dialogSlideIn 0.2s ease-out;
}

@keyframes dialogSlideIn {
  from {
    opacity: 0;
    transform: translateY(-20px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

.confirm-dialog-header {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 20px 20px 10px;
  border-bottom: 1px solid var(--border-color, #f0f0f0);
}

.confirm-icon {
  font-size: 24px;
}

.confirm-dialog-header h3 {
  margin: 0;
  font-size: 18px;
  color: var(--text-primary, #2c3e50);
}

.confirm-dialog-body {
  padding: 20px;
}

.confirm-dialog-body p {
  margin: 0 0 8px;
  font-size: 15px;
  color: var(--text-primary, #2c3e50);
}

.confirm-hint {
  font-size: 13px !important;
  color: #7f8c8d !important;
}

.confirm-dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  padding: 0 20px 20px;
}

.btn-cancel {
  padding: 10px 20px;
  border: 1px solid var(--border-color, #ddd);
  background: var(--card-bg, white);
  border-radius: 6px;
  cursor: pointer;
  font-size: 14px;
  color: var(--text-secondary, #666);
  transition: all 0.2s;
}

.btn-cancel:hover {
  background: var(--bg-tertiary, #f5f5f5);
}

.btn-confirm {
  padding: 10px 20px;
  border: none;
  background: #e74c3c;
  color: white;
  border-radius: 6px;
  cursor: pointer;
  font-size: 14px;
  transition: all 0.2s;
}

.btn-confirm:hover {
  background: #c0392b;
}

/* 设置弹窗样式 - 新版配置面板 */
.settings-dialog-overlay {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  bottom: 0;
  background-color: rgba(0, 0, 0, 0.5);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 1000;
}

.settings-dialog {
  background: var(--card-bg, white);
  border-radius: 12px;
  width: 95%;
  max-width: 1000px;
  max-height: 85vh;
  overflow: hidden;
  box-shadow: 0 8px 32px rgba(0, 0, 0, 0.2);
  animation: dialogSlideIn 0.2s ease-out;
  display: flex;
  flex-direction: column;
}

.settings-dialog-header {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 16px 20px;
  border-bottom: 1px solid var(--border-color, #f0f0f0);
  background: var(--card-bg, white);
  flex-shrink: 0;
}

.settings-icon {
  font-size: 20px;
}

.settings-dialog-header h3 {
  margin: 0;
  flex: 1;
  font-size: 16px;
  color: var(--text-primary, #2c3e50);
}

/* 设置面板主体 - 左右布局 */
.settings-panel-body {
  display: flex;
  flex: 1;
  overflow: hidden;
}

/* 左侧提供商列表 */
.settings-sidebar {
  width: 260px;
  background: var(--bg-tertiary, #f8f9fa);
  border-right: 1px solid var(--border-color, #e0e0e0);
  display: flex;
  flex-direction: column;
  flex-shrink: 0;
}

.sidebar-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 16px;
  border-bottom: 1px solid var(--border-color, #e0e0e0);
}

.sidebar-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary, #2c3e50);
}

.btn-add-provider {
  width: 28px;
  height: 28px;
  border: 1px dashed #ccc;
  border-radius: 6px;
  background: var(--card-bg, white);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--text-secondary, #666);
  transition: all 0.2s;
}

.btn-add-provider:hover {
  border-color: #3498db;
  color: #3498db;
  background: var(--bg-tertiary, #f0f7ff);
}

.provider-add-form {
  padding: 12px;
  border-bottom: 1px solid var(--border-color, #e0e0e0);
  display: flex;
  align-items: center;
  gap: 6px;
}

/*
 * 提供商列只有 250px 左右宽：如果不锁住按钮宽度，flex 会把「确定/取消」压到 36px，
 * 中文两字被拆成两行，行高随之被撑到 46px、连输入框一起被拉高（实测过）。
 * 输入框加 min-width: 0 才能在窄容器里正常收缩。
 */
.provider-add-form input {
  flex: 1 1 auto;
  min-width: 0;
  padding: 6px 10px;
  border: 1px solid var(--border-color, #ddd);
  border-radius: 4px;
  font-size: 13px;
}

/* 新增提供商：先选供应商，自动填 name + Base URL（避免手打地址填错） */
.provider-add-form {
  flex-wrap: wrap;
}

.provider-preset-select {
  flex: 1 1 100%;
  min-width: 0;
  padding: 6px 8px;
  border: 1px solid var(--border-color, #ddd);
  border-radius: 4px;
  font-size: 12px;
  background: #fff;
}

.provider-preset-url {
  flex: 1 1 100%;
  color: #64748b;
  background: #f8fafc;
}

.provider-preset-inline {
  margin-bottom: 6px;
  font-size: 12px;
}

.provider-url-hint {
  margin: 6px 0 0;
  font-size: 11.5px;
  line-height: 1.5;
  color: #64748b;
}

.provider-url-hint.danger {
  color: #b45309;
  background: #fffbeb;
  border: 1px solid #fde68a;
  border-radius: 6px;
  padding: 5px 8px;
}

.btn-provider-confirm,
.btn-provider-cancel {
  flex: 0 0 auto;
  white-space: nowrap;
  min-height: 30px;
}

.btn-provider-confirm {
  padding: 6px 12px;
  background: #3498db;
  color: white;
  border: none;
  border-radius: 4px;
  font-size: 12px;
  cursor: pointer;
}

.btn-provider-cancel {
  padding: 6px 12px;
  background: var(--bg-tertiary, #f5f5f5);
  color: var(--text-secondary, #666);
  border: 1px solid var(--border-color, #ddd);
  border-radius: 4px;
  font-size: 12px;
  cursor: pointer;
}

.provider-list {
  flex: 1;
  overflow-y: auto;
  padding: 4px;
}

.provider-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 14px;
  border-radius: 8px;
  cursor: pointer;
  transition: all 0.2s;
  margin-bottom: 2px;
}

.provider-item:hover {
  background: var(--bg-tertiary, #e8f4fc);
}

.provider-item.active {
  background: #3498db;
  color: white;
}

.provider-icon {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  background: var(--border-color, #e0e0e0);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.provider-item.active .provider-icon {
  background: rgba(255, 255, 255, 0.2);
}

.provider-info {
  flex: 1;
  min-width: 0;
}

.provider-name {
  display: block;
  font-size: 14px;
  font-weight: 500;
  color: var(--text-primary, #2c3e50);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.provider-item.active .provider-name {
  color: white;
}

.provider-url {
  display: block;
  font-size: 11px;
  color: #95a5a6;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.provider-item.active .provider-url {
  color: rgba(255, 255, 255, 0.7);
}

.provider-delete {
  width: 24px;
  height: 24px;
  border: none;
  background: transparent;
  border-radius: 4px;
  cursor: pointer;
  color: #95a5a6;
  display: flex;
  align-items: center;
  justify-content: center;
  opacity: 0;
  transition: all 0.2s;
}

.provider-item:hover .provider-delete {
  opacity: 1;
}

.provider-item.active .provider-delete {
  color: rgba(255, 255, 255, 0.7);
}

.provider-delete:hover {
  background: rgba(0, 0, 0, 0.1);
}

/* 右侧配置详情 */
.settings-content {
  flex: 1;
  min-width: 0;
  overflow-y: auto;
}

/* 提供商配置 */
.model-switch {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 9px;
  padding: 14px;
  margin-bottom: 16px;
  background: var(--bg-tertiary);
  border-radius: 10px;
  overflow-wrap: anywhere;
  line-height: 1.5;
}
.model-switch .form-label { margin-bottom: 0; }
.model-switch small, .provider-count { color: var(--text-muted); font-size: 12px; }
.provider-count { display: block; margin-top: 3px; }
.model-switch-row { display: flex; gap: 8px; flex-wrap: wrap; }
.model-switch-row select { min-width: 0; flex: 1 1 240px; text-overflow: ellipsis; }
.model-switch-row button { flex-shrink: 0; }
.provider-notice {
  flex: 1 1 220px;
  min-width: 0;
  max-height: 5em;
  overflow: auto;
  font-size: 13px;
  overflow-wrap: anywhere;
  color: var(--accent-ink);
}
.provider-config {
  padding: 0;
}

.provider-header {
  flex-wrap: wrap;
  gap: 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 20px;
  border-bottom: 1px solid var(--border-color, #f0f0f0);
  background: var(--bg-tertiary, #fafafa);
}

.provider-title-row {
  display: flex;
  align-items: center;
  gap: 14px;
  min-width: 0;
  overflow-wrap: anywhere;
}

.provider-icon-large {
  flex-shrink: 0;
  width: 48px;
  height: 48px;
  border-radius: 10px;
  background: linear-gradient(135deg, #667eea 0%, #764ba2 100%);
  display: flex;
  align-items: center;
  justify-content: center;
  color: white;
}

.provider-display-name {
  margin: 0;
  font-size: 18px;
  color: var(--text-primary, #2c3e50);
}

.provider-url-text {
  display: block;
  font-size: 13px;
  color: #7f8c8d;
  margin-top: 2px;
}

.btn-save-config {
  padding: 8px 16px;
  background: #27ae60;
  color: white;
  border: none;
  border-radius: 6px;
  font-size: 14px;
  cursor: pointer;
  display: flex;
  align-items: center;
  gap: 6px;
  transition: background 0.2s;
}

.btn-save-config:hover {
  background: #2ecc71;
}

/* 配置表单 */
.config-form {
  padding: 20px;
}

.form-section {
  background: var(--card-bg, white);
  border-radius: 8px;
  padding: 16px;
  margin-bottom: 16px;
  border: 1px solid var(--border-color, #e0e0e0);
}

.form-item {
  margin-bottom: 16px;
}

.form-item:last-child {
  margin-bottom: 0;
}

.form-label {
  display: block;
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary, #2c3e50);
  margin-bottom: 4px;
}

.form-hint {
  display: block;
  font-size: 12px;
  color: #95a5a6;
  margin-bottom: 8px;
}

.form-input {
  width: 100%;
  padding: 10px 14px;
  border: 1px solid var(--border-color, #ddd);
  border-radius: 6px;
  font-size: 14px;
  transition: all 0.2s;
  box-sizing: border-box;
}

.form-input:focus {
  outline: none;
  border-color: #3498db;
  box-shadow: 0 0 0 3px rgba(52, 152, 219, 0.1);
}

.password-field {
  display: flex;
  gap: 8px;
}

.password-field .form-input {
  flex: 1;
  min-width: 0;
}

.toggle-key-btn {
  padding: 10px 14px;
  background: var(--bg-tertiary, #f5f5f5);
  border: 1px solid var(--border-color, #ddd);
  border-radius: 6px;
  font-size: 13px;
  color: var(--text-secondary, #666);
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.2s;
}

.toggle-key-btn:hover {
  background: var(--border-color, #e8e8e8);
  border-color: #3498db;
  color: #3498db;
}

/* 模型配置区域 */
.model-section {
  background: var(--card-bg, white);
  border-radius: 8px;
  padding: 16px;
  border: 1px solid var(--border-color, #e0e0e0);
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 16px;
}

.section-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--text-primary, #2c3e50);
}

.section-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.search-input {
  padding: 6px 12px;
  border: 1px solid var(--border-color, #ddd);
  border-radius: 4px;
  font-size: 13px;
  width: 160px;
}

.btn-get-models, .btn-custom-model {
  padding: 6px 12px;
  border: 1px solid var(--border-color, #ddd);
  border-radius: 4px;
  font-size: 13px;
  cursor: pointer;
  display: flex;
  align-items: center;
  gap: 4px;
  transition: all 0.2s;
}

.btn-get-models {
  background: var(--bg-tertiary, #f0f7ff);
  color: #3498db;
  border-color: #d0e3ff;
}

.btn-get-models:hover {
  background: var(--bg-tertiary, #e0f0ff);
}

.btn-custom-model {
  background: #f0fff4;
  color: #27ae60;
  border-color: #d0f0dc;
}

.btn-custom-model:hover {
  background: #e0ffe8;
}

.custom-model-form {
  display: flex;
  gap: 8px;
  margin-bottom: 16px;
  padding: 12px;
  background: var(--bg-tertiary, #f8f9fa);
  border-radius: 6px;
}

.custom-model-form .form-input {
  flex: 1;
  padding: 8px 12px;
}

.btn-model-confirm {
  padding: 8px 14px;
  background: #3498db;
  color: white;
  border: none;
  border-radius: 4px;
  font-size: 13px;
  cursor: pointer;
}

.btn-model-cancel {
  padding: 8px 14px;
  background: var(--bg-tertiary, #f5f5f5);
  color: var(--text-secondary, #666);
  border: 1px solid var(--border-color, #ddd);
  border-radius: 4px;
  font-size: 13px;
  cursor: pointer;
}

/* 厂商选项卡：模型列表混排时，用页签把来源分开 */
.model-provider-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 10px 0 4px;
  padding-bottom: 8px;
  border-bottom: 1px solid #eef0f3;
}

.model-provider-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 12px;
  border: 1px solid #e5e7eb;
  border-radius: 14px;
  background: #fff;
  color: #4b5563;
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s;
}

.model-provider-tab:hover {
  border-color: #a5b4fc;
  color: #4338ca;
}

.model-provider-tab.active {
  background: #eef2ff;
  border-color: #6366f1;
  color: #4338ca;
  font-weight: 600;
}

.model-provider-tab .tab-count {
  min-width: 16px;
  padding: 0 4px;
  border-radius: 8px;
  background: #f3f4f6;
  color: #6b7280;
  font-size: 11px;
  text-align: center;
}

.model-provider-tab.active .tab-count {
  background: #fff;
  color: #4338ca;
}

/* 模型配置列表 */
.model-config-list {
  max-height: 300px;
  overflow-y: auto;
}

.model-config-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 14px;
  border-radius: 6px;
  border: 1px solid #e9ecef;
  margin-bottom: 6px;
  transition: all 0.2s;
}

.model-config-item:hover {
  background: var(--bg-tertiary, #f8f9fa);
}

/* 当前正在使用的模型：左侧色条 + 淡底色，避免在一长串模型里找不到 */
.model-config-item.is-current {
  border-color: var(--accent-color, #3498db);
  background: rgba(52, 152, 219, 0.08);
}

.model-current-tag,
.model-vision-tag {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 8px;
  font-size: 11px;
  font-weight: 500;
  vertical-align: middle;
}

.model-current-tag {
  background: var(--accent-color, #3498db);
  color: #fff;
}

.model-vision-tag {
  background: rgba(155, 89, 182, 0.16);
  color: #8e44ad;
}

.model-source-note {
  margin: 0 0 10px 0;
  font-size: 12px;
  color: var(--text-secondary, #666);
}

.model-source-hint {
  color: var(--text-muted, #999);
}

.model-info {
  flex: 1;
  min-width: 0;
}

.model-name {
  display: block;
  font-size: 14px;
  font-weight: 500;
  color: var(--text-primary, #2c3e50);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.model-id {
  display: block;
  overflow-wrap: anywhere;
  font-size: 12px;
  color: #95a5a6;
  margin-top: 2px;
}

.model-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

.model-action-btn {
  width: 28px;
  height: 28px;
  border: none;
  background: transparent;
  border-radius: 4px;
  cursor: pointer;
  color: #7f8c8d;
  display: flex;
  align-items: center;
  justify-content: center;
  transition: all 0.2s;
}

.model-action-btn:hover {
  background: var(--border-color, #f0f0f0);
  color: #3498db;
}

.model-action-btn.delete-btn:hover {
  background: #ffebee;
  color: #e74c3c;
}

.empty-models {
  text-align: center;
  padding: 40px;
  color: #95a5a6;
}

.empty-models p {
  margin-top: 8px;
  font-size: 14px;
}

/* 智能体配置区域 */
.persona-config {
  padding: 20px;
}

/* ==================== 双层提示词：人格与状态面板 ==================== */
.settings-tabs {
  display: flex;
  gap: 4px;
  padding: 10px 10px 0;
}

.settings-tab {
  flex: 1;
  padding: 7px 6px;
  font-size: 12px;
  border: 1px solid var(--border-color, #e5e7eb);
  background: transparent;
  color: var(--text-secondary, #6b7280);
  border-radius: 6px;
  cursor: pointer;
}

.settings-tab.active {
  background: #3498db;
  border-color: #3498db;
  color: #fff;
}

.astrbot-status-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  display: inline-block;
}

.astrbot-status-dot.online { background: #2ecc71; }
.astrbot-status-dot.offline { background: #e74c3c; }

.persona-pick-list {
  padding: 8px;
  overflow-y: auto;
  flex: 1;
}

.persona-pick-item {
  padding: 8px 10px;
  border-radius: 6px;
  cursor: pointer;
  border: 1px solid transparent;
  margin-bottom: 4px;
}

.persona-pick-item:hover {
  background: var(--hover-bg, rgba(52, 152, 219, 0.08));
}

.persona-pick-item.active {
  border-color: #3498db;
  background: rgba(52, 152, 219, 0.12);
}

.persona-pick-name {
  font-size: 13px;
  font-weight: 500;
  color: var(--text-primary, #2c3e50);
  display: flex;
  align-items: center;
  gap: 6px;
}

.persona-tag {
  font-size: 10px;
  font-weight: 400;
  padding: 1px 5px;
  border-radius: 3px;
  background: rgba(46, 204, 113, 0.15);
  color: #27ae60;
}

.persona-tag.warn {
  background: rgba(241, 196, 15, 0.18);
  color: #b7950b;
}

.persona-tag.ok {
  background: rgba(46, 204, 113, 0.15);
  color: #27ae60;
}

.persona-view-btn {
  margin-top: 4px;
  font-size: 11px;
  padding: 2px 6px;
  border-radius: 4px;
  border: 1px solid var(--border-color, #e5e7eb);
  background: transparent;
  color: var(--text-secondary, #6b7280);
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

/* 人设全文弹层 */
.persona-detail-mask {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.45);
  z-index: 3000;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}

.persona-detail {
  width: min(720px, 100%);
  max-height: 80vh;
  display: flex;
  flex-direction: column;
  background: var(--card-bg, #fff);
  border-radius: 10px;
  padding: 16px;
  box-shadow: 0 12px 40px rgba(0, 0, 0, 0.28);
}

.persona-detail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 14px;
  color: var(--text-primary, #2c3e50);
  margin-bottom: 8px;
}

.persona-detail-audit {
  font-size: 12px;
  border-radius: 6px;
  padding: 6px 10px;
  margin-bottom: 8px;
}

.persona-detail-audit.ok {
  color: #27ae60;
  background: rgba(46, 204, 113, 0.12);
}

.persona-detail-audit.warn {
  color: #b7950b;
  background: rgba(241, 196, 15, 0.15);
}

.persona-detail-body {
  flex: 1;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 12px;
  line-height: 1.7;
  background: var(--hover-bg, rgba(0, 0, 0, 0.03));
  border: 1px solid var(--border-color, #e5e7eb);
  border-radius: 6px;
  padding: 12px;
  color: var(--text-primary, #2c3e50);
}

.persona-detail-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 10px;
}

.persona-detail-hint {
  font-size: 11px;
  color: var(--text-secondary, #7f8c8d);
  line-height: 1.5;
}

.btn-mini.primary {
  background: #3498db;
  border-color: #3498db;
  color: #fff;
}

.persona-pick-preview {
  font-size: 11px;
  color: var(--text-secondary, #7f8c8d);
  margin-top: 2px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.persona-status-panel {
  padding: 20px;
  overflow-y: auto;
}

.status-card {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 14px;
  border-radius: 8px;
  margin-bottom: 10px;
  border: 1px solid var(--border-color, #e5e7eb);
  background: var(--card-bg, #fff);
}

.status-card.ok { border-left: 3px solid #2ecc71; }
.status-card.bad { border-left: 3px solid #e74c3c; }
.status-card.neutral { border-left: 3px solid #3498db; }

.status-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  flex-shrink: 0;
}

.status-dot.online { background: #2ecc71; }
.status-dot.offline { background: #e74c3c; }

.status-text {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 13px;
  color: var(--text-primary, #2c3e50);
}

.status-sub {
  font-size: 11px;
  color: var(--text-secondary, #7f8c8d);
}

.btn-mini {
  font-size: 11px;
  padding: 4px 8px;
  border-radius: 5px;
  border: 1px solid var(--border-color, #e5e7eb);
  background: transparent;
  color: var(--text-secondary, #6b7280);
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.persona-message {
  font-size: 12px;
  color: #2980b9;
  background: rgba(52, 152, 219, 0.1);
  border-radius: 6px;
  padding: 8px 10px;
  margin-bottom: 10px;
}

.persona-message.warn {
  color: #b7950b;
  background: rgba(241, 196, 15, 0.15);
}

.persona-contract {
  margin-top: 12px;
  font-size: 12px;
  color: var(--text-secondary, #7f8c8d);
}

.persona-contract summary {
  cursor: pointer;
  font-size: 12px;
  color: #2980b9;
}

.persona-contract pre {
  margin-top: 8px;
  max-height: 260px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 11px;
  line-height: 1.6;
  background: var(--hover-bg, rgba(0, 0, 0, 0.03));
  border: 1px solid var(--border-color, #e5e7eb);
  border-radius: 6px;
  padding: 10px;
  color: var(--text-primary, #2c3e50);
}

.persona-busy {
  font-size: 12px;
  color: var(--text-secondary, #7f8c8d);
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.spinner {
  width: 12px;
  height: 12px;
  border: 2px solid rgba(52, 152, 219, 0.3);
  border-top-color: #3498db;
  border-radius: 50%;
  animation: persona-spin 0.8s linear infinite;
}

@keyframes persona-spin {
  to { transform: rotate(360deg); }
}

.persona-help {
  font-size: 12px;
  line-height: 1.7;
  color: var(--text-secondary, #7f8c8d);
  border-top: 1px dashed var(--border-color, #e5e7eb);
  padding-top: 10px;
}

.persona-help p { margin: 0 0 6px; }

/* 设置弹窗底部 */
.settings-dialog-footer {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 10px;
  padding: 16px 20px;
  border-top: 1px solid var(--border-color, #f0f0f0);
  background: var(--card-bg, white);
  flex-shrink: 0;
}

.conv-title {
  font-size: 14px;
  color: var(--text-primary, #2c3e50);
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.conv-meta {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: #7f8c8d;
  margin-top: 4px;
}

.empty-conversations {
  text-align: center;
  padding: 20px;
  color: #95a5a6;
  font-size: 14px;
}
.conversations-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 24px 12px;
  text-align: center;
  color: var(--text-muted, #7f8c8d);
  font-size: 13px;
  line-height: 1.6;
}
.conversations-state.is-error { color: var(--danger-color, #c0392b); }
.conversations-retry-btn,
.conversation-inline-error button,
.chat-inline-retry {
  padding: 4px 12px;
  border: 1px solid currentColor;
  border-radius: 4px;
  background: transparent;
  color: inherit;
  font-size: 12px;
  cursor: pointer;
}
.conversation-inline-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
  padding: 8px 10px;
  border: 1px solid color-mix(in srgb, var(--warning-color, #9a6500) 40%, var(--card-bg, #fff));
  border-radius: 6px;
  background: color-mix(in srgb, var(--warning-color, #9a6500) 13%, var(--card-bg, #fff));
  color: var(--warning-color, #7a4b00);
  font-size: 12px;
  line-height: 1.5;
}
.chat-inline-error {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
  padding: 10px 12px;
  border: 1px solid color-mix(in srgb, var(--warning-color, #9a6500) 40%, var(--card-bg, #fff));
  border-radius: 8px;
  background: color-mix(in srgb, var(--warning-color, #9a6500) 13%, var(--card-bg, #fff));
  color: var(--warning-color, #7a4b00);
  font-size: 13px;
  line-height: 1.5;
}
.chat-inline-error > span { flex: 1; }
.chat-inline-dismiss {
  flex: none;
  width: 24px;
  height: 24px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: inherit;
  font-size: 18px;
  line-height: 1;
  cursor: pointer;
}

/* 对话分组样式 */
.panel-header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.toggle-group-btn {
  background: transparent;
  border: 1px solid var(--border-color, #ddd);
  border-radius: 6px;
  padding: 4px 8px;
  cursor: pointer;
  display: flex;
  align-items: center;
  gap: 4px;
  color: var(--text-secondary, #666);
  font-size: 12px;
  transition: all 0.2s;
}

.toggle-group-btn:hover {
  background: var(--border-color, #f0f0f0);
  color: var(--text-primary, #333);
}

.toggle-group-btn.active {
  background: #5b5bd6;
  border-color: #5b5bd6;
  color: white;
}

.conv-group {
  margin-bottom: 4px;
}

.conv-group-header {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 10px 12px;
  background: var(--bg-tertiary, #f8f9fa);
  border-radius: 6px;
  cursor: pointer;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-primary, #333);
  transition: background 0.2s;
}

.conv-group-header:hover {
  background: var(--bg-tertiary, #e9ecef);
}

.conv-group-title {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conv-group-count {
  background: var(--border-color, #e0e0e0);
  color: var(--text-secondary, #666);
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 10px;
  font-weight: 500;
}

.conv-group-items {
  padding-left: 8px;
  border-left: 2px solid var(--border-color, #e0e0e0);
  margin-left: 12px;
}

.conv-group-items .conversation-item {
  border-radius: 6px;
}

.conv-group-items .conversation-item:hover {
  background-color: var(--bg-tertiary, #f0f4ff);
}

.conv-group-items .conv-content {
  padding: 8px 10px;
}

.chat-messages {
  flex: 1;
  overflow-y: auto;
  padding: 20px;
  background-color: var(--bg-tertiary, #f5f5f5);
}

.empty-chat {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 100%;
  color: #95a5a6;
}

.empty-icon {
  font-size: 48px;
  margin-bottom: 10px;
}

.empty-hint {
  font-size: 12px;
  margin-top: 8px;
  color: #bdc3c7;
}

.message-wrapper {
  display: flex;
  margin-bottom: 10px;
}

.message-wrapper.message-self {
  justify-content: flex-end;
}

.message-bubble {
  max-width: 70%;
  padding: 10px 14px;
  border-radius: 18px;
  display: flex;
  gap: 10px;
  align-items: flex-start;
}

.message-left {
  background-color: var(--card-bg, white);
  border-bottom-left-radius: 4px;
  flex-direction: row;
  margin-right: auto;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.1);
}

.message-right {
  background-color: #3498db;
  color: white;
  border-bottom-right-radius: 4px;
  flex-direction: row-reverse;
  margin-left: auto;
}

.message-content {
  display: flex;
  flex-direction: column;
}

.message-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
  font-size: 12px;
}

.message-left .message-header {
  color: #7f8c8d;
}

.message-right .message-header {
  color: rgba(255, 255, 255, 0.8);
}

.message-sender {
  font-weight: 500;
}

.message-text {
  word-break: break-word;
  line-height: 1.35;
  font-size: 14px;
  white-space: pre-wrap;
}

.message-text p {
  margin: 4px 0;
}

.message-text ul,
.message-text ol {
  margin: 4px 0;
  padding-left: 20px;
}

.message-text li {
  margin: 2px 0;
}

.message-text h1,
.message-text h2,
.message-text h3,
.message-text h4 {
  margin: 6px 0 4px;
  font-size: 1.1em;
}

.message-actions {
  display: flex;
  gap: 8px;
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px solid rgba(0, 0, 0, 0.06);
}

/* 自己发的消息：操作条右对齐 */
.message-actions.self-actions {
  justify-content: flex-end;
}

.msg-action-btn.forward-btn {
  color: #2980b9;
}

.msg-action-btn.forward-btn:hover {
  background: rgba(52, 152, 219, 0.12);
}

.msg-action-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 8px;
  border: none;
  background: transparent;
  color: #7f8c8d;
  font-size: 12px;
  cursor: pointer;
  border-radius: 4px;
  transition: all 0.2s;
}

.msg-action-btn:hover {
  background-color: rgba(52, 152, 219, 0.1);
  color: #3498db;
}

.msg-action-btn svg {
  flex-shrink: 0;
}

.msg-action-btn.voice-btn.generating {
  color: #f39c12;
  cursor: not-allowed;
  opacity: 0.9;
}

.msg-action-btn.voice-btn.playing {
  color: #27ae60;
}

.msg-action-btn .spin-icon {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.voice-player {
  margin-top: 10px;
  padding: 8px 12px;
  background: linear-gradient(135deg, #e8f5e9 0%, #f1f8e9 100%);
  border-radius: 8px;
  border: 1px solid #c8e6c9;
}

.voice-player audio {
  width: 100%;
  max-width: 400px;
}

/* 系统消息样式 */
.message-system {
  justify-content: center;
}

.message-system-bubble {
  background-color: var(--bg-tertiary, #f0f7ff);
  border: 1px solid #d0e3ff;
  border-radius: 12px;
  max-width: 90%;
  margin: 10px auto;
  padding: 12px 16px;
}

.message-system-text {
  color: #4a6fa5;
  font-size: 13px;
  line-height: 1.6;
}

.loading-indicator {
  text-align: center;
  padding: 10px;
  color: #7f8c8d;
}

.loading-dots::after {
  content: '...';
  animation: dots 1.5s steps(4, end) infinite;
}

@keyframes dots {
  0%, 20% { content: ''; }
  40% { content: '.'; }
  60% { content: '..'; }
  80%, 100% { content: '...'; }
}

.chat-input-area {
  padding: 12px 20px 15px;
  background-color: var(--card-bg, white);
  border-top: 1px solid var(--border-color, #e0e0e0);
}

.model-selector-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
  padding: 8px 12px;
  background: linear-gradient(135deg, #f8fbff 0%, #f1f5fb 100%);
  border: 1px solid #e3ebf5;
  border-radius: 10px;
}

.model-selector {
  display: flex;
  align-items: center;
  flex: 1 1 65%;
  min-width: 220px;
  max-width: 340px;
  gap: 8px;
  color: #4a5568;
  font-size: 13px;
}

@media (max-width: 760px) {
  .settings-dialog { max-height: 94dvh; }
  .settings-panel-body { flex-direction: column; }
  .settings-sidebar {
    width: auto;
    max-height: 32dvh;
    overflow-y: auto;
    border-right: 0;
    border-bottom: 1px solid var(--border-color);
  }
  .settings-content { flex: 1 1 auto; min-height: 0; }
  .settings-sidebar > * { flex-shrink: 0; }
  .settings-sidebar .provider-list {
    display: flex;
    flex: none;
    overflow-x: auto;
    gap: 4px;
  }
  .provider-item { flex: 0 0 195px; padding: 8px 10px; }
  .provider-item .provider-url { display: none; }
  .sidebar-header { padding: 6px 12px; }
  .provider-header, .config-form, .form-section, .model-section { padding: 12px; }
  .model-switch-row button { justify-content: center; flex-grow: 1; }
  .section-actions .search-input { width: 100%; box-sizing: border-box; }

  .model-selector-bar {
    flex-wrap: wrap;
    gap: 6px 10px;
    padding: 6px 8px;
  }

  .model-selector-bar .model-selector {
    flex: 1 1 100%;
    min-width: 0;
    max-width: none;
  }

  .model-selector-bar .model-tip {
    flex: 1 1 100%;
    max-width: 100%;
  }
}

.model-selector svg {
  color: #7f8c8d;
  flex-shrink: 0;
}

.model-loading {
  font-size: 12px;
  color: #95a5a6;
  font-style: italic;
}

.model-error {
  font-size: 14px;
  color: #e74c3c;
  cursor: help;
  padding: 0 4px;
}

.model-empty-tip {
  color: #e67e22 !important;
  background: rgba(230, 126, 34, 0.08) !important;
  border-color: rgba(230, 126, 34, 0.25) !important;
  font-size: 12px !important;
}

.model-refresh-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  width: 26px;
  height: 26px;
  border: 1px solid #cbd5e0;
  background-color: var(--card-bg, white);
  border-radius: 6px;
  color: #7f8c8d;
  cursor: pointer;
  transition: all 0.2s;
}

.model-refresh-btn:hover {
  border-color: #3498db;
  color: #3498db;
  background-color: var(--bg-tertiary, #f0f7ff);
}

.model-tip {
  font-size: 12px;
  color: #5b5bd6;
  background: rgba(91, 91, 214, 0.08);
  padding: 3px 10px;
  border-radius: 10px;
  white-space: nowrap;
  flex: 0 1 auto;
  min-width: 0;
  max-width: 35%;
  overflow: hidden;
  text-overflow: ellipsis;
}

.model-tip b {
  font-weight: 600;
}

/* 模型来源标签：与模型名并排，避免「同名模型分不清哪家」 */
.model-provider-tag {
  margin-left: 6px;
  padding: 0 6px;
  border-radius: 8px;
  font-size: 11px;
  line-height: 16px;
  color: #4f46e5;
  background: rgba(79, 70, 229, 0.12);
  border: 1px solid rgba(79, 70, 229, 0.25);
}

.input-wrapper.is-drop-target {
  outline: 2px dashed #6366f1;
  outline-offset: 2px;
  background: #eef2ff;
}

.input-wrapper {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

/* 待发送图片预览 */
.pending-image {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  border: 1px solid var(--border-color, #dfe4ea);
  border-radius: 10px;
  background: var(--bg-tertiary, #f8f9fa);
  width: fit-content;
  max-width: 100%;
}
.pending-image-thumb { width: 36px; height: 36px; object-fit: cover; border-radius: 6px; flex-shrink: 0; }
.pending-image-name {
  font-size: 12px;
  color: var(--text-secondary, #666);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 180px;
}
.pending-image-remove {
  border: none;
  background: transparent;
  color: var(--text-muted, #999);
  cursor: pointer;
  font-size: 12px;
  padding: 0 2px;
}
.pending-image-remove:hover { color: #e74c3c; }

.input-row { display: flex; align-items: center; gap: 10px; }

.attach-btn {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  border: 1px solid var(--border-color, #dfe4ea);
  border-radius: 50%;
  background: var(--card-bg, #fff);
  color: var(--text-secondary, #5b6b7c);
  cursor: pointer;
  transition: all 0.18s;
}
.attach-btn:hover:not(:disabled) {
  border-color: var(--accent-color, #3498db);
  color: var(--accent-color, #3498db);
  background: rgba(52, 152, 219, 0.08);
}
.attach-btn:disabled { opacity: 0.5; cursor: not-allowed; }
.image-file-input { display: none; }

/* 气泡里已发送的图片 */
.message-image {
  max-width: 220px;
  max-height: 220px;
  border-radius: 8px;
  margin-bottom: 6px;
  display: block;
}

.input-wrapper .input-row input[type="text"] {
  flex: 1;
  padding: 12px 16px;
  border: 1px solid var(--border-color, #ddd);
  border-radius: 24px;
  font-size: 14px;
  outline: none;
  transition: border-color 0.2s;
}

.input-wrapper .input-row input[type="text"]:focus {
  border-color: #3498db;
}

.input-wrapper .input-row input[type="text"]:disabled {
  background-color: var(--bg-tertiary, #f5f5f5);
  cursor: not-allowed;
}

.send-btn {
  padding: 12px 24px;
  background-color: #3498db;
  color: white;
  border: none;
  border-radius: 24px;
  font-size: 14px;
  cursor: pointer;
  transition: background-color 0.2s;
}

.send-btn:hover:not(:disabled) {
  background-color: #2980b9;
}

.send-btn:disabled {
  background-color: #bdc3c7;
  cursor: not-allowed;
}

.conversation-info {
  font-size: 12px;
  color: #7f8c8d;
  margin-top: 8px;
  text-align: center;
}

/* 积分不足提示条 */
.credits-banner {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 14px 18px;
  margin: 0 16px 12px;
  border-radius: 10px;
  background: linear-gradient(135deg, #fff8e6 0%, #fff3cd 100%);
  border: 1px solid #ffc107;
  box-shadow: 0 2px 8px rgba(255, 193, 7, 0.15);
  animation: bannerIn 0.3s ease;
}

@keyframes bannerIn {
  from { opacity: 0; transform: translateY(-8px); }
  to { opacity: 1; transform: translateY(0); }
}

.credits-banner-icon {
  flex-shrink: 0;
  color: #f39c12;
  margin-top: 1px;
}

.credits-banner-body {
  flex: 1;
  min-width: 0;
}

.credits-banner-title {
  font-size: 14px;
  color: #856404;
  font-weight: 600;
  margin-bottom: 10px;
  line-height: 1.5;
}

.credits-banner-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.banner-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  border-radius: 20px;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  border: none;
  transition: all 0.2s;
  white-space: nowrap;
}

.banner-btn-primary {
  background: linear-gradient(135deg, #27ae60 0%, #2ecc71 100%);
  color: white;
  box-shadow: 0 2px 6px rgba(39, 174, 96, 0.25);
}

.banner-btn-primary:hover {
  transform: translateY(-1px);
  box-shadow: 0 4px 10px rgba(39, 174, 96, 0.35);
}

.banner-btn-upgrade {
  background: linear-gradient(135deg, #667eea 0%, #764ba2 100%);
  color: white;
  box-shadow: 0 2px 6px rgba(102, 126, 234, 0.25);
}

.banner-btn-upgrade:hover {
  transform: translateY(-1px);
  box-shadow: 0 4px 10px rgba(102, 126, 234, 0.35);
}

.banner-btn-close {
  background: rgba(0,0,0,0.05);
  color: #856404;
  padding: 6px 8px;
}

.banner-btn-close:hover {
  background: rgba(0,0,0,0.1);
}

/* 扣费成功轻量提示 */
.credit-hint-toast {
  position: absolute;
  bottom: 88px;
  left: 50%;
  transform: translateX(-50%);
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 8px 16px;
  background: rgba(39, 174, 96, 0.95);
  color: white;
  font-size: 13px;
  font-weight: 500;
  border-radius: 20px;
  box-shadow: 0 4px 12px rgba(39, 174, 96, 0.3);
  z-index: 50;
  backdrop-filter: blur(6px);
  white-space: nowrap;
}

.credit-hint-enter-active,
.credit-hint-leave-active {
  transition: all 0.35s ease;
}

.credit-hint-enter-from,
.credit-hint-leave-to {
  opacity: 0;
  transform: translate(-50%, 12px);
}

/* AI 分析结果的推荐提示 */
.analysis-extra-hint {
  padding: 8px 12px;
  margin-bottom: 10px;
  border-radius: 8px;
  background: linear-gradient(135deg, #f0f1ff 0%, #eef6ff 100%);
  color: #4b4fa3;
  font-size: 12.5px;
  line-height: 1.55;
  border: 1px solid #d9dcff;
}
.analysis-extra-hint b {
  color: #5b5bd6;
  font-weight: 600;
}

/* ===================== 暗色主题：输入区 ===================== */
/* 模型选择条与提示块用的是浅色渐变 / 半透明浅紫，不随变量走，需要单独覆盖 */
.theme-dark .model-selector-bar {
  background: linear-gradient(135deg, #1e293b 0%, #16213e 100%);
  border-color: #24304a;
}
.theme-dark .model-selector { color: #cbd5e1; }
.theme-dark .model-refresh-btn {
  color: #94a3b8;
  border-color: #334155;
  background-color: rgba(255, 255, 255, 0.06);
}
.theme-dark .model-tip {
  color: #c7d2fe;
  background: rgba(129, 140, 248, 0.18);
}
.theme-dark .input-wrapper input {
  background-color: rgba(255, 255, 255, 0.05);
  color: #e5e7eb;
}
.theme-dark .input-wrapper input::placeholder { color: #94a3b8; }
.theme-dark .send-btn:disabled {
  background-color: #3a4560;
  color: #94a3b8;
}

/* ===================== RAG：引用开关与引用列表 ===================== */
.kb-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 6px 4px;
  font-size: 12px;
  color: #64748b;
  cursor: pointer;
  user-select: none;
}
.kb-toggle input {
  accent-color: #6366f1;
  cursor: pointer;
  flex: 0 0 auto;
  width: 15px;
  height: 15px;
  margin: 0;
  padding: 0;
}
.theme-dark .kb-toggle { color: #94a3b8; }
</style>
