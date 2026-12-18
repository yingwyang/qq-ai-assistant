import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { syncConfigDir, REPORTER_NAME } from './sync-snowluma-report.mjs';

const makeConfig = (reporter) => ({
  mode: 'snapshot',
  networks: {
    httpServers: [{ name: 'http-default', port: 3000, accessToken: 'server-local-token', reportSelfMessage: true }],
    httpClients: reporter ? [reporter] : [],
    wsServers: [{ name: 'ws-default', port: 3001, accessToken: 'ws-local-token' }],
    wsClients: [],
  },
});

test('换号的新快照没有 httpClients：检查模式报缺口，修复复用令牌并开启自身消息上报，不输出令牌，重复运行幂等', () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'qqai-snowluma-test-'));
  const configDir = path.join(tmp, 'config');
  const backupRoot = path.join(tmp, 'backups');
  fs.mkdirSync(configDir);
  const old = makeConfig({ name: REPORTER_NAME, url: 'http://127.0.0.1:8081/api/napcat/webhook', messageFormat: 'array', reportSelfMessage: true, accessToken: 'webhook-test-secret', timeout: 3000, retryTimes: 0 });
  const fresh = makeConfig(null);
  fresh.networks.httpServers[0].reportSelfMessage = false;
  fresh.networks.httpServers[0].accessToken = 'new-account-server-token';
  fs.writeFileSync(path.join(configDir, 'onebot_10001.json'), JSON.stringify(old));
  fs.writeFileSync(path.join(configDir, 'onebot_20002.json'), JSON.stringify(fresh));

  const check = syncConfigDir({ configDir, checkOnly: true });
  assert.deepEqual(check.changed.map((x) => x.uin), ['20002']);
  assert.equal(JSON.parse(fs.readFileSync(path.join(configDir, 'onebot_20002.json'), 'utf8')).networks.httpClients.length, 0, '检查模式不写文件');
  assert.equal(check.backupDir, null);

  const first = syncConfigDir({ configDir, backupRoot, now: new Date('2026-12-18T00:18:00Z') });
  assert.deepEqual(first.changed.map((x) => x.uin), ['20002']);
  assert.ok(first.changed[0].reasons.includes('缺少后端 HTTP 上报器'));
  assert.ok(fs.existsSync(path.join(first.backupDir, 'onebot_20002.json')));
  assert.ok(!fs.existsSync(path.join(first.backupDir, 'onebot_10001.json')), '未变化账号不进入备份');
  const repaired = JSON.parse(fs.readFileSync(path.join(configDir, 'onebot_20002.json'), 'utf8'));
  assert.equal(repaired.networks.httpClients.length, 1);
  assert.equal(repaired.networks.httpClients[0].accessToken, 'webhook-test-secret');
  assert.equal(repaired.networks.httpClients[0].reportSelfMessage, true);
  assert.equal(repaired.networks.httpClients[0].messageFormat, 'array');
  assert.equal(repaired.networks.httpServers[0].accessToken, 'new-account-server-token', '不得把后端令牌写到 OneBot 服务端');
  assert.equal(repaired.networks.httpServers[0].reportSelfMessage, true);
  assert.equal(repaired.networks.wsServers[0].accessToken, 'ws-local-token');
  assert.ok(!JSON.stringify(first).includes('webhook-test-secret'), '结果对象不回显令牌');

  const second = syncConfigDir({ configDir, backupRoot: path.join(tmp, 'backups-again') });
  assert.deepEqual(second.changed, []);
  assert.deepEqual(second.unchanged.sort(), ['10001', '20002']);
  assert.equal(second.backupDir, null);
  fs.rmSync(tmp, { recursive: true, force: true });
});

test('旧上报节点令牌陈旧或地址错误时修正，不触碰其他 HTTP 客户端；无模板时不写配置', () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'qqai-snowluma-test-'));
  const configDir = path.join(tmp, 'config');
  fs.mkdirSync(configDir);
  const template = makeConfig({ name: REPORTER_NAME, url: 'http://127.0.0.1:8081/api/napcat/webhook', messageFormat: 'array', reportSelfMessage: true, accessToken: 'correct-secret', timeout: 3000, retryTimes: 0 });
  const stale = makeConfig({ name: REPORTER_NAME, url: 'http://127.0.0.1:9999/wrong', messageFormat: 'string', reportSelfMessage: false, accessToken: 'stale-secret', enabled: false });
  stale.networks.httpClients.push({ name: 'another-tool', url: 'http://127.0.0.1:7777/hook', accessToken: 'other-secret', reportSelfMessage: false });
  fs.writeFileSync(path.join(configDir, 'onebot_10001.json'), JSON.stringify(template));
  fs.writeFileSync(path.join(configDir, 'onebot_30003.json'), JSON.stringify(stale));
  const result = syncConfigDir({ configDir, backupRoot: path.join(tmp, 'b') });
  assert.deepEqual(result.changed.map((x) => x.uin), ['30003']);
  const next = JSON.parse(fs.readFileSync(path.join(configDir, 'onebot_30003.json'), 'utf8'));
  assert.equal(next.networks.httpClients.length, 2);
  assert.equal(next.networks.httpClients[0].accessToken, 'correct-secret');
  assert.equal(next.networks.httpClients[0].url, 'http://127.0.0.1:8081/api/napcat/webhook');
  assert.equal(next.networks.httpClients[0].enabled, true);
  assert.deepEqual(next.networks.httpClients[1], { name: 'another-tool', url: 'http://127.0.0.1:7777/hook', accessToken: 'other-secret', reportSelfMessage: false });

  const empty = path.join(tmp, 'empty'); fs.mkdirSync(empty);
  fs.writeFileSync(path.join(empty, 'onebot_40004.json'), JSON.stringify(makeConfig(null)));
  const before = fs.readFileSync(path.join(empty, 'onebot_40004.json'), 'utf8');
  const noTemplate = syncConfigDir({ configDir: empty });
  assert.equal(noTemplate.templateMissing, true);
  assert.equal(fs.readFileSync(path.join(empty, 'onebot_40004.json'), 'utf8'), before);
  fs.rmSync(tmp, { recursive: true, force: true });
});
