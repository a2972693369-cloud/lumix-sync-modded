# LUMIX Sync 改版 21.0.0

基于官方 **Panasonic LUMIX Sync v2.0.15**（`com.panasonic.jp.lumixsync`）的修改版。
官方包名、名称、版本号全部保持不变，仅注入扩展层代码（使用 AI 辅助完成）。

## 功能

### USB-C 直连监看（PTP over USB）
- 取景：`PtpUsbTransport → LumixCamera → LiveviewLoop`
- 控制：AF / 拍照 / 录像 / ISO± / ISO 自动 / 快门± / EV± / 白平衡
- 监看：峰值 / 斑马 / 伪色 / 网格 / 安全框 / 波形 / 矢量 / 3D LUT（内置 + 自行导入 .cube）
- 工具：全屏、截图（Pictures/LumixExt）、日志导出
- 左上常驻参数条：`ISO 800  快门 1/60  EV +0.0  档位 M  帧 128`
- 看门狗：10 秒无画面自动重启取景（最多 3 次）

### 采集卡监看（UVC）
- 一键全自动 / 直连引擎（USBMonitor + UVCCamera）/ 直接开流 / 取帧模式
- 分辨率切换（失败自动回退）、自检、隐藏UI、旋转、监看工具

### S5 服务模式（04DA:2370）
- 13 个固件指纹校验（MC801 FW 2.9）
- 19 半字 RAM 补丁：6K Open Gate（`0x00ED`）/ 5.9K（`0x00F1`）/ 解除录制限时
- 提示音替换：44.1kHz 单声道 16-bit WAV（≤3 秒）→ 写暂存区 + 改声音表，可一键还原
- 暂存区扫描（只读）
- **全部只改 RAM，拔电池即恢复原厂**

## 安装

1. 下载 `lumix-sync-modded-21.0.0.apk`
2. 与官方签名不同，需先卸载官方 LUMIX Sync（会清掉登录状态）
3. 安装后，首页底部出现 4 个磁贴：USB-C 直连相机 / 采集卡监看 / S5 解锁 / 功能总览

## 已知限制

- USB 取景上限 **1024×576@30**（相机固件限制）
- **快门只能在 M / S 档调整**（视频档与 P/A 档由相机接管），UI 会显示当前档位
- USB 下无法触摸对焦（`AF_AREA` 只返回模式枚举）
- 监看工具为 CPU 逐像素计算，高分辨率会掉帧（叠加 ≥3 个时自动隔行采样）

## 校验

```
文件   lumix-sync-modded-21.0.0.apk
大小   46.9 MB
SHA-256 见仓库 0-校验清单.txt
签名   自签名（CN=Lumix Monitor, O=Qiran, C=CN）
```

## 致谢

服务模式协议与解锁表来自 [s5-unlocker](https://github.com/rileydeacon/s5-unlocker)、
[yis2014/Lumix_S5](https://github.com/yis2014/Lumix_S5)；
USB-PTP 经验来自 [lumix-USB-tether-monitor-android](https://github.com/velkilllmer/lumix-USB-tether-monitor-android)；
声音表结构来自 LumixTool；UVC 库为 [UVCAndroid](https://github.com/shiyinghan/UVCAndroid)。
本项目的代码整合、注入方案与界面实现，**使用 AI 辅助完成**。

## 免责声明

> 本项目与 **Panasonic（松下）无任何关联**，未获授权、认可或赞助。
> 官方 LUMIX Sync 的版权、商标与全部资源**归 Panasonic 所有**。
> 若权利人认为本项目侵犯其权益，**请联系删除**，收到通知后立即下线。
> 仅供个人学习研究，**禁止商业用途**；使用后果由使用者自行承担，**与项目作者无关**。

---

## ⚠️ 可能有错误，欢迎反馈

这是一个边试边改的个人项目，**一定有 bug，也有没做完的地方**：
USB 取景偶发断流、部分采集卡尺寸列表为空、监看工具在高分辨率下掉帧、
提示音只做了 1 个槽位、锐化是近似算法而非真正 FSR。

遇到问题时请开 Issue，并附上：相机型号/固件、手机型号/Android 版本、复现步骤、
状态行截图，以及「日志 → 导出」得到的 `lumix-usb-*.txt` / `lumix-uvc-*.txt`。
日志里的 `结果=`、`现值=`、异常类名这三样，基本能直接定位问题。

不承诺响应时间，也不保证全部修复，但可复现且带日志的问题通常会给出原因与绕法。
