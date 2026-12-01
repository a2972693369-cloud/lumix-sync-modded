# 重要说明 / NOTICE

## 本项目是什么

本软件（`lumix-monitor-21.0.0-lumixsync-ext.apk`）**不是独立应用**，而是
**在 Panasonic 官方 Android 应用「LUMIX Sync」（`com.panasonic.jp.lumixsync`，v2.0.15）的基础上做的修改版**。

- 官方 App 的名称、图标、包名、版本号（`versionCode 20015999` / `versionName 2.0.15`）、
  官方全部界面与功能，**均保持原样未改动**。
- 我们在其中**注入**了自己的代码（`classes3.dex`，约 2.5 MB），并额外加了 4 个入口磁贴：
  `USB-C 直连相机` / `采集卡监看` / `S5 解锁` / `功能总览`。

## 版权与归属

- **LUMIX Sync 的版权归 Panasonic（松下）所有。**
  本修改版与 Panasonic 无任何关联，未获其授权、背书或赞助。
- 本项目仅包含**我们自己编写的代码**，**不包含**任何松下源码、固件或受版权保护的资源；
  官方 APK 需由使用者自备（见 `BUILD.md`）。
- 若权利人认为本修改版侵犯其权益，**请联系删除**，我们会在收到通知后立即下线相关内容。

## 仅供个人研究

- 本修改版仅供**在自己合法拥有的设备上**做个人研究与学习使用。
- 因使用本修改版导致的任何后果（设备异常、数据丢失、保修失效等）由使用者自行承担。
- 涉及相机服务模式（`04DA:2370`）的写入**只改 RAM，不写 flash**，拔电池即恢复原厂；
  但仍存在写错地址导致死机的可能（拔电池可恢复）。

## 给其他修改者的话（重要）

如果你想在这个包的基础上继续改，请注意：

```
1. 包名必须保持 com.panasonic.jp.lumixsync
2. versionCode 必须 ≥ 20015999（否则无法覆盖安装）
3. 签名必须与已安装版本一致；换签名 = 必须先卸载（会清掉官方 App 的登录状态）
4. 不要改 versionName（保持 2.0.15，避免与官方版本混淆）
5. android:sharedUserId 必须删除（否则签名不一致时安装报「安装包异常」）
6. .so 必须 STORED + 4096 对齐（官方是 extractNativeLibs=false，错位会安装失败）
7. 不要新增 Activity（实测一点就闪退），所有界面用 DecorView 覆盖层实现
```

## 组件许可

| 组件 | 许可 |
|---|---|
| 本项目代码 | MIT（见 `LICENSE`） |
| UVCAndroid（herohan） | Apache-2.0 |
| 服务模式地址表参考 | `rileydeacon/s5-unlocker`（MIT）、`yis2014/Lumix_S5`（MIT） |
