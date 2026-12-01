@echo off
chcp 65001 >nul
title 发布 Release 并上传 APK
cd /d "%~dp0"

echo ==================================================
echo   创建 GitHub Release 并上传 APK
echo ==================================================
echo.
echo 需要：仓库已推送成功，且准备一个 Personal Access Token
echo  token 权限：Contents = Read and write
echo.

set /p OWNER=GitHub 用户名:
set /p REPO=仓库名（默认 lumix-sync-modded）:
if "%REPO%"=="" set REPO=lumix-sync-modded
set /p TOKEN=粘贴 Token（github_pat_ 开头，输入时不回显）:

set TAG=v21.0.0
set NAME=LUMIX Sync 改版 21.0.0
set APK=lumix-sync-modded-21.0.0.apk

echo.
echo [1/2] 创建 Release %TAG% ……
curl -s -X POST ^
  -H "Authorization: Bearer %TOKEN%" ^
  -H "Accept: application/vnd.github+json" ^
  https://api.github.com/repos/%OWNER%/%REPO%/releases ^
  -d "{\"tag_name\":\"%TAG%\",\"name\":\"%NAME%\",\"body\":\"见仓库 RELEASE_NOTES.md：USB-C 直连监看 / 采集卡 / S5 服务模式（6K、提示音）。使用 AI 辅助完成；版权归 Panasonic，侵权请联系删除。\",\"draft\":false,\"prerelease\":false}" ^
  -o release.json
type release.json | findstr /i "upload_url html_url message" 

echo.
echo [2/2] 上传 %APK% ……
powershell -NoProfile -Command "(Get-Content release.json -Raw | ConvertFrom-Json).upload_url -replace '\{.*\}','' | Set-Content upload.txt"
set /p UPLOAD=<upload.txt
if "%UPLOAD%"=="" goto :fail

curl -s -X POST ^
  -H "Authorization: Bearer %TOKEN%" ^
  -H "Content-Type: application/vnd.android.package-archive" ^
  --data-binary "@%APK%" ^
  "%UPLOAD%?name=%APK%" ^
  -o upload.json
type upload.json | findstr /i "browser_download_url message"

echo.
echo 完成。若上面出现 browser_download_url，说明 APK 已挂到 Release。
echo 打开 https://github.com/%OWNER%/%REPO%/releases 查看。
del release.json upload.txt upload.json >nul 2>&1
pause
exit /b 0

:fail
echo 创建 Release 失败，请检查 Token 权限或仓库名。
pause