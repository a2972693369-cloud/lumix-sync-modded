@echo off
chcp 65001 >nul
title 一键发布 LUMIX Sync 改版 1.0.0
cd /d "%~dp0"

setlocal enabledelayedexpansion
set TAG=v1.0.0
set NAME=LUMIX Sync 改版 1.0.0
set APK=lumix-sync-modded-1.0.0.apk

echo ==========================================================
echo   LUMIX Sync 改版 1.0.0  -  一键推送 + 发布
echo ==========================================================
echo.

rem ---------- 1) 代理 ----------
git config --global http.proxy  "http://127.0.0.1:7890" >nul 2>&1
git config --global https.proxy "http://127.0.0.1:7890" >nul 2>&1
echo [1/5] 代理已设为 127.0.0.1:7890（Clash 默认端口）

rem ---------- 2) 连通性 ----------
echo [2/5] 测试 GitHub 连通性……
git ls-remote --heads https://github.com/git/git.git >nul 2>&1
if errorlevel 1 (
  echo.
  echo   连不上 GitHub。请确认：
  echo     - 代理软件（Clash / v2ray）已运行
  echo     - HTTP 端口是 7890；不是的话用记事本改本文件里的两行 127.0.0.1:7890
  echo.
  pause & exit /b 1
)
echo       连通 OK

rem ---------- 3) 远端 ----------
echo.
set /p URL=粘贴仓库地址（https://github.com/用户名/lumix-sync-modded.git）:
if "%URL%"=="" goto :cancel
git remote remove origin >nul 2>&1
git remote add origin "%URL%"
echo [3/5] 远端：%URL%
set REPOURL=%URL%
set REPOURL=%REPOURL:.git=%
for %%A in ("%REPOURL%") do set SLUG=%%~nxA
set TEMPURL=%REPOURL%
:strip
for /f "tokens=1,* delims=/" %%a in ("%TEMPURL%") do (
  if not "%%b"=="" ( set TEMPURL=%%b & goto strip )
)
set OWNER=%TEMPURL%
echo       识别为：%OWNER%/%SLUG%

rem ---------- 4) 推送 ----------
echo.
echo [4/5] 推送代码……（登录：用户名=GitHub 用户名，密码=Personal Access Token）
git push -u origin main
if errorlevel 1 goto :fail

rem ---------- 5) 发布 Release ----------
echo.
echo [5/5] 是否现在创建 Release 并上传 APK？
echo        需要 Token（权限：Contents = Read and write）
set /p GO=现在发布？输入 y 继续，其它键跳过:
if /i not "%GO%"=="y" goto :done
set /p TOKEN=粘贴 Token（github_pat_ 开头）:

echo.
echo   创建 Release %TAG% ……
curl -s -X POST ^
  -H "Authorization: Bearer %TOKEN%" ^
  -H "Accept: application/vnd.github+json" ^
  https://api.github.com/repos/%OWNER%/%SLUG%/releases ^
  -d "{\"tag_name\":\"%TAG%\",\"name\":\"%NAME%\",\"draft\":false,\"prerelease\":false,\"body\":\"见仓库 RELEASE_NOTES.md。\\n\\n基于官方 LUMIX Sync v2.0.15 的修改版（扩展层代码使用 AI 辅助完成）。\\n版权归 Panasonic 所有，侵权请联系删除；仅供个人学习研究。\"}" ^
  -o release.json
findstr /i "message" release.json >nul && (
  echo   Release 创建失败：
  type release.json
  echo.
  echo   若提示 already_exists，说明 v1.0.0 已存在，下面会直接尝试上传附件。
)

powershell -NoProfile -Command "try{(Get-Content release.json -Raw ^| ConvertFrom-Json).upload_url -replace '\{.*\}','' ^| Set-Content upload.txt}catch{'' ^| Set-Content upload.txt}" >nul 2>&1
set /p UPLOAD=<upload.txt
if "%UPLOAD%"=="" (
  rem Release 已存在时，查一次它的 upload_url
  curl -s -H "Authorization: Bearer %TOKEN%" ^
    https://api.github.com/repos/%OWNER%/%SLUG%/releases/tags/%TAG% -o release2.json
  powershell -NoProfile -Command "try{(Get-Content release2.json -Raw ^| ConvertFrom-Json).upload_url -replace '\{.*\}','' ^| Set-Content upload.txt}catch{'' ^| Set-Content upload.txt}" >nul 2>&1
  set /p UPLOAD=<upload.txt
)

if "%UPLOAD%"=="" (
  echo   拿不到 upload_url，请手动在网页上传 APK。
  goto :done
)

echo   上传 %APK%（46.9 MB，需要几十秒）……
curl -s -X POST ^
  -H "Authorization: Bearer %TOKEN%" ^
  -H "Content-Type: application/vnd.android.package-archive" ^
  --data-binary "@%APK%" ^
  "%UPLOAD%?name=%APK%" ^
  -o upload.json
findstr /i "browser_download_url" upload.json && (
  echo   上传成功 ✔
) || (
  echo   上传可能失败，返回：
  type upload.json
)

:done
echo.
echo ==========================================================
echo   完成
echo   仓库：https://github.com/%OWNER%/%SLUG%
echo   发布：https://github.com/%OWNER%/%SLUG%/releases/tag/%TAG%
echo ==========================================================
del release.json release2.json upload.txt upload.json >nul 2>&1
pause
exit /b 0

:fail
echo.
echo 推送失败。常见原因：
echo   1) 仓库地址写错
echo   2) 密码栏不是 Personal Access Token
echo   3) 远端仓库不是空的（建库时勾了 README）
echo.
pause
exit /b 1

:cancel
echo 已取消。
pause