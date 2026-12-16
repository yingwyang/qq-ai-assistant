<template>
  <div class="tab-panel admin-invite-codes">
    <AdminPageHeader title="邀请码管理" subtitle="生成、查看与停用注册邀请码；仅当管理员开启注册门禁时参与校验">
      <button class="btn-action" :disabled="loading" @click="load">
        {{ loading ? '刷新中...' : '刷新' }}
      </button>
    </AdminPageHeader>

    <section class="invite-guidance" aria-label="邀请码与注册开关说明">
      <p><b>两个开关分开看：</b><code>APP_REGISTRATION_ENABLED</code> 决定是否开放自助注册；<code>REGISTRATION_REQUIRE_INVITE=true</code> 决定注册时是否必须填写有效邀请码。邀请码只在门禁开启时校验。</p>
      <p>邀请码固定 8 位、不区分大小写；已停用、已过期或用尽后不可再使用，已消耗次数不退回。门禁开关由后端环境配置控制，本页只管理邀请码。</p>
    </section>

    <form class="invite-form" @submit.prevent="handleCreate">
      <div class="filter-field">
        <label for="invite-max-uses">可用次数（1-1000）</label>
        <input
          id="invite-max-uses"
          v-model.number="form.maxUses"
          type="number"
          min="1"
          max="1000"
          step="1"
          required
          :disabled="creating"
        />
      </div>
      <div class="filter-field">
        <label for="invite-expires">过期时间（可选）</label>
        <input
          id="invite-expires"
          v-model="form.expiresAt"
          type="datetime-local"
          :disabled="creating"
        />
      </div>
      <div class="filter-field is-grow">
        <label for="invite-note">备注（可选）</label>
        <input
          id="invite-note"
          v-model.trim="form.note"
          type="text"
          maxlength="100"
          placeholder="例如：发给某位同学"
          :disabled="creating"
        />
      </div>
      <button type="submit" class="btn-action promote" :disabled="creating">
        {{ creating ? '生成中...' : '生成邀请码' }}
      </button>
    </form>

    <div v-if="formError" class="invite-error" role="alert">{{ formError }}</div>

    <div v-if="created" class="invite-created" role="status">
      <span>新邀请码</span>
      <code>{{ created.code }}</code>
      <button type="button" class="btn-action" @click="copyCode(created.code)">复制</button>
      <span class="invite-created-meta">
        可用 {{ created.maxUses }} 次{{ created.expiresAt ? '，过期 ' + formatTime(created.expiresAt) : '，长期有效' }}
      </span>
    </div>

    <div class="user-table-wrapper">
      <table class="user-table">
        <thead>
          <tr>
            <th>编号</th>
            <th>邀请码</th>
            <th>使用情况</th>
            <th>过期时间</th>
            <th>状态</th>
            <th>备注</th>
            <th>创建人</th>
            <th>创建时间</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-if="loading">
            <td colspan="9"><StatePanel state="loading" compact /></td>
          </tr>
          <tr v-else-if="loadError">
            <td colspan="9">
              <StatePanel state="error" :title="loadError" action-text="重试" @action="load" compact />
            </td>
          </tr>
          <tr v-else-if="codes.length === 0">
            <td colspan="9"><StatePanel state="empty" title="暂无邀请码" compact /></td>
          </tr>
          <tr v-for="row in codes" v-else :key="row.id">
            <td>{{ row.id }}</td>
            <td><code class="invite-code">{{ row.code }}</code></td>
            <td>{{ row.usedCount }} / {{ row.maxUses }}</td>
            <td>{{ row.expiresAt ? formatTime(row.expiresAt) : '长期有效' }}</td>
            <td>
              <span class="status-badge" :class="statusOf(row).cls">{{ statusOf(row).text }}</span>
            </td>
            <td>{{ row.note || '-' }}</td>
            <td>{{ row.createdBy || '-' }}</td>
            <td>{{ formatTime(row.createdAt) }}</td>
            <td>
              <button
                v-if="statusOf(row).text === '有效'"
                class="btn-action disable"
                :disabled="revokingId === row.id"
                @click="handleRevoke(row)"
              >
                {{ revokingId === row.id ? '停用中...' : '停用' }}
              </button>
              <span v-else class="muted-dash">-</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<script>
import { onMounted, reactive, ref } from 'vue';
import AdminPageHeader from '../../components/admin/AdminPageHeader.vue';
import StatePanel from '../../components/common/StatePanel.vue';
import { showConfirm } from '../../components/ConfirmDialog.vue';
import { showToast } from '../../components/Toast.vue';
import { adminApi } from '../../services/api';
import { copyTextToClipboard } from '../../utils/clipboard';

export default {
  name: 'AdminInviteCodes',
  components: { AdminPageHeader, StatePanel },
  setup() {
    const codes = ref([]);
    const loading = ref(false);
    const loadError = ref('');
    const creating = ref(false);
    const formError = ref('');
    const created = ref(null);
    const revokingId = ref(null);
    const form = reactive({ maxUses: 1, expiresAt: '', note: '' });

    async function load() {
      loading.value = true;
      loadError.value = '';
      try {
        const data = await adminApi.listInviteCodes();
        codes.value = Array.isArray(data) ? data : [];
      } catch (e) {
        loadError.value = e.message || '获取邀请码失败';
      } finally {
        loading.value = false;
      }
    }

    async function handleCreate() {
      const maxUses = Number(form.maxUses);
      if (!Number.isInteger(maxUses) || maxUses < 1 || maxUses > 1000) {
        formError.value = '可用次数需在 1-1000 之间';
        return;
      }
      const payload = { maxUses };
      if (form.note) payload.note = form.note;
      if (form.expiresAt) {
        const expires = new Date(form.expiresAt);
        if (Number.isNaN(expires.getTime()) || expires.getTime() <= Date.now()) {
          formError.value = '过期时间必须晚于当前时间';
          return;
        }
        payload.expiresAt = form.expiresAt.length === 16 ? `${form.expiresAt}:00` : form.expiresAt;
      }

      creating.value = true;
      formError.value = '';
      try {
        created.value = await adminApi.createInviteCode(payload);
        form.note = '';
        form.expiresAt = '';
        showToast('邀请码已生成', 'success');
        await load();
      } catch (e) {
        formError.value = e.message || '生成邀请码失败';
      } finally {
        creating.value = false;
      }
    }

    async function handleRevoke(row) {
      const ok = await showConfirm({
        title: '停用邀请码',
        message: `停用后邀请码 ${row.code} 将无法再用于注册，此操作不可恢复。`,
        type: 'warning',
        confirmText: '停用',
      });
      if (!ok) return;
      revokingId.value = row.id;
      try {
        await adminApi.revokeInviteCode(row.id);
        showToast('邀请码已停用', 'success');
        await load();
      } catch (e) {
        showToast(e.message || '停用失败', 'error');
      } finally {
        revokingId.value = null;
      }
    }

    async function copyCode(code) {
      try {
        await copyTextToClipboard(code);
        showToast('复制成功', 'success');
      } catch (e) {
        showToast('复制失败，请手动选中复制', 'error');
      }
    }

    function statusOf(row) {
      if (!row.active) return { text: '已停用', cls: 'inactive' };
      if (row.expiresAt && new Date(row.expiresAt).getTime() <= Date.now()) {
        return { text: '已过期', cls: 'inactive' };
      }
      if (Number(row.usedCount) >= Number(row.maxUses)) {
        return { text: '已用尽', cls: 'inactive' };
      }
      return { text: '有效', cls: 'active' };
    }

    function formatTime(value) {
      if (!value) return '-';
      const d = new Date(value);
      return Number.isNaN(d.getTime()) ? String(value) : d.toLocaleString('zh-CN', { hour12: false });
    }

    onMounted(load);

    return {
      codes,
      loading,
      loadError,
      creating,
      formError,
      created,
      revokingId,
      form,
      load,
      handleCreate,
      handleRevoke,
      copyCode,
      statusOf,
      formatTime,
    };
  },
};
</script>

<style scoped>
.admin-invite-codes .invite-form {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: flex-end;
  padding: 16px;
  margin-bottom: 16px;
  background: var(--card-bg, #fff);
  border: 1px solid var(--border-color, #e8e8e8);
  border-radius: 8px;
}

.admin-invite-codes .invite-guidance {
  margin-bottom: 16px;
  padding: 12px 16px;
  border: 1px solid var(--border-color, #e8e8e8);
  border-radius: 8px;
  background: var(--bg-tertiary, #f8f9fa);
  color: var(--text-secondary, #666);
  font-size: 13px;
  line-height: 1.7;
}

.admin-invite-codes .invite-guidance p {
  margin: 0;
}

.admin-invite-codes .invite-guidance p + p {
  margin-top: 4px;
}

.admin-invite-codes .invite-guidance b {
  color: var(--text-primary, #333);
}

.admin-invite-codes .invite-guidance code {
  font-family: ui-monospace, Consolas, monospace;
  font-size: 12px;
  color: var(--text-primary, #333);
}

.admin-invite-codes .invite-form .filter-field input {
  min-width: 180px;
}

.admin-invite-codes .invite-error {
  margin: 0 0 12px;
  color: #e74c3c;
  font-size: 13px;
}

.admin-invite-codes .invite-created {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  padding: 10px 14px;
  margin-bottom: 16px;
  background: var(--card-bg, #fff);
  border: 1px solid var(--accent-color, #3498db);
  border-radius: 8px;
  color: var(--text-primary, #333);
}

.admin-invite-codes .invite-created code {
  font-size: 18px;
  font-weight: 700;
  letter-spacing: 1px;
}

.admin-invite-codes .invite-created-meta {
  color: var(--text-secondary, #666);
  font-size: 13px;
}

.admin-invite-codes .invite-code {
  font-family: ui-monospace, Consolas, monospace;
  letter-spacing: 0.5px;
}

.admin-invite-codes .muted-dash {
  color: var(--text-secondary, #666);
}
</style>
