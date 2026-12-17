// 本地 ComfyUI 文本出图：固定 seed 可复现。仅写入传入的输出目录，不改任务服务。
import fs from 'node:fs';
import path from 'node:path';

const host = 'http://127.0.0.1:8188';
const outDir = process.argv[2];
if (!outDir) throw new Error('输出目录必填');
fs.mkdirSync(outDir, { recursive: true });

const positive = [
  'masterpiece', 'best quality', 'very aesthetic', 'absurdres', 'newest',
  '1girl', 'solo', 'chibi', 'super deformed', 'face focus', 'head portrait', 'looking at viewer',
  'bright cyan hair', 'blue gradient hair', 'short bob cut', 'fluffy hair', 'large ahoge',
  'big turquoise eyes', 'yellow eyes', 'sparkling eyes', 'open mouth', 'fang', 'happy smile',
  'small wind chime hair ornament', 'translucent glass bell', 'yellow paper strip',
  'dark navy hood', 'white sailor collar', 'yellow ribbon', 'cyan trim',
  'anime style', 'thick clean lineart', 'vibrant colors', 'cel shading', 'glossy highlights',
  'centered composition', 'simple background', 'dark blue background', 'sticker',
].join(', ');
const negative = [
  'lowres', 'bad anatomy', 'bad hands', 'text', 'error', 'cropped', 'worst quality', 'low quality',
  'normal quality', 'jpeg artifacts', 'signature', 'watermark', 'username', 'blurry', 'realistic',
  'photorealistic', '3d', 'nsfw', 'multiple girls', 'complex background', 'scenery', 'logo frame',
].join(', ');

const seeds = [2026121701, 2026121702, 2026121703, 2026121704];
const ckpt = 'Illustrious-XL-v2.0.safetensors';
const vae = 'sdxl-vae-fp16-fix.safetensors';
const width = 1024, height = 1024;

async function post(g) {
  const r = await (await fetch(host + '/prompt', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ prompt: g }) })).json();
  if (r.error) throw new Error(JSON.stringify(r).slice(0, 1000));
  return r.prompt_id;
}
async function wait(id, timeout) {
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    await new Promise(r => setTimeout(r, 800));
    const h = await (await fetch(host + '/history/' + id)).json();
    if (h[id]) return h[id];
  }
  throw new Error('出图超时 ' + id);
}

const results = [];
for (const [i, seed] of seeds.entries()) {
  const g = {
    '1': { class_type: 'CheckpointLoaderSimple', inputs: { ckpt_name: ckpt } },
    '2': { class_type: 'CLIPTextEncode', inputs: { text: positive, clip: ['1', 1] } },
    '3': { class_type: 'CLIPTextEncode', inputs: { text: negative, clip: ['1', 1] } },
    '4': { class_type: 'EmptyLatentImage', inputs: { width, height, batch_size: 1 } },
    '5': { class_type: 'KSampler', inputs: { model: ['1', 0], positive: ['2', 0], negative: ['3', 0], latent_image: ['4', 0], seed, steps: 30, cfg: 5, sampler_name: 'dpmpp_2m', scheduler: 'karras', denoise: 1 } },
    '6': { class_type: 'VAELoader', inputs: { vae_name: vae } },
    '7': { class_type: 'VAEDecode', inputs: { samples: ['5', 0], vae: ['6', 0] } },
    '8': { class_type: 'SaveImage', inputs: { images: ['7', 0], filename_prefix: `xiaoyin_candidate_${i + 1}_${seed}` } },
  };
  const t0 = Date.now();
  const id = await post(g);
  const h = await wait(id, 150000);
  const im = h.outputs?.['8']?.images?.[0];
  if (!im) throw new Error('没有输出图 ' + JSON.stringify(h).slice(0, 600));
  const src = path.join('D:/ai/ComfyUI-aki-v3.2/ComfyUI/output', im.filename);
  const dst = path.join(outDir, `candidate-${i + 1}-seed${seed}.png`);
  fs.copyFileSync(src, dst);
  results.push({ candidate: i + 1, seed, seconds: Math.round((Date.now() - t0) / 1000), file: path.basename(dst), comfy: im.filename });
  console.log(`candidate=${i + 1} seed=${seed} seconds=${results.at(-1).seconds} file=${path.basename(dst)}`);
}
console.log(JSON.stringify({ ckpt, vae, width, height, steps: 30, cfg: 5, sampler: 'dpmpp_2m', scheduler: 'karras', positive, negative, results }, null, 2));
