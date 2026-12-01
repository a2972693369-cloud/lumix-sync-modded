# Lumix S5 GitHub 生态调研（2026-12）

> 目的：找现成的 S5 逆向成果，把「USB 控制 / 监看 / 解锁」三块补强。
> 结论：社区进展比预期多，尤其是**固件层 + 服务模式**；USB 监看这块有一个项目与我们的实现几乎同源。

## 一、值得关注的项目（按对我们的价值排序）

| 仓库 | ⭐ | 内容 | 对我们的价值 |
|---|---|---|---|
| [velkilllmer/lumix-USB-tether-monitor-android](https://github.com/velkilllmer/lumix-USB-tether-monitor-android) | 4 | Android USB-PTP 监看：liveview JPEG、峰值/斑马/伪色/波形/矢量/LUT、ISO/快门/EV/WB/PhotoStyle、AF | ⭐⭐⭐ **同源实现**，文件结构与我们一致（`PtpUsbTransport` / `LiveviewLoop` / `MonitorScreen`） |
| [yis2014/Lumix_S5](https://github.com/yis2014/Lumix_S5) | 92 | 固件逆向总集：AES 解密 47 分区、ECDSA P-256 换公钥、boot detour、SD 卡 `PATCHES.BIN`、RAM 19 半字解锁、地址表 | ⭐⭐⭐ 服务模式 + 解锁的**权威参考** |
| [Lucas-Qh-Lai/lumix-s5-all-in-one](https://github.com/Lucas-Qh-Lai/lumix-s5-all-in-one) | 40 | Mode-A 整合固件：6K/5.9K 四档置顶、LUT 全格调、提示音替换、QEMU/Unicorn 离线验证 | ⭐⭐ 解锁「增强档」的来源，可作可选 profile |
| [USER-HFC/moment-s5](https://github.com/USER-HFC/moment-s5) | 4 | Android 实况照片（USB 取景 + 回放） | ⭐ 可参考回放/文件传输 |
| [SYZ-0319/Lumix-S5-Tether](https://github.com/SYZ-0319/Lumix-S5-Tether) | 8 | USB 即拍即传到安卓相册 | ⭐ 我们的「截图」已有类似功能 |
| [sapoepsilon/lumix-remote](https://github.com/sapoepsilon/lumix-remote) | 14 | Mac 端 Wi-Fi/BT 遥控（web + CLI） | ⭐ Wi-Fi `cam.cgi` 参考 |
| [BorisPatloch/lumix-monitor](https://github.com/BorisPatloch/lumix-monitor) | 9 | UDP 取景 + 伪色 + V-Log 归一化 | ⭐ V-Log 曲线参考 |
| [tobiasbrummer/lux-lat-long-log](https://github.com/tobiasbrummer/lux-lat-long-log) | 5 | BLE GPS 打点（逆了 S5 的 BLE 协议） | ⭐ 以后做 GPS 定位 |

## 二、关键技术情报（直接可用的）

### 1. PTP 命令表（velkilllmer 实测确认）
```
0x9102  OpenSession（松下厂商会话，必须先在 0x1002 标准会话之后）
0x9412  开启 liveview
0x9706  取一帧（JPEG）
0x9108  读设备属性
0x9403  写设备属性（ISO/快门/EV/WB 全走这条）
0x9404  快门（拍照）
0x9405  自动对焦
0x9416  手动对焦
```

### 2. 控制命令失败的常见原因（他们的原话）
```
① 事务必须串行：用公平锁 ReentrantLock(true)，liveview 每帧后要让出锁
② 某些机器必须先后发 USB Still-Image「Device Reset Request」(bRequest 0x66)
   并对端点 clearHalt，否则后续命令一律超时
③ 相机在 PC(Storage) 模式下不响应 PTP —— 必须 PC(Tether)
```

### 3. USB 取景上限（实测）
```
最大 1024x576 @ 30fps；再高的分辨率相机不提供
（我们现在 640x432 是默认值，可以往上提到 1024x576）
```

### 4. 触摸对焦（我们一直想要的）
```
AF_AREA (0x02000070) 在 USB 下只返回 0x71..0x76 的"模式枚举"，没有坐标
→ USB 触摸对焦做不到；只有 Wi-Fi 的 cam.cgi 支持点对焦
（和我们之前的实测结论一致）
```

## 三、解锁（服务模式）—— 权威数据

### 进入服务模式的正确姿势（比我们提示的更精确）
```
相机先关机 → 右转盘转到 P 档 → 左转盘转到单拍
→ 同时按住「播放(PLAYBACK)」+「AF ON」→ 开机
→ USB 标识变为 04DA:2370
```

### 19 半字解锁档（`profiles_v29.json`，真机验证）
```
0x86F15E90/92/94/96   NTSC 白名单
0x87089614/1C/24/2C   Master ROM-in-RAM 模板（关机再开仍生效）
0x08A68C5C/64/6C/74   活动 MOV 源模板
0x08A6845C/5E/64/6C/6E/74  实时 UI 菜单表（含可见标志 0x0104）
0x868261B6            录制上限（0x4628 → 0x2000）
```

### 其它可选增强（来自 Lucas 的 Mode-A）
```
· 6K/5.9K 四档「置顶」而非替换末两档
· LUT 作用于全部照片格调（需修 0x866AE770 防回放双叠）
· 提示音替换：0x06E35100 声音表，A:\SOUNDS\00.wav..27.wav，
  格式严格 44100Hz / 单声道 / 16-bit PCM，总大小 ≤ 3 MiB
· ECDSA 验签绕过：0x068C704E 两字节补丁（刷未签名固件时用）
· 版本号校验：0x06867D12 保持原厂
```

### 地址表（节选，来自 ADDRESS_TABLE.md）
| 地址 | 用途 |
|---|---|
| `0x800003C4` | Reset 链主核心交接点（原厂首字节 `D8 F0 9F E5`） |
| `0x868F9A0C` | 主核入口分支（原厂 `82 00 00 EA`） |
| `0x87086300` | 曾用作 rodata 代码洞（复用前必须读回并恢复） |
| `0x8F000100` 起 | 探针/复制缓冲区候选（Service USB 读回确认） |
| `0x8DC00000` / `0x8DF00000` | OSD 双缓冲 |

## 四、我们要吸收的三件事（下一版动手）

| 顺序 | 改动 | 依据 |
|---|---|---|
| 1 | **控制命令前先做 `0x66` 设备复位 + clearHalt**，再发 0x9403 | velkilllmer 明确说"没有这两步命令全超时" |
| 2 | **ISO/快门/EV 改成写 `*_PARAM` 并用 PARAM 的 allowed 列表**（当前我们读的是值属性） | 同上项目的实现方式 |
| 3 | **取景分辨率上限提到 1024×576@30**，超出自动回落到该值 | 实测上限 |

## 五、备注

- 本次调研拉到的原文：`refs/gh/*.md`、`ADDRESS_TABLE.md`、`profiles_v29.json`、`yis_MainActivity.java`
- 之前对 Noir Lite 的 jadx 反编译**失败**（输出 0 个 java 文件，已确认是 jadx 1.5.0 对该混淆包的问题），
  不再以它为参考，改以上面这些**有真机验证记录**的项目为准。
