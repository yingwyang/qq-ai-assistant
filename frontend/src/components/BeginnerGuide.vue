<template>
  <Teleport to="body">
    <div class="guide-overlay" @click.self="$emit('close')">
      <div class="guide-modal" role="dialog" aria-modal="true" aria-label="新手指南">
        <div class="guide-head">
          <div>
            <h2>新手指南</h2>
            <p>不用懂电脑，也不用懂技术，照着下面几步就能用。</p>
          </div>
          <button class="guide-close" type="button" aria-label="关闭" @click="$emit('close')">×</button>
        </div>

        <div class="guide-steps">
          <div class="guide-step">
            <div class="guide-num">1</div>
            <div>
              <h3>看群里都聊了什么</h3>
              <p>在<b>左边</b>点一个群的名字，中间就会出现这个群的聊天记录。名字旁边红红的数字是还没看的新消息数量。</p>
            </div>
          </div>

          <div class="guide-step">
            <div class="guide-num">2</div>
            <div>
              <h3>问 AI 问题</h3>
              <p>点右边的 <b>「AI 助手」</b>，在最下面输入你想问的问题，按<b>回车</b>或点「发送」。<br>
                如果想让它参考这个群的聊天记录回答，就勾上 <b>「引用群历史」</b>；回答下面的 <b>[1] [2]</b> 可以点，能跳到原消息。</p>
            </div>
          </div>

          <div class="guide-step">
            <div class="guide-num">3</div>
            <div>
              <h3>让机器人自动回复</h3>
              <p>点左下角自己的头像 →「个人中心」→ 左边「AI 自动回复」：<br>
                ① 打开总开关；② 选择「私聊自动回复」或「群里有人的消息 @机器人 时回复」；<br>
                ③ 需要的话，填上只回复哪些群 / 哪些人，或者哪些群 / 哪些人不回复；④ 点「保存设置」。</p>
              <button class="guide-link-btn" type="button" @click="goAutoReply">去设置自动回复 →</button>
            </div>
          </div>

          <div class="guide-step">
            <div class="guide-num">4</div>
            <div>
              <h3>群号、QQ 号在哪里找</h3>
              <p><b>群号：</b>打开 QQ 群 → 点右上角「≡」或「设置」→ 群资料最上面的一串数字。<br>
                <b>QQ 号：</b>点对方头像 → 资料卡里「QQ 号」后面的一串数字。</p>
            </div>
          </div>
        </div>

        <div class="guide-faq">
          <div class="guide-faq-title">常见问题</div>
          <ul>
            <li><b>不想让某个群 / 某个人收到自动回复？</b>把它们填进「这些群不回复 / 这些人不回复」并保存。</li>
            <li><b>想关掉自动回复？</b>进「AI 自动回复」页，关掉总开关，点保存即可。</li>
            <li><b>模型、参数这些看不懂？</b>保持默认就好，不需要改。</li>
            <li><b>机器人不回复？</b>先看看总开关和对应场景有没有打开，群里必须有人 <b>@机器人</b> 才会回复。</li>
          </ul>
        </div>

        <div class="guide-foot">
          <button class="guide-primary" type="button" @click="$emit('close')">我知道了</button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script>
import { useRouter } from 'vue-router';

export default {
  name: 'BeginnerGuide',
  emits: ['close'],
  setup(props, { emit }) {
    const router = useRouter();
    const goAutoReply = () => {
      emit('close');
      router.push({ path: '/user-center', query: { tab: 'ai-reply' } });
    };
    return { goAutoReply };
  },
};
</script>

<style scoped>
.guide-overlay {
  position: fixed; inset: 0; z-index: 3000;
  background: rgba(15, 23, 42, 0.55);
  display: flex; align-items: center; justify-content: center;
  padding: 20px;
}
.guide-modal {
  width: min(720px, 100%);
  max-height: 88vh; overflow-y: auto;
  background: #fff; border-radius: 16px;
  box-shadow: 0 25px 60px rgba(0, 0, 0, 0.25);
  padding: 22px 24px;
  color: #1f2937;
}
.guide-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 14px; }
.guide-head h2 { margin: 0 0 4px 0; font-size: 20px; }
.guide-head p { margin: 0; font-size: 13px; color: #6b7280; }
.guide-close { border: none; background: transparent; font-size: 26px; line-height: 1; color: #9ca3af; cursor: pointer; padding: 0 4px; }
.guide-close:hover { color: #374151; }
.guide-steps { display: flex; flex-direction: column; gap: 12px; }
.guide-step { display: flex; gap: 12px; padding: 12px 14px; border: 1px solid #e5e7eb; border-radius: 12px; background: #fafafa; }
.guide-num { flex: none; width: 26px; height: 26px; border-radius: 50%; background: #4f46e5; color: #fff; display: flex; align-items: center; justify-content: center; font-weight: 700; font-size: 13px; margin-top: 2px; }
.guide-step h3 { margin: 0 0 4px 0; font-size: 14.5px; }
.guide-step p { margin: 0; font-size: 13px; line-height: 1.8; color: #4b5563; }
.guide-step b { color: #111827; }
.guide-link-btn { margin-top: 8px; padding: 5px 10px; border: 1px solid #c7d2fe; border-radius: 8px; background: #eef2ff; color: #4338ca; font-size: 12.5px; cursor: pointer; }
.guide-link-btn:hover { background: #e0e7ff; }
.guide-faq { margin-top: 14px; padding: 12px 14px; border-radius: 12px; background: #f0fdf4; border: 1px solid #bbf7d0; }
.guide-faq-title { font-size: 13.5px; font-weight: 700; color: #166534; margin-bottom: 4px; }
.guide-faq ul { margin: 0; padding-left: 18px; font-size: 12.5px; line-height: 1.85; color: #374151; }
.guide-foot { display: flex; justify-content: flex-end; margin-top: 16px; }
.guide-primary { padding: 9px 22px; border: none; border-radius: 8px; background: #4f46e5; color: #fff; font-size: 13.5px; font-weight: 600; cursor: pointer; }
.guide-primary:hover { background: #4338ca; }
@media (max-width: 600px) {
  .guide-modal { padding: 16px; }
}
.theme-dark .guide-modal { background: var(--card-bg, #1e1e3a); color: var(--text-primary, #e0e0e0); }
.theme-dark .guide-head p { color: var(--text-muted, #8c8c8c); }
.theme-dark .guide-step { background: var(--bg-tertiary, #0f3460); border-color: var(--border-color, #333344); }
.theme-dark .guide-step p { color: var(--text-secondary, #b0b0b0); }
.theme-dark .guide-step b { color: var(--text-primary, #e0e0e0); }
.theme-dark .guide-faq { background: rgba(34, 197, 94, 0.08); border-color: rgba(34, 197, 94, 0.25); }
.theme-dark .guide-faq-title { color: #4ade80; }
.theme-dark .guide-faq ul { color: var(--text-secondary, #b0b0b0); }
.theme-dark .guide-link-btn { background: rgba(52, 152, 219, 0.15); border-color: rgba(52, 152, 219, 0.4); color: #7fb4ef; }
</style>
