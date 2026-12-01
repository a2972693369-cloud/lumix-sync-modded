# src 目录说明

## 当前生效的类（21.0.0）

| 类 | 作用 |
|---|---|
| `entry/UsbView.java` | USB-C 直连主界面（预览 + 全部控制/监看 + LUT + 日志） |
| `entry/UvcView.java` | 采集卡监看（CameraHelper / 直连引擎 / 取帧模式 / 工具） |
| `entry/S5ServiceMode.java` | 服务模式：13 指纹校验、19 半字解锁、提示音替换、暂存区扫描 |
| `entry/HelpView.java` | 「功能总览」页（与实现同步更新的说明） |
| `entry/Overlays.java` | 覆盖层挂载/清理/返回键工具 |
| `entry/FsrView.java` | GL 超分实验实现（当前 UI 未启用，改为 CPU 锐化） |
| `lumix/*` `ptp/*` `usb/*` `lut/*` | 协议栈（PTP 容器、传输层、相机会话、取景循环、LUT） |

## 历史遗留类（不再被 UI 调用，保留作参考）

| 类 | 说明 |
|---|---|
| `entry/UsbPageActivity.java` | 早期「新增 Activity」方案（会闪退，已废弃） |
| `entry/UsbSafeActivity.java` | 早期诊断入口（已被 Overlays + UsbView 覆盖层取代） |
| `entry/UvcExtActivity.java` | 早期采集卡 Activity（已由 UvcView 覆盖层取代） |
| `entry/UsbDialog.java` | 早期 Dialog 方案（已由 UsbView 取代） |
| `entry/OverlayUi.java` | 早期覆盖层实现（已由 UsbView 重写版取代） |
| `entry/Probe.java` | 早期「点一下弹 Toast」的二分探针 |

> 这些类仍在 APK 里（manifest 也仍有对应条目），但不会被执行。
> 若二次开发，建议先删掉它们以及 manifest 中对应的 `<activity>` 声明，再重新构建。