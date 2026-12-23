
<template>
  <div class="chat-interface">
    <!-- 顶部群聊选择器 -->
    <div class="chat-header">
      <div class="group-selector">
        <button @click="loadMessages" class="hdr-btn" :disabled="isLoading" title="刷新消息">
          <Icon v-if="!isLoading" name="refresh" :size="16" />
          <span v-else class="hdr-spinner"></span>
        </button>
        <button
          @click="toggleSelectionMode"
          class="hdr-btn hdr-btn-selection"
          :class="{ active: isSelectionMode }"
          :title="isSelectionMode ? '退出多选' : '多选消息（批量删除 / AI 分析）'"
        >
          <Icon :name="isSelectionMode ? 'close' : 'check-circle'" :size="16" />
          <span class="hdr-btn-label">{{ isSelectionMode ? '退出多选' : '多选' }}</span>
        </button>
      </div>
      <div v-if="currentGroupName" class="current-group">
        <Icon name="group" :size="14" />
        <span class="current-group-name">{{ currentGroupName }}</span>
      </div>
    </div>

    <!-- 选择模式操作栏 -->
    <div v-if="isSelectionMode" class="selection-toolbar">
      <div class="selection-info">
        <span class="selected-count">
          <Icon name="check-circle" :size="13" />
          已选择 <b>{{ selectedMessages.length }}</b> 条
        </span>
        <label class="selection-mode-label">
          <input type="checkbox" v-model="isMultiSelect" />
          多选模式
        </label>
      </div>
      <div class="selection-actions">
        <div class="quick-select">
          <span class="quick-select-icon"><Icon name="list" :size="12" /></span>
          <input
            type="number"
            v-model="quickSelectCount"
            min="1"
            placeholder="数量"
            class="quick-select-input"
          />
          <button @click="selectRecentMessages" class="toolbar-btn">
            <Icon name="schedule" :size="13" /> 选择最近
          </button>
        </div>
        <button @click="clearSelection" class="toolbar-btn">
          <Icon name="close" :size="13" /> 清空
        </button>
        <button
          v-if="capabilities.forwardSend"
          @click="forwardSelected"
          :disabled="selectedMessages.length === 0"
          class="toolbar-btn"
        >
          <Icon name="send" :size="13" /> 合并转发
        </button>
        <button v-else-if="group?.official" class="toolbar-btn" :disabled="!selectedMessages.length"
                title="整理为可编辑的文字，确认后发到本群" @click="shareSelected">
          <Icon name="send" :size="13" /> 合并分享
        </button>
        <button
          @click="deleteSelected"
          :disabled="selectedMessages.length === 0"
          class="toolbar-btn toolbar-btn-danger"
        >
          <Icon name="trash" :size="13" /> 删除
        </button>
        <button
          @click="openAnalysisPicker"
          :disabled="selectedMessages.length === 0"
          class="toolbar-btn toolbar-btn-primary"
        >
          <Icon name="robot" :size="13" /> AI 分析
        </button>
      </div>
    </div>

    <!-- AI 分析类型选择弹窗 -->
    <div v-if="showAnalysisPicker" class="analysis-picker-mask" @click.self="closeAnalysisPicker">
      <div class="analysis-picker">
        <div class="analysis-picker-header">
          <div class="analysis-picker-title">选择分析维度</div>
          <div class="analysis-picker-sub">
            不同维度产出对「融入圈子」有不同价值的洞察
            <span v-if="groupTypeLabel" class="analysis-picker-gt">（当前群类型：{{ groupTypeLabel }}）</span>
          </div>
          <button class="analysis-picker-close" @click="closeAnalysisPicker" title="关闭">
            <Icon name="close" :size="16" />
          </button>
        </div>
        <div class="analysis-picker-grid">
          <button
            v-for="opt in analysisTypeOptions"
            :key="opt.value"
            :class="['analysis-picker-item', { recommended: opt.recommended }]"
            :disabled="selectedMessages.length === 0"
            @click="analyzeWithType(opt.value)"
          >
            <div class="analysis-picker-icon"><Icon :name="opt.iconName" :size="24" /></div>
            <div class="analysis-picker-info">
              <div class="analysis-picker-name">
                {{ opt.label }}
                <Icon v-if="opt.recommendedBadge" name="star" :size="12" style="color:#f59e0b;margin-left:2px" />
                <span v-if="opt.recommended" class="recommended-tag">推荐</span>
              </div>
              <div class="analysis-picker-desc">{{ opt.desc }}</div>
            </div>
          </button>
        </div>
        <!-- 用户附加输入框：和转发内容一起发给 LLM -->
        <div class="analysis-picker-input-area">
          <textarea
            v-model="analysisUserPrompt"
            class="analysis-picker-input"
            placeholder="补充说明（可选）：例如『重点分析图片内容』或『我刚进群，帮我找共同话题』..."
            rows="2"
            maxlength="500"
            @keydown.enter.prevent="analyzeWithType(analysisTypeOptions[0]?.value)"
          ></textarea>
        </div>
      </div>
    </div>
    <!-- 群日报「今日速览」（AI 摘要阶段 3）：打开群聊时自动拉取该群最新一期 -->
    <div v-if="groupDigest" class="group-digest">
      <div class="digest-header">
        <span class="digest-title"><Icon name="chart" :size="14" /> 今日速览</span>
        <span class="digest-date">{{ groupDigest.digestDate || '今天' }}</span>
        <span
          v-if="digestSentimentLabel"
          class="ai-sentiment"
          :class="'st-' + (groupDigest.sentiment || '')"
        >{{ digestSentimentLabel }}</span>
        <span class="digest-actions">
          <button class="digest-btn" @click="toggleDigestExpand" :title="digestExpanded ? '收起速览' : '展开完整速览'">
            {{ digestExpanded ? '收起' : '展开' }}
          </button>
          <button
            v-if="isAdmin"
            class="digest-btn"
            :disabled="digestPushing || groupDigest.invalid"
            :title="groupDigest.invalid ? '请先重新生成有效速览' : '把这一期速览发送到该 QQ 群（手动触发）'"
            @click="openPushConfirm"
          >
            <span v-if="digestPushing" class="msg-action-spinner"></span>
            {{ digestPushing ? '推送中…' : '推送到群' }}
          </button>
          <button class="digest-btn primary" :disabled="digestGenerating" @click="generateDigest">
            <span v-if="digestGenerating" class="msg-action-spinner"></span>
            {{ digestGenerating ? '生成中…' : '重新生成' }}
          </button>
        </span>
      </div>
      <div class="digest-summary" :class="{ expanded: digestExpanded }">{{ groupDigest.summary }}</div>
      <div v-if="digestTags.length" class="ai-summary-tags">
        <button v-for="tag in digestTags" :key="tag" class="ai-tag clickable" title="搜索该标签" @click="openTagSearch(tag)">#{{ tag }}</button>
      </div>
      <div v-if="digestExpanded" class="digest-meta">
        <span v-if="groupDigest.messageCount != null">共 {{ groupDigest.messageCount }} 条消息参与生成</span>
        <span v-if="groupDigest.model"> · 模型 {{ groupDigest.model }}</span>
      </div>
      <!-- 历史速览：点击切换查看某一期（只用已拉到的数据，不触发新的生成） -->
      <div v-if="digestExpanded && digestHistory.length > 1" class="digest-history">
        <span class="digest-history-label">历史速览</span>
        <button
          v-for="item in digestHistory"
          :key="item.digestDate"
          class="digest-history-chip"
          :class="{ active: item.digestDate === groupDigest.digestDate }"
          @click="viewHistoryDigest(item)"
        >{{ item.digestDate }}</button>
        <span class="digest-history-tools">
          <button class="digest-btn" @click="toggleHistoryPanel">
            {{ historyPanelOpen ? '收起列表' : '全部历史' }}
          </button>
          <button class="digest-btn" :disabled="digestExporting" @click="exportDigests">
            {{ digestExporting ? '导出中…' : '导出 Markdown' }}
          </button>
        </span>
      </div>
      <!-- 全部历史：日期 / 条数 / 一句话，点击即在该群速览卡片中查看 -->
      <div v-if="digestExpanded && historyPanelOpen" class="digest-history-panel">
        <div v-if="digestHistoryLoading" class="digest-history-loading">加载中…</div>
        <template v-else>
          <button
            v-for="item in digestHistory"
            :key="'h-' + item.digestDate"
            class="digest-history-row"
            :class="{ active: item.digestDate === groupDigest.digestDate }"
            @click="viewHistoryDigest(item)"
          >
            <span class="digest-history-row-date">{{ item.digestDate }}</span>
            <span class="digest-history-row-count">{{ item.messageCount ?? '-' }} 条</span>
            <span class="digest-history-row-summary">{{ item.summary }}</span>
          </button>
          <div class="digest-history-footer">
            <span class="digest-history-total">已加载 {{ digestHistory.length }} 期</span>
            <button
              v-if="digestHistory.length >= digestHistoryLimit && digestHistoryLimit < 200"
              class="digest-btn"
              :disabled="digestHistoryLoading"
              @click="loadMoreHistory"
            >加载更多（每页 30）</button>
            <span v-else class="digest-history-total">已到最早一期</span>
          </div>
        </template>
      </div>
    </div>
    <!-- 无日报：一行很淡的提示，点击即可生成（不占空间） -->
    <div v-else-if="groupId" class="group-digest digest-empty">
      <button class="digest-empty-btn" :disabled="digestGenerating" @click="generateDigest">
        <span v-if="digestGenerating" class="msg-action-spinner"></span>
        {{ digestGenerating ? '正在生成今日速览，请稍候…' : '今日暂无速览，点击生成' }}
      </button>
    </div>

    <div class="messages-area" ref="messagesContainer" @scroll="handleScroll">
      <div v-if="isLoadingMore" class="load-more-hint">加载更早的消息...</div>
      <div v-if="messages.length === 0 && !isLoading" class="empty-state">
        <div class="empty-icon"><Icon name="chat" :size="48" /></div>
        <p>请选择群聊开始对话</p>
      </div>
      
      <div v-else-if="isLoading" class="loading-state">
        <div class="loading-spinner"></div>
        <p>加载消息中...</p>
      </div>
      
      <div v-else class="messages-list">
        <div
          v-for="message in renderMessages"
          :key="message.id"
          :id="'msg-' + message.id"
          class="message-wrapper"
          :class="{
            'message-self': isSelfMessage(message),
            'message-other': !isSelfMessage(message),
            'message-selected': isSelected(message.id),
            'selection-mode': isSelectionMode,
            'message-last-seen': lastSeenAnchorId != null && message.id === lastSeenAnchorId,
            'message-highlight': highlightedMessageId === message.id
          }"
          @click="isSelectionMode && toggleMessageSelection(message.id)"
        >
          <!-- 选择框 -->
          <div v-if="isSelectionMode" class="message-checkbox" @click.stop>
            <input 
              type="checkbox" 
              :checked="isSelected(message.id)"
              @change="toggleMessageSelection(message.id)"
            />
          </div>
          
          <!-- 群消息（左对齐） -->
          <div v-if="!isSelfMessage(message)" class="message-bubble message-left">
            <img 
              :src="getAvatar(message.userQq)" 
              class="message-avatar-img"
              @error="handleAvatarError"
            />
            <div class="message-content-wrapper">
              <div class="message-header">
                <span class="message-user">{{ message.userNickname || message.userName || '未知用户' }}</span>
                <span class="message-time">{{ formatTime(message.sendTime || message.timestamp) }}</span>
              </div>
              <!-- 消息内容 -->
              <MessageContent :message="message" :qq-nickname-map="qqNicknameMap" :gallery="chatImageGallery" @navigate-to-message="handleNavigateToMessage" />
              <div v-if="message.reactions && message.reactions.length" class="msg-reactions">
                <button
                  v-for="r in message.reactions"
                  :key="r.emojiId"
                  class="msg-reaction-chip"
                  :title="'取消 ' + reactionChar(r.emojiId)"
                  @click.stop="toggleReaction(message, r.emojiId, false)"
                >{{ reactionChar(r.emojiId) }} {{ r.count }}</button>
              </div>
              <!-- 按需摘要按钮（悬停显示） -->
              <div class="msg-actions" @click.stop>
                <button v-if="capabilities.reaction" class="msg-action-btn" title="贴一个 QQ 表情" @click="openReactionPicker(message)">
                  <Icon name="star" :size="12" /> 表情
                </button>
                <button v-if="capabilities.poke" class="msg-action-btn" title="戳一戳这个成员" @click="pokeUser(message)">
                  <Icon name="user" :size="12" /> 戳一戳
                </button>
                <button class="msg-action-btn" title="回复这条消息（发送身份：机器人）" @click="startReply(message)">
                  <Icon name="back" :size="12" /> 回复
                </button>
                <button
                  class="msg-action-btn"
                  :disabled="isSummarizing(message.id)"
                  :title="message.aiSummaryView ? '重新生成摘要' : '为这条消息生成 AI 摘要'"
                  @click="summarizeOne(message)"
                >
                  <span v-if="isSummarizing(message.id)" class="msg-action-spinner"></span>
                  <Icon v-else name="robot" :size="12" />
                  {{ isSummarizing(message.id) ? '生成中…' : (message.aiSummaryView ? '重新摘要' : 'AI 摘要') }}
                </button>
              </div>
              <!-- AI 摘要（结构化：标签 + 情感 + 一句话摘要） -->
              <div v-if="message.aiSummaryView" class="ai-summary">
                <div class="ai-summary-header">
                  <span class="ai-icon"><Icon name="robot" :size="14" /></span>
                  <span>AI 摘要</span>
                  <span v-if="message.aiSummaryView.sentimentLabel" class="ai-sentiment" :class="'st-' + message.aiSummaryView.sentiment">
                    {{ message.aiSummaryView.sentimentLabel }}
                  </span>
                </div>
                <div class="ai-summary-content">{{ message.aiSummaryView.text }}</div>
                <div v-if="message.aiSummaryView.tags.length" class="ai-summary-tags">
                  <button
                    v-for="tag in message.aiSummaryView.tags"
                    :key="tag"
                    class="ai-tag clickable"
                    title="搜索该标签"
                    @click.stop="openTagSearch(tag)"
                  >#{{ tag }}</button>
                </div>
              </div>
            </div>
          </div>
          
          <!-- 用户消息（右对齐） -->
          <div v-else class="message-bubble message-right">
            <img 
              :src="getAvatar(message.userQq)" 
              class="message-avatar-img"
              @error="handleAvatarError"
            />
            <div class="message-content-wrapper">
              <div class="message-header">
                <span class="message-time">{{ formatTime(message.sendTime || message.timestamp) }}</span>
                <span class="message-user">{{ message.userNickname || message.userName || '我' }}</span>
              </div>
              <!-- 消息内容 -->
              <MessageContent :message="message" :qq-nickname-map="qqNicknameMap" :gallery="chatImageGallery" @navigate-to-message="handleNavigateToMessage" />
              <div v-if="message.reactions && message.reactions.length" class="msg-reactions">
                <button
                  v-for="r in message.reactions"
                  :key="r.emojiId"
                  class="msg-reaction-chip"
                  :title="'取消 ' + reactionChar(r.emojiId)"
                  @click.stop="toggleReaction(message, r.emojiId, false)"
                >{{ reactionChar(r.emojiId) }} {{ r.count }}</button>
              </div>
              <!-- 按需摘要按钮（悬停显示） -->
              <div class="msg-actions" @click.stop>
                <button v-if="capabilities.reaction" class="msg-action-btn" title="贴一个 QQ 表情" @click="openReactionPicker(message)">
                  <Icon name="star" :size="12" /> 表情
                </button>
                <button v-if="capabilities.poke" class="msg-action-btn" title="戳一戳这个成员" @click="pokeUser(message)">
                  <Icon name="user" :size="12" /> 戳一戳
                </button>
                <button class="msg-action-btn" title="回复这条消息（发送身份：机器人）" @click="startReply(message)">
                  <Icon name="back" :size="12" /> 回复
                </button>
                <button
                  class="msg-action-btn"
                  :disabled="isSummarizing(message.id)"
                  :title="message.aiSummaryView ? '重新生成摘要' : '为这条消息生成 AI 摘要'"
                  @click="summarizeOne(message)"
                >
                  <span v-if="isSummarizing(message.id)" class="msg-action-spinner"></span>
                  <Icon v-else name="robot" :size="12" />
                  {{ isSummarizing(message.id) ? '生成中…' : (message.aiSummaryView ? '重新摘要' : 'AI 摘要') }}
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- 推送日报确认弹窗（手动触发，发送前展示原文） -->
    <!-- 表情回应选择器 -->
    <div v-if="reactionTarget" class="reaction-mask" @click.self="reactionTarget = null">
      <div class="reaction-panel">
        <div class="reaction-title">贴一个 QQ 表情</div>
        <div class="reaction-grid">
          <button v-for="e in REACTION_EMOJIS" :key="e.id" class="reaction-item" @click="pickReaction(e.id)">
            {{ e.char }}
          </button>
        </div>
        <button class="reaction-cancel" @click="reactionTarget = null">取消</button>
      </div>
    </div>

    <div v-if="pushConfirmOpen" class="push-confirm-mask" @click.self="pushConfirmOpen = false">
      <div class="push-confirm">
        <div class="push-confirm-title">推送到 QQ 群</div>
        <div class="push-confirm-sub">将向群 <b>{{ groupId }}</b> 发送以下内容（手动触发，不可撤回）：</div>
        <pre class="push-confirm-text">{{ pushPreviewText }}</pre>
        <div class="push-confirm-actions">
          <button class="digest-btn" @click="pushConfirmOpen = false">取消</button>
          <button class="digest-btn primary" :disabled="digestPushing" @click="confirmPush">
            {{ digestPushing ? '推送中…' : '确认发送' }}
          </button>
        </div>
      </div>
    </div>

    <!-- 标签 / 关键词搜索面板 -->
    <div v-if="searchOpen" class="tag-search-panel">
      <div class="tag-search-header">
        <span class="tag-search-title">
          <Icon name="search" :size="14" />
          {{ searchTag ? `标签：${searchTag}` : '搜索消息' }}
        </span>
        <button class="tag-search-close" @click="closeSearch"><Icon name="close" :size="14" /></button>
      </div>
      <div class="tag-search-bar">
        <input
          v-model.trim="searchKeyword"
          type="text"
          :placeholder="searchTag ? '在该标签下继续筛选关键词…' : '输入关键词搜索本群消息'"
          @keyup.enter="runSearch"
        />
        <button class="digest-btn primary" :disabled="searchLoading" @click="runSearch">
          {{ searchLoading ? '搜索中…' : '搜索' }}
        </button>
      </div>
      <div class="tag-search-body">
        <div v-if="searchFallbackNote" class="tag-search-note">{{ searchFallbackNote }}</div>
        <div v-if="searchLoading" class="tag-search-empty">搜索中…</div>
        <div v-else-if="!searchResults.length" class="tag-search-empty">
          {{ searchSearched ? '没有匹配的消息' : '点击摘要里的标签，或输入关键词开始搜索' }}
        </div>
        <button
          v-for="item in searchResults"
          :key="item.id"
          class="tag-search-item"
          @click="jumpToMessage(item)"
        >
          <div class="tag-search-item-head">
            <span class="tag-search-item-user">{{ item.userNickname || item.userQq || '未知' }}</span>
            <span class="tag-search-item-time">{{ formatTime(item.sendTime) }}</span>
          </div>
          <div class="tag-search-item-text">{{ item.contentSnippet || item.aiSummaryShort }}</div>
          <div v-if="item.aiTags" class="tag-search-item-tags">{{ String(item.aiTags).split(',').map(t => '#' + t.trim()).join(' ') }}</div>
        </button>
      </div>
    </div>

    <!-- 跳转浮条：可回到「上次看到」，离开底部时可跳最新 -->
    <div v-if="groupId && (hasUnreadBeforeView || !atBottomState)" class="chat-jump-float">
      <button
        v-if="hasUnreadBeforeView"
        class="chat-jump-btn"
        :title="`跳到上次看到的位置（还有 ${unseenCount} 条没看）`"
        @click="scrollToLastSeen()"
      >{{ unseenLabel }}</button>
      <button
        v-if="!atBottomState"
        class="chat-jump-btn primary"
        title="跳到最新消息"
        @click="scrollToBottom()"
      >{{ unreadSinceMarkerCount > 0 ? unreadSinceMarkerCount + ' 条新消息' : '回到最新' }} ↓</button>
    </div>

    <!-- 消息输入栏：以机器人账号身份发到该群（Enter 发送 / Shift+Enter 换行） -->
    <div v-if="groupId" class="chat-composer">
      <div v-if="group?.official" class="official-actions">
        <button v-if="!replyTarget" type="button" :disabled="!latestOfficialMessage" @click="startReply(latestOfficialMessage)"
                title="选中群成员的消息后，可被动回复文字、图片或文件">回复最近消息</button>
        <span v-else>正在回复群消息，可附图片或文件</span>
        <router-link to="/user-center?tab=official-bot">私聊收件箱 · AI 起草</router-link>
        <small v-if="!recentText">{{ officialReceiptHint || '网页发送群文字后，收到回执可在此撤回 60 秒' }}</small>
      </div>
      <div v-if="recentText" class="composer-receipt" role="status">
        <span>刚刚发送 · {{ recentText.preview }}</span>
        <button type="button" :disabled="recallingText" @click="recallRecentText">
          {{ recallingText ? '撤回中…' : '撤回这条消息' }}
        </button>
      </div>
      <!-- 回复 / @ 目标提示条 -->
      <div v-if="replyTarget || atTargets.length" class="composer-chips">
        <span v-if="replyTarget" class="composer-chip chip-reply">
          <Icon name="back" :size="11" />
          回复 {{ replyTarget.userNickname || replyTarget.userQq || '该消息' }}：{{ replyPreview }}
          <button class="chip-close" title="取消回复" @click="cancelReply"><Icon name="close" :size="12" /></button>
        </span>
        <span v-for="t in atTargets" :key="'at-' + t.qq" class="composer-chip chip-at">
          @{{ t.nickname }}
          <button class="chip-close" :title="'取消 @' + t.nickname" @click="removeAtTarget(t.qq)"><Icon name="close" :size="12" /></button>
        </span>
      </div>

      <!-- 成员选择（@） -->
      <div v-if="showAtPicker" class="at-picker">
        <div class="at-picker-head">
          <input v-model.trim="atSearch" type="text" placeholder="搜索群成员昵称或 QQ…" class="at-picker-search" />
          <button class="at-picker-close" @click="showAtPicker = false"><Icon name="close" :size="14" /></button>
        </div>
        <div class="at-picker-body">
          <div v-if="membersLoading" class="at-picker-empty">加载中…</div>
          <div v-else-if="!filteredMembers.length" class="at-picker-empty">没有匹配的成员</div>
          <button v-for="m in filteredMembers" :key="'m-' + m.qq" class="at-picker-item" @click="addAtTarget(m)">
            <span class="at-picker-name">{{ m.nickname || m.qq }}</span>
            <span class="at-picker-qq">{{ m.qq }}</span>
          </button>
        </div>
      </div>

      <div
        class="composer-row"
        :class="{ 'is-drop-target': dropActive }"
        @dragenter.prevent="onDropDragEnter"
        @dragover.prevent="onDropDragOver"
        @dragleave.prevent="onDropDragLeave"
        @drop.prevent="onDropAttach"
      >
        <button class="composer-icon-btn" :class="{ active: showAtPicker }" title="提及群成员" @click="toggleAtPicker">
          <Icon name="person" :size="15" />
        </button>
        <button v-if="canSendFile" class="composer-icon-btn" :disabled="sendBusy" :title="`发送图片或文件（≤${maxUploadMb}MB）`" @click="triggerAttach">
          <span v-if="attachUploading" class="msg-action-spinner"></span>
          <Icon v-else name="image" :size="15" />
        </button>
        <input ref="fileInputRef" type="file" class="composer-file-input" @change="onAttachChange" />
        <textarea
          ref="composerRef"
          v-model="composerText"
          class="composer-input"
          rows="1"
          :placeholder="composerPlaceholder"
          title="以机器人身份发送到群聊（Enter 发送，Shift+Enter 换行）"
          :disabled="sendBusy"
          @keydown.enter.exact.prevent="sendComposerText"
          @input="autoGrowComposer"
        ></textarea>
        <button
          v-if="group?.official"
          class="composer-icon-btn"
          :disabled="sendBusy || !composerText.trim()"
          title="把输入文本合成语音发到官方群"
          @click="sendOfficialTts"
        >
          <span v-if="ttsSending" class="msg-action-spinner"></span>
          <Icon v-else name="audio" :size="15" />
        </button>
        <button
          class="composer-send"
          :disabled="sendBusy || (!composerText.trim() && !atTargets.length)"
          title="以机器人账号发送到该 QQ 群"
          @click="sendComposerText"
        >
          <span v-if="composerSending" class="msg-action-spinner"></span>
          <Icon v-else name="send" :size="15" />
          {{ composerSending ? '发送中' : '发送' }}
        </button>
      </div>
    </div>

  </div>
</template>

<script>
import { computed, onMounted } from 'vue';
import Icon from './Icon.vue';
import MessageContent from './MessageContent.vue';
import { formatMessageTime } from '../utils/formatTime';
import { useChatDigest } from '../composables/useChatDigest';
import { useChatSearch } from '../composables/useChatSearch';
import { useChatComposer } from '../composables/useChatComposer';
import { useChatMessages } from '../composables/useChatMessages';
import { useChatSelection } from '../composables/useChatSelection';

export default {
  name: 'ChatInterface',
  components: {
    Icon,
    MessageContent
  },
  props: {
    group: {
      type: Object,
      default: null
    },
    /** 是否管理员（决定是否显示「推送到群」按钮；后端同样要求 ADMIN） */
    isAdmin: {
      type: Boolean,
      default: false
    }
  },
  emits: ['analysis-result', 'new-message-arrived', 'read', 'seen'],

  setup(props, { emit }) {
    const groupId = computed(() => props.group?.groupId || '');
    // 官方群 ownerQq 是 AppID，消息 selfQq 固定为 official；不统一会被实时消息身份过滤掉
    const selfQq = computed(() => (props.group?.official ? 'official' : (props.group?.ownerQq || '')));
    const isAdmin = computed(() => props.isAdmin || (localStorage.getItem('user_role') || '') === 'ADMIN');

    // 各 composable 只通过明确参数协作：digest/search/composer/selection 不直接共享隐式单例
const digest = useChatDigest(groupId, selfQq);
    const messages = useChatMessages({
      props,
      emit,
      groupId,
      selfQq,
      loadDigest: digest.loadGroupDigest,
      resetDigest: digest.resetDigest
    });
    const composer = useChatComposer({
      groupId,
      selfQq,
      official: computed(() => !!props.group?.official),
      currentGroupName: messages.currentGroupName,
      scrollToBottom: messages.scrollToBottom
    });
    const search = useChatSearch({
      groupId,
      highlightedMessageId: messages.highlightedMessageId
    });
    const selection = useChatSelection({
      props,
      groupId,
      messages: messages.messages,
      qqNicknameMap: messages.qqNicknameMap,
      capabilities: composer.capabilities,
      prepareShare: composer.prepareShare,
      emit
    });

    onMounted(() => { composer.loadCapabilities(); });

    return {
      groupId,
      isAdmin,
      ...messages,
      ...digest,
      ...composer,
      latestOfficialMessage: computed(() => [...messages.messages.value].reverse().find(m =>
        m.id && String(m.groupId) === String(groupId.value) && !m.selfMessage && !m.isSelfMessage
        && !m.deleted && !m.recalled && m.userQq !== 'official')),
      ...search,
      ...selection,
      formatTime: formatMessageTime
    };
  }
};
</script>


<style scoped>
.chat-interface {
  background-color: var(--card-bg, white);
  border-radius: 8px;
  box-shadow: 0 2px 4px rgba(0, 0, 0, 0.1);
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  position: relative;   /* 推送确认弹窗与搜索面板以此为定位基准 */
}

.chat-header {
  padding: 8px 16px;
  border-bottom: 1px solid var(--border-color, #e0e0e0);
  background-color: var(--bg-tertiary, #f8f9fa);
  display: flex;
  justify-content: space-between;
  align-items: center;
  min-height: 48px;
}

.group-selector {
  display: flex;
  gap: 8px;
  align-items: center;
}

/* 顶部图标按钮（统一 SVG 图标 + 悬停反馈） */
.hdr-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 32px;
  min-width: 32px;
  padding: 0 10px;
  border: 1px solid var(--border-color, #dfe4ea);
  border-radius: 8px;
  background: var(--card-bg, #fff);
  color: var(--text-secondary, #5b6b7c);
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.18s;
}
.hdr-btn:hover:not(:disabled) {
  border-color: var(--accent-color, #3498db);
  color: var(--accent-color, #3498db);
  background: rgba(52, 152, 219, 0.08);
}
.hdr-btn:disabled { opacity: 0.55; cursor: not-allowed; }
.hdr-btn-label { white-space: nowrap; }
.hdr-btn-selection.active {
  border-color: #e74c3c;
  color: #e74c3c;
  background: rgba(231, 76, 60, 0.08);
}
.hdr-spinner {
  width: 12px;
  height: 12px;
  border: 2px solid rgba(52, 152, 219, 0.35);
  border-top-color: #3498db;
  border-radius: 50%;
  animation: msg-action-spin 0.7s linear infinite;
}

.current-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 600;
  color: var(--text-primary, #2c3e50);
  font-size: 14px;
  min-width: 0;
}
.current-group-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 42vw;
}

.messages-area {
  flex: 1;
  overflow-y: auto;
  padding: 20px;
}

/* ===== 消息输入栏（以机器人身份发到该群）===== */
/* 「上次看到」分隔线：锚点消息上方一条虚线 + 说明文字 */
.message-wrapper.message-last-seen {
  position: relative;
  margin-top: 28px;
}

.message-wrapper.message-last-seen::before {
  content: '上次看到这里';
  position: absolute;
  top: -22px;
  left: 0;
  right: 0;
  padding-top: 4px;
  border-top: 1px dashed var(--border-color, #dfe4ea);
  color: var(--text-secondary, #8a94a6);
  font-size: 11px;
  line-height: 14px;
  text-align: center;
  pointer-events: none;
}

/* 跳转浮条：右下角、压在输入框上方 */
.chat-jump-float {
  position: absolute;
  right: 20px;
  bottom: 104px;
  z-index: 6;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 6px;
}

.chat-jump-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 6px 12px;
  border: 1px solid var(--border-color, #dfe4ea);
  border-radius: 999px;
  background: var(--card-bg, #fff);
  color: var(--text-primary, #2c3e50);
  font-size: 12px;
  line-height: 16px;
  cursor: pointer;
  box-shadow: 0 2px 10px rgba(0, 0, 0, 0.12);
  transition: background 0.15s, color 0.15s, border-color 0.15s;
}

.chat-jump-btn:hover {
  border-color: var(--accent-color, #3498db);
  color: var(--accent-color, #3498db);
}

.chat-jump-btn.primary {
  border-color: transparent;
  background: var(--accent-color, #3498db);
  color: #fff;
}

.chat-jump-btn.primary:hover {
  background: var(--accent-color, #3498db);
  color: #fff;
  filter: brightness(1.08);
}

.chat-composer {
  flex-shrink: 0;
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 16px 12px;
  border-top: 1px solid var(--border-color, #e0e0e0);
  background: var(--card-bg, #fff);
}
.composer-row { display: flex; align-items: flex-end; gap: 8px; }
.official-actions {
  display: flex; flex-wrap: wrap; align-items: center; gap: 6px 12px;
  font-size: 12px; color: var(--text-muted); margin-bottom: 5px;
}
.official-actions a, .official-actions button {
  background: transparent; border: 0; padding: 0; color: var(--accent-ink); font: inherit; cursor: pointer;
}
.official-actions button:disabled { color: var(--text-muted); cursor: default; }
.official-actions small { font-size: inherit; }
.composer-receipt {
  display: flex;
  align-items: center;
  gap: 12px;
  color: var(--text-secondary);
  font-size: 13px;
}
.composer-receipt span { overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.composer-receipt button {
  flex-shrink: 0;
  background: transparent;
  border: 0;
  padding: 4px;
  color: var(--accent-color, #3762ab);
  cursor: pointer;
}
.composer-receipt button:hover { text-decoration: underline; }
.composer-receipt button:disabled { opacity: 0.65; cursor: progress; }
.composer-row.is-drop-target {
  outline: 2px dashed #6366f1;
  outline-offset: 2px;
  background: #eef2ff;
  border-radius: 8px;
}

/* 回复 / @ 提示条 */
.composer-chips { display: flex; flex-wrap: wrap; gap: 6px; }
.composer-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  max-width: 100%;
  padding: 3px 8px;
  border-radius: 8px;
  font-size: 11.5px;
  line-height: 1.5;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.chip-reply { background: rgba(52, 152, 219, 0.12); color: var(--accent-color, #3498db); }
.chip-at { background: rgba(39, 174, 96, 0.12); color: #219a52; }
.chip-close {
  border: none;
  background: transparent;
  color: inherit;
  opacity: 0.7;
  font-size: 11px;
  cursor: pointer;
  padding: 0 2px;
}
.chip-close:hover { opacity: 1; }

/* 图标按钮（@、附件） */
.composer-icon-btn {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border: 1px solid var(--border-color, #dfe4ea);
  border-radius: 10px;
  background: var(--card-bg, #fff);
  color: var(--text-secondary, #5b6b7c);
  cursor: pointer;
  transition: all 0.18s;
}
.composer-icon-btn:hover:not(:disabled) {
  border-color: var(--accent-color, #3498db);
  color: var(--accent-color, #3498db);
  background: rgba(52, 152, 219, 0.08);
}
.composer-icon-btn.active {
  border-color: var(--accent-color, #3498db);
  color: var(--accent-color, #3498db);
  background: rgba(52, 152, 219, 0.12);
}
.composer-icon-btn:disabled { opacity: 0.5; cursor: not-allowed; }
.composer-file-input { display: none; }

/* 成员选择弹层 */
.at-picker {
  position: absolute;
  left: 16px;
  bottom: calc(100% - 4px);
  width: min(320px, 74%);
  max-height: 300px;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--border-color, #dfe4ea);
  border-radius: 10px;
  background: var(--card-bg, #fff);
  box-shadow: 0 10px 28px rgba(0, 0, 0, 0.16);
  overflow: hidden;
  z-index: 40;
}
.at-picker-head {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 10px;
  border-bottom: 1px solid var(--border-color, #eef1f5);
}
.at-picker-search {
  flex: 1;
  min-width: 0;
  padding: 6px 8px;
  border: 1px solid var(--border-color, #dfe4ea);
  border-radius: 6px;
  background: var(--bg-tertiary, #f8f9fa);
  color: var(--text-primary, #333);
  font-size: 12px;
}
.at-picker-search:focus { outline: none; border-color: var(--accent-color, #3498db); }
.at-picker-close {
  border: none;
  background: transparent;
  color: var(--text-muted, #999);
  cursor: pointer;
  font-size: 13px;
  padding: 2px 4px;
}
.at-picker-body { flex: 1; overflow-y: auto; }
.at-picker-empty { padding: 18px; text-align: center; font-size: 12px; color: var(--text-muted, #999); }
.at-picker-item {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  padding: 7px 12px;
  border: none;
  border-bottom: 1px solid var(--border-color, #f4f6f9);
  background: transparent;
  text-align: left;
  cursor: pointer;
  transition: background 0.15s;
}
.at-picker-item:hover { background: var(--bg-tertiary, #f8f9fa); }
.at-picker-name { font-size: 12.5px; color: var(--text-primary, #333); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.at-picker-qq { flex-shrink: 0; font-size: 11px; color: var(--text-muted, #999); }

.composer-input {
  flex: 1;
  min-width: 0;
  resize: none;
  max-height: 120px;
  padding: 9px 12px;
  border: 1px solid var(--border-color, #dfe4ea);
  border-radius: 10px;
  background: var(--bg-tertiary, #f8f9fa);
  color: var(--text-primary, #333);
  font-size: 13px;
  line-height: 1.5;
  font-family: inherit;
  transition: border-color 0.18s, background 0.18s;
}
.composer-input:focus {
  outline: none;
  border-color: var(--accent-color, #3498db);
  background: var(--card-bg, #fff);
}
.composer-input:disabled { opacity: 0.6; cursor: not-allowed; }
.composer-input::placeholder { color: var(--text-muted, #9aa5b1); }

.composer-send {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 36px;
  padding: 0 16px;
  border: none;
  border-radius: 10px;
  background: var(--accent-color, #3498db);
  color: #fff;
  font-size: 13px;
  cursor: pointer;
  transition: background 0.18s, opacity 0.18s;
}
.composer-send:hover:not(:disabled) { background: #2980b9; }
.composer-send:disabled { opacity: 0.5; cursor: not-allowed; }
.composer-send .msg-action-spinner { border-color: rgba(255, 255, 255, 0.4); border-top-color: #fff; }

.load-more-hint {
  text-align: center;
  color: var(--text-muted, #888);
  font-size: 13px;
  padding: 8px 0 12px;
}

.empty-state, .loading-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 100%;
  color: var(--text-secondary, #666);
}

.empty-icon {
  font-size: 48px;
  margin-bottom: 10px;
}

.loading-spinner {
  border: 4px solid #f3f3f3;
  border-top: 4px solid #3498db;
  border-radius: 50%;
  width: 40px;
  height: 40px;
  animation: spin 1s linear infinite;
  margin-bottom: 10px;
}

@keyframes spin {
  0% { transform: rotate(0deg); }
  100% { transform: rotate(360deg); }
}

.messages-list {
  display: flex;
  flex-direction: column;
  gap: 15px;
}

.message-wrapper {
  display: flex;
  margin-bottom: 10px;
  width: 100%;
}

.message-wrapper.message-self {
  justify-content: flex-end;
}

.message-wrapper.message-other {
  justify-content: flex-start;
}

.message-bubble {
  max-width: 70%;
  padding: 12px 16px;
  border-radius: 18px;
  display: flex;
  gap: 10px;
  align-items: flex-start;
}

.message-left {
  /* 浅色主题保持原值；暗色主题单独覆盖（原来写死 #f1f3f4，暗色下气泡是亮块） */
  background-color: #f1f3f4;
  border-bottom-left-radius: 4px;
  flex-direction: row;
  margin-right: auto;
}
.theme-dark .message-left {
  background-color: #16213e;
  color: #e0e0e0;
}

.message-right {
  background-color: #3498db;
  color: white;
  border-bottom-right-radius: 4px;
  flex-direction: row-reverse;
  margin-left: auto;
}

.message-avatar-img {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  object-fit: cover;
  flex-shrink: 0;
}

.message-content-wrapper {
  flex: 1;
  min-width: 0;
}

.message-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 4px;
  font-size: 12px;
  color: var(--text-secondary, #666);
}

.message-right .message-header {
  color: rgba(255, 255, 255, 0.8);
}

.message-user {
  font-weight: 500;
}

.message-time {
  color: #95a5a6;
}

.message-right .message-time {
  color: rgba(255, 255, 255, 0.6);
}

.message-text {
  line-height: 1.4;
  word-wrap: break-word;
}

.message-image {
  margin-top: 5px;
}

.message-image img {
  max-width: 100%;
  max-height: 300px;
  border-radius: 8px;
  cursor: pointer;
  transition: transform 0.2s;
}

.message-image img:hover {
  transform: scale(1.02);
}

.ai-summary {
  margin-top: 8px;
  padding: 10px 12px;
  background-color: #e3f2fd;
  border-radius: 8px;
  font-size: 14px;
}

.ai-summary-header {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
  font-weight: 500;
  color: #1976d2;
}

.ai-summary-content {
  line-height: 1.5;
  color: var(--text-primary, #333);
}

/* 情感徽章 */
.ai-sentiment {
  margin-left: auto;
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  background: rgba(25, 118, 210, 0.12);
  color: #1565c0;
}
.ai-sentiment.st-positive { background: rgba(46, 125, 50, 0.14); color: #2e7d32; }
.ai-sentiment.st-negative { background: rgba(198, 40, 40, 0.14); color: #c62828; }
.ai-sentiment.st-neutral { background: rgba(96, 125, 139, 0.16); color: #546e7a; }

/* 标签 */
.ai-summary-tags { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 8px; }
.ai-tag {
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 11.5px;
  background: rgba(25, 118, 210, 0.1);
  color: #1565c0;
}

/* 暗色主题 */
.theme-dark .ai-summary { background-color: rgba(25, 118, 210, 0.16); }
.theme-dark .ai-summary-header { color: #90caf9; }
.theme-dark .ai-sentiment { background: rgba(144, 202, 249, 0.18); color: #90caf9; }
.theme-dark .ai-sentiment.st-positive { background: rgba(165, 214, 167, 0.18); color: #a5d6a7; }
.theme-dark .ai-sentiment.st-negative { background: rgba(239, 154, 154, 0.18); color: #ef9a9a; }
.theme-dark .ai-sentiment.st-neutral { background: rgba(176, 190, 197, 0.18); color: #b0bec5; }
.theme-dark .ai-tag { background: rgba(144, 202, 249, 0.16); color: #90caf9; }

/* ===== 群日报「今日速览」卡片（AI 摘要阶段 3）=====
   全部使用主题变量，暗色模式下由 .theme-dark 的变量自动适配，不写死浅色背景 */
.group-digest {
  flex-shrink: 0;
  margin: 10px 16px 0;
  padding: 10px 12px;
  border: 1px solid var(--border-color, #e0e0e0);
  border-radius: 8px;
  background-color: var(--bg-tertiary, #f8f9fa);
  font-size: 13px;
}

.digest-header {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.digest-title {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-weight: 600;
  color: var(--accent-color, #3498db);
}

.digest-date {
  font-size: 12px;
  color: var(--text-muted, #999);
}

.digest-actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-left: auto;
}

/* 卡片内情感徽章不需要再撑开左侧空间 */
.group-digest .ai-sentiment { margin-left: 0; }

.digest-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 10px;
  border: 1px solid var(--border-color, #d8dee9);
  border-radius: 999px;
  background-color: var(--card-bg, #fff);
  color: var(--text-secondary, #666);
  font-size: 11.5px;
  cursor: pointer;
  transition: all 0.15s;
}
.digest-btn:hover:not(:disabled) {
  border-color: var(--accent-color, #3498db);
  color: var(--accent-color, #3498db);
}
.digest-btn:disabled { cursor: progress; opacity: 0.75; }
.digest-btn.primary { color: var(--accent-color, #3498db); border-color: var(--accent-color, #3498db); }

.digest-summary {
  margin-top: 6px;
  color: var(--text-primary, #333);
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-word;
}
/* 折叠时最多两行；「展开」后显示完整文本 */
.digest-summary:not(.expanded) {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.digest-meta {
  margin-top: 6px;
  font-size: 11.5px;
  color: var(--text-muted, #999);
}

/* 历史速览日期切换 */
.digest-history {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px dashed var(--border-color, #e0e0e0);
}
.digest-history-label { font-size: 11.5px; color: var(--text-muted, #999); }
.digest-history-chip {
  padding: 2px 8px;
  border-radius: 6px;
  border: 1px solid var(--border-color, #e0e0e0);
  background: var(--card-bg, #fff);
  color: var(--text-secondary, #666);
  font-size: 11.5px;
  cursor: pointer;
  transition: all 0.15s;
}
.digest-history-chip:hover { border-color: var(--accent-color, #3498db); color: var(--accent-color, #3498db); }
.digest-history-chip.active { background: rgba(52, 152, 219, 0.12); border-color: var(--accent-color, #3498db); color: var(--accent-color, #3498db); }
.digest-history-tools { display: inline-flex; gap: 6px; margin-left: auto; }

/* 全部历史面板 */
.digest-history-panel {
  margin-top: 8px;
  max-height: 260px;
  overflow-y: auto;
  border: 1px solid var(--border-color, #e0e0e0);
  border-radius: 8px;
  background: var(--card-bg, #fff);
}
.digest-history-loading { padding: 12px; text-align: center; font-size: 12px; color: var(--text-muted, #999); }
.digest-history-row {
  display: flex;
  align-items: baseline;
  gap: 10px;
  width: 100%;
  padding: 8px 12px;
  border: none;
  border-bottom: 1px solid var(--border-color, #eef1f5);
  background: transparent;
  text-align: left;
  cursor: pointer;
  transition: background 0.15s;
}
.digest-history-row:hover { background: var(--bg-tertiary, #f8f9fa); }
.digest-history-row.active { background: rgba(52, 152, 219, 0.1); }
.digest-history-row-date { flex-shrink: 0; font-size: 12px; font-weight: 600; color: var(--text-primary, #333); }
.digest-history-row-count { flex-shrink: 0; font-size: 11.5px; color: var(--text-muted, #999); }
.digest-history-row-summary {
  font-size: 12px;
  color: var(--text-secondary, #666);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.digest-history-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
}
.digest-history-total { font-size: 11.5px; color: var(--text-muted, #999); }

/* 可点击的标签 chip */
.ai-tag.clickable {
  border: none;
  cursor: pointer;
  font-family: inherit;
  transition: all 0.15s;
}
.ai-tag.clickable:hover { background: rgba(52, 152, 219, 0.22); }

/* 推送确认弹窗 */
.push-confirm-mask {
  position: absolute;
  inset: 0;
  background: rgba(0, 0, 0, 0.42);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 60;
}
.push-confirm {
  width: min(520px, 88%);
  background: var(--card-bg, #fff);
  border: 1px solid var(--border-color, #e0e0e0);
  border-radius: 12px;
  padding: 18px 20px;
  box-shadow: 0 12px 32px rgba(0, 0, 0, 0.22);
}
.push-confirm-title { font-size: 15px; font-weight: 600; color: var(--text-primary, #333); margin-bottom: 6px; }
.push-confirm-sub { font-size: 12.5px; color: var(--text-secondary, #666); margin-bottom: 10px; }
.push-confirm-text {
  margin: 0 0 14px 0;
  padding: 10px 12px;
  max-height: 220px;
  overflow-y: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--text-primary, #333);
  background: var(--bg-tertiary, #f8f9fa);
  border-radius: 8px;
}
.push-confirm-actions { display: flex; justify-content: flex-end; gap: 10px; }

/* 标签 / 关键词搜索面板 */
.tag-search-panel {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  width: min(420px, 92%);
  background: var(--card-bg, #fff);
  border-left: 1px solid var(--border-color, #e0e0e0);
  box-shadow: -8px 0 24px rgba(0, 0, 0, 0.16);
  display: flex;
  flex-direction: column;
  z-index: 55;
}
.tag-search-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 14px;
  border-bottom: 1px solid var(--border-color, #eef1f5);
}
.tag-search-title { display: inline-flex; align-items: center; gap: 6px; font-size: 13px; font-weight: 600; color: var(--text-primary, #333); }
.tag-search-close {
  border: none;
  background: transparent;
  color: var(--text-muted, #999);
  font-size: 15px;
  cursor: pointer;
  padding: 2px 6px;
  border-radius: 6px;
}
.tag-search-close:hover { background: var(--bg-tertiary, #f8f9fa); color: var(--text-primary, #333); }
.tag-search-bar { display: flex; gap: 8px; padding: 10px 14px; border-bottom: 1px solid var(--border-color, #eef1f5); }
.tag-search-bar input {
  flex: 1;
  min-width: 0;
  padding: 7px 10px;
  border: 1px solid var(--border-color, #d8dee9);
  border-radius: 6px;
  background: var(--card-bg, #fff);
  color: var(--text-primary, #333);
  font-size: 12.5px;
}
.tag-search-body { flex: 1; overflow-y: auto; padding: 6px 0 12px; }
.tag-search-empty { padding: 24px 16px; text-align: center; font-size: 12.5px; color: var(--text-muted, #999); }
.tag-search-note {
  margin: 8px 14px 2px;
  padding: 6px 10px;
  border-radius: 6px;
  background: rgba(52, 152, 219, 0.1);
  color: var(--accent-color, #3498db);
  font-size: 11.5px;
  line-height: 1.5;
}
.tag-search-item {
  display: block;
  width: 100%;
  padding: 10px 14px;
  border: none;
  border-bottom: 1px solid var(--border-color, #f2f4f7);
  background: transparent;
  text-align: left;
  cursor: pointer;
  transition: background 0.15s;
}
.tag-search-item:hover { background: var(--bg-tertiary, #f8f9fa); }
.tag-search-item-head { display: flex; justify-content: space-between; gap: 8px; margin-bottom: 4px; }
.tag-search-item-user { font-size: 12px; font-weight: 600; color: var(--text-primary, #333); }
.tag-search-item-time { font-size: 11px; color: var(--text-muted, #999); }
.tag-search-item-text {
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--text-secondary, #555);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.tag-search-item-tags { margin-top: 5px; font-size: 11px; color: var(--accent-color, #3498db); }

/* 无日报时的一行淡提示（不占空间） */
.digest-empty {
  margin: 4px 16px 0;
  padding: 4px 12px;
  display: flex;
  justify-content: center;
  border: none;
  background: transparent;
}

.digest-empty-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 2px 8px;
  border: none;
  background: transparent;
  color: var(--text-muted, #999);
  font-size: 12px;
  cursor: pointer;
  transition: color 0.15s;
}
.digest-empty-btn:hover:not(:disabled) { color: var(--accent-color, #3498db); }
.digest-empty-btn:disabled { cursor: progress; }

/* 按需摘要按钮（平时隐藏，鼠标悬停消息时出现） */
.msg-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 4px;
  opacity: 0;
  transition: opacity 0.15s;
}
.message-wrapper:hover .msg-actions,
.message-wrapper:focus-within .msg-actions { opacity: 1; }

.msg-action-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  border-radius: 999px;
  border: 1px solid var(--border-color, #d8dee9);
  background: var(--card-bg, #fff);
  color: var(--text-secondary, #666);
  font-size: 11.5px;
  cursor: pointer;
  transition: all 0.15s;
}
.msg-action-btn:hover:not(:disabled) {
  border-color: var(--accent-color, #3498db);
  color: var(--accent-color, #3498db);
}
.msg-action-btn:disabled { cursor: progress; opacity: 0.75; }

.msg-action-spinner {
  width: 10px;
  height: 10px;
  border: 2px solid rgba(52, 152, 219, 0.35);
  border-top-color: #3498db;
  border-radius: 50%;
  animation: msg-action-spin 0.7s linear infinite;
}
@keyframes msg-action-spin { to { transform: rotate(360deg); } }

/* 滚动条样式 */
.messages-area::-webkit-scrollbar {
  width: 6px;
}

.messages-area::-webkit-scrollbar-track {
  background: var(--bg-tertiary, #f1f1f1);
  border-radius: 3px;
}

.messages-area::-webkit-scrollbar-thumb {
  background: #c1c1c1;
  border-radius: 3px;
}

.messages-area::-webkit-scrollbar-thumb:hover {
  background: #a8a8a8;
}

/* ===== 多选工具栏（统一 SVG 图标 + 规范按钮）===== */
.selection-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 10px 16px;
  background-color: var(--bg-tertiary, #f8f9fa);
  border-bottom: 1px solid var(--border-color, #e0e0e0);
  gap: 12px;
  flex-wrap: wrap;
}

.selection-info { display: flex; align-items: center; gap: 16px; }

.selected-count {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(52, 152, 219, 0.12);
  color: var(--accent-color, #3498db);
  font-size: 12.5px;
}
.selected-count b { font-weight: 700; }

.selection-mode-label {
  display: flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  color: var(--text-secondary, #666);
  font-size: 12.5px;
}
.selection-mode-label input[type="checkbox"] {
  width: 15px;
  height: 15px;
  cursor: pointer;
  accent-color: var(--accent-color, #3498db);
}

.selection-actions { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }

.quick-select {
  display: inline-flex;
  align-items: center;
  gap: 0;
  border: 1px solid var(--border-color, #dfe4ea);
  border-radius: 8px;
  background: var(--card-bg, #fff);
  padding-left: 8px;
  color: var(--text-muted, #8a97a5);
}
.quick-select-icon { display: inline-flex; align-items: center; }
.quick-select-input {
  width: 56px;
  padding: 6px 6px 6px 6px;
  border: none;
  background: transparent;
  color: var(--text-primary, #333);
  font-size: 12.5px;
  text-align: center;
}
.quick-select-input:focus { outline: none; }
.quick-select .toolbar-btn { border: none; border-left: 1px solid var(--border-color, #dfe4ea); border-radius: 0 8px 8px 0; }

/* 工具栏按钮：默认描边风格，主/危险态用色区分 */
.toolbar-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 6px 12px;
  border: 1px solid var(--border-color, #dfe4ea);
  border-radius: 8px;
  background: var(--card-bg, #fff);
  color: var(--text-secondary, #5b6b7c);
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.18s;
}
.toolbar-btn:hover:not(:disabled) {
  border-color: var(--accent-color, #3498db);
  color: var(--accent-color, #3498db);
  background: rgba(52, 152, 219, 0.08);
}
.toolbar-btn:disabled { opacity: 0.5; cursor: not-allowed; }

.toolbar-btn-primary {
  border-color: rgba(39, 174, 96, 0.5);
  color: #219a52;
}
.toolbar-btn-primary:hover:not(:disabled) {
  border-color: #27ae60;
  color: #fff;
  background: #27ae60;
}

.toolbar-btn-danger {
  border-color: rgba(231, 76, 60, 0.5);
  color: #e74c3c;
}
.toolbar-btn-danger:hover:not(:disabled) {
  border-color: #e74c3c;
  color: #fff;
  background: #e74c3c;
}

/* 消息选择框 */
.message-checkbox {
  display: flex;
  align-items: center;
  padding: 0 10px;
  cursor: pointer;
}

.message-checkbox input[type="checkbox"] {
  width: 20px;
  height: 20px;
  cursor: pointer;
  accent-color: #3498db;
}

/* 选择模式下的消息样式 */
.message-wrapper.selection-mode {
  cursor: pointer;
  transition: background-color 0.2s;
  border-radius: 8px;
}

.message-wrapper.selection-mode:hover {
  background-color: rgba(52, 152, 219, 0.1);
}

.message-wrapper.message-selected {
  background-color: rgba(52, 152, 219, 0.15);
  border-radius: 8px;
}

.message-wrapper.message-highlight {
  animation: highlight-pulse 3s ease;
}

@keyframes highlight-pulse {
  0% {
    background-color: rgba(255, 235, 59, 0.5);
    box-shadow: 0 0 0 2px rgba(255, 235, 59, 0.6);
  }
  100% {
    background-color: transparent;
    box-shadow: none;
  }
}

/* 响应式设计 */
@media (max-width: 768px) {
  .message-bubble {
    max-width: 85%;
  }
  
  .chat-header {
    flex-direction: column;
    align-items: flex-start;
    gap: 10px;
  }
  
  .group-selector {
    width: 100%;
    max-width: none;
  }
  
  .selection-toolbar {
    flex-direction: column;
    align-items: flex-start;
    gap: 10px;
  }
  
  .selection-actions {
    width: 100%;
    justify-content: flex-end;
  }
}

/* ============ AI 分析类型选择弹窗 ============ */
.analysis-picker-mask {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.45);
  z-index: 1000;
  display: flex;
  align-items: center;
  justify-content: center;
  backdrop-filter: blur(2px);
}
.analysis-picker {
  width: min(680px, 92vw);
  max-height: 85vh;
  background: var(--card-bg, white);
  border-radius: 14px;
  box-shadow: 0 20px 60px rgba(0, 0, 0, 0.22);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  animation: ap-pop 0.22s ease-out;
}
@keyframes ap-pop {
  from { opacity: 0; transform: translateY(8px) scale(0.98); }
  to   { opacity: 1; transform: translateY(0)   scale(1);    }
}
.analysis-picker-header {
  padding: 18px 22px 14px;
  border-bottom: 1px solid #eef0f3;
  display: flex;
  flex-direction: column;
  position: relative;
  background: linear-gradient(180deg, #f8faff 0%, #ffffff 100%);
}
.analysis-picker-title {
  font-size: 18px;
  font-weight: 700;
  color: var(--text-primary, #1f2937);
  margin-bottom: 4px;
}
.analysis-picker-sub {
  font-size: 13px;
  color: #6b7280;
}
.analysis-picker-gt {
  color: #5b5bd6;
  font-weight: 500;
  margin-left: 4px;
}
.analysis-picker-close {
  position: absolute;
  right: 16px;
  top: 16px;
  width: 30px;
  height: 30px;
  border-radius: 8px;
  border: none;
  background: transparent;
  color: #6b7280;
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  transition: all 0.15s;
}
.analysis-picker-close:hover {
  background: var(--bg-tertiary, #f0f1f5);
  color: var(--text-primary, #1f2937);
}
.analysis-picker-grid {
  padding: 16px 18px 22px;
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  overflow-y: auto;
}
.analysis-picker-item {
  text-align: left;
  padding: 14px 16px;
  border-radius: 12px;
  border: 1.5px solid var(--border-color, #e5e7eb);
  background: var(--bg-tertiary, #fafbfc);
  cursor: pointer;
  display: flex;
  gap: 12px;
  align-items: flex-start;
  transition: all 0.18s ease;
  color: inherit;
  font: inherit;
}
.analysis-picker-item:hover:not(:disabled) {
  border-color: #9ca3ff;
  background: var(--bg-tertiary, #f4f5ff);
  transform: translateY(-1px);
  box-shadow: 0 6px 16px rgba(91, 91, 214, 0.12);
}
.analysis-picker-item:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
.analysis-picker-item.recommended {
  border-color: #c4c7ff;
  background: var(--bg-tertiary, #eef0ff);
  position: relative;
}
.analysis-picker-item.recommended:hover:not(:disabled) {
  border-color: #5b5bd6;
  background: var(--bg-tertiary, #e6e8ff);
}
.analysis-picker-icon {
  font-size: 24px;
  line-height: 1;
  margin-top: 1px;
  flex-shrink: 0;
}
.analysis-picker-info {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.analysis-picker-name {
  font-size: 14.5px;
  font-weight: 600;
  color: var(--text-primary, #1f2937);
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.recommended-tag {
  font-size: 11px;
  font-weight: 500;
  padding: 1.5px 7px;
  border-radius: 999px;
  background: linear-gradient(135deg, #8a8fff 0%, #5b5bd6 100%);
  color: white;
  letter-spacing: 0.2px;
}
.analysis-picker-desc {
  font-size: 12.5px;
  color: #6b7280;
  line-height: 1.55;
}
@media (max-width: 560px) {
  .analysis-picker-grid { grid-template-columns: 1fr; }
}

.analysis-picker-input-area {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--border-color, #f0f0f0);
}
.analysis-picker-input {
  width: 100%;
  padding: 10px 12px;
  border: 1px solid var(--border-color, #e0e0e0);
  border-radius: 8px;
  font-size: 13px;
  font-family: inherit;
  resize: none;
  outline: none;
  transition: border-color 0.2s;
  box-sizing: border-box;
}
.analysis-picker-input:focus {
  border-color: #4f46e5;
}
.analysis-picker-input::placeholder {
  color: #bbb;
}

.msg-reactions { display: flex; flex-wrap: wrap; gap: 4px; margin-top: 4px; }
.msg-reaction-chip { border: 1px solid var(--border-color, #e5e5e5); background: var(--bg-secondary, #f7f7f7); border-radius: 10px; padding: 1px 7px; font-size: 12px; cursor: pointer; }
.reaction-mask { position: fixed; inset: 0; background: rgba(0,0,0,.35); display: flex; align-items: center; justify-content: center; z-index: 1200; }
.reaction-panel { background: var(--bg-primary, #fff); border-radius: 12px; padding: 16px; width: 300px; box-shadow: 0 12px 32px rgba(0,0,0,.2); }
.reaction-title { font-size: 14px; margin-bottom: 10px; color: var(--text-primary, #333); }
.reaction-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 8px; }
.reaction-item { font-size: 22px; padding: 6px 0; border: 1px solid var(--border-color, #eee); border-radius: 8px; background: transparent; cursor: pointer; }
.reaction-item:hover { background: var(--bg-secondary, #f2f2f2); }
.reaction-cancel { margin-top: 12px; width: 100%; padding: 6px; border-radius: 8px; border: 1px solid var(--border-color, #eee); background: transparent; cursor: pointer; }
</style>
