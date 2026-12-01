@echo off
chcp 65001 >nul
title 推送 LUMIX Sync 改版 到 GitHub
cd /d "%~dp0"

echo ==================================================
echo   推送 LUMIX Sync 改版 到 GitHub
echo ==================================================
echo.

rem ---- 1) 走本地代理（Clash / v2ray 常见端口 7890）----
git config --global http.proxy  "http://127.0.0.1:7890" >nul 2>&1
git config --global https.proxy "http://127.0.0.1:7890" >nul 2>&1
echo [1/4] 已设置代理 127.0.0.1:7890

rem ---- 2) 连通性自检 ----
echo [2/4] 测试 GitHub 连通性……
git ls-remote --heads https://github.com/git/git.git >nul 2>&1
if errorlevel 1 (
  echo.
  echo 连不上 GitHub。请确认：
  echo   · 代理软件（Clash / v2ray 等）正在运行
  echo   · 它的 HTTP 端口是 7890（不是就在本文件里改这两行）
  echo.
  pause
  exit /b 1
)
echo       连通 OK

rem ---- 3) 设置远端 ----
set /p URL=请粘贴仓库地址（形如 https://github.com/你的名字/lumix-sync-modded.git）:
if "%URL%"=="" goto :cancel
git remote remove origin >nul 2>&1
git remote add origin "%URL%"
echo [3/4] 远端已设置：%URL%

rem ---- 4) 推送 ----
echo [4/4] 正在推送……登录时用户名填 GitHub 用户名，密码填 Personal Access Token
echo.
git push -u origin main
if errorlevel 1 goto :fail

echo.
echo 推送完成！
echo 下一步：仓库页 -^> Releases -^> Draft a new release
echo   Tag: v21.0.0    附件: lumix-sync-modded-21.0.0.apk
echo.
pause
exit /b 0

:fail
echo.
echo 推送失败。若提示 403 / authentication failed：
echo   说明密码栏填的不是 Personal Access Token。
echo   GitHub -^> Settings -^> Developer settings -^> Personal access tokens
echo   -^> Fine-grained tokens -^> Generate new token -^> 权限勾 Contents: Read and write
echo.
pause
exit /b 1

:cancel
echo 已取消。
pause