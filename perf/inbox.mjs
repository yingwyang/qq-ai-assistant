// Run from the repository root with node perf/inbox.mjs. No backend or credentials required.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { existsSync, readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import os from 'node:os';
import { execFileSync } from 'node:child_process';

const root = fileURLToPath(new URL('../frontend/', import.meta.url));
const require = createRequire(new URL('../frontend/package.json', import.meta.url));
const { chromium } = require('playwright-core');
const { createServer, version } = require('vite');
const vue = require('@vitejs/plugin-vue').default;
const edge = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const server = await createServer({
  root, configFile: false, envFile: false, plugins: [vue(), {
    name: 'inbox-bench',
    enforce: 'pre',
    // Hold the final inbox implementation fixed and vary just the extra list request.
    transform(source, id) {
      if (!id.endsWith('/src/components/OfficialInbox.vue')) return;
      const call = 'refresh({ historyOnly: !syncError.value });';
      assert(source.includes(call), '请复核联系人切换入口');
      return source.replace(call, "if (location.search === '?list') refresh(); else " + call);
    },
    resolveId(id) { if (id === '/bench.js') return id; },
    load(id) {
      if (id === '/bench.js') return `
        import Inbox from '/src/components/OfficialInbox.vue';
        import {createApp} from 'vue';
        createApp(Inbox).mount('#app');
      `;
    },
  }], logLevel: 'error',
  server: { host: '127.0.0.1', port: 0, hmr: false, open: false },
});
const base = '/api/user/official-bot/direct';
const contacts = [1, 2].map(id => ({ id, peer: 'contact-' + id, lastActivity: 1 }));
const runs = [];
try {
  await server.listen();
  const origin = server.resolvedUrls.local[0];
  for (const loadList of [true, false, false, true, true, false]) {
    const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH || (existsSync(edge) ? edge : undefined) });
    try {
      const page = await browser.newPage();
      const requests = [];
      await page.route('**/*', async route => {
        const url = route.request().url();
        if (!url.startsWith(origin)) return route.abort();
        const path = new URL(url).pathname;
        if (path === '/') return route.fulfill({contentType:'text/html', body:`<div id="app"></div>
          <script type="module" src="/bench.js"></script>`});
        if (!path.startsWith('/api/')) return route.continue();
        assert([base, base + '/1', base + '/2'].includes(path));
        const id = Number(path.split('/').pop());
        requests.push(id || 0);
        const data = id ? {items:[{id, text:'message-' + id, createdMs:1, attachments:[]}], more:false, replyUntil:0}
          : {contacts, total:2, online:true};
        return route.fulfill({json:{code:200, data}});
      });
      await page.goto(origin + (loadList ? '?list' : ''));
      await page.locator('nav button').first().waitFor({timeout:5000});
      const open = async index => {
        await page.locator('nav button').nth(index).dispatchEvent('click');
        await page.getByText('message-' + (index + 1), { exact:true }).waitFor({timeout:2500});
      };
      await open(0);
      await open(1);
      const warmup = requests.splice(0);
      const start = performance.now();
      for (let i = 0; i < 20; i++) await open(i % 2);
      const ms = Math.round(performance.now() - start);
      assert.deepEqual(requests.filter(Boolean), Array.from({length:20}, (_, i) => i % 2 + 1));
      assert.equal(requests.length, loadList ? 40 : 20);
      assert(ms < 9000, '轮询可能干扰测量');
      runs.push({ loadList, browser:browser.version(), warmup, requests, total:requests.length, ms,
        driverPeakKiB:process.resourceUsage().maxRSS });
    } finally { await browser.close(); }
  }
  console.log(JSON.stringify({commit:execFileSync('git',['rev-parse','HEAD'],{cwd:root,encoding:'utf8'}).trim(),
    inboxSha256:createHash('sha256').update(readFileSync(root + 'src/components/OfficialInbox.vue')).digest('hex'),
    node:process.version, vite:version, cpu:os.cpus()[0].model, system:os.version(), runs}, null, 2));
} finally { await server.close(); }
