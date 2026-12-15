<template>
  <div class="reset-page">
    <div class="reset-card">
      <div class="reset-head">
        <h1>找回密码</h1>
        <p>通过账号绑定的邮箱验证码重置密码</p>
      </div>

      <div v-if="done" class="done-box" data-test="reset-done">
        <div class="done-icon">✓</div>
        <h2>密码已重置</h2>
        <p>请使用新密码登录；你之前的登录态已全部失效。</p>
        <button class="btn-primary" @click="goLogin">返回登录</button>
      </div>

      <template v-else>
        <form class="reset-form" @submit.prevent="handleSend">
          <div class="field">
            <label for="reset-email">绑定邮箱</label>
            <input
              id="reset-email"
              v-model.trim="email"
              type="email"
              placeholder="请输入账号绑定的邮箱"
              autocomplete="email"
              :disabled="loading"
              required
            />
          </div>
          <button class="btn-primary" type="submit" :disabled="loading || cooldown > 0">
            {{ cooldown > 0 ? `${cooldown} 秒后可重新发送` : (loading ? '发送中...' : '发送验证码') }}
          </button>
          <p v-if="info" class="msg info" data-test="reset-info">{{ info }}</p>
        </form>

        <form v-if="sent" class="reset-form step-two" @submit.prevent="handleConfirm">
          <div class="field">
            <label for="reset-code">邮箱验证码</label>
            <input
              id="reset-code"
              v-model.trim="code"
              type="text"
              inputmode="numeric"
              maxlength="6"
              placeholder="请输入 6 位数字验证码"
              autocomplete="one-time-code"
              :disabled="loading"
              required
            />
          </div>
          <div class="field">
            <label for="reset-password">新密码</label>
            <input
              id="reset-password"
              v-model="newPassword"
              type="password"
              placeholder="8-64 位，含大小写字母和数字"
              autocomplete="new-password"
              :disabled="loading"
              required
            />
          </div>
          <div class="field">
            <label for="reset-confirm">确认新密码</label>
            <input
              id="reset-confirm"
              v-model="confirmPassword"
              type="password"
              placeholder="请再次输入新密码"
              autocomplete="new-password"
              :disabled="loading"
              required
            />
          </div>
          <p class="hint">规则：8-64 位，且同时包含大写字母、小写字母与数字；重置后所有设备都需重新登录。</p>
          <button class="btn-primary" type="submit" :disabled="loading">
            {{ loading ? '提交中...' : '重置密码' }}
          </button>
        </form>

        <p v-if="error" class="msg error" data-test="reset-error">{{ error }}</p>
        <div class="reset-foot">
          <a href="#" @click.prevent="goLogin">← 返回登录</a>
        </div>
      </template>
    </div>
  </div>
</template>

<script setup>
import { onUnmounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { authApi } from '../services/api';

const router = useRouter();
const email = ref('');
const sent = ref(false);
const code = ref('');
const newPassword = ref('');
const confirmPassword = ref('');
const loading = ref(false);
const error = ref('');
const info = ref('');
const done = ref(false);
const cooldown = ref(0);
let cooldownTimer = null;

const STRONG_PASSWORD = /^(?=.*[a-z])(?=.*[A-Z])(?=.*\d)[A-Za-z\d@$!%*?&]{8,64}$/;

function startCooldown() {
  cooldown.value = 60;
  if (cooldownTimer) clearInterval(cooldownTimer);
  cooldownTimer = setInterval(() => {
    cooldown.value -= 1;
    if (cooldown.value <= 0 && cooldownTimer) {
      clearInterval(cooldownTimer);
      cooldownTimer = null;
    }
  }, 1000);
}

function goLogin() {
  router.push('/login');
}

async function handleSend() {
  error.value = '';
  if (!email.value || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.value)) {
    error.value = '请输入正确的邮箱地址';
    return;
  }
  loading.value = true;
  try {
    await authApi.requestPasswordReset(email.value);
    sent.value = true;
    info.value = '如果该邮箱已绑定账号，验证码已发送，请查收邮件（10 分钟内有效）。';
    startCooldown();
  } catch (e) {
    error.value = e.message || '发送失败，请稍后重试';
  } finally {
    loading.value = false;
  }
}

async function handleConfirm() {
  error.value = '';
  if (!/^\d{6}$/.test(code.value)) {
    error.value = '请输入 6 位数字验证码';
    return;
  }
  if (!STRONG_PASSWORD.test(newPassword.value)) {
    error.value = '新密码需为 8-64 位，且同时包含大写字母、小写字母与数字';
    return;
  }
  if (newPassword.value !== confirmPassword.value) {
    error.value = '两次输入的新密码不一致';
    return;
  }
  loading.value = true;
  try {
    await authApi.confirmPasswordReset(email.value, code.value, newPassword.value);
    localStorage.removeItem('user_info');
    localStorage.removeItem('user_role');
    done.value = true;
  } catch (e) {
    error.value = e.message || '验证码错误或已过期';
  } finally {
    loading.value = false;
  }
}

onUnmounted(() => {
  if (cooldownTimer) clearInterval(cooldownTimer);
});
</script>

<style scoped>
.reset-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: linear-gradient(135deg, #eef4ff 0%, #f7f9fc 45%, #fdf2f8 100%);
}

.reset-card {
  width: 100%;
  max-width: 440px;
  padding: 32px;
  background: #fff;
  border-radius: 16px;
  box-shadow: 0 18px 50px rgba(31, 45, 61, 0.12);
}

.reset-head h1 {
  margin: 0;
  font-size: 24px;
  color: #1f2d3d;
}

.reset-head p {
  margin: 8px 0 24px;
  font-size: 13px;
  color: #7b8794;
}

.reset-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.reset-form.step-two {
  margin-top: 20px;
  padding-top: 20px;
  border-top: 1px dashed #e2e8f0;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field label {
  font-size: 13px;
  font-weight: 600;
  color: #3d4a5c;
}

.field input {
  width: 100%;
  box-sizing: border-box;
  padding: 11px 12px;
  border: 1px solid #d7dee8;
  border-radius: 8px;
  font-size: 14px;
  color: #1f2d3d;
  background: #fff;
  outline: none;
  transition: border-color 0.2s, box-shadow 0.2s;
}

.field input:focus {
  border-color: #4c7ef3;
  box-shadow: 0 0 0 3px rgba(76, 126, 243, 0.14);
}

.field input:disabled {
  background: #f5f7fa;
}

.btn-primary {
  width: 100%;
  padding: 11px 18px;
  border: none;
  border-radius: 8px;
  background: #3d6df2;
  color: #fff;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: background 0.2s, opacity 0.2s;
}

.btn-primary:hover:not(:disabled) {
  background: #2f5bd1;
}

.btn-primary:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.hint {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: #7b8794;
}

.msg {
  margin: 0;
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 13px;
  line-height: 1.5;
}

.msg.info {
  background: #eef5ff;
  color: #2b5bb5;
}

.msg.error {
  background: #fff1f0;
  color: #c0392b;
}

.reset-foot {
  margin-top: 18px;
  text-align: center;
}

.reset-foot a {
  color: #4c7ef3;
  font-size: 13px;
  text-decoration: none;
}

.done-box {
  text-align: center;
  padding: 8px 0 2px;
}

.done-icon {
  width: 48px;
  height: 48px;
  margin: 0 auto 12px;
  border-radius: 50%;
  background: #e8f8ef;
  color: #1f9d55;
  font-size: 26px;
  line-height: 48px;
}

.done-box h2 {
  margin: 0 0 8px;
  font-size: 18px;
  color: #1f2d3d;
}

.done-box p {
  margin: 0 0 20px;
  font-size: 13px;
  color: #7b8794;
}
</style>
