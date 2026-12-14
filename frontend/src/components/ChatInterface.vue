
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
    
    <!-- 小白提示条：看一次就会，可点「知道了」永久隐藏 -->
    <div v-if="showNoviceTip" class="novice-tip-bar">
      <span>💡 小提示：左边点群名看聊天记录；点「多选」可以批量删除或让 AI 分析；右边「AI 助手」可以直接问问题。看不懂的按钮先别点，不影响看消息。</span>
      <button type="button" class="novice-tip-close" @click="dismissNoviceTip">知道了</button>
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
            :disabled="digestPushing"
            title="把这一期速览发送到该 QQ 群（手动触发）"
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
        <button class="tag-search-close" @click="closeSearch">✕</button>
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
      <!-- 回复 / @ 目标提示条 -->
      <div v-if="replyTarget || atTargets.length" class="composer-chips">
        <span v-if="replyTarget" class="composer-chip chip-reply">
          <Icon name="back" :size="11" />
          回复 {{ replyTarget.userNickname || replyTarget.userQq || '该消息' }}：{{ replyPreview }}
          <button class="chip-close" title="取消回复" @click="cancelReply">✕</button>
        </span>
        <span v-for="t in atTargets" :key="'at-' + t.qq" class="composer-chip chip-at">
          @{{ t.nickname }}
          <button class="chip-close" :title="'取消 @' + t.nickname" @click="removeAtTarget(t.qq)">✕</button>
        </span>
      </div>

      <!-- 成员选择（@） -->
      <div v-if="showAtPicker" class="at-picker">
        <div class="at-picker-head">
          <input v-model.trim="atSearch" type="text" placeholder="搜索群成员昵称或 QQ…" class="at-picker-search" />
          <button class="at-picker-close" @click="showAtPicker = false">✕</button>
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
        <button v-if="canSendFile" class="composer-icon-btn" :disabled="attachUploading" title="发送图片或文件（≤20MB）" @click="triggerAttach">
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
          :disabled="composerSending || attachUploading"
          @keydown.enter.exact.prevent="sendComposerText"
          @input="autoGrowComposer"
        ></textarea>
        <button
          v-if="group?.official"
          class="composer-icon-btn"
          :disabled="ttsSending || !composerText.trim()"
          title="把输入文本合成语音发到官方群"
          @click="sendOfficialTts"
        >
          <span v-if="ttsSending" class="msg-action-spinner"></span>
          <Icon v-else name="audio" :size="15" />
        </button>
        <button
          class="composer-send"
          :disabled="composerSending || attachUploading || !composerText.trim()"
          title="发送到该 QQ 群（发送身份为机器人账号，不可撤回）"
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
import { ref, nextTick, watch, onMounted, onUnmounted, computed } from 'vue';
import Icon from './Icon.vue';
import { messageApi, systemApi } from '../services/api';
import MessageContent from './MessageContent.vue';
import { showToast } from './Toast.vue';
import { showConfirm } from './ConfirmDialog.vue';
import { useMessageWebSocket } from '../composables/useMessageWebSocket';
import { extractForwardXmlTitles, extractForwardMessages, extractImageUrl } from '../utils/messageParser';
import { formatMessageTime } from '../utils/formatTime';
import logger from '../utils/logger';

const PAGE_SIZE = 50;
const FALLBACK_POLL_MS = 10000;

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
    // 官方群的 ownerQq 是 AppID，而消息里的 selfQq 固定为 'official'；
    // 不统一会导致 WS 实时消息被身份过滤掉，只能靠轮询/刷新
    const selfQq = computed(() => (props.group?.official ? 'official' : (props.group?.ownerQq || '')));
    // 兼容：父组件未传 isAdmin 时回退到登录时缓存的角色，避免按钮消失
    const isAdmin = computed(() => props.isAdmin || (localStorage.getItem('user_role') || '') === 'ADMIN');
    const messages = ref([]);
    const isLoading = ref(false);
    // 「上次看到」锚点：后端 group_read_state.last_seen_message_id，滚到底才前移
    const lastSeenMessageId = ref(null);
    const lastSeenRecvMs = ref(null);
    // 「上次看到」之后还有多少条没看（服务端按锚点统计）；浮条用它显示「有 N 条信息未看」
    const unseenCount = ref(0);
    // 用户点了「上次看到」并从那里往下爬：这之后滚到底才允许把大段未读一次清掉
    let traversingUnread = false;
    // 点「上次看到」后的跳转瞬间：容器还在底部，这一帧的 scroll 事件不能当成「用户滚到底」，
    // 否则会立刻把锚点推到最新、把刚跳到的分隔线抹掉。
    let jumpingToAnchor = false;
    // 只有用户自己的输入（滚轮/触摸/按键/按住滚动条）才算「在翻」；
    // 图片撑高、新消息自动滚到底这类程序化滚动不能当成已读，否则浮条会被误清。
    const USER_INPUT_WINDOW_MS = 1500;
    let lastUserScrollInputAt = 0;
    let leftBottomByUser = false;
    const markUserScrollInput = () => { lastUserScrollInputAt = Date.now(); };
    // 是否停在聊天框底部（决定「N 条新消息 ↓」浮条是否显示）
    const atBottomState = ref(true);
    // 当前会话已加载消息里的全部图片（按消息顺序）→ 供图片预览左右切换
    const chatImageGallery = computed(() =>
      (messages.value || []).map(extractImageUrl).filter(Boolean)
    );

    // 第一条「上次看到」之后的消息下标；-1 表示已读到最新或还没有锚点
    const lastSeenIndex = computed(() => {
      const seenId = Number(lastSeenMessageId.value || 0);
      const list = messages.value || [];
      if (!seenId || list.length === 0) return -1;
      // 锚点比窗口还早：不能把「第一条之后」当作分隔线，必须继续向前翻页找锚点
      if (seenId < Number(list[0].id)) return -1;
      for (let i = 0; i < list.length; i++) {
        if (Number(list[i].id) > seenId) return i;
      }
      return -1;
    });
    // 锚点落在当前加载范围内时，用它画分隔线（锚点消息本身已读，分隔线放在下一条之前）
    const lastSeenAnchorId = computed(() =>
      lastSeenIndex.value >= 0 ? messages.value[lastSeenIndex.value]?.id : null
    );
    // 锚点比当前窗口还早（未读 > 一页）：需要向前翻页才能把分隔线找出来
    const anchorOlderThanWindow = computed(() => {
      const seenId = Number(lastSeenMessageId.value || 0);
      const list = messages.value || [];
      if (!seenId || list.length === 0) return false;
      return Number(list[0].id) > seenId;
    });
    const unreadSinceMarkerCount = computed(() => {
      const seenId = Number(lastSeenMessageId.value || 0);
      if (!seenId) return 0;
      if (lastSeenIndex.value >= 0) return messages.value.length - lastSeenIndex.value;
      return anchorOlderThanWindow.value ? messages.value.length : 0;
    });
    const hasUnreadBeforeView = computed(() =>
      anchorOlderThanWindow.value
      || (lastSeenAnchorId.value != null && lastSeenIndex.value < messages.value.length - 1)
    );
    // 浮条主按钮文案：把「上次看到」说清楚是「还有多少条没看」
    const unseenLabel = computed(() =>
      unseenCount.value > 0 ? `↑ 有 ${unseenCount.value} 条信息未看` : '↑ 上次看到'
    );

    const SENTIMENT_LABELS = { positive: '积极', neutral: '中性', negative: '消极' };

    /**
     * 结构化摘要视图模型。
     * 优先用后端解析好的字段（aiSummaryShort / aiTags / aiSentiment）；
     * 老数据只有 aiSummary 原始 JSON，这里兼容解析一次（去掉 ```json 围栏），
     * 避免页面上直接显示一坨 JSON。
     */
    const buildSummaryView = (message) => {
      const tagsOf = raw => (typeof raw === 'string' && raw ? raw.split(',').map(s => s.trim()).filter(Boolean) : []);
      const withLabel = view => ({
        ...view,
        sentimentLabel: SENTIMENT_LABELS[view.sentiment] || ''
      });

      if (message.aiSummaryShort || message.aiTags || message.aiSentiment) {
        return withLabel({
          tags: tagsOf(message.aiTags),
          sentiment: message.aiSentiment || '',
          text: message.aiSummaryShort || ''
        });
      }
      const raw = message.aiSummary;
      if (!raw) return null;
      let text = String(raw).trim().replace(/^```[a-zA-Z]*\s*/, '').replace(/\s*```$/, '');
      try {
        const obj = JSON.parse(text);
        return withLabel({
          tags: Array.isArray(obj?.tags) ? obj.tags.filter(Boolean).map(String) : [],
          sentiment: obj?.sentiment || '',
          text: obj?.summary || text
        });
      } catch (e) {
        return withLabel({ tags: [], sentiment: '', text });
      }
    };

    /** 渲染用消息列表：带上结构化摘要视图（只算一次，避免模板里反复解析） */
    const renderMessages = computed(() =>
      (messages.value || []).map(m => ({ ...m, aiSummaryView: buildSummaryView(m) }))
    );

    // ===== 阶段 1：单条按需摘要 =====
    const summarizingIds = ref(new Set());
    const isSummarizing = id => summarizingIds.value.has(id);

    const summarizeOne = async (message) => {
      if (!message || isSummarizing(message.id)) return;
      const force = !!message.aiSummaryView;   // 已有摘要时按钮含义是"重新摘要"
      const mark = (set, id) => { const n = new Set(set); n.add(id); return n; };
      const unmark = (set, id) => { const n = new Set(set); n.delete(id); return n; };
      summarizingIds.value = mark(summarizingIds.value, message.id);
      try {
        const res = await messageApi.summarize(message.id, force);
        const view = res?.summary;
        if (!view) {
          showToast('摘要返回为空，请稍后重试', 'warning');
          return;
        }
        // 就地更新，卡片会立刻出现（renderMessages 是 computed，会自动重算）
        message.aiSummaryShort = view.summary || '';
        message.aiSentiment = view.sentiment || '';
        message.aiTags = Array.isArray(view.tags) ? view.tags.join(',') : (message.aiTags || '');
        showToast(res?.cached ? '已使用已有摘要' : '摘要生成完成', 'success');
      } catch (err) {
        const msg = err?.message || '摘要生成失败';
        showToast(msg, 'error');
        logger.warn('[summarize] 失败 messageId=', message.id, msg);
      } finally {
        summarizingIds.value = unmark(summarizingIds.value, message.id);
      }
    };
    // ===== 阶段 3：群日报「今日速览」 =====
    // 后端接口：GET /api/groups/{groupId}/digest/latest、POST /api/groups/{groupId}/digest
    const groupDigest = ref(null);        // 当前群最新一期日报（后端视图：summary/tags/sentiment/digestDate/messageCount）
    const digestGenerating = ref(false);  // 生成中（按钮转圈 + 禁用）
    const digestExpanded = ref(false);    // 是否展开完整内容
    const digestHistory = ref([]);        // 历史日报（用于展开后的日期切换）

    /** 查看历史某一期：直接用已拉到的数据切换显示，不触发新的生成（不烧额度） */
    const viewHistoryDigest = (item) => {
      if (!item) return;
      groupDigest.value = item;
    };

    // ===== 历史分页浏览 + 导出 =====
    const historyPanelOpen = ref(false);
    const digestHistoryLoading = ref(false);
    const digestHistoryLimit = ref(30);      // 每页 30，最多 200（后端 limit 上限）
    const digestExporting = ref(false);

    /** 拉取历史列表（limit 递增即"加载更多"） */
    const fetchDigestHistory = async (gid, limit) => {
      if (!gid) return [];
      const res = await messageApi.getGroupDigests(gid, limit);
      const arr = Array.isArray(res) ? res : (Array.isArray(res?.data) ? res.data : []);
      return arr.filter(Boolean);
    };

    const toggleHistoryPanel = async () => {
      historyPanelOpen.value = !historyPanelOpen.value;
      if (!historyPanelOpen.value || !groupId.value) return;
      digestHistoryLoading.value = true;
      try {
        digestHistory.value = await fetchDigestHistory(groupId.value, digestHistoryLimit.value);
      } catch (e) {
        showToast(e?.message || '加载历史速览失败', 'error');
      } finally {
        digestHistoryLoading.value = false;
      }
    };

    const loadMoreHistory = async () => {
      if (!groupId.value) return;
      const next = Math.min(digestHistoryLimit.value + 30, 200);
      digestHistoryLoading.value = true;
      try {
        const list = await fetchDigestHistory(groupId.value, next);
        digestHistory.value = list;
        digestHistoryLimit.value = next;
      } catch (e) {
        showToast(e?.message || '加载更多失败', 'error');
      } finally {
        digestHistoryLoading.value = false;
      }
    };

    // ===== 手动推送日报到 QQ 群（仅管理员，发送前二次确认） =====
    const pushConfirmOpen = ref(false);
    const digestPushing = ref(false);

    /** 与后端 push 接口拼装口径保持一致，用于发送前预览 */
    const pushPreviewText = computed(() => {
      const d = groupDigest.value;
      if (!d) return '';
      const lines = [`【今日速览】${d.digestDate || ''}`, d.summary || ''];
      if (digestTags.value.length) lines.push('标签：' + digestTags.value.join('、'));
      lines.push('—— 由 AI 生成');
      return lines.join('\n');
    });

    const openPushConfirm = () => {
      if (!groupDigest.value) {
        showToast('当前没有可推送的速览', 'warning');
        return;
      }
      pushConfirmOpen.value = true;
    };

    const confirmPush = async () => {
      if (!groupId.value || !groupDigest.value) return;
      digestPushing.value = true;
      try {
        const res = await messageApi.pushGroupDigest(groupId.value, groupDigest.value.digestDate);
        pushConfirmOpen.value = false;
        showToast(res?.pushed ? '已推送到群' : '推送完成', 'success');
      } catch (e) {
        showToast(e?.message || '推送失败', 'error');
      } finally {
        digestPushing.value = false;
      }
    };

    // ===== 网页发送群消息（以机器人身份）=====
    const composerText = ref('');
    const composerSending = ref(false);
    const ttsSending = ref(false);
    const composerRef = ref(null);

    // 回复 / @ / 附件
    const replyTarget = ref(null);        // 被回复的消息（用于 replyToId 与提示条）
    const atTargets = ref([]);            // [{qq, nickname}] 待 @ 的成员
    const showAtPicker = ref(false);
    const atSearch = ref('');
    const groupMembers = ref([]);
    const membersLoading = ref(false);
    const attachUploading = ref(false);
    const fileInputRef = ref(null);

    const composerPlaceholder = computed(() => {
      const name = currentGroupName.value || groupId.value;
      const prefix = replyTarget.value ? `回复 ${replyTarget.value.userNickname || replyTarget.value.userQq}：` : '';
      return `${prefix}以机器人身份发送到「${name}」…（Enter 发送 / Shift+Enter 换行）`;
    });

    /** 被回复消息的文本摘要（去掉 CQ 码，截断） */
    const replyPreview = computed(() => {
      const m = replyTarget.value;
      if (!m) return '';
      const raw = m.aiSummaryShort || m.content || '';
      const text = String(raw).replace(/\[CQ:[^\]]*\]/g, '').replace(/\s+/g, ' ').trim();
      return text.length > 36 ? text.slice(0, 36) + '…' : text;
    });

    const filteredMembers = computed(() => {
      const kw = atSearch.value.trim().toLowerCase();
      const list = groupMembers.value || [];
      if (!kw) return list.slice(0, 60);
      return list
        .filter(m => String(m.nickname || '').toLowerCase().includes(kw) || String(m.qq || '').includes(kw))
        .slice(0, 60);
    });

    const loadAtMembers = async () => {
      if (!groupId.value) return;
      membersLoading.value = true;
      try {
        const res = await messageApi.getGroupMembers(groupId.value);
        const arr = Array.isArray(res) ? res : (Array.isArray(res?.data) ? res.data : []);
        groupMembers.value = arr.filter(m => m && m.qq);
      } catch (e) {
        showToast(e?.message || '获取群成员失败', 'error');
        groupMembers.value = [];
      } finally {
        membersLoading.value = false;
      }
    };

    const toggleAtPicker = async () => {
      showAtPicker.value = !showAtPicker.value;
      atSearch.value = '';
      if (showAtPicker.value && groupMembers.value.length === 0) await loadAtMembers();
    };

    const addAtTarget = (m) => {
      if (!m || !m.qq) return;
      if (!atTargets.value.some(t => t.qq === m.qq)) {
        atTargets.value = [...atTargets.value, { qq: m.qq, nickname: m.nickname || m.qq }];
      }
      showAtPicker.value = false;
      atSearch.value = '';
      nextTick(() => composerRef.value?.focus());
    };

    const removeAtTarget = (qq) => {
      atTargets.value = atTargets.value.filter(t => t.qq !== qq);
    };

    const startReply = (message) => {
      if (!message) return;
      replyTarget.value = message;
      nextTick(() => composerRef.value?.focus());
    };

    const cancelReply = () => { replyTarget.value = null; };

    /** 清空回复/@ 状态（发送成功后调用） */
    const resetComposerExtras = () => {
      replyTarget.value = null;
      atTargets.value = [];
      showAtPicker.value = false;
      atSearch.value = '';
    };

    /** 输入框随内容自动增高（最高 120px） */
    const autoGrowComposer = () => {
      const el = composerRef.value;
      if (!el) return;
      el.style.height = 'auto';
      el.style.height = Math.min(el.scrollHeight, 120) + 'px';
    };

    const sendComposerText = async () => {
      const text = composerText.value.trim();
      if ((!text && atTargets.value.length === 0) || composerSending.value || !groupId.value) return;
      if (text.length > 2000) {
        showToast('消息过长，最多 2000 字', 'warning');
        return;
      }
      composerSending.value = true;
      try {
        await messageApi.sendGroupText(groupId.value, {
          text,
          replyToId: replyTarget.value?.id || null,
          atQqs: atTargets.value.map(t => t.qq)
        });
        composerText.value = '';
        resetComposerExtras();
        await nextTick();
        autoGrowComposer();
        scrollToBottom();
        showToast('已发送（发送身份：机器人账号）', 'success');
      } catch (e) {
        showToast(e?.message || '发送失败', 'error');
      } finally {
        composerSending.value = false;
      }
    };

    const sendOfficialTts = async () => {
      const text = composerText.value.trim();
      if (!text || ttsSending.value || !groupId.value) return;
      if (text.length > 500) {
        showToast('语音文本最多 500 字', 'warning');
        return;
      }
      ttsSending.value = true;
      try {
        await messageApi.sendOfficialTts(groupId.value, {
          text,
          replyToId: replyTarget.value?.id || null,
        });
        composerText.value = '';
        resetComposerExtras();
        await nextTick();
        autoGrowComposer();
        showToast('语音已发送到官方群', 'success');
      } catch (e) {
        showToast(e?.message || '语音发送失败', 'error');
      } finally {
        ttsSending.value = false;
      }
    };

    // ===== 图片 / 文件发送 =====
    const MAX_UPLOAD_BYTES = 20 * 1024 * 1024;

    const triggerAttach = () => {
      if (attachUploading.value) return;
      fileInputRef.value?.click();
    };

    /** 上传并发送一个文件/图片（选文件与拖放共用） */
    const sendAttachFile = async (file) => {
      if (!file || !groupId.value) return;
      if (!canSendFile.value) {
        showToast('当前渠道不支持发送文件', 'warning');
        return;
      }
      if (file.size > MAX_UPLOAD_BYTES) {
        showToast(`文件过大（${(file.size / 1024 / 1024).toFixed(1)}MB），最大 20MB`, 'warning');
        return;
      }
      attachUploading.value = true;
      try {
        await messageApi.sendGroupMedia(groupId.value, {
          file,
          text: composerText.value.trim(),
          replyToId: replyTarget.value?.id || null,
          atQqs: atTargets.value.map(t => t.qq)
        });
        composerText.value = '';
        resetComposerExtras();
        await nextTick();
        autoGrowComposer();
        scrollToBottom();
        showToast(`已发送 ${file.name}`, 'success');
      } catch (err) {
        showToast(err?.message || '发送失败', 'error');
      } finally {
        attachUploading.value = false;
      }
    };

    // ===== 表情回应 =====
    // QQ 表情 id（set_msg_emoji_like 用），先用一小张固定表，实测能显示再扩
    const REACTION_EMOJIS = [
      { id: '128077', char: '👍' },
      { id: '128514', char: '😂' },
      { id: '128536', char: '😍' },
      { id: '128561', char: '😱' },
      { id: '128557', char: '😭' },
      { id: '128545', char: '😡' },
      { id: '128527', char: '😏' },
      { id: '128591', char: '🙏' },
    ];
    const reactionTarget = ref(null);
    const reactionChar = (id) => (REACTION_EMOJIS.find(e => e.id === String(id))?.char || '🙂');
    const openReactionPicker = (message) => {
      if (!capabilities.value.reaction) {
        showToast('当前渠道不支持表情回应', 'warning');
        return;
      }
      reactionTarget.value = message;
    };
    const toggleReaction = async (message, emojiId, set) => {
      try {
        const res = await messageApi.setMessageReaction(groupId.value, message.id, emojiId, set);
        message.reactions = res?.reactions || [];
      } catch (e) {
        showToast(e?.message || '表情回应失败', 'error');
      }
    };
    const pickReaction = (emojiId) => {
      const target = reactionTarget.value;
      reactionTarget.value = null;
      if (target) toggleReaction(target, emojiId, true);
    };

    /** 群内戳一戳 */
    const pokeUser = async (message) => {
      const target = message?.userQq;
      if (!target) return;
      try {
        await messageApi.sendPoke(groupId.value, String(target));
        showToast('已戳一戳', 'success');
      } catch (e) {
        showToast(e?.message || '戳一戳失败', 'error');
      }
    };

    // 渠道能力：fileSend=false（如官方机器人）时不显示附件入口，避免“按钮在、点了报错”
    const capabilities = ref({});
    const canSendFile = computed(() => capabilities.value?.fileSend === true);
    const loadCapabilities = async () => {
      try {
        const st = await systemApi.getImStatus();
        capabilities.value = st?.capabilities || {};
      } catch (e) {
        capabilities.value = {};
      }
    };

    const onAttachChange = async (e) => {
      const file = e?.target?.files?.[0];
      if (e?.target) e.target.value = '';   // 允许重复选同一个文件
      await sendAttachFile(file);
    };

    // ===== 拖放图片/文件进输入区 =====
    // 不处理 drop 时，浏览器会把被拖 <img> 的 src 当文本插进输入框（用户看到的是图片路径）。
    const dropActive = ref(false);
    const onDropDragEnter = () => { dropActive.value = true; };
    const onDropDragLeave = () => { dropActive.value = false; };
    const onDropDragOver = (e) => { if (e && e.dataTransfer) e.dataTransfer.dropEffect = 'copy'; };

    const onDropAttach = async (e) => {
      dropActive.value = false;
      if (attachUploading.value || composerSending.value) return;
      const dt = e && e.dataTransfer;
      if (!dt) return;

      // 1) 系统拖入的真实文件
      const files = Array.from(dt.files || []);
      if (files.length) {
        await sendAttachFile(files[0]);
        return;
      }

      // 2) 从页面拖来的图片链接（text/html 的 <img src>、uri-list、纯文本 URL）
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
        showToast('无法读取本地文件路径，请用「图片/文件」按钮选择', 'warning');
        return;
      }

      // 后端绝对地址（localhost:8081/images/...）还原成相对路径，走 Vite 代理，避免 CORS
      try {
        const parsed = new URL(url, window.location.origin);
        const isBackend = ['localhost', '127.0.0.1'].includes(parsed.hostname) && parsed.port === '8081';
        if (parsed.origin === window.location.origin || isBackend) {
          url = parsed.pathname + parsed.search;
        }
      } catch {
        // 解析失败按原样试
      }

      try {
        const resp = await fetch(url, { credentials: 'include' });
        if (!resp.ok) throw new Error('HTTP ' + resp.status);
        const blob = await resp.blob();
        const type = String(blob.type || '');
        if (!type.startsWith('image/') && !type.startsWith('video/') && !type.startsWith('audio/')) {
          showToast('拖入的内容不是图片/音视频，请改用「图片/文件」按钮选择', 'warning');
          return;
        }
        const ext = (type.split('/')[1] || 'png').replace('jpeg', 'jpg');
        await sendAttachFile(new File([blob], '拖入文件.' + ext, { type }));
      } catch (err) {
        logger.warn('拖入文件读取失败:', err);
        showToast('无法读取拖入的文件（可能受跨域限制），请改用「图片/文件」按钮选择', 'error');
      }
    };

    // ===== 标签 / 关键词搜索（点击摘要标签跳转搜索） =====
    const searchOpen = ref(false);
    const searchTag = ref('');
    const searchKeyword = ref('');
    const searchResults = ref([]);
    const searchLoading = ref(false);
    const searchSearched = ref(false);
    // 兜底提示：日报标签未必存在于消息级 ai_tags，此时会退化为关键词搜索并在此说明
    const searchFallbackNote = ref('');

    const runSearch = async () => {
      if (!groupId.value) return;
      if (!searchTag.value && !searchKeyword.value) {
        showToast('请输入关键词', 'warning');
        return;
      }
      searchLoading.value = true;
      searchFallbackNote.value = '';
      try {
        let list = await messageApi.searchMessages({
          groupId: groupId.value,
          tag: searchTag.value,
          keyword: searchKeyword.value,
          limit: 50
        });
        let arr = Array.isArray(list) ? list : (Array.isArray(list?.data) ? list.data : []);
        // 兜底：日报的标签存在 group_digest.tags，消息本身可能没有 ai_tags → 标签查不到时退化为关键词搜索
        if (!arr.length && searchTag.value && !searchKeyword.value) {
          const kwList = await messageApi.searchMessages({
            groupId: groupId.value,
            tag: '',
            keyword: searchTag.value,
            limit: 50
          });
          const kwArr = Array.isArray(kwList) ? kwList : (Array.isArray(kwList?.data) ? kwList.data : []);
          if (kwArr.length) {
            arr = kwArr;
            searchFallbackNote.value = `没有带「${searchTag.value}」标签的消息，已按关键词搜索`;
          }
        }
        searchResults.value = arr;
        searchSearched.value = true;
      } catch (e) {
        showToast(e?.message || '搜索失败', 'error');
        searchResults.value = [];
      } finally {
        searchLoading.value = false;
      }
    };

    /** 点击标签：打开面板并立即按该标签搜索 */
    const openTagSearch = (tag) => {
      searchTag.value = String(tag || '').replace(/^#/, '').trim();
      searchKeyword.value = '';
      searchResults.value = [];
      searchSearched.value = false;
      searchOpen.value = true;
      if (searchTag.value) runSearch();
    };

    const closeSearch = () => {
      searchOpen.value = false;
      searchTag.value = '';
      searchKeyword.value = '';
      searchResults.value = [];
      searchSearched.value = false;
      searchFallbackNote.value = '';
    };

    /** 点击结果：若该消息已在当前加载范围内则滚动高亮，否则提示 */
    const jumpToMessage = async (item) => {
      if (!item?.id) return;
      const el = document.getElementById('msg-' + item.id);
      if (!el) {
        showToast('该消息不在当前加载范围内（可上滑加载更早消息后重试）', 'info');
        return;
      }
      highlightedMessageId.value = item.id;
      await nextTick();
      el.scrollIntoView({ behavior: 'smooth', block: 'center' });
      setTimeout(() => { if (highlightedMessageId.value === item.id) highlightedMessageId.value = null; }, 2500);
    };

    /** 导出为 Markdown（纯前端拼装 + Blob 下载，不新增后端接口） */    const exportDigests = async () => {
      if (!groupId.value || digestExporting.value) return;
      digestExporting.value = true;
      try {
        const list = await fetchDigestHistory(groupId.value, 200);
        if (!list.length) {
          showToast('该群还没有速览可以导出', 'warning');
          return;
        }
        const SENT = { positive: '积极', neutral: '中性', negative: '消极' };
        const lines = [
          `# 群 ${groupId.value} 群日报`,
          '',
          `> 导出时间：${new Date().toLocaleString('zh-CN')} · 共 ${list.length} 期`,
          ''
        ];
        list.forEach(d => {
          lines.push(`## ${d.digestDate}（${d.messageCount ?? '-'} 条消息${d.sentiment ? ' · ' + (SENT[d.sentiment] || d.sentiment) : ''}）`);
          lines.push('');
          lines.push(d.summary || '');
          const tags = Array.isArray(d.tags) ? d.tags : String(d.tags || '').split(',').filter(Boolean);
          if (tags.length) {
            lines.push('');
            lines.push('标签：' + tags.map(t => String(t).trim()).filter(Boolean).join('、'));
          }
          lines.push('');
        });
        const blob = new Blob([lines.join('\n')], { type: 'text/markdown;charset=utf-8' });
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = `群日报-${groupId.value}-${new Date().toISOString().slice(0, 10)}.md`;
        document.body.appendChild(a);
        a.click();
        document.body.removeChild(a);
        URL.revokeObjectURL(url);
        showToast(`已导出 ${list.length} 期速览`, 'success');
      } catch (e) {
        showToast(e?.message || '导出失败', 'error');
      } finally {
        digestExporting.value = false;
      }
    };

    const DIGEST_SENTIMENT_LABELS = { positive: '积极', neutral: '中性', negative: '消极' };
    const digestSentimentLabel = computed(() => DIGEST_SENTIMENT_LABELS[groupDigest.value?.sentiment] || '');
    // tags 后端存的是逗号分隔字符串（新接口），这里同时兼容数组形式
    const digestTags = computed(() => {
      const raw = groupDigest.value?.tags;
      if (Array.isArray(raw)) return raw.filter(Boolean).map(String);
      return (typeof raw === 'string' && raw)
        ? raw.split(',').map(s => s.trim()).filter(Boolean)
        : [];
    });

    /** 兼容「data 里直接是日报对象」与「data 被省略（无日报）」两种响应形态 */
    const normalizeDigest = (res) => {
      if (!res || typeof res !== 'object') return null;
      if (res.summary || res.digestDate || res.tags) return res;
      const inner = res.data;
      if (inner && (inner.summary || inner.digestDate || inner.tags)) return inner;
      return null;
    };

    /** 拉取该群最新一期日报；没有日报时静默置空，不打扰用户 */
    const loadGroupDigest = async (gid) => {
      if (!gid) {
        groupDigest.value = null;
        digestHistory.value = [];
        return;
      }
      try {
        groupDigest.value = normalizeDigest(await messageApi.getLatestGroupDigest(gid));
        digestExpanded.value = false;
      } catch (error) {
        // 没有日报 / 无权限都不应影响群聊浏览
        groupDigest.value = null;
        logger.warn('[digest] 加载今日速览失败:', error);
      }
      // 历史列表（失败静默，仅用于展开后的日期切换）
      try {
        const list = await messageApi.getGroupDigests(gid, 10);
        const arr = Array.isArray(list) ? list : (Array.isArray(list?.data) ? list.data : []);
        digestHistory.value = arr.filter(Boolean);
      } catch (e) {
        digestHistory.value = [];
      }
    };

    /**
     * 生成今日速览。
     * 首次生成 → force=false（后端同群同天幂等，避免重复烧额度）；
     * 已有速览时按钮含义是「重新生成」→ force=true，真正重跑一次大模型。
     */
    const generateDigest = async () => {
      if (digestGenerating.value || !groupId.value) return;
      const hadDigest = !!groupDigest.value;
      digestGenerating.value = true;
      try {
        const view = normalizeDigest(await messageApi.generateGroupDigest(groupId.value, null, hadDigest));
        if (!view) {
          showToast('速览返回为空，请稍后重试', 'warning');
          return;
        }
        groupDigest.value = view;
        digestExpanded.value = true;  // 生成后直接展开，便于看到完整速览
        showToast(hadDigest ? '今日速览已重新生成' : '今日速览生成完成', 'success');
      } catch (error) {
        logger.warn('[digest] 生成今日速览失败:', error);
        showToast(error?.message || '生成今日速览失败', 'error');
      } finally {
        digestGenerating.value = false;
      }
    };

    const toggleDigestExpand = () => { digestExpanded.value = !digestExpanded.value; };

    const currentGroupName = ref('');
    const messagesContainer = ref(null);
    const currentPage = ref(0);
    const totalMessages = ref(0);
    const hasMore = ref(true);
    const isLoadingMore = ref(false);
    const highlightedMessageId = ref(null);
    let fallbackPollInterval = null;
    let highlightTimer = null;
    
    const currentUserId = 'current_user';
    
    // 选择模式相关状态
    const isSelectionMode = ref(false);
    const showNoviceTip = ref(localStorage.getItem('qqai_chat_tip_hidden') !== '1');
    const dismissNoviceTip = () => {
      showNoviceTip.value = false;
      try { localStorage.setItem('qqai_chat_tip_hidden', '1'); } catch (e) { /* ignore */ }
    };
    const isMultiSelect = ref(false);
    const selectedMessageIds = ref(new Set());
    const quickSelectCount = ref('');
    const showAnalysisPicker = ref(false);
    const analysisUserPrompt = ref('');
    
    // 计算选中的消息数量
    const selectedMessages = computed(() => Array.from(selectedMessageIds.value));
    
    // 计算选中的消息数据
    const selectedMessagesData = computed(() => {
      return messages.value.filter(msg => selectedMessageIds.value.has(msg.id));
    });

    // 群类型标签（从 props.group.groupType 推断，用于给推荐分析类型打标）
    const GROUP_TYPE_LABELS = {
      GAME: '游戏群', STUDY: '学习群', WORK: '工作群',
      HOBBY: '兴趣群', LIFE: '生活群', SOCIAL: '社交群',
      OTHER: '其他群'
    };
    const GROUP_TYPE_RECOMMEND = {
      GAME: ['meme-dictionary', 'integration-guide', 'summary'],
      STUDY: ['summary', 'topic-trend', 'integration-guide'],
      WORK: ['summary', 'integration-guide', 'social-graph'],
      HOBBY: ['meme-dictionary', 'persona-match', 'summary'],
      LIFE: ['integration-guide', 'topic-trend', 'summary'],
      SOCIAL: ['social-graph', 'persona-match', 'integration-guide'],
      OTHER: ['summary', 'integration-guide']
    };
    const groupType = computed(() => {
      const gt = props.group?.groupType;
      return gt && GROUP_TYPE_RECOMMEND[gt] ? gt : 'OTHER';
    });
    const groupTypeLabel = computed(() => GROUP_TYPE_LABELS[groupType.value] || '其他群');

    // 6 种融入导向分析类型选项（根据群类型高亮推荐）
    const analysisTypeOptions = computed(() => {
      const recommended = new Set(GROUP_TYPE_RECOMMEND[groupType.value] || GROUP_TYPE_RECOMMEND.OTHER);
      const list = [
        { value: 'summary', label: '群聊速览', desc: '群主题 / 氛围 / 近期热点，快速了解群在聊什么', iconName: 'chart' },
        { value: 'social-graph', label: '社交图谱', desc: '活跃人物 / 意见领袖 / 话题带动者，知道谁是关键人', iconName: 'network' },
        { value: 'topic-trend', label: '话题趋势', desc: '上升 / 稳定 / 衰退话题，把握参与时机', iconName: 'trending' },
        { value: 'integration-guide', label: '融入指南', desc: '参与建议 / 共同兴趣 / 避雷提示（核心维度）', iconName: 'compass', recommendedBadge: true },
        { value: 'meme-dictionary', label: '梗词典', desc: '群内特有梗 / 缩写 / 表情含义，看懂黑话', iconName: 'book-open' },
        { value: 'persona-match', label: '人设匹配', desc: '形象定位建议 / 发言风格参考，塑造受欢迎的人设', iconName: 'theater' }
      ];
      return list.map(o => ({ ...o, recommended: recommended.has(o.value) }));
    });

    const openAnalysisPicker = () => {
      if (selectedMessages.value.length === 0) {
        showToast('请先选择要分析的消息', 'warning');
        return;
      }
      analysisUserPrompt.value = '';
      showAnalysisPicker.value = true;
    };
    const closeAnalysisPicker = () => { showAnalysisPicker.value = false; };

    // 群成员昵称映射（从后端接口加载，覆盖历史所有发送者）
    const groupMemberMap = ref(new Map());

    // 根据已加载消息 + 群成员映射构建 QQ 号 -> 昵称，用于渲染 @某人
    const qqNicknameMap = computed(() => {
      const map = new Map(groupMemberMap.value);
      messages.value.forEach(msg => {
        if (msg.userQq && msg.userNickname) {
          // 保留最新昵称（后续消息可能改名）
          map.set(String(msg.userQq), msg.userNickname);
        }
      });
      return map;
    });

    const loadGroupMembers = async (gid) => {
      try {
        const members = await messageApi.getGroupMembers(gid);
        const map = new Map();
        (members || []).forEach(m => {
          if (m.qq) {
            map.set(String(m.qq), m.nickname || m.qq);
          }
        });
        groupMemberMap.value = map;
      } catch (error) {
        logger.warn('加载群成员昵称映射失败:', error);
      }
    };

    const sortMessagesAsc = (list) => [...list].sort((a, b) => {
      return new Date(a.sendTime || a.timestamp) - new Date(b.sendTime || b.timestamp);
    });

    const mergeMessage = (incoming) => {
      // 后端广播的已删除消息不应再出现在当前视图
      if (incoming.deleted) {
        messages.value = messages.value.filter(m => m.id !== incoming.id);
        return;
      }
      const idx = messages.value.findIndex(m => m.id === incoming.id);
      if (idx >= 0) {
        messages.value[idx] = { ...messages.value[idx], ...incoming };
      } else {
        messages.value.push(incoming);
        messages.value = sortMessagesAsc(messages.value);
      }
    };

    const getLastMessageId = () => {
      if (messages.value.length === 0) return 0;
      return Math.max(...messages.value.map(m => m.id || 0));
    };

    const resolveGroup = () => {
      if (props.group?.groupId) return props.group;
      return null;
    };

    // 切群请求序号：快速连点不同群时，只让最后一次请求的结果落到界面与滚动位置
    let loadSeq = 0;
    let pendingScroll = false;
    // 首屏定位期间挂起「滚到顶部自动翻页」和「新消息跟随到底」，
    // 否则骨架/空列表的 scrollTop=0 会先触发翻页，把刚对好的锚点顶走
    let initializing = false;
    const loadMessages = async (showLoading = true, scrollToBottomFlag = true) => {
      const seq = ++loadSeq;
      initializing = true;
      atBottomState.value = false;
      try {
        const g = resolveGroup();
        if (!g) {
          messages.value = [];
          currentGroupName.value = '';
          groupDigest.value = null;
          initializing = false;
          return;
        }
        const gid = g.groupId;
        const sq = g.ownerQq;

        if (showLoading) isLoading.value = true;
        currentPage.value = 0;
        hasMore.value = true;
        // 切群先清空旧锚点，避免拿上一个群的 lastSeen 去比新群的 message id
        lastSeenMessageId.value = null;
        lastSeenRecvMs.value = null;
        unseenCount.value = 0;
        traversingUnread = false;
        leftBottomByUser = false;
        lastUserScrollInputAt = 0;
        lastReadNotifyAt = 0;
        lastSeenNotifyAt = 0;

        const [response, readState] = await Promise.all([
          messageApi.getMessagesByGroupIdPaged(gid, 0, PAGE_SIZE, sq),
          messageApi.getGroupReadState(gid).catch(() => null),
        ]);
        // 已经切到别的群了，旧响应直接丢弃，避免把旧群消息/滚动带到新群
        if (seq !== loadSeq) return;
        const list = sortMessagesAsc(response.messages || []);
        messages.value = list;
        lastSeenMessageId.value = readState?.lastSeenMessageId ?? null;
        lastSeenRecvMs.value = readState?.lastSeenRecvMs ?? null;
        refreshUnseenCount();

        // 同时加载该群历史成员昵称映射，用于解析 @消息
        loadGroupMembers(gid);
        // 同时加载该群最新一期日报（今日速览卡片）
        loadGroupDigest(gid);
        totalMessages.value = response.total || list.length;
        // 后端默认不再 COUNT：优先用 hasMore，旧接口返回 total 时再兜底比较
        hasMore.value = response.hasMore === true
          || (response.total != null && list.length < response.total);
        currentGroupName.value = list.length > 0
          ? (list[0].groupName || `群聊 ${gid}`)
          : `群聊 ${gid}`;

        wsSubscribe(gid);
        wsConnect();

        if (scrollToBottomFlag) {
          // 首屏滚动必须等 loading 骨架卸掉、消息列表真正挂载后再做。
          // 之前直接 nextTick 时 isLoading 仍为 true，列表被骨架替换，
          // 拿到的 scrollHeight 是骨架高度，等列表渲染完就停在顶部（时快时慢即由此而来）。
          pendingScroll = true;
        }
      } catch (error) {
        logger.error('加载消息失败:', error);
        if (showLoading) showToast(`加载消息失败: ${error.message}`, 'error');
      } finally {
        if (seq === loadSeq) {
          if (showLoading) isLoading.value = false;
          const release = () => setTimeout(() => {
            if (seq === loadSeq) initializing = false;
          }, 400);
          if (pendingScroll) {
            pendingScroll = false;
            await nextTick();
            // 两帧后再滚：等骨架撤下、列表完成一次布局，滚动位置才算得准
            requestAnimationFrame(() => requestAnimationFrame(() => {
              if (seq !== loadSeq) return;
              // 进群统一落在最新一条；「上次看到」留在浮条里，需要爬楼时再点
              scrollToBottom(false);
              release();
            }));
          } else {
            release();
          }
        }
      }
    };

    const loadMoreMessages = async () => {
      if (!hasMore.value || isLoadingMore.value || !groupId.value || !selfQq.value) return;
      isLoadingMore.value = true;
      const container = messagesContainer.value;
      const prevScrollHeight = container?.scrollHeight || 0;

      try {
        // keyset 分页：用最旧一条的 (serverRecvMs, id) 作为游标，深度翻页不退化
        const oldest = messages.value[0];
        if (!oldest || oldest.serverRecvMs == null || oldest.id == null) {
          // 兼容历史数据：没有游标字段时退回旧 OFFSET 分页
          currentPage.value += 1;
          const legacy = await messageApi.getMessagesByGroupIdPaged(
            groupId.value, currentPage.value, PAGE_SIZE, selfQq.value
          );
          const legacyOlder = sortMessagesAsc(legacy.messages || []);
          const existing = new Set(messages.value.map(m => m.id));
          messages.value = [...legacyOlder.filter(m => !existing.has(m.id)), ...messages.value];
          hasMore.value = legacy.hasMore === true
            || (legacy.total != null && messages.value.length < legacy.total);
          return;
        }
        const response = await messageApi.getMessagesBefore(
          groupId.value, oldest.serverRecvMs, oldest.id, PAGE_SIZE, selfQq.value
        );
        const older = sortMessagesAsc(response.messages || []);
        if (older.length === 0) {
          hasMore.value = false;
          return;
        }
        const existingIds = new Set(messages.value.map(m => m.id));
        const unique = older.filter(m => !existingIds.has(m.id));
        messages.value = [...unique, ...messages.value];
        hasMore.value = response.hasMore === true;

        nextTick(() => {
          if (container) {
            container.scrollTop = container.scrollHeight - prevScrollHeight;
          }
        });
      } catch (error) {
        logger.error('加载更多消息失败:', error);
        currentPage.value -= 1;
      } finally {
        isLoadingMore.value = false;
      }
    };

    const fetchIncremental = async () => {
      if (!groupId.value || !selfQq.value || messages.value.length === 0) return;
      try {
        const afterId = getLastMessageId();
        const newMessages = await messageApi.getMessagesSince(groupId.value, afterId, selfQq.value);
        if (!newMessages?.length) return;
        const wasAtBottom = !initializing && isAtBottom();
        newMessages.forEach(mergeMessage);
        if (wasAtBottom) nextTick(() => scrollToBottom(!hasUnreadBeforeView.value));
        // 停在底部时新消息已经当场看过：红点由 seen 清掉，浮条的「有 N 条信息未看」
        // 只代表进群时的积压量，不能跟着新消息往上加
        if (!wasAtBottom) refreshUnseenCount();
        // 通知父组件：有新消息，触发 Sidebar 刷新，让新消息多的群移至顶层
        emit('new-message-arrived');
      } catch (error) {
        logger.warn('增量拉取失败:', error);
      }
    };

    const markMessageRecalled = (messageId) => {
      if (!messageId) return;
      const target = messages.value.find(m => String(m.messageId) === String(messageId));
      if (target) target.recalled = true;
    };

    const handleWebSocketMessage = (data) => {
      // 戳一戳通知：只提示，不落库
      if (data?.type === 'message_poke') {
        if (data.groupId === groupId.value) {
          const from = qqNicknameMap.value?.[data.fromQq] || data.fromQq || '有人';
          const to = qqNicknameMap.value?.[data.targetQq] || data.targetQq || '某人';
          showToast(`${from} 拍了拍 ${to}`, 'info');
        }
        return;
      }
      // 表情回应事件：只带 db id 与汇总，不受“当前选中 QQ”过滤
      if (data?.type === 'message_reaction') {
        if (data.groupId === groupId.value) {
          const target = messages.value.find(m => m.id === data.messageDbId);
          if (target) target.reactions = data.reactions || [];
        }
        return;
      }
      // 撤回事件没有 message 载荷，且不受“当前选中 QQ”过滤
      if (data?.type === 'message_recalled') {
        if (data.groupId === groupId.value) markMessageRecalled(data.messageId);
        return;
      }
      if (!data?.message || data.groupId !== groupId.value) return;
      // 如果当前选中了特定 QQ，只接收该 QQ 的消息
      if (selfQq.value && data.message?.selfQq !== selfQq.value) return;
      const wasAtBottom = !initializing && isAtBottom();
      if (data.type === 'new_message') {
        mergeMessage(data.message);
        if (wasAtBottom) nextTick(() => scrollToBottom(!hasUnreadBeforeView.value));
        if (!wasAtBottom) refreshUnseenCount();
        emit('new-message-arrived');
      } else if (data.type === 'message_update') {
        mergeMessage(data.message);
      }
    };

    const { connect: wsConnect, subscribe: wsSubscribe, unsubscribe: wsUnsubscribe, disconnect: wsDisconnect, connected: wsConnected } =
      useMessageWebSocket(handleWebSocketMessage);

    const startFallbackPoll = () => {
      stopFallbackPoll();
      fallbackPollInterval = setInterval(fetchIncremental, FALLBACK_POLL_MS);
    };

    const stopFallbackPoll = () => {
      if (fallbackPollInterval) {
        clearInterval(fallbackPollInterval);
        fallbackPollInterval = null;
      }
    };

    // WS/轮询互斥：WS 连接成功时停轮询，断开时启轮询
    watch(wsConnected, (isConnected) => {
      if (isConnected) {
        stopFallbackPoll();
      } else {
        startFallbackPoll();
      }
    });

    const handleScroll = () => {
      if (!messagesContainer.value || isLoadingMore.value) return;
      atBottomState.value = isAtBottom();
      // 用户自己离开底部后又自己滚回来 = 中间这段未读被看过，允许推进「上次看到」锚点
      if (Date.now() - lastUserScrollInputAt < USER_INPUT_WINDOW_MS) {
        if (!atBottomState.value) {
          leftBottomByUser = true;
        } else if (leftBottomByUser) {
          leftBottomByUser = false;
          traversingUnread = true;
        }
      }
      // 首屏定位期间不响应滚动：此时 scrollTop 还是 0，会被当成「用户滚到顶部」
      if (initializing) return;
      if (messagesContainer.value.scrollTop < 80 && hasMore.value) {
        loadMoreMessages();
      }
      notifySeenIfAtBottom();
      notifyReadIfAtBottom();
    };

    const isSelfMessage = (message) => {
      // 判断是否是登录账号发送的消息
      // 通过比较 userQq 和 selfQq 是否相等来判断
      if (message.userQq && message.selfQq) {
        return message.userQq === message.selfQq;
      }
      // 备用方案：检查 isSelfMessage 字段
      if (message.isSelfMessage !== undefined) {
        return message.isSelfMessage;
      }
      // 兼容旧数据
      return message.userId === currentUserId || message.userName === '我' || message.userNickname === '我';
    };

    const getAvatar = (userQq) => {
      // 使用 QQ 头像 API
      if (userQq) {
        return `https://q.qlogo.cn/headimg_dl?dst_uin=${userQq}&spec=100`;
      }
      return 'https://q.qlogo.cn/headimg_dl?dst_uin=0&spec=100';
    };

    const handleAvatarError = (e) => {
      e.target.src = 'https://q.qlogo.cn/headimg_dl?dst_uin=0&spec=100';
    };

    // formatMessageTime 从 utils/formatTime.js 导入

    const scrollToBottom = (notify = true, force = false) => {
      if (!messagesContainer.value) return;
      const container = messagesContainer.value;
      container.scrollTop = container.scrollHeight;
      atBottomState.value = true;
      // 停在最新一条 = 已经看过最新消息：清侧栏红点，但不动「上次看到」锚点
      notifySeenIfAtBottom(true);
      if (notify) notifyReadIfAtBottom(force);
      // 图片/视频等异步加载后可能撑高容器，延迟再次滚动到底
      requestAnimationFrame(() => {
        setTimeout(() => {
          if (messagesContainer.value) {
            messagesContainer.value.scrollTop = messagesContainer.value.scrollHeight;
            if (notify) notifyReadIfAtBottom(force);
          }
        }, 100);
      });
    };
    
    // 检查是否在底部（允许10px的误差）
    const isAtBottom = () => {
      if (!messagesContainer.value) return false;
      const container = messagesContainer.value;
      return container.scrollHeight - container.scrollTop - container.clientHeight <= 10;
    };

    // 跳到「上次看到」锚点（爬楼回来）：锚点不在当前窗口时先向前翻页找它
    const MAX_ANCHOR_PAGES = 8;
    const scrollToLastSeen = async (smooth = true) => {
      if (!Number(lastSeenMessageId.value || 0)) return;
      let pages = 0;
      while (lastSeenAnchorId.value == null && anchorOlderThanWindow.value
          && hasMore.value && pages < MAX_ANCHOR_PAGES) {
        const before = messages.value.length;
        await loadMoreMessages();
        pages += 1;
        if (messages.value.length === before) break;
        await nextTick();
      }
      let anchorId = lastSeenAnchorId.value;
      if (anchorId == null) {
        // 锚点比翻页上限还早（几百条未读）：退化成从当前最早一条往下爬，
        // 用户一路滚到底同样算「把这段未读看完了」，不能让浮条永远清不掉。
        if (anchorOlderThanWindow.value) {
          const first = messages.value[0];
          const el = first ? document.getElementById('msg-' + first.id) : null;
          atBottomState.value = false;
          traversingUnread = true;
          if (el) {
            jumpingToAnchor = true;
            setTimeout(() => { jumpingToAnchor = false; }, 800);
            el.scrollIntoView({ behavior: smooth ? 'smooth' : 'auto', block: 'start' });
          }
        }
        return;
      }
      // 锚点恰好是当前窗口第一条时无法居中（上面没有内容），再补一页历史当上下文
      if (lastSeenIndex.value <= 1 && hasMore.value) {
        const before = messages.value.length;
        await loadMoreMessages();
        if (messages.value.length > before) await nextTick();
        anchorId = lastSeenAnchorId.value;
      }
      const el = document.getElementById('msg-' + anchorId);
      if (!el) return;
      atBottomState.value = false;
      // 从这里开始往下读：滚回底部时才把「上次看到」之后的未读一次性清掉
      traversingUnread = true;
      jumpingToAnchor = true;
      setTimeout(() => { jumpingToAnchor = false; }, 800);
      el.scrollIntoView({ behavior: smooth ? 'smooth' : 'auto', block: 'center' });
      startAnchorAlign(anchorId);
    };

    // 图片/视频加载会改变锚点上方的高度，跳转后 1.5s 内持续把分隔线拉回视口中心；
    // 用户一旦自己滚动/按键就立刻停手，避免抢滚动条。
    let anchorAlignTimer = null;
    let anchorAlignStop = null;
    const stopAnchorAlign = () => {
      if (anchorAlignTimer) {
        clearInterval(anchorAlignTimer);
        anchorAlignTimer = null;
      }
      if (anchorAlignStop) {
        anchorAlignStop();
        anchorAlignStop = null;
      }
    };
    const startAnchorAlign = (anchorId) => {
      stopAnchorAlign();
      const container = messagesContainer.value;
      if (!container) return;
      const stop = () => stopAnchorAlign();
      ['wheel', 'touchstart', 'keydown', 'pointerdown'].forEach(ev =>
        container.addEventListener(ev, stop, { once: true, passive: true })
      );
      anchorAlignStop = () => {
        ['wheel', 'touchstart', 'keydown', 'pointerdown'].forEach(ev =>
          container.removeEventListener(ev, stop)
        );
      };
      const startedAt = Date.now();
      anchorAlignTimer = setInterval(() => {
        if (Date.now() - startedAt > 1500) { stopAnchorAlign(); return; }
        const el = document.getElementById('msg-' + anchorId);
        if (!el) { stopAnchorAlign(); return; }
        const cr = container.getBoundingClientRect();
        const r = el.getBoundingClientRect();
        const delta = (r.top + r.height / 2) - (cr.top + cr.height / 2);
        if (Math.abs(delta) > 2) container.scrollTop += delta;
      }, 120);
    };

    // 「有 N 条信息未看」的服务端统计：按「上次看到」锚点算，翻了好几页也能给出准确数字。
    // 250ms 合并：WS 连续推送多条时只发一次请求。
    let unseenTimer = null;
    const refreshUnseenCount = () => {
      const gid = groupId.value;
      if (!gid) { unseenCount.value = 0; return; }
      if (unseenTimer) clearTimeout(unseenTimer);
      unseenTimer = setTimeout(async () => {
        unseenTimer = null;
        const account = props.group?.official ? '' : (props.group?.ownerQq || '');
        try {
          const res = await messageApi.getUnreadCount(gid, account);
          if (gid !== groupId.value) return;
          unseenCount.value = Number(res?.count) || 0;
        } catch (e) {
          logger.warn('统计未读条数失败:', e);
        }
      }, 250);
    };

    // 红点触发：进群默认停在最新一条，就算「看过最新」→ 清侧栏红点；
    // 但「上次看到」锚点不动，浮条「有 N 条信息未看」仍可回去爬楼。
    // 节流 1.5s：滚动/图片撑高会连续判定，服务端只需要最后一次。
    const SEEN_NOTIFY_INTERVAL = 1500;
    let lastSeenNotifyAt = 0;
    const notifySeenIfAtBottom = (force = false) => {
      const gid = groupId.value;
      if (!gid) return;
      if (!force && initializing) return;
      if (!isAtBottom()) return;
      const now = Date.now();
      if (now - lastSeenNotifyAt < SEEN_NOTIFY_INTERVAL) return;
      lastSeenNotifyAt = now;
      emit('seen', {
        groupId: String(gid),
        ownerQq: selfQq.value ? String(selfQq.value) : undefined,
      });
    };

    // 已读触发：滚到聊天框底部（而不是点开左侧群聊）才通知父组件推进「上次看到」锚点。
    // 1.2s 节流：滚轮抖动/图片撑高容器会连续触发多次判定，服务端只需最后一次。
    const READ_NOTIFY_INTERVAL = 1200;
    let lastReadNotifyAt = 0;
    const notifyReadIfAtBottom = (force = false) => {
      const gid = groupId.value;
      if (!gid) return;
      if (jumpingToAnchor) return;
      // 上方还有没看过的消息时，不因为「刚好停在底部」或新消息滚到底就把它们一起清掉
      if (!force && hasUnreadBeforeView.value && !traversingUnread) return;
      if (!isAtBottom()) return;
      const now = Date.now();
      if (now - lastReadNotifyAt < READ_NOTIFY_INTERVAL) return;
      lastReadNotifyAt = now;
      // 最后一条消息作为「上次看到」锚点；本地立即前移，分隔线与浮条随之消失
      const last = messages.value[messages.value.length - 1] || null;
      const seenId = last ? last.id : lastSeenMessageId.value;
      const seenMs = last ? (last.serverRecvMs ?? lastSeenRecvMs.value) : lastSeenRecvMs.value;
      lastSeenMessageId.value = seenId;
      lastSeenRecvMs.value = seenMs;
      atBottomState.value = true;
      traversingUnread = false;
      unseenCount.value = 0;
      emit('read', {
        groupId: String(gid),
        ownerQq: selfQq.value ? String(selfQq.value) : undefined,
        lastSeenMessageId: seenId ?? null,
        lastSeenRecvMs: seenMs ?? null,
      });
    };

    // 点击引用消息后滚动到原消息并高亮
    const handleNavigateToMessage = (messageId) => {
      const target = messages.value.find(m => m.id === messageId || String(m.id) === String(messageId));
      if (!target) {
        showToast('原消息不在当前视图中，请加载更多消息', 'warning');
        return;
      }
      const el = document.getElementById(`msg-${target.id}`);
      if (el) {
        el.scrollIntoView({ behavior: 'smooth', block: 'center' });
        highlightedMessageId.value = target.id;
        if (highlightTimer) clearTimeout(highlightTimer);
        highlightTimer = setTimeout(() => {
          highlightedMessageId.value = null;
        }, 3000);
      } else {
        showToast('原消息不在当前视图中，请加载更多消息', 'warning');
      }
    };

    watch(() => props.group, (newGroup, oldGroup) => {
      const oldGid = oldGroup?.groupId;
      const newGid = newGroup?.groupId;
      if (oldGid) wsUnsubscribe(oldGid);
      if (newGid) {
        groupMemberMap.value = new Map();
        loadMessages();
      } else {
        stopFallbackPoll();
        messages.value = [];
        currentGroupName.value = '';
        groupDigest.value = null;
        digestExpanded.value = false;
      }
    }, { immediate: true, deep: true });

    const USER_SCROLL_EVENTS = ['wheel', 'touchstart', 'keydown', 'pointerdown'];
    const bindUserScrollTracking = () => {
      const box = messagesContainer.value;
      if (!box) return;
      USER_SCROLL_EVENTS.forEach(ev => box.addEventListener(ev, markUserScrollInput, { passive: true }));
    };

    onMounted(() => {
      bindUserScrollTracking();
      if (props.group?.groupId) {
        loadMessages();
      }
      loadCapabilities();
      startFallbackPoll();
    });
    
    onUnmounted(() => {
      const box = messagesContainer.value;
      if (box) {
        USER_SCROLL_EVENTS.forEach(ev => box.removeEventListener(ev, markUserScrollInput));
      }
      stopFallbackPoll();
      wsDisconnect();
      if (highlightTimer) {
        clearTimeout(highlightTimer);
        highlightTimer = null;
      }
    });
    
    // 切换选择模式
    const toggleSelectionMode = () => {
      isSelectionMode.value = !isSelectionMode.value;
      if (!isSelectionMode.value) {
        // 退出选择模式时清空选择
        clearSelection();
      }
    };
    
    // 切换消息选择状态
    const toggleMessageSelection = (messageId) => {
      if (!isMultiSelect.value) {
        // 单选模式：只保留当前选中的消息
        if (selectedMessageIds.value.has(messageId)) {
          selectedMessageIds.value.clear();
        } else {
          selectedMessageIds.value.clear();
          selectedMessageIds.value.add(messageId);
        }
      } else {
        // 多选模式：切换选中状态
        if (selectedMessageIds.value.has(messageId)) {
          selectedMessageIds.value.delete(messageId);
        } else {
          selectedMessageIds.value.add(messageId);
        }
      }
    };
    
    // 检查消息是否被选中
    const isSelected = (messageId) => {
      return selectedMessageIds.value.has(messageId);
    };
    
    // 清空选择
    const clearSelection = () => {
      selectedMessageIds.value.clear();
    };

    /** 把选中消息合并转发到当前群（按数据库 id，最多 20 条） */
    const forwardSelected = async () => {
      if (selectedMessages.value.length === 0) return;
      if (!capabilities.value.forwardSend) {
        showToast('当前渠道不支持合并转发', 'warning');
        return;
      }
      const ok = await showConfirm({
        title: '合并转发',
        message: `将把选中的 ${selectedMessages.value.length} 条消息合并转发到本群，发送后不可撤回。`,
        confirmText: '转发',
        type: 'warning',
      });
      if (!ok) return;
      try {
        const res = await messageApi.sendGroupForward(groupId.value, selectedMessages.value);
        showToast(`已合并转发 ${res?.count || selectedMessages.value.length} 条消息`, 'success');
        clearSelection();
      } catch (e) {
        showToast(e?.message || '合并转发失败', 'error');
      }
    };
    
    // 快速选择最近n条消息
    const selectRecentMessages = () => {
      const count = parseInt(quickSelectCount.value);
      if (isNaN(count) || count <= 0) {
        showToast('请输入有效的数量', 'warning');
        return;
      }
      
      // 按时间排序消息，取最近的count条
      const sortedMessages = [...messages.value].sort((a, b) => {
        const timeA = new Date(a.sendTime || a.timestamp || 0);
        const timeB = new Date(b.sendTime || b.timestamp || 0);
        return timeB - timeA;
      });
      
      // 清空之前的选择
      selectedMessageIds.value.clear();
      
      // 选择最近的count条消息
      const recentMessages = sortedMessages.slice(0, count);
      recentMessages.forEach(msg => {
        selectedMessageIds.value.add(msg.id);
      });
      
      showToast(`已选择最近 ${recentMessages.length} 条消息`, 'success');
    };
    
    // extractForwardXmlTitles / extractForwardMessages 从 utils/messageParser.js 导入
    const cleanMessageText = (text) => {
      if (!text) return '[无内容]';
      return text
        .replace(/\[CQ:image[^\]]*\]/g, '[图片]')
        .replace(/\[CQ:video[^\]]*\]/g, '[视频]')
        .replace(/\[CQ:(?:record|voice)[^\]]*\]/g, '[语音]')
        .replace(/\[CQ:face[^\]]*\]/g, '[表情]')
        .replace(/\[CQ:file[^\]]*\]/g, '[文件]')
        .replace(/\[CQ:at,qq=([^,\]]+)\]/g, (match, qq) => {
          const nickname = qqNicknameMap.value.get(String(qq));
          return nickname ? `@${nickname}` : `@${qq}`;
        })
        .replace(/\[CQ:reply[^\]]*\]/g, '')
        .replace(/\[CQ:forward[^\]]*\]/g, '[聊天记录]')
        .replace(/\[CQ:[^\]]+\]/g, '')
        .trim() || '[无内容]';
    };
    const formatMessageForAnalysis = (msg) => {
      const type = (msg.messageType || 'TEXT').toUpperCase();
      if (type === 'FORWARD') {
        const children = extractForwardMessages(msg);
        if (children.length === 0) return '[聊天记录]';
        const lines = children.map(child => {
          const childType = (child.messageType || 'TEXT').toUpperCase();
          const childText = childType === 'FORWARD'
            ? formatMessageForAnalysis(child)
            : cleanMessageText(child.content);
          return `${child.userNickname || child.userName || '未知用户'}: ${childText}`;
        });
        return `[聊天记录]\n${lines.join('\n')}`;
      }
      if (type === 'IMAGE') return '[图片]';
      if (type === 'VIDEO') return '[视频]';
      if (type === 'VOICE' || type === 'AUDIO') return '[语音]';
      return cleanMessageText(msg.content);
    };

    // 用指定的 analysisType 启动分析（由分析类型选择器按钮调用）
    // —— 注意：不再在前端构造 prompt，LLM prompt 由后端按 messageIds 查 DB + 渲染 prompts.yml 模板生成
    const analyzeWithType = (analysisType) => {
      if (selectedMessages.value.length === 0) {
        showToast('请先选择要分析的消息', 'warning');
        return;
      }
      const selectedData = selectedMessagesData.value.map(msg => ({
        user: msg.userNickname || msg.userName || '未知用户',
        content: formatMessageForAnalysis(msg)
      }));

      closeAnalysisPicker();

      // 发送分析请求事件给父组件（最终由 AstrBotChat 调用后端 /api/astrbot/analyze-selected 接口）
      emit('analysis-result', {
        type: 'request',
        analysisType: analysisType || 'summary',
        messageIds: Array.from(selectedMessageIds.value),
        groupId: groupId.value,
        userPrompt: analysisUserPrompt.value || '',
        messages: selectedData // 用于前端展示「已选 N 条消息」的折叠卡片（不传给 LLM）
      });

      // 退出选择模式
      isSelectionMode.value = false;
      clearSelection();
    };

    // 兼容保留：原有的 analyzeSelected 仍保留给旧调用点（如果有的话），默认走 summary
    const analyzeSelected = () => analyzeWithType('summary');

    // 删除选中的消息
    const deleteSelected = async () => {
      if (selectedMessages.value.length === 0) {
        showToast('请先选择要删除的消息', 'warning');
        return;
      }

      // 判断是否包含图片/视频/语音消息，给用户"同时删除媒体文件"的选项
      const hasMedia = messages.value.some(m => {
        if (!selectedMessages.value.includes(m.id)) return false;
        const type = (m.messageType || 'TEXT').toUpperCase();
        return ['IMAGE', 'VIDEO', 'VOICE', 'AUDIO'].includes(type)
          || (m.content && /^\s*\[CQ:(image|video|record)\b/i.test(m.content))
          || (m.content && String(m.content).startsWith('/images/'));
      });

      // 两步确认改为项目内统一弹窗（不再使用原生 window.confirm）
      const first = await showConfirm({
        title: '删除消息',
        message: hasMedia
          ? `确定要删除选中的 ${selectedMessages.value.length} 条消息吗？删除后无法恢复。`
          : `确定要删除选中的 ${selectedMessages.value.length} 条消息吗？`,
        type: 'warning',
        confirmText: '下一步',
      });
      if (!first) return;

      // 只有当包含媒体时，再询问是否删除媒体文件（两步确认）
      let deleteMedia = false;
      if (hasMedia) {
        deleteMedia = await showConfirm({
          title: '同时删除媒体文件？',
          message: '选中的消息里包含图片/视频/语音。\n确认：同时删除磁盘上的媒体文件（不可恢复）；\n取消：仅软删除消息记录，媒体文件保留。',
          type: 'warning',
          confirmText: '同时删除媒体',
          cancelText: '仅删除消息',
        });
      }

      try {
        const result = await messageApi.deleteMessagesBatch(selectedMessages.value, deleteMedia);
        const deletedIds = new Set(selectedMessages.value);
        messages.value = messages.value.filter(msg => !deletedIds.has(msg.id));
        showToast(`成功删除 ${result.deletedCount || selectedMessages.value.length} 条消息${deleteMedia ? '（媒体文件已清理）' : ''}`, 'success');

        clearSelection();
        isSelectionMode.value = false;
      } catch (error) {
        logger.error('删除消息失败:', error);
        showToast(`删除失败: ${error.message}`, 'error');
      }
    };

    return {
      groupId,
      messages,
      chatImageGallery,
      renderMessages,
      isSummarizing,
      summarizeOne,
      // 群日报「今日速览」
      groupDigest,
      digestTags,
      digestSentimentLabel,
      digestGenerating,
      digestExpanded,
      digestHistory,
      viewHistoryDigest,
      historyPanelOpen,
      digestHistoryLoading,
      digestHistoryLimit,
      digestExporting,
      toggleHistoryPanel,
      loadMoreHistory,
      exportDigests,
      // 手动推送 + 标签搜索
      isAdmin,
      pushConfirmOpen,
      digestPushing,
      pushPreviewText,
      openPushConfirm,
      confirmPush,
      searchOpen,
      searchTag,
      searchKeyword,
      searchResults,
      searchLoading,
      searchSearched,
      searchFallbackNote,
      runSearch,
      openTagSearch,
      closeSearch,
      jumpToMessage,
      showNoviceTip,
      dismissNoviceTip,
      // 网页发送群消息
      composerText,
      composerSending,
      ttsSending,
      sendOfficialTts,
      composerRef,
      autoGrowComposer,
      sendComposerText,
      // 回复 / @ / 附件
      replyTarget,
      replyPreview,
      atTargets,
      showAtPicker,
      atSearch,
      membersLoading,
      filteredMembers,
      attachUploading,
      dropActive,
      onDropDragEnter,
      onDropDragOver,
      onDropDragLeave,
      onDropAttach,
      fileInputRef,
      composerPlaceholder,
      startReply,
      cancelReply,
      toggleAtPicker,
      addAtTarget,
      removeAtTarget,
      triggerAttach,
      onAttachChange,
      toggleDigestExpand,
      generateDigest,
      isLoading,
      capabilities,
      canSendFile,
      currentGroupName,
      messagesContainer,
      isLoadingMore,
      loadMessages,
      handleScroll,
      isSelfMessage,
      getAvatar,
      handleAvatarError,
      formatTime: formatMessageTime,
      highlightedMessageId,
      lastSeenAnchorId,
      lastSeenMessageId,
      hasUnreadBeforeView,
      unseenCount,
      unseenLabel,
      atBottomState,
      unreadSinceMarkerCount,
      scrollToLastSeen,
      scrollToBottom,
      handleNavigateToMessage,
      qqNicknameMap,
      // 选择模式相关
      isSelectionMode,
      isMultiSelect,
      selectedMessages,
      forwardSelected,
      REACTION_EMOJIS,
      reactionTarget,
      reactionChar,
      openReactionPicker,
      pickReaction,
      pokeUser,
      toggleReaction,
      selectedMessagesData,
      quickSelectCount,
      toggleSelectionMode,
      toggleMessageSelection,
      isSelected,
      clearSelection,
      selectRecentMessages,
      analyzeSelected,
      analyzeWithType,
      deleteSelected,
      // AI 分析类型选择弹窗
      showAnalysisPicker,
      openAnalysisPicker,
      closeAnalysisPicker,
      analysisTypeOptions,
      groupTypeLabel,
      analysisUserPrompt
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
.novice-tip-bar {
  display: flex; align-items: center; justify-content: space-between; gap: 10px;
  margin: 0 12px 8px 12px; padding: 7px 12px;
  border-radius: 9px; background: #f0fdf4; border: 1px solid #bbf7d0;
  color: #166534; font-size: 12px; line-height: 1.6;
}
.novice-tip-close {
  flex: none; padding: 3px 10px; border: 1px solid #86efac; border-radius: 6px;
  background: #fff; color: #15803d; font-size: 12px; cursor: pointer;
}
.novice-tip-close:hover { background: #dcfce7; }
.theme-dark .novice-tip-bar {
  background: rgba(34, 197, 94, 0.12);
  border-color: rgba(34, 197, 94, 0.35);
  color: #86efac;
}
.theme-dark .novice-tip-close {
  background: transparent;
  border-color: rgba(34, 197, 94, 0.5);
  color: #86efac;
}
</style>
