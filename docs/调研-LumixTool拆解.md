# LumixTool 0.4.3 拆解笔记（Electron + Python）

> 来源：`LumixTool-0.4.3-win-x64`（Electron 应用 + 内嵌 Python 3.13）
> 作用：把这份工具与我们的实现做交叉验证，并记录可借鉴的功能。

## 一、结构

```
LumixTool.exe                  Electron 主程序（238 MB）
resources/app.asar             JS 前端/主进程
resources/app.asar.unpacked/python/
    s5focus.py                 748 行：声音表 + 解锁补丁后端
    s5svc.py                   358 行：Windows WinUSB 传输层（服务模式）
    lut_payloads.json          内置 LUT 负载
resources/python/              内嵌 CPython 3.13（pywin32/winusb 依赖）
driver/                        WinUSB 驱动安装脚本（VID_04DA&PID_2370）
```

## 二、它做的功能

| 功能 | 实现要点 |
|---|---|
| **相机提示音替换** | 声音表 `0x86E35100`，28 个槽（`ID1 = TBL + 32`），每槽 32 字节头 |
| **提示音写入 RAM** | 暂存区 `0x8F000000–0x8F800000`，写入带 `LMXTSLOT` 魔数头（16 字节） |
| **解锁 6K/5.9K/无限录制** | `set-unlock 0/1`：19 个半字补丁 + 13 个指纹校验 |
| **RAM 诊断 / 扫描** | `scan [start] [length]`：只读扫描空闲区（0x55/0 填充） |
| **WinUSB 驱动安装** | PowerShell 脚本 + `.inf`，GUID `{CDE53111-…}` |
| **LUT 负载** | `lut_payloads.json`（内置几条曲线） |

## 三、与我们实现的交叉验证（重要）

### 1. 解锁补丁表 —— **完全一致**

他们的 `UNLOCK_PATCHES`（19 条）与我们 `S5ServiceMode.PATCHES` 逐条相同：

```
0x86F15E90 0x00F1 / 0x86F15E92 0x80F1 / 0x86F15E94 0x00ED / 0x86F15E96 0x80ED
0x87089614 0x00F1 / 0x8708961C 0x80F1 / 0x87089624 0x00ED / 0x8708962C 0x80ED
0x08A68C5C 0x00F1 / 0x08A68C64 0x80F1 / 0x08A68C6C 0x00ED / 0x08A68C74 0x80ED
0x08A6845C 0x00F1 / 0x08A6845E 0x0104 / 0x08A68464 0x80F1
0x08A6846C 0x00ED / 0x08A6846E 0x0104 / 0x08A68474 0x80ED
0x868261B6 0x2000（原厂 0x4628）
```

指纹表（13 条）也一致 —— 说明两边都源自 `rileydeacon/s5-unlocker`。

### 2. 声音表信息（我们尚未实现，可作为后续功能）

```
TBL           = 0x86E35100
ID1           = TBL + 32
槽数           = 28
单槽头         = 32 字节
暂存区         = 0x8F000000 – 0x8F800000
音频格式       = 44.1 kHz / 单声道 / 16-bit PCM
尾部静音       = 2048 字节（约 23 ms），用于避开 DMA 溢出窗口
最大采样       = 3 × 44100（3 秒）
```

**为什么要有 2048 字节尾部**：固件对 ID 1–3 用双环形缓冲，`soundplay_task` 在定时器 #3 触发后异步停 DMA；
不留静音尾，DMA 会读到 `0x55`/旧数据 → 出现爆音。这个细节我们之前不知道。

### 3. 服务模式传输层

他们的 `s5svc.py` 与我们 `S5ServiceMode` 同类：WinUSB bulk + 16 字节帧（`0x9B` 读 / `0x9C` 写）。
差别：Windows 端需要装 WinUSB 驱动并把接口绑定到 `{CDE53111-593A-43C9-AB10-EA9DACF2C573}`，
Android 端则由系统 USB Host + `claimInterface` 直接可用 —— **我们在移动端反而更省事**。

## 四、可以借鉴 / 值得做的

| 优先级 | 项 | 说明 |
|---|---|---|
| 中 | **提示音替换** | 已有完整的表结构、暂存区、尾部静音参数；实现需 WAV→PCM 校验（44.1k/单声道/16bit，≤3s） |
| 中 | **RAM 扫描器** | 只读扫描 0x8F000000–0x8F800000，显示 0x55/0 空闲区，便于未来功能定位暂存空间 |
| 低 | 内置 LUT 负载 | 他们只有几条；我们已有 6 个官方 .cube |
| 低 | WinUSB 驱动安装 | 仅 Windows 需要，Android 不需要 |

## 五、结论

```
· 解锁这条线：两边数据 100% 一致 → 我们的 19 半字 + 13 指纹是正确的
· 声音表这条线：他们有完整实现（含 DMA 尾部静音这个关键细节），我们还没有
· 传输层：我们（Android）比他们（Windows + WinUSB 驱动）更简单
```

如需继续，最有价值的下一步是**把提示音替换搬进 App**（纯 RAM 写入，拔电池即恢复）。
