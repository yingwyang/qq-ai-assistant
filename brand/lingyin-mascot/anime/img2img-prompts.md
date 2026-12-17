# 小音 · 二次元角色标识｜强模型图生图提示词

参考图：[`source/xiaoyin-original-1024.png`](source/xiaoyin-original-1024.png)。
目标不是换角色，而是保留“玻璃风铃里的蓝发金瞳 Q 版小音”的身份，把草稿线、含义模糊的
花饰、发灰的纸签和偏闷的底色修成可当应用图标的商业二次元插画。

> 后续进展：用户使用这些提示词精修得到的 `source/xiaoyin-refined-1536.png` 已被选为 v2 主母版；
> 本手册与初稿继续保留，便于再次采样或做局部微调。

## 1. 中文主提示词（首选）

适用于支持自然语言编辑的强模型（GPT Image、Gemini 图像编辑、Seedream、即梦图生图、
Flux Kontext 等）。直接附上参考图并粘贴：

```text
请以我附上的图作参考，做一次“同角色、同构图的高完成度二次元标志精修”，保留角色身份并实际重绘线稿与颜色，不做简单锐化或滤镜放大。输出一张 1:1 方形、单个原创 Q 版少女风铃拟人角色图标。

【必须保留的角色识别】
大头小身的 Q 版头肩肖像，正面看向观者，居中构图。圆润小脸、开心张嘴笑、露出一颗小虎牙，双颊有很淡的粉色。深靛蓝的蓬松短发包住脸颊，齐刘海自然分叉，头顶保留一撮明显弯曲的大呆毛；贴脸两侧内层发尾保留青绿到电光蓝的渐变。保留又大又亮的金黄色眼睛，虹膜有琥珀到亮金的层次、圆润深色瞳孔和星形高光，眼神灵动。保留两侧小巧的透明玻璃花形发饰、深海军蓝上衣、带藏蓝细边的白色水手领、领口中央的柠檬黄蝴蝶结。角色待在透明玻璃风铃罩内，罩体包住头部和肩部；右下保留铃口、深蓝小铃铛、细绳与斜向下垂的短册纸签，纸签完整留在画面内。

【这次要优化成什么样】
把原来偏草稿、粗细不匀的黑线重绘为高级商业二次元手游角色图标的精致线稿：外轮廓用深蓝黑粗线，内部用干净的细线，线条流畅、闭合、有粗细变化，没有毛边、脏灰、重复描线或涂抹痕迹。上色采用清透的赛璐璐平涂为主，辅以清晰柔和的渐变、干净的肤色阴影与少量锐利高光；眼睛细节丰富但不浑浊，星形高光清楚地落在虹膜上。玻璃风铃罩要画成真正清透的薄玻璃：外圈用冰白和青色细描边，带克制的弧形镜面高光、青蓝折射和通透感，内部不遮脸，轮廓保持圆润完整。把两侧模糊的花饰整理成两枚轮廓清楚的半透明海玻璃花铃发饰，冰青色、有细小折光，精致但尺度小，不抢眼睛。右下纸签重绘为干净的柠檬黄渐变短册，末端带一点青绿反光，与深蓝扣件、白色细绳清晰连接，形状利落，不糊成一团。

【颜色与背景】
整体用午夜藏蓝、钴蓝、声纹青、冰白和柠檬黄构成高级冷色二次元配色；色彩干净、鲜明、暗部通透偏蓝紫，整体是清冷的蓝青基调，金黄只集中在眼睛、蝴蝶结与纸签。背景是干净平整的灰钴蓝（约 #3F5278），玻璃风铃后面有很轻的冰青色径向泛光，让人物、玻璃亮边与深色头发从底色中分离；背景只留柔和光晕，氛围安静通透，没有复杂场景。

【构图与成品规格】
角色与风铃居中，占画面约 82%–86%，外圈四周留有均匀安全边距，玻璃风铃的亮边和右下纸签均不贴边、不被裁切。表情、眼神、发色分区、水手领和纸签的位置与参考图一致。细节服务于大形：缩到 64 像素时仍能先读到四个识别点——金色星瞳、青蓝渐变发尾、冰白玻璃轮廓、右下柠檬黄纸签。最终成品像一张可直接用作应用图标的精致原创二次元角色徽章；整幅画面只有这一位角色和她的风铃道具，没有文字、签名、水印、英文、汉字、界面边框或圆角图标底板，保留干净的方形满版画面。
```

### 中文主提示词的改动清单

- “同角色、同构图、实际重绘”约束模型：避免只磨皮或把整个人换成别的动漫女孩。
- 用“外轮廓深蓝黑粗线 + 内部干净细线 + 粗细变化”修掉原图的粗糙草稿线。
- 把两侧难辨认的花饰明确解释成**半透明海玻璃花铃**；这是精修，不是新增设定。
- 把右下发灰、带杂色笔触的纸签明确成**柠檬黄渐变 + 青绿反光**，让其承担强调色。
- 把发闷的底色定成**灰钴蓝 + 淡青径向泛光**；冷调保持统一，同时让深蓝头发与玻璃亮边有对比。
- “64px 四个识别点”是图标验收条件，不是画质形容词；括号中的颜色是约束而非装饰。

## 2. English natural-language prompt

For high-end instruction/reference-edit models that follow English more reliably.

```text
Use the attached image as the identity and composition reference. Perform an identity-preserving, high-end anime character-icon polish and genuinely redraw the line art and colors; do not merely upscale, sharpen, or filter the reference. Output one square 1:1 original chibi anime wind-chime mascot illustration.

KEEP THE CHARACTER IDENTITY: a large-headed chibi girl shown from the shoulders up, facing the viewer and centered. Soft round face, joyful open-mouth smile with one tiny fang, faint pink blush. Fluffy deep-indigo bob hair with a naturally split fringe, a prominent curved ahoge on top, and aqua-to-electric-blue gradient inner locks framing both cheeks. Keep very large luminous golden-yellow eyes with amber-to-bright-gold irises, round dark pupils, crisp star-shaped highlights, and a lively expression. Keep two small transparent glass flower ornaments on the sides, a dark navy top with a white sailor collar and navy stripes, and a lemon-yellow bow at the throat. She is inside a transparent glass wind-chime sphere that encloses her head and shoulders. At the lower right keep the bell opening, tiny dark-blue clapper, thin cord, and the diagonally hanging paper tanzaku strip, fully inside the frame.

REFINE THE ARTWORK: turn the rough, uneven sketch lines into polished commercial anime-game character-icon line art. Use deep blue-black outer contours, delicate inner lines, smooth closed strokes with intentional line-weight variation, and no muddy grey smears or repeated sketch marks. Paint with clean, luminous cel shading, soft controlled gradients, clear skin shadows, and a few razor-sharp highlights. The golden eyes must be intricate yet legible, with star highlights clearly defined inside the irises. Render the wind chime as genuinely clear, thin blown glass: a complete rounded silhouette, fine ice-white and cyan rim lines, restrained curved specular highlights, cool blue-green refraction, and a see-through interior that never obscures her face. Simplify the two ambiguous side ornaments into delicate translucent sea-glass flower-chime hairpins, pale ice-cyan with tiny sharp reflections. Redraw the lower-right tanzaku as a crisp lemon-yellow gradient paper strip, a subtle turquoise reflection at its tip, cleanly attached to a dark navy clasp and thin white cord.

COLOR AND LIGHT: premium cool-toned anime palette of midnight indigo, cobalt, luminous cyan, ice white, and lemon yellow. Colors are clean, vivid, and transparent in the shadows; the golden yellow is concentrated in the eyes, bow, and paper strip. Background: clean flat slate-cobalt blue around #3F5278 with a very soft pale-cyan radial glow behind the glass sphere so the navy hair, bright glass rim, and silhouette separate clearly. Minimal background only.

COMPOSITION AND FINISH: centered emblem occupying about 82–86% of the square, even safe margins, the entire glass silhouette and lower-right tanzaku fully visible. Keep the pose, facial expression, color placement, sailor collar, and paper-strip position faithful to the reference. Prioritize large readable shapes: at 64 pixels the four recognition points are the golden starry eyes, cyan-blue hair tips, ice-white glass rim, and lemon-yellow tag. The final result should look like a polished original anime character badge ready to become an app icon. The entire image contains only this one character and her wind-chime prop: no hands, no extra people, no typography, no letters, no signature, no watermark, no logo text, no UI frame, and no rounded app-icon plate. Keep a clean full-bleed square image.
```

## 3. SDXL / Illustrious / NoobAI 的标签式提示词

适合仍走 Stable Diffusion 系图生图的模型。自然语言大模型不需要使用这一组标签。

### Positive

```text
masterpiece, best quality, very aesthetic, absurdres, newest, highres, ultra-detailed, 1girl, solo, original character, chibi, super deformed, oversized head, head and shoulders, front view, facing viewer, centered, cheerful smile, wide open mouth, single fang, faint blush, pale clear skin, huge sparkling eyes, golden eyes, yellow iris, amber gradient eyes, round dark pupils, star-shaped highlights, detailed luminous eyes, deep indigo hair, navy blue fluffy bob cut, long bangs, cyan hair highlights, aqua gradient inner hair, electric blue hair tips, large curved ahoge, two translucent glass flower hair ornaments, sea-glass hairpins, dark navy sailor top, white sailor collar, navy trim, lemon yellow bow tie, inside transparent glass wind chime, spherical clear glass shell, rounded glass rim, ice white rim highlight, cyan refraction, subtle caustic light, clear see-through glass, dark blue bell clapper, thin white cord, lemon yellow tanzaku, hanging paper strip, lower right paper tag, turquoise sheen, clean crisp lineart, bold deep navy outer contours, delicate inner lines, smooth variable line weight, cel shading, soft clean gradients, glossy anime highlights, premium anime game character icon, vivid colors, cool color palette, midnight blue, cobalt, cyan, lemon yellow accents, clean flat slate blue background, soft pale cyan radial halo
```

### Negative

```text
lowres, worst quality, low quality, normal quality, jpeg artifacts, blurry, out of focus, rough sketch, messy sketch lines, uneven lineart, broken outlines, repeated strokes, dirty smears, muddy colors, dull colors, greyish skin, low contrast, washed-out glass, opaque glass, plastic helmet, robot helmet, sci-fi visor, bad anatomy, bad proportions, deformed face, asymmetrical eyes, crossed eyes, dull eyes, missing pupils, missing star highlights, extra eyes, extra mouth, extra characters, multiple girls, reflection of another person, hands, extra fingers, arms, full body, animal ears, cat ears, horns, wings, photorealistic, realistic, cosplay, 3D render, clay, doll, simplified flat vector, minimalist icon, warm tint, sepia, terracotta, orange lighting, beige paper, cream background, brown hair, red eyes, text, letters, chinese characters, watermark, signature, artist name, logo text, UI frame, square border, passport photo, cropped, cut off glass rim, cut off paper strip, out of frame
```

## 4. 图生图参数建议

| 模型／模式 | 推荐参数 | 用途 |
|---|---|---|
| 指令式图像编辑模型（GPT Image、Gemini、Seedream、Flux Kontext 等） | 参考图保真度／相似度选高；输出 1024² 或 2K；选“编辑／参照重绘”而非“重新想象”；用第 1 节中文或第 2 节英文 | 首轮直接用强模型理解材质、线稿、色彩，通常最省事 |
| SDXL / Illustrious 图生图保脸清稿 | 原图 1024×1024；`denoise 0.28–0.38`；steps 30–36；CFG 5–6；DPM++ 2M Karras；用第 3 节 | 更接近原图，先修线条和色彩，细节提升较含蓄 |
| SDXL / Illustrious 推荐平衡档 | `denoise 0.40–0.48`；其余同上 | 最有希望同时改善线稿、眼睛、玻璃罩与纸签；不固定 seed 时可抽 4 张选脸最稳的 |
| 大改造型 | `denoise 0.52–0.58` + ControlNet SoftEdge/Lineart/Canny（权重约 0.55–0.75，结束步约 0.8）+ IP-Adapter 角色参考 | 只追求更强插画质感时用；单开高 denoise 容易换脸或丢失纸签 |

**不要用低 denoise 反复叠加“masterpiece”来修结构。** 内容层问题——花饰是什么、纸签在哪里、
玻璃罩有多圆——要在提示词里写清楚；画风层问题——线条糊、颜色灰——才由 clean lineart、
cel shading、palette 与 denoise 负责。若第一轮脸很稳但玻璃边或纸签仍糙，直接对那两个区域局部重绘。

## 5. 局部重绘短提示词

仅在整图身形和脸已满意、局部仍糊时使用。遮罩只覆盖要修的部件，向外羽化约 6–10%。

- **外圈玻璃边／两侧发饰**：`clear hand-blown glass wind-chime rim and two tiny translucent sea-glass flower hairpins, crisp ice-white contour, fine cyan refractions, restrained sharp specular arcs, translucent pale-aqua petals, polished anime cel shading, clean lineart, cool blue palette`
- **右下纸签**：`complete diagonal lemon-yellow anime tanzaku paper strip at lower right, crisp clean edges, smooth lemon-to-yellow-green gradient, delicate turquoise reflection at the tip, attached by a navy clasp and thin white cord, cel shading, crisp highlights, no text`
- **眼睛**：`large luminous golden anime eyes, amber-to-bright-yellow gradient iris, round dark pupils, crisp star-shaped catchlights, glassy reflections, clean upper eyeliner, symmetrical and expressive, premium anime game character icon detail`

验收顺序：先看**脸和神态是否仍是小音**，再看**轮廓线与玻璃是否干净通透**，然后看**纸签是否完整且呈柠檬黄**；
最后才比较锐度、饱和度和文件尺寸。若脸变了但画面更锐，这张对“同角色优化”仍是失败稿。
