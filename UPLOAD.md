# 如何把本项目传到 GitHub

## 方案 A：装 Git（推荐，能传大文件与 Releases）

### 1. 安装 Git
```powershell
winget install --id Git.Git -e --source winget
```
装完重开终端，验证：`git --version`

### 2. 配置身份
```powershell
git config --global user.name  "你的名字"
git config --global user.email "你的邮箱"
```

### 3. 在 GitHub 建空仓库
浏览器打开 https://github.com/new
- Repository name: `lumix-sync-modded`
- 不要勾 "Add a README"（本地已有）
- Create repository

### 4. 本地初始化并推送
```powershell
cd C:\Users\Qiran\Desktop\LUMIX-Sync-Modded-21.0.0
git init
git add .
git commit -m "LUMIX Sync 改版 21.0.0：USB-C 监看 / 采集卡 / S5 服务模式"
git branch -M main
git remote add origin https://github.com/<你的用户名>/lumix-sync-modded.git
git push -u origin main
```
第一次 push 会要求登录：用 **Personal Access Token** 当密码
（GitHub → Settings → Developer settings → Personal access tokens → Fine-grained tokens → 勾 `Contents: Read and write`）

### 5. 把 APK 发到 Releases（不要放进仓库）
- 仓库页 → Releases → Draft a new release
- Tag: `v21.0.0`，Title: `LUMIX Sync 改版 21.0.0`
- 附件拖入 `lumix-sync-modded-21.0.0.apk`
- Publish release

> `.gitignore` 已经排除了 `*.apk`、`*.jks`、`official-decoded/`、`refs/`，
> 所以仓库里只会有源码与文档，安装包走 Releases。

---

## 方案 B：不装 Git，全程网页（简单但有限制）

1. 浏览器打开 https://github.com/new → 建仓库 `lumix-sync-modded`（勾 Add a README）
2. 仓库页 → **Add file → Upload files**
3. 把桌面文件夹里的 `README.md`、`NOTICE.md`、`PROTOCOL.md`、`BUILD.md`、
   `LIMITATIONS.md`、`CHANGELOG.md`、`LICENSE`、`inject_dex3.py`、`inject_dex3_from.py`
   以及 `src`、`docs` 两个文件夹**一起拖进去** → Commit changes
4. **APK 不能走网页上传**（网页单文件上限 25 MB，我们的包 47 MB）
   → 用 Releases 页面上传（Releases 支持单文件 2 GB，不需要 Git）

---

## 上传前检查

```powershell
# 确认没有把密钥/官方包传上去
git status --porcelain | Select-String -Pattern "\.jks|\.keystore|official-decoded|refs/"
```
应无输出。

## 建议的仓库描述（About 栏）

```
基于 Panasonic LUMIX Sync 的改版：USB-C 直连监看 / 采集卡 / S5 服务模式解锁（6K Open Gate、提示音替换）
```
Topics: `lumix` `panasonic` `s5` `ptp` `uvc` `android` `camera-monitor`