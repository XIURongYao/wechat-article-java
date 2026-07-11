@echo off
chcp 65001 >nul
cd /d "%~dp0"

set JAVA_EXE="C:\java\jdk\jdk8\bin\java.exe"

REM 探测 JVM 位数：32 位无法分配 2GB 堆，需使用更小上限
"%JAVA_EXE%" -version 2>&1 | findstr /I "64-Bit" >nul
if %ERRORLEVEL%==0 (
    set HEAP=1g
) else (
    set HEAP=512m
)
echo 检测到 JVM，使用堆内存上限: %HEAP%

echo Starting Wechat Article Tool (heap=%HEAP%)...
%JAVA_EXE% -Xmx%HEAP% -jar target\wechat-article-tool-1.0.0.jar
pause
