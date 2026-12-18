#!/usr/bin/env node
/**
 * 修复 SnowLuma 换 QQ 后“群里在说话，铃音一条消息也收不到”。
 *
 * SnowLuma 的 config/onebot_<QQ>.json 是按登录账号分别保存的快照。旧号配置过
 * HTTP 上报，不代表新号也有。新号默认 httpClients=[]，日志会显示 adapters=2；
 * SnowLuma 自己能收到 QQ 事件，但不会 POST 到铃音后端。
 *
 * 本脚本只维护 SnowLuma 官方每账号快照中的 qqai-backend HTTP 上报节点：
 * - 复用已有后端上报节点的 URL 与非空 accessToken（不在终端输出令牌）；
 * - 为缺少上报器的新账号补齐，并统一开启自身消息上报；
 * - 不修改 HTTP/WS 端口、其他连接、登录资料或第三方程序；
 * - 写前备份到系统临时目录，原子替换，重复运行幂等。
 *
 * 写入配置后，通过系统管理中心重启 SnowLuma，使其重新加载当前 QQ 的配置。
 */
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const REPORTER_NAME = 'qqai-backend';
export const DEFAULT_WEBHOOK_URL = 'http://127.0.0.1:8081/api/napcat/webhook';
export const DEFAULT_CONFIG_DIR = 'D:/SnowLuma-v2.2.1-win-x64/config';

const isObject = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);
const sameUrl = (a, b) => typeof a === 'string' && a.trim().replace(/\/+$/, '') === b.trim().replace(/\/+$/, '');
const hasToken = (v) => typeof v === 'string' && v.trim().length > 0;

/**
 * 同步指定配置目录。返回结果只包含账号、字段名与备份路径，不包含 Token。
 */
export function syncConfigDir({ configDir = DEFAULT_CONFIG_DIR, webhookUrl = DEFAULT_WEBHOOK_URL, checkOnly = false, backupRoot = os.tmpdir(), now = new Date() } = {}) {
  const dir = path.resolve(configDir);
  if (!fs.existsSync(dir) || !fs.statSync(dir).isDirectory()) throw new Error(`SnowLuma 配置目录不存在: ${dir}`);
  const names = fs.readdirSync(dir).filter((name) => /^onebot_\d+\.json$/.test(name));
  const entries = names.map((name) => {
    const file = path.join(dir, name);
    try {
      return { name, file, uin: name.match(/^onebot_(\d+)\.json$/)[1], root: JSON.parse(fs.readFileSync(file, 'utf8')) };
    } catch (error) {
      return { name, file, uin: '', root: null, error: error.message };
    }
  });

  // 从任何已有后端上报节点取一份模板。旧账号通常已有；此模板的令牌对后端全局生效。
  let template = null;
  for (const entry of entries) {
    const clients = entry.root?.networks?.httpClients;
    if (!Array.isArray(clients)) continue;
    const found = clients.find((c) => isObject(c) && hasToken(c.accessToken) && (c.name === REPORTER_NAME || sameUrl(c.url, webhookUrl)));
    if (found) { template = found; break; }
  }

  if (!template) {
    return { dir, webhookUrl, templateMissing: true, changed: [], unchanged: [], skipped: entries.filter((e) => e.error || e.root?.mode !== 'snapshot').map((e) => ({ uin: e.uin || e.name, reason: e.error || '不是 snapshot 配置' })), backupDir: null };
  }

  const changed = [];
  const unchanged = [];
  const skipped = [];
  const writes = [];
  for (const entry of entries) {
    if (!entry.root || entry.error) { skipped.push({ uin: entry.uin || entry.name, reason: entry.error || 'JSON 解析失败' }); continue; }
    const root = entry.root;
    if (root.mode !== 'snapshot' || !isObject(root.networks)) { skipped.push({ uin: entry.uin, reason: '不是 SnowLuma 标准 snapshot 配置' }); continue; }
    const net = root.networks;
    if (net.httpClients !== undefined && !Array.isArray(net.httpClients)) { skipped.push({ uin: entry.uin, reason: 'httpClients 不是数组' }); continue; }
    const reasons = [];
    if (!Array.isArray(net.httpClients)) { net.httpClients = []; reasons.push('httpClients 缺失'); }
    let reporter = net.httpClients.find((c) => isObject(c) && (c.name === REPORTER_NAME || sameUrl(c.url, webhookUrl)));
    if (!reporter) {
      reporter = {
        name: REPORTER_NAME,
        url: webhookUrl,
        messageFormat: 'array',
        reportSelfMessage: true,
        accessToken: template.accessToken,
        timeout: Number.isFinite(template.timeout) && template.timeout > 0 ? template.timeout : 3000,
        retryTimes: Number.isInteger(template.retryTimes) && template.retryTimes >= 0 ? template.retryTimes : 0,
      };
      net.httpClients.push(reporter);
      reasons.push('缺少后端 HTTP 上报器');
    } else {
      if (reporter.name !== REPORTER_NAME) { reporter.name = REPORTER_NAME; reasons.push('上报器名称'); }
      if (!sameUrl(reporter.url, webhookUrl)) { reporter.url = webhookUrl; reasons.push('上报地址'); }
      if (reporter.accessToken !== template.accessToken) { reporter.accessToken = template.accessToken; reasons.push('上报令牌与后端不一致'); }
      if (reporter.messageFormat !== 'array') { reporter.messageFormat = 'array'; reasons.push('消息格式'); }
      if (reporter.reportSelfMessage !== true) { reporter.reportSelfMessage = true; reasons.push('未开启自身消息上报'); }
      if (reporter.enabled === false) { reporter.enabled = true; reasons.push('上报器被禁用'); }
    }
    for (const server of Array.isArray(net.httpServers) ? net.httpServers : []) {
      if (isObject(server) && server.name === 'http-default' && server.reportSelfMessage !== true) {
        server.reportSelfMessage = true;
        reasons.push('HTTP 服务端未开启自身消息上报');
      }
    }
    if (reasons.length) { changed.push({ uin: entry.uin, reasons }); writes.push({ ...entry, root }); } else unchanged.push(entry.uin);
  }

  let backupDir = null;
  if (!checkOnly && writes.length) {
    const stamp = now.toISOString().replace(/[-:.TZ]/g, '').slice(0, 15);
    backupDir = path.join(backupRoot, `qqai-snowluma-sync-backup-${stamp}`);
    fs.mkdirSync(backupDir, { recursive: true });
    for (const item of writes) {
      fs.copyFileSync(item.file, path.join(backupDir, item.name));
      const tmp = `${item.file}.qqai-${process.pid}.tmp`;
      fs.writeFileSync(tmp, `${JSON.stringify(item.root, null, 2)}\n`, 'utf8');
      fs.renameSync(tmp, item.file);
    }
  }
  return { dir, webhookUrl, templateMissing: false, changed, unchanged, skipped, backupDir };
}

function parseArgs(argv) {
  const args = { configDir: process.env.SNOWLUMA_CONFIG_DIR || path.join(process.env.SNOWLUMA_HOME || path.dirname(DEFAULT_CONFIG_DIR), 'config'), webhookUrl: DEFAULT_WEBHOOK_URL, checkOnly: false };
  for (let i = 2; i < argv.length; i++) {
    if (argv[i] === '--config-dir') args.configDir = argv[++i];
    else if (argv[i] === '--url') args.webhookUrl = argv[++i];
    else if (argv[i] === '--check-only') args.checkOnly = true;
    else if (argv[i] === '--help' || argv[i] === '-h') args.help = true;
    else throw new Error(`未知参数: ${argv[i]}`);
  }
  return args;
}

async function main() {
  const args = parseArgs(process.argv);
  if (args.help) {
    console.log('用法: node qqai-launcher/sync-snowluma-report.mjs [--config-dir DIR] [--url WEBHOOK_URL] [--check-only]');
    console.log('先停止 SnowLuma 可避免运行中的实例覆盖文件；补齐后启动/重启 SnowLuma 才会加载新配置。');
    return;
  }
  const result = syncConfigDir(args);
  console.log(`SnowLuma 配置目录: ${result.dir}`);
  if (result.templateMissing) {
    console.error('未找到任何已配置的后端 HTTP 上报节点作为令牌模板。');
    console.error('请先在 SnowLuma 控制台 → OneBot → HTTP 客户端 添加一个 qqai-backend 上报器（地址见 IM 接入页），再运行本脚本同步其他 QQ。');
    process.exitCode = 2;
    return;
  }
  for (const item of result.changed) console.log(`${args.checkOnly ? '需修复' : '已修复'} QQ ${item.uin}: ${item.reasons.join('、')}`);
  for (const uin of result.unchanged) console.log(`正常 QQ ${uin}: 后端上报器已就绪`);
  for (const item of result.skipped) console.warn(`跳过 QQ ${item.uin}: ${item.reason}`);
  if (result.backupDir) console.log(`已备份被修改的配置到: ${result.backupDir}`);
  if (args.checkOnly && result.changed.length) { process.exitCode = 1; return; }
  if (result.changed.length) console.log('配置已保存。通过系统管理中心 → 组件控制重启 SnowLuma，并确认其日志显示 adapters=3 且不再出现 OneBot.POST 失败；无需重启后端。');
  else console.log('无需修改。若当前登录的 QQ 仍不是这个账号，请先确认 QQ 应用实际登录的账号。');
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch((error) => { console.error(error.message); process.exitCode = 2; });
}
