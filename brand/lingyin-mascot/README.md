# 小音 · 铃音二次元角色标识

方向 D「纸风铃精灵」的二次元落地稿。角色 **小音（XIAOYIN）** 是原创 Q 版动漫角色：
蓝发青梢、金黄色星形眼，笑着待在一只透明玻璃风铃罩里，风铃下方连着柠檬黄色纸签。
她既可作为动漫头像／应用图标，也可延展空状态、加载和群聊表情。

这不是通用机器人头像，也没有沿用 Claude 暖橙奶油视觉；角色材质采用清冷青蓝、
金黄与夜幕蓝，以粗黑动漫线稿和赛璐璐色块呈现。

## 交付素材

| 路径 | 内容 | 用途 |
|---|---|---|
| [anime/source/xiaoyin-refined-1536.png](anime/source/xiaoyin-refined-1536.png) | **1536×1536 精修主母版**（用户提供的强模型图生图结果，无损 RGB PNG） | 主视觉、海报、图标与头像裁切母版 |
| [anime/source/xiaoyin-original-1024.png](anime/source/xiaoyin-original-1024.png) | 保留的 1024×1024 本地初稿 | 生成探索与 img2img 输入参考 |
| [anime/assets/xiaoyin-app-icon-1024.png](anime/assets/xiaoyin-app-icon-1024.png) | 1024×1024 RGBA 圆角应用图标，外区透明 | 桌面／启动页主图标 |
| `anime/assets/xiaoyin-app-icon-{512,256,128,64,32}.png` | 同源多尺寸缩略图 | 客户端图标、文档与网页 |
| [anime/assets/xiaoyin-avatar-circle-1024.png](anime/assets/xiaoyin-avatar-circle-1024.png) | 1024×1024 圆形透明头像，带冰色外环 | QQ 群头像、系统账号头像 |
| `anime/assets/xiaoyin-avatar-circle-{512,256,128,64}.png` | 同源头像多尺寸 | 会话／评论／导航头像 |
| [anime/showcase-light.png](anime/showcase-light.png) · [showcase-dark.png](anime/showcase-dark.png) | 1600×1000 深浅色品牌板 | 展示角色理念、色板与 96→16px 使用示例 |
| [anime/brand-board.html](anime/brand-board.html) | 可自行打开的品牌板 | 修改文案例或重新截图 |
| [anime/generation.json](anime/generation.json) | 模型、参数、提示词、seed、SHA-256 | 复现和说明角色来源 |

## 角色设计

- **玻璃风铃罩**：保留“铃音”的外轮廓，同时像聊天气泡；不是通知铃铛，也不是机器人头盔。
- **青蓝渐变发尾与金黄星眼**：二次元角色的高辨识度特征，也是小尺寸图标最优先保留的部分。
- **柠檬黄悬纸**：风铃短册化身聊天便笺，传达提问、回复和可追溯引用。
- **性格**：开朗、好奇、会认真听人说话；品牌口号「风一响，就回你。」

## 使用建议

- **主应用图标**：直接用 `xiaoyin-app-icon-1024.png` 或对应尺寸；已从 1536 精修母版裁切并留出透明圆角，不需要再蒙版。
- **登录页／启动页**：使用 1536 精修母版置于冷白或午夜蓝背景，可配「风一响，就回你。」。
- **QQ 群／用户头像**：使用 `xiaoyin-avatar-circle-1024.png`，圆形蒙版和冰白外环已烘焙在透明 PNG 中。
- **极小尺寸**：建议实际显示不小于 24px；16px 应优先使用主图标简化显示，脸部细节会自然成为色块。
- 初稿来自本地 Illustrious-XL v2.0 动漫底模固定 seed 的探索与筛选；当前主母版是用户使用强模型图生图后的精修稿，
  显著改善了描线、海玻璃花饰、玻璃折射、星形眼和纸签配色。外部精修的具体模型与采样参数未随附件提供，溯源见 `anime/generation.json`。
  若要正式注册为商标，建议再由画师据此清稿、统一线宽与头饰，并完成近似商标检索。

`generate-candidates.mjs` 是本地采样脚本（依赖 `http://127.0.0.1:8188`），
本地初稿选中 seed `2026121701`。用户确认精修版为正式角色后，系统已接入：

- `frontend/public/brand/xiaoyin-icon-*.png`：16／32／48／64／128／192／256／512 px 浏览器与主屏图标；
- `frontend/public/brand/apple-touch-icon.png`：180 px 不透明 iOS 图标；
- `frontend/public/favicon.ico`：16／32／48 多尺寸 favicon；
- `frontend/public/site.webmanifest`：名称、主题色与 192／512 图标清单；
- 登录页宽屏左上品牌位与窄屏登录卡头像位改用小音圆角图标，原先的通用机器人占位图和旧紫色 favicon 已移除；暖砂皮肤下也保留小音原本的冷色，不再套陶土色底。
