# 构建说明

> 目标：把一个**你自己设备上的官方 LUMIX Sync APK** 加上扩展层，产出可直接安装的 APK。
> 全程离线，不需要官方源码。

## 0. 环境

| 组件 | 版本 | 备注 |
|---|---|---|
| JDK | 21 | `JAVA_HOME` 指向它 |
| Android SDK build-tools | 34.0.0 | 需要 `aapt2`、`apksigner`、`zipalign` |
| apktool | 2.9.3 | `java -jar apktool.jar` |
| Gradle | 8.7 | 用于编译 injectapp |
| Python | 3.10+ | 跑注入脚本 |

## 1. 反编译官方 APK

```bash
java -jar apktool.jar d -f official-lumixsync.apk -o official-decoded
```

## 2. 打补丁（三处）

### 2.1 Manifest

- 删除 `android:sharedUserId`（否则签名不同装不上）
- 用 `apktool.yml` 把 `versionCode` 抬高（覆盖安装需要更大）
- 前提：官方 App 的 `enableOnBackInvokedCallback` 保持原样

### 2.2 首页磁贴

`res/layout/activity_guidance_menu_list.xml` 末尾追加两行四块磁贴，
`res/values/strings.xml` 加文案，`res/values/ext_ids.xml` 加 id，
`res/drawable/ext_icon_*.xml` 放矢量图标。

### 2.3 HomeActivity.smali

```smali
.method public onLumixExtendUsb(Landroid/view/View;)V
    invoke-static {p0}, Lcom/lumixmonitor/entry/UsbView;->show(Landroid/app/Activity;)V
    return-void
.end method
```
同理 `onLumixExtendUvc` / `onLumixExtendUnlock` / `onLumixExtendHelp`。

另外三处**必须注入**（否则返回键/文件选择器/覆盖层都不正常）：

```smali
# 返回键（Android 13+ 的 predictive back 不走 onBackPressed）
.method public dispatchKeyEvent(Landroid/view/KeyEvent;)Z
    # KEYCODE_BACK(4) → Overlays.closeTop(this) → 吞掉
.method protected onBackPressed()V
    # 同上（旧系统路径）

# 文件选择器回调（LUT 导入）
# 注入到 HomeActivity 现有的 f1(IILandroid/content/Intent;)V 开头
invoke-static/range {p0 .. p3}, Lcom/lumixmonitor/entry/UsbView;->onActivityResult(Landroid/app/Activity;IILandroid/content/Intent;)V
```

## 3. 编译注入模块

```bash
cd injectapp
GRADLE_USER_HOME=../gradle-home ../gradle-dist/gradle-8.7/bin/gradle.bat :app:assembleRelease
```

产物：`injectapp/app/build/outputs/apk/release/app-release-unsigned.apk`（含我们全部代码的 `classes.dex`）。

## 4. 打包：dex 注入 + 对齐 + 签名

```bash
# 4.1 先把 apktool 重打包（不含我们的 dex）
java -jar apktool.jar b official-decoded --use-aapt2 -o raw.apk

# 4.2 用 inject_dex3.py 把模块的 classes.dex 作为 classes3.dex 追加，
#     同时把 .so 与 resources.arsc 以 STORED + 4096 对齐 写入
python inject_dex3.py

# 4.3 签名
apksigner sign --ks lumix-release.jks --ks-key-alias lumix \
  --ks-pass pass:**** --key-pass pass:**** \
  --out lumix-monitor-<ver>-lumixsync-ext.apk final.apk

# 4.4 校验
zipalign -c -v 4 lumix-monitor-<ver>-lumixsync-ext.apk
apksigner verify lumix-monitor-<ver>-lumixsync-ext.apk
```

### 为什么必须 post-inject dex

apktool 在 `b` 阶段会用解码目录里的 `smali*` 重建 dex，**如果我们的 classes.dex 放进解码目录，
apktool 会用自己的缓存覆盖它**（本项目踩过：反复得到 3,764 字节的旧 dex）。
所以一律：apktool 只负责官方部分 → 生成 APK 后再用 Python 追加 `classes3.dex`。

### 为什么 .so 必须 STORED + 4096 对齐

官方 APK 是 `extractNativeLibs="false"`，系统直接 mmap 包内 .so。
若 .so 被压缩或未按 4096 对齐 → 安装时报「安装包异常」。
Python 侧通过在 local file header 的 extra field 写入 `0xD935` 字段补齐。

## 5. 常见错误对照

| 现象 | 原因 |
|---|---|
| 安装报「安装包异常」 | `sharedUserId` 未删 / `.so` 被压缩或未对齐 / versionCode 未抬高 |
| 点磁贴直接闪退 | 新增 Activity（本项目改用 DecorView 覆盖层）；或类名/签名写错 |
| `IllegalStateException: child already has a parent` | 覆盖层残留，需按 tag 先清理（`Overlays.purge`） |
| 返回键直接退出 App | 未注入 `dispatchKeyEvent` / `OnBackInvokedCallback` |
| 文件选择器无回调 | 未注入 `f1(...)` 转发 |
| `NoSuchFieldException: current` | Kotlin `val` 属性要用 `getCurrent()` 而不是字段 |

## 6. 版本号约定

```
<major>.<minor>.<patch>-lumixsync-ext
例：20.62.0-lumixsync-ext
```
