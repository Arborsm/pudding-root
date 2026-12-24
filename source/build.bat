@echo off
rem Build timer-bin for pudding (aarch64 static) using the NDK toolchain.
setlocal
set "NDK_ROOT=%~dp0..\..\ndk\android-ndk-r26d"
set "BIN=%NDK_ROOT%\toolchains\llvm\prebuilt\windows-x86_64\bin"
set "CC=%BIN%\aarch64-linux-android34-clang.cmd"
if not exist "%CC%" (
    echo NDK clang not found: %CC%
    exit /b 1
)
cd /d "%~dp0"
set F=-O2 -std=gnu11 -ffunction-sections -fdata-sections
echo [1/3] timer_pudding.c
call "%CC%" %F% -static -fno-stack-protector -fno-pic -I. -c timer_pudding.c -o timer.o
if errorlevel 1 exit /b 1
echo [2/3] ko_patch.c
call "%CC%" %F% -fno-pic -Dmain=ko_patch_cli -c ko_patch.c -o ko_patch.o
if errorlevel 1 exit /b 1
echo [3/3] link
call "%CC%" -static -o timer-bin-pudding timer.o ko_patch.o -Wl,--gc-sections -Wl,-s -Wl,--build-id=none -Wl,-z,norelro -pthread
if errorlevel 1 exit /b 1
dir timer-bin-pudding
