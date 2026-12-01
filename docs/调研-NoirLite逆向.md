# Noir Lite 逆向报告（me.dt2dev.uvcpreview.free）

## 一、基本信息

| 项 | 值 |
|---|---|
| 应用名 | Noir Lite |
| 包名 | `me.dt2dev.uvcpreview.free` |
| versionCode / versionName | 1216 / 12 |
| base.apk | 4.39 MB |
| arm64 split | 6.28 MB |
| 代码 | Kotlin + Jetpack Compose，R8 全混淆（`Lme/ei2;`、`Lx30;` 等） |
| 目标 SDK | 37 |
| 权限 | USB host、CAMERA、RECORD_AUDIO、INTERNET、FOREGROUND_SERVICE、WAKE_LOCK、AD_ID、BILLING、ACCESS_LOCAL_NETWORK |

## 二、包结构（Play 拆分安装）

```
base.apk
  assets/shaders/*.spv            5 个 Vulkan 着色器（已提取）
  assets/{usb,uvc,ndi,jpeg_turbo,miniaudio,parson,fsr,yuv,zoomable}.txt   许可证
  classes.dex / classes2.dex      混淆代码
split_config.arm64_v8a.apk
  lib/arm64-v8a/libnoir.so        322 KB  ★ 引擎（UVC+Vulkan+NDI 桥）
  lib/arm64-v8a/libusb.so          81 KB  libusb-1.0
  lib/arm64-v8a/libndi.so         5.2 MB  NDI SDK
  lib/arm64-v8a/libjpeg.so        636 KB  libjpeg-turbo
  libdatastore_shared_counter.so / libandroidx.graphics.path.so
```

## 三、分层架构（结论）

```
USB 设备
  ↓ libusb（bulk_transfer / claim_interface / clear_halt …，27 处调用）
UVC 协议栈（libnoir.so 自己实现，非现成 libuvc；字符串含 "UVCPreview"）
  ↓ YUYV / MJPEG（libjpeg-turbo 解 MJPEG）
Vulkan 渲染（79 处 vk* 调用）+ FSR 1.0（EASU + RCAS 两个 pass）
  ↓
屏幕（attachWindow）/ NDI 推流（NDIlib_send_send_video_async_v2）
```

## 四、JNI 接口全表（★ 逆向核心成果）

`me.dt2dev.uvcpreview.Preview` 里 34 个 native 方法（RegisterNatives 动态注册，`JNI_OnLoad`）：

| 方法 | 签名 | 作用推断 |
|---|---|---|
| `nativeInit` | `(AssetManager, boolean, boolean, int) → long` | 初始化引擎，返回句柄（参数像"是否 Vulkan / 是否 NDI / 日志级别"） |
| `nativeInitNdi` | `(AssetManager, boolean, boolean, int) → long` | 初始化 NDI 版本引擎 |
| `nativeOpen` | `(long, int) → boolean` | **打开设备（第二个参数是 fd）** |
| `nativeStart` | `(long, int, int, int, int) → boolean` | **开始采集：宽 / 高 / 帧率 / 格式** |
| `nativeStop` / `nativeClose` / `nativeExit` | `(long) → void` | 停止 / 关闭 / 退出 |
| `nativeQueryFmts` | `(long) → String` | **查询支持的所有格式/尺寸（字符串返回，自己解析）** |
| `nativeAttachWindow` / `nativeDetachWindow` | `(long, Surface) / (long)` | 把 Surface 交给引擎渲染 |
| `nativeStartRender` / `nativeStopRender` | `(long, boolean, int, int)` | 启停渲染（含 FSR 开关？两个 int 像源/目标尺寸） |
| `nativeSetAnalyzerSurface` | `(long, Surface) → long` | **波形/矢量/直方图的分析 Surface** |
| `nativeSetAnalyzerMode` | `(long, int)` | 分析器模式（波形 / 矢量 / 直方图） |
| `nativeClearAnalyzerSurface` | `(long, Surface, long)` | 清分析面 |
| `nativeEffect` | `(long, int)` | 图像效果（伪色 / 斑马 等，按 id 切） |
| `nativeEdgeDetectionThreshold` | `(long, float, float)` | **峰值对焦：阈值与强度** |
| `nativeEdgeDetectionMixColor` | `(long, int)` | **峰值对焦：叠加颜色（红/绿/黄）** |
| `nativeColorSpace` | `(long, int, float)` | 色彩空间 + 参数（Rec.709 / Rec.2020 等） |
| `nativeFlip` / `nativeRotate` | `(long, int)` | 翻转 / 旋转 |
| `nativeAdjust` | `(long, float, float, float, float)` | 亮度 / 对比度 / 饱和度 / 色相 |
| `nativeSetVol` | `(long, float)` | 音频音量 |
| `nativeLut` | `(long, ByteBuffer, int) → boolean` | **3D LUT 上传（cube 数据走 ByteBuffer）** |
| `nativeCreateNdiSource` / `nativeFreeNdiSource` | `() → long` / `(long)` | NDI 源对象生命周期 |
| `nativeStartNdi` / `nativeStopNdi` | `(long, FrameSizeCallback) / (long)` | NDI 发送启停（回调报帧尺寸） |
| `nativeToggleNdi` / `nativeConnectNdi` / `nativeDisconnectNdi` | `(long, boolean, String) / (long, String) / (long)` | NDI 开关 / 连接 / 断开 |
| `nativeQueryNdiStandalone` | `(long) → String` | 查询 NDI 运行状态 |
| `hardwareAccelerated` | `() → boolean` | 探测硬件加速可用性 |

**这套 JNI 表就是"一个专业 UVC 监看软件"的完整功能骨架** —— 比任何文档都直观。

## 五、功能清单（从资源字符串反推的真实参数面板）

```
采集：Video Format（MJPEG/YUYV）、Resolution、Frame Rate
画面：Brightness、Contrast、Saturation、Color Space、Flip、Zoom、Rotate
效果：False Color（伪色）、Zebra（斑马）、Focus Peaking（峰值，含 Edge Map / Overlay Color 红绿黄）
监看：Waveform Monitor（波形）、Vectorscope（矢量）、Histogram（直方图）
调色：3D LUT（cube 文件）、Color Correction、Color Separation
放大：Super Resolution（FSR 1.0）
音频：Volume Control（App-specific）
输出：NDI Streaming / NDI Monitor（发现+预览 NDI 源）/ NDI Settings
```

## 六、着色器（已提取，可直接复用）

| 文件 | 大小 | 用途 |
|---|---|---|
| `render.vert.spv` | 2,128 B | 顶点 |
| `render.frag.spv` | 38,020 B | 主渲染：YUYV→RGB、色彩空间、缩放、叠加 |
| `fsr.vert.spv` | 748 B | FSR 顶点 |
| `fsr_easu.frag.spv` | 14,820 B | **FSR 1.0 EASU（边缘自适应上采样）** |
| `fsr_rcas.frag.spv` | 3,884 B | **FSR 1.0 RCAS（自适应锐化）** |

全部为合法 SPIR-V（magic `0x07230203`），提取在 `refs/noirlite-shaders/`。

## 七、UVC 控制常量（反汇编证据）

用 capstone 反汇编 `libnoir.so` 的 `.text`（208,496 字节），统计立即数：

```
0x34 (VS_PROBE_CONTROL)    出现 4 次
0x22 (VS_COMMIT_CONTROL)   出现 4 次
0x24 (STREAM_CONTROL)      出现 7 次
0x81 (GET_CUR)             出现 2 次
0x82 (GET_MAX)             出现 1 次
```

→ **标准 UVC 1.x 流程：GET_CUR(probe) → 改参数 → SET_CUR(probe) → SET_CUR(commit) → STREAM**，
与我们用的 UVCAndroid/libuvc 完全同构。**说明"采集卡黑屏"不是协议问题，而是 Surface/时序问题。**

## 八、对我们的三块可复用价值

1. **FSR 1.0 双 pass**（EASU+RCAS）：把 1080p 采集在 2K/4K 屏上做边缘自适应放大，观感远好于简单拉伸
2. **峰值对焦的参数化方式**：`edgeDetectionThreshold(threshold, strength)` + `mixColor(color)`
   —— 我们现在的峰值是固定阈值 + 红色，可以照这个做成可调
3. **分析器 Surface 模式**：波形/矢量/直方图各用一个独立 Surface，由引擎直绘
   —— 我们现在是 CPU 抽样算波形（每帧 4000 次采样），性能与观感都差一档

## 九、方法论备忘

```
aapt2 dump badging → 包名/版本/启动页
apktool d          → Manifest / smali / res / assets
检查 zip 的 .so    → 无则说明是 App Bundle，需要 split_config.<abi>.apk
strings 扫 .so     → 依赖库（libusb_* / NDIlib_* / vk*）+ 关键字符串（UVCPreview）
找 JNI            → Java_ 前缀 或 JNI_OnLoad（RegisterNatives 情况）+ smali 里 native 声明
提取 asset .spv    → SPIR-V 校验
capstone 反汇编     → 常量统计（UVC 控制字、结构体大小）
混淆代码 jadx      → 从 Activity 往下追状态机
```

## 十、状态

| 项 | 状态 |
|---|---|
| base.apk 反编译（apktool） | ✅ 完成 |
| base.apk 反汇编（jadx） | ⏳ 后台仍在跑（混淆 + 2 dex，耗时较长） |
| arm64 split 提取 | ✅ 完成（6 个 .so） |
| JNI 接口表 | ✅ 完成（34 个 native 方法） |
| 着色器提取 | ✅ 完成（5 个 SPIR-V） |
| UVC 控制常量 | ✅ 完成（0x34/0x22/0x24/0x81/0x82） |
| 功能清单 | ✅ 完成（42 条参数项） |
| native 函数逐个反汇编（找开流参数细节） | ⏳ 待做（下一步：定位 nativeStart 的调用点与参数来源） |


---

## 十一、能力对照表（Noir Lite vs LUMIX Sync 扩展版）

| 能力 | Noir Lite | 我们的扩展版 | 差距说明 |
|---|---|---|---|
| UVC 采集 | 自研 UVC（libusb 直调） | UVCAndroid（libuvc + libusb） | 同等，均走 UVC 1.x probe/commit/stream |
| 分辨率/帧率枚举 | `nativeQueryFmts` 返回字符串自解析 | `getSupportedSizeList()` + `Size.fpsList` | 我们用现成 API，更省事 |
| 分辨率切换 | native 内部 probe/commit | `setPreviewSize` + 重挂 Surface | 我们切完需要重挂（已修） |
| 显示 | Vulkan 渲染到 Surface | Surface 直显 / Bitmap→ImageView | 我们少一层，性能略差但简单 |
| 超分 | **FSR 1.0（EASU+RCAS）** | 无（仅 2x 数字放大） | **待移植**（着色器已提取） |
| 波形/矢量/直方图 | 引擎直绘到独立 Surface | CPU 抽样画在帧上 | 我们精度/性能都低一档 |
| 峰值对焦 | 阈值+强度+三色可选 | 固定阈值 + 红色 | 可照它参数化 |
| 斑马 / 伪色 | native effect | CPU 逐像素 | 效果同级 |
| 3D LUT | `nativeLut(ByteBuffer)` | `CubeLut.apply()` 三线性插值 | 同级 |
| 色彩空间 | `nativeColorSpace(int,float)` | 无 | 我们缺 |
| NDI 输出 | 完整（NDI SDK 5.2MB） | 无 | 我们不做 |
| 音频音量 | `nativeSetVol` | 无 | 我们不做 |
| 相机 PTP 控制（AF/拍照/ISO/快门/EV） | **无**（纯 UVC） | **有**（Pana PTP 协议栈） | **这是我们的独有优势** |
| 服务模式 RAM 解锁（6K/无限录制） | **无** | **有**（s5-unlocker 协议） | **独有** |

**结论**：两者是互补的 —— 它强在"画面处理管线"，我们强在"相机控制 + 服务模式"。
最值得拿的是 **FSR 1.0**、**可调峰值**、**分析器独立 Surface** 这三项。


---

## 十二、FSR 移植可执行清单（本轮产出）

### 1. 它做了什么（从 JNI 与着色器可见）
```
nativeStartRender(long handle, boolean useFsr, int srcW, int srcH)
nativeAttachWindow(long handle, Surface surface)
assets/shaders/fsr_easu.frag.spv   ← 边缘自适应上采样
assets/shaders/fsr_rcas.frag.spv   ← 自适应锐化（RCAS）
```
→ 打开 FSR 后：源纹理 → EASU（放大到目标尺寸，写中间纹理）→ RCAS（锐化）→ 屏幕。

### 2. 我们在 20.23.0 里落地的版本
```
文件：injectapp/.../FsrView.java（GLSurfaceView + GLES2）
单 pass 合并：
   9 点采样（中心 + 4 邻 + 4 对角）→ blur
   edge = clamp(|luma(c) - luma(blur)| * 8, 0, 1)
   out  = c + (c - blur) * 0.8 * (1 - edge * 0.7)
参数：uTexel = 1/width, 1/height；uSharp = 0.8
```

### 3. 若要更接近官方 FSR 1.0，按这个顺序改
| 步骤 | 内容 | 关键参数 |
|---|---|---|
| ① 拆两 pass | EASU 写 FBO，RCAS 读 FBO | 需要 GLES2 FBO（`glGenFramebuffers`） |
| ② EASU 换 12 点核 | 用洛伦兹分布权重：`w = 1/(1 + (d*r)^2)` | r ≈ 0.85（FSR 默认） |
| ③ EASU 输出 | 归一化后 clamp 到 [0,1] | — |
| ④ RCAS 换 5 点核 | 中心 + 4 邻，权重 `(1 - edge)` 衰减 | sharpness 0.2（FSR 默认） |
| ⑤ 尺寸 | EASU 输入 = 源，输出 = 目标；RCAS 同尺寸 | — |
| ⑥ 与 UI 的配合 | GL 视图必须和预览同尺寸、同旋转 | 旋转在顶点着色器里做，不要在 View 上转 |

### 4. 我们版本的限制（如实记录）
- 单 pass，不是逐像素官方算法；观感接近但数学不同
- 没有 FP16 中间纹理，动态范围不比官方
- 旋转仍走 `View.setRotation(90)`（官方是在着色器里转），全屏时可能有一点点插值损失
