# LUMIX Sync 改版（LUMIX Sync Modded）

> **为什么叫这个名字**：GitHub 上已经有名为 `lumix-monitor` 的项目，为避免重名，
> 本项目取名为 **LUMIX Sync 改版（lumix-sync-modded）**：
> 名字直说它是「在 LUMIX Sync 上做的改版」，也不与既有项目混淆。

在**松下官方 LUMIX Sync（Android）基础上**注入的一个扩展层：保留官方全部功能，另加三块官方没有的能力。

| 能力 | 说明 |
|---|---|
| **USB-C 直连监看** | 不用采集卡，USB 线直连 S5，PTP 取景 + 相机控制 + 监看工具 |
| **采集卡监看** | UVC 采集卡取景（UVCAndroid），支持分辨率切换与监看工具 |
| **S5 服务模式解锁** | 读写相机 RAM：6K Open Gate / 5.9K / 解除录制限时（只走 RAM，拔电池即恢复） |

> 本项目是**独立开发**，与 Panasonic 无关，不使用其源码或资源；
> 注入对象是**你自己设备上合法购买的官方 APK**。风险自负。

---

## 功能清单

### USB-C 直连（PTP over USB）

- 取景：`PtpUsbTransport → LumixCamera → LiveviewLoop`（JPEG 帧）
- 控制：AF / 拍照 / 录像 / ISO± / ISO 自动 / 快门± / EV± / 白平衡
- 监看：峰值 / 斑马 / 伪色 / 网格 / 安全框 / 波形 / 矢量 / 3D LUT（.cube 可导入）
- 工具：全屏（隐藏控件）、截图、日志导出
- 常驻参数条：`ISO 800  快门 1/60  EV +0.0  档位 M  帧 128`

### 采集卡监看（UVC）

- 直连引擎（USBMonitor + UVCCamera）/ CameraHelper 两条路
- 分辨率列表切换（失败自动回退）
- 帧回调模式（RGB → Bitmap），可叠加监看工具

### S5 服务模式（只读 + 可写）

- 13 个固件指纹校验（MC801 FW 2.9）
- 19 半字 RAM 补丁：6K 3:2 Open Gate（`0x00ED`）/ 5.9K 16:9（`0x00F1`）/ 解除 30-15 分钟限时（`0x868261B6`）
- 「执行解锁 / 恢复原值」均需二次确认，写完自动回读校验
- **提示音替换**：选 44.1kHz/单声道/16-bit WAV（≤3 秒）→ 写暂存区 + 改声音表 ID1 → 可一键恢复原厂
- **暂存区扫描**：只读检查 0x8F000000 起是否有占位头

---

## 安装

1. 从 Releases 下载 `lumix-sync-modded-<version>.apk`
2. 覆盖安装（与官方签名不同，需先卸载官方版；**这会清掉官方 App 的登录状态**）
3. 打开后底部会出现 4 个磁贴：`USB-C 直连相机`、`采集卡监看`、`S5 解锁`、`功能总览`

> 安装包体积约 47 MB（官方 base 43 MB + 我们的 dex ≈ 2.5 MB + 库）

---

## 使用前提

| 功能 | 前提 |
|---|---|
| USB-C 取景 | 相机 USB 模式 = **PC(Tether)**，设备应为 `04DA:2382` |
| S5 解锁 | 相机进**服务模式**：关机 → 右转盘 P → 左转盘单拍 → 按住 **PLAYBACK + AF ON** 开机 → 出现 `04DA:2370` |
| 采集卡 | UVC 免驱采集卡，插上授权 USB 权限 |

---

## 已知限制（诚实清单）

见 [LIMITATIONS.md](LIMITATIONS.md)，要点：

- **USB 取景上限 1024×576@30**（相机固件限制，非本项目限制）
- **快门只能在 M / S 档手动设置**；P / A 档相机拒绝写入（会提示当前档位）
- **触摸对焦 USB 不可用**：`AF_AREA(0x02000070)` 在 USB 下只返回模式枚举，无坐标；仅 Wi-Fi `cam.cgi` 支持
- 监看工具是 **CPU 逐像素计算**，1024×576 下会掉帧（可开「锐化」以外的少叠加）
- LUT 走 CPU 三线性插值，33³ 表在 640×432 下约 +15 ms/帧
- 注入层无法新增 Activity（会闪退），所有界面以「DecorView 覆盖层」实现

---

## 目录结构（开发）

```
injectapp/                 # 注入模块（Android library/application，Kotlin+Java）
  app/src/main/java/com/lumixmonitor/
    entry/                 # UsbView / UvcView / S5ServiceMode / HelpView / Overlays
    ptp/                   # PtpUsbTransport / Ptp 容器 / PtpLog
    lumix/                 # LumixCamera / LiveviewLoop / LumixProps / LumixCodec
    usb/                   # LumixUsbConnector
    lut/                   # CubeLut（旧实现，现由 UsbView 内自研解析替代）
official-decoded/          # 官方 APK 的 apktool 解码目录（需自行准备）
inject_dex3.py             # 把 injectapp 的 classes.dex 作为 classes3.dex 注入
```

构建与打包见 [BUILD.md](BUILD.md)，协议细节见 [PROTOCOL.md](PROTOCOL.md)。

---

## 协议速查（详见 PROTOCOL.md）

```
0x1002  OpenSession（标准会话，必须先发）
0x9102  OpenSession（Panasonic 厂商会话）
0x9412  开启 liveview
0x9706  取一帧 JPEG
0x9108  读设备属性
0x9403  写设备属性（ISO / 快门 / EV / 白平衡）
0x9404  快门
0x9405  自动对焦
0x9416  手动对焦
```

服务模式（04DA:2370）RAM 读写：`0x9B` 读半字 / `0x9C` 写半字（16 字节帧，校验和 = sum[1..13]）。

---

## 许可

MIT。第三方组件：
- UVCAndroid（herohan）— Apache-2.0
- 解锁地址表参考：`rileydeacon/s5-unlocker`、`yis2014/Lumix_S5`（MIT）
- NDI / FSR 相关仅作研究参考，未包含其二进制
