<template>
  <section class="risk-panel" aria-labelledby="credit-risk-title">
    <div class="risk-head">
      <div>
        <h3 id="credit-risk-title">AI 成本风控</h3>
        <p>区分「付费请求超额吸收」与「主动赠送成本」，吸收额达到阈值后暂停新的付费 AI 调用。</p>
      </div>
      <div class="risk-head-actions">
        <span
          v-if="riskSummary"
          class="status-badge"
          :class="riskSummary.globalOpen ? 'inactive' : 'active'"
        >{{ riskSummary.globalOpen ? '全站熔断开启' : '运行中' }}</span>
        <button type="button" class="btn-action" :disabled="riskLoading" @click="loadCreditRisk(riskPage)">
          {{ riskLoading ? '加载中...' : '刷新风控' }}
        </button>
      </div>
    </div>

    <StatePanel v-if="riskLoading && !riskSummary" state="loading" title="正在汇总今日成本风控..." compact />
    <StatePanel
      v-else-if="riskError"
      state="error"
      :title="riskError"
      action-text="重试"
      compact
      @action="loadCreditRisk(riskPage)"
    />
    <template v-else-if="riskSummary">
      <div class="risk-metrics">
        <div class="risk-metric" :class="{ 'is-open': riskSummary.globalOpen }">
          <span class="metric-label">今日吸收 / 全站限额</span>
          <strong>{{ riskSummary.absorbedToday }} / {{ riskSummary.dailyAbsorbedLimit > 0 ? riskSummary.dailyAbsorbedLimit : '关闭' }}</strong>
          <small>{{ riskSummary.dailyAbsorbedLimit > 0 ? `剩余 ${riskSummary.remainingToday}` : '限额未启用' }}</small>
        </div>
        <div class="risk-metric">
          <span class="metric-label">今日超额事件</span>
          <strong>{{ riskSummary.absorbedEventsToday }}</strong>
          <small>仅付费请求实际 &gt; 实收</small>
        </div>
        <div class="risk-metric">
          <span class="metric-label">计划内赠送成本</span>
          <strong>{{ riskSummary.sponsoredToday }}</strong>
          <small>管理员免费 / 配额 / 封顶</small>
        </div>
        <div class="risk-metric">
          <span class="metric-label">计费口径总成本</span>
          <strong>{{ riskSummary.billableCostToday }}</strong>
          <small>按实际 token 或既定估算口径</small>
        </div>
        <div class="risk-metric">
          <span class="metric-label">在途预授权</span>
          <strong>{{ riskSummary.inflightHolds }} 笔</strong>
          <small>冻结 {{ riskSummary.inflightReserved }} 积分</small>
        </div>
      </div>

      <p class="risk-note">
        全站日限额 {{ riskSummary.dailyAbsorbedLimit > 0 ? riskSummary.dailyAbsorbedLimit : '已关闭' }}，
        单用户日限额 {{ riskSummary.userDailyAbsorbedLimit > 0 ? riskSummary.userDailyAbsorbedLimit : '已关闭' }}
        {{ riskSummary.enabled ? '' : '（当前仅记账，熔断已关闭）' }}。阈值由部署环境变量配置；
        熔断只拦截后续付费调用，已放行的长请求仍可能落账，因此吸收额可能超过阈值。每日 {{ riskSummary.resetsAt }} 重置。
      </p>

      <div class="risk-events-head">
        <h4>超额吸收事件 <span>共 {{ riskTotalElements }} 笔</span></h4>
        <div v-if="riskTotalPages > 1" class="risk-pager">
          <button type="button" class="btn-action" :disabled="riskLoading || riskPage <= 0" @click="goToRiskPage(riskPage - 1)">上一页</button>
          <span>第 {{ riskPage + 1 }} / {{ riskTotalPages }} 页</span>
          <button type="button" class="btn-action" :disabled="riskLoading || riskPage >= riskTotalPages - 1" @click="goToRiskPage(riskPage + 1)">下一页</button>
        </div>
      </div>
      <div class="risk-table-wrap">
        <table class="risk-table">
          <thead>
            <tr>
              <th>结算时间</th>
              <th>服务</th>
              <th>用户</th>
              <th>实际 / 实收 / 吸收</th>
              <th>模型或会话</th>
              <th>预授权</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="riskLoading">
              <td colspan="6"><StatePanel state="loading" compact /></td>
            </tr>
            <tr v-else-if="riskIncidents.length === 0">
              <td colspan="6"><StatePanel state="empty" title="所选区间没有付费超额吸收事件" compact /></td>
            </tr>
            <template v-else>
              <tr v-for="item in riskIncidents" :key="item.reservationId">
                <td>{{ formatDate(item.settledAt) }}</td>
                <td>{{ item.service === 'analyze' ? 'AI 分析' : '网页对话' }}</td>
                <td>
                  <button
                    type="button"
                    class="risk-user-link"
                    :title="`查看用户 #${item.userId} 的积分流水`"
                    @click="viewTransactions(item.userId)"
                  >#{{ item.userId }}</button>
                </td>
                <td class="risk-amounts">
                  <strong>{{ item.actualCost }}</strong> / {{ item.chargedAmount }} /
                  <span>+{{ item.absorbedAmount }}</span>
                </td>
                <td class="risk-target" :title="item.relatedId || item.model || ''">{{ item.model || item.relatedId || '-' }}</td>
                <td>#{{ item.reservationId }}（冻结 {{ item.reservedAmount }}）</td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>
    </template>
  </section>
</template>

<script>
import { inject, onMounted } from 'vue';
import StatePanel from '../common/StatePanel.vue';

export default {
  name: 'AdminCreditRiskPanel',
  components: { StatePanel },
  setup() {
    const credits = inject('adminUserCredits');
    const formatDate = inject('adminFormatDate');
    const setActiveTab = inject('adminSetActiveTab', null);
    const router = inject('adminRouter', null);
    const loadCreditRisk = (page = credits.riskPage.value) => credits.loadCreditRisk(page);
    const goToRiskPage = (page) => credits.goToRiskPage(page);
    /** 复用后台既有跳转：带 userId 进入资金流水，直接核对该用户的真实扣费/发放记录。 */
    const viewTransactions = (userId) => {
      if (!setActiveTab) return;
      setActiveTab('credit-transactions');
      if (router) router.replace({ query: { tab: 'credit-transactions', userId: String(userId) } });
    };
    onMounted(() => {
      if (!credits.riskSummary.value && !credits.riskLoading.value) credits.loadCreditRisk(0);
    });
    return {
      riskSummary: credits.riskSummary,
      riskIncidents: credits.riskIncidents,
      riskLoading: credits.riskLoading,
      riskError: credits.riskError,
      riskPage: credits.riskPage,
      riskTotalElements: credits.riskTotalElements,
      riskTotalPages: credits.riskTotalPages,
      loadCreditRisk,
      goToRiskPage,
      viewTransactions,
      formatDate,
    };
  },
};
</script>

<style scoped>
.risk-panel {
  margin: 0 0 18px;
  padding: 16px;
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
  background: var(--bg-secondary);
  color: var(--text-primary);
}
.risk-head, .risk-head-actions, .risk-events-head, .risk-pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.risk-head h3, .risk-events-head h4 {
  margin: 0;
  font-size: 15px;
}
.risk-head p {
  margin: 4px 0 0;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.55;
}
.risk-metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(155px, 1fr));
  gap: 10px;
  margin-top: 14px;
}
.risk-metric {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
  padding: 11px 12px;
  border: 1px solid var(--border-color);
  border-radius: var(--radius-sm);
  background: var(--bg-primary);
}
.risk-metric.is-open {
  border-color: var(--danger-color);
}
.metric-label, .risk-metric small {
  color: var(--text-muted);
  font-size: 11px;
}
.risk-metric strong {
  font-size: 20px;
  line-height: 1.2;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.risk-metric.is-open strong {
  color: var(--danger-color);
}
.risk-note {
  margin: 10px 0 14px;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.6;
}
.risk-events-head h4 span {
  color: var(--text-muted);
  font-size: 12px;
  font-weight: normal;
}
.risk-pager {
  justify-content: flex-start;
  color: var(--text-secondary);
  font-size: 12px;
}
.risk-table-wrap {
  margin-top: 8px;
  overflow-x: auto;
  border: 1px solid var(--border-color);
  border-radius: var(--radius-sm);
}
.risk-table {
  width: 100%;
  min-width: 720px;
  border-collapse: collapse;
  font-size: 12px;
}
.risk-table th, .risk-table td {
  padding: 8px 10px;
  text-align: left;
  border-bottom: 1px solid var(--border-color);
  white-space: nowrap;
}
.risk-table th {
  color: var(--text-secondary);
  font-weight: 600;
  background: var(--bg-tertiary);
}
.risk-table tbody tr:last-child td {
  border-bottom: 0;
}
.risk-user-link {
  border: 0;
  padding: 0;
  background: none;
  color: var(--accent-color);
  font: inherit;
  text-decoration: underline;
  cursor: pointer;
}
.risk-amounts strong {
  color: var(--text-primary);
}
.risk-amounts span {
  color: var(--danger-color);
  font-weight: 600;
}
.risk-target {
  max-width: 200px;
  overflow: hidden;
  text-overflow: ellipsis;
}
</style>
