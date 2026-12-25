# 命令行路线、底层原理与维护文档

本文档涵盖本仓库中 **Android App（`app/`）以外** 的全部内容：Termux / Shizuku 命令行入口、设备端主流程脚本与 exploit 资产说明、安全边界、源码重编译，以及 KernelSU LKM 升级方法。

> 如果只使用手机端 **布丁 Root App**，直接阅读根目录 [README.md](../README.md) 即可。

---

## 1. 非 App 文件清单与部署位置

| 仓库路径 | 部署到手机 | 权限 | 说明 |
|---|---|---|---|
| `termux/.shortcuts/root.sh` | `~/.shortcuts/root.sh` | `700` | Termux 入口 `termux-root-dispatch.sh`（adb 优先，Shizuku `rish` 兜底） |
| `termux/bashrc.block` | `~/.bashrc`（追加或整文件替换） | `644` | 打开 Termux 自动执行的块 `termux-autoroot-block.sh` |
| `termux/scan_ports.py` | `~/scan_ports.py` | `755` | 单进程非阻塞端口扫描（仅标准库） |
| `device/pudding-root.sh` | `/data/local/tmp/pudding-root.sh` | `755` | 设备端主流程（以 uid 2000 shell 运行） |
| `device/timer-pudding` | `/data/local/tmp/timer-pudding` | `755` | aarch64 静态 exploit 二进制，已内置 `ko_patch` |
| `device/cve98260-app/kernelsu-<ver>.ko` | `/data/local/tmp/cve98260-app/` | `644` | KernelSU 官方 LKM（`lkm-aarch64-android16-6.12`），可同时放多个版本，脚本自动选用版本最高的一个（当前带 `v3.3.2`） |
| `device/cve98260-app/kernelsu-<ver>.ko.und` | 同上 | `644` | 该 LKM 的未定义符号清单（缓存；缺失时脚本会现场解析 LKM） |
| `device/cve98260-app/ksud-<ver>` | 同上 | `755` | 与该 LKM 同版本的 `ksud`（APK 内 `lib/arm64-v8a/libksud.so`）。内核模块与 `ksud` 的 UAPI 版本必须一致 |
| `device/cve98260-app/syms.txt` | `/data/local/tmp/cve98260-app/syms.txt` | `644` | 本机内核**完整** kallsyms（126,592 个符号，5.9 MB），从 `boot.img` 提取；与 KernelSU 版本无关 |
| `tools/update-kernelsu.py` | 不需要部署 | — | PC 端：拉取最新 KernelSU 发行版并适配进仓库（见 §7） |
| `source/*` | 不需要部署 | — | `timer_pudding.c`、`ko_patch.c`、`build.bat`、`profile.conf`、`pudding_profile.h` |
| `SHA256SUMS.txt` | — | — | 本仓库跟踪文件的 SHA-256（构建产物、本机配置和按需下载的管理器 APK 除外） |

`~/` 指 `/data/data/com.termux/files/home`。

运行时自动生成的文件（不要手动创建）：

- `/data/local/tmp/.pudding_planted`：每 boot 一次的 plant 标记（写入当前 `boot_id`）
- `/data/local/tmp/cve98260-app/ksu.ko`、`syms_min.txt`：脚本从选中的 LKM 与 `syms.txt` 就位的副本（exploit 二进制写死读这两个文件名）
- `/data/local/tmp/cve98260-app/ksu_patched.ko`：按本次开机 KASLR slide 修补后的 ko
- `/data/local/tmp/ksu_stage.sh`、`/data/local/tmp/ksu_result`
- `~/.pudding_adb_port`：上次成功的无线调试端口缓存
- `~/.pudding_auto_<boot_id>`：本 boot 是否已自动执行过
- `~/pudding.log`：唯一日志，每次运行**覆盖**，只保留最新一次
- `manager/KernelSU.apk`：在 PC 上运行 `tools/update-kernelsu.py` 时下载的本地副本，供 `adb install` 用；不入库

---

## 2. 兼容性与依赖清单

### 2.1 硬性前提：设备 / 内核必须完全匹配

| 项 | 要求 |
|---|---|
| 机型 | Xiaomi 17，代号 `pudding`，型号 `25113PN0EC` |
| 系统 | HyperOS `OS4.0.6.0.XPCCNXM`，Android 17（SDK 37） |
| 内核 | `6.12.69-android16-6-g43b5ab7e247d-abogki561813157-4k` |
| 架构 | aarch64，4 KB 页，8 核 |
| Bootloader | 全程不写分区、不改锁状态 |

`timer-pudding` 里的符号地址、结构体偏移、slab 尺寸都是**针对这套内核**从 boot 镜像反推的。其他机型或不同系统/内核版本**不要运行**（会写坏内存）；重新移植需要按目标设备内核重新推导 profile 并重编译。

### 2.2 Termux 路线所需应用

| 应用 | 是否必需 | 说明 |
|---|---|---|
| Termux | 必需（Termux 路线） | 已验证版本：GitHub 签名 `v0.118.3` arm64-v8a；`~/.shortcuts/root.sh` 的 shebang 指向 `/data/data/com.termux/files/usr/bin/bash` |
| KernelSU 管理器 | 必需 | 包名 `me.weishu.kernelsu`。PC 上运行 `tools/update-kernelsu.py` 后 `adb install manager/KernelSU.apk`。加载模块后脚本会强制重启它以拿到 `ksu_driver` fd（`CROWNED`） |
| Shizuku | 可选 | 仅在 adb 通道不可用时兜底。需要 `~/{rish,rish_shizuku.dex}`，运行时 `RISH_APPLICATION_ID=com.termux` |
| Termux:Widget | 可选 | 用于把 `~/.shortcuts/root.sh` 放到桌面 |

### 2.3 Termux 内需安装的包

| 包 / 命令 | 是否必需 | 用途 |
|---|---|---|
| `bash` | 必需 | 入口脚本使用 `/dev/tcp`，Termux 默认 `sh`（dash）不支持 |
| `android-tools`（`adb`） | 必需* | 首选通道：连本机无线调试；该版 adb 不带 mDNS，由脚本自己扫端口 |
| `python`（`python3`） | 强烈建议 | `scan_ports.py` 仅用标准库，全端口扫描约 10–18 秒；缺省退回纯 bash 扫描会慢很多 |
| `coreutils` | 默认已装 | 提供 `tee`、`stdbuf`、`date`、`seq`、`mktemp`、`tr`、`sort` 等 |
| `awk`（`gawk`） | 需要 | `adb devices` 输出过滤 |

```sh
pkg update
pkg install bash android-tools python coreutils gawk
```

\* 如果不用 adb、只走 Shizuku，`android-tools` 可以不装，但 Shizuku 必须已启动且 `rish` 已就位。

### 2.4 无线调试与 Shizuku 通道

- **adb 通道**：打开开发者选项 → 无线调试，首次执行 `adb pair localhost:<配对端口>` 输入 6 位配对码即可长期信任。Android 17 需确保 Termux 被允许访问本地网络（附近设备/本地网络权限组）。端口发现顺序：已连接 → `~/.pudding_adb_port` 缓存 → `python3 scan_ports.py`（先 `32768–60999`，无结果再 `1024–65535`）→ 逐个 `adb connect`。
- **Shizuku 通道（可选）**：放置 `~/rish` 与 `~/rish_shizuku.dex`，设置 `export RISH_APPLICATION_ID=com.termux`。仅在 adb 通道完全不可用时触发；若 adb 通道已执行设备端脚本但失败，直接返回 `rc=2`，不会重复运行。

### 2.5 设备端运行时依赖

`pudding-root.sh` 由系统 `/system/bin/sh`（mksh）运行，只需系统自带命令：`id`、`cat`、`grep`、`sleep`、`am`、`pidof`、`ls`、`getenforce`。`timer-pudding` 为静态链接 aarch64 二进制，不依赖 Termux 库。需要 `/proc` 与 `/proc/slabinfo` 可读，uid 2000 shell 可写 `/data/local/tmp`。

---

## 3. 手动部署步骤（Termux / PC ADB）

### 3.1 推送设备端资产

```sh
adb push device/pudding-root.sh /data/local/tmp/pudding-root.sh
adb push device/timer-pudding /data/local/tmp/timer-pudding
adb push device/cve98260-app /data/local/tmp/
adb shell chmod 755 /data/local/tmp/pudding-root.sh /data/local/tmp/timer-pudding
adb shell chmod 644 /data/local/tmp/cve98260-app/*.ko /data/local/tmp/cve98260-app/*.und /data/local/tmp/cve98260-app/syms.txt
adb shell chmod 755 /data/local/tmp/cve98260-app/ksud-*
```

`/data/local/tmp/cve98260-app` 必须让 uid 2000（shell）可写，以便运行时生成 `ksu_patched.ko`。

### 3.2 安装管理器与初始化 `/data/adb/ksud`

```sh
python3 tools/update-kernelsu.py
adb install -r manager/KernelSU.apk
```

首次部署 `/data/adb/ksud`（已有则重启后仍保留，LKM 升级后 `pudding-root.sh` 会自动替换同版本并重跑 `install`）：

```sh
su -c 'cp /data/local/tmp/cve98260-app/ksud-3.3.2 /data/adb/ksud && chmod 755 /data/adb/ksud'
```

### 3.3 配置 Termux 侧脚本

```sh
cd ~/pudding-pkg

mkdir -p ~/.shortcuts
cp termux/.shortcuts/root.sh ~/.shortcuts/root.sh
chmod 700 ~/.shortcuts/root.sh

cp termux/scan_ports.py ~/scan_ports.py
chmod 755 ~/scan_ports.py

cat termux/bashrc.block >> ~/.bashrc
```

不要同时追加到 `~/.profile`。若使用 Shizuku 兜底，额外放置 `~/rish`（`chmod 700`）与 `~/rish_shizuku.dex`（`chmod 400`）。

---

## 4. Termux 使用方式、日志与退出码

### 自动与手动执行

- **自动模式**：满足交互式 shell（存在 `PS1`）、`~/.shortcuts/root.sh` 可执行、未设置 `PUDDING_SKIP`、且当前 `boot_id` 对应的 `~/.pudding_auto_<boot_id>` 不存在时，打开 Termux 即自动执行。临时跳过：`PUDDING_SKIP=1 bash`。
- **手动执行**：`bash ~/.shortcuts/root.sh`。
- **实时日志**：唯一日志文件为 `~/pudding.log`（每次覆盖）。可用 `tail -f ~/pudding.log` 实时查看。

成功时日志末尾应包含：

```
[+] 管理器已加冕 (ksu_driver fd)
================= 验收 =================
getenforce : Enforcing
su -c id   : uid=0(root) gid=0(root) groups=0(root) context=u:r:ksu:s0
manager    : CROWNED
module     : kernelsu ... Live ... (O)
========================================
[+] 完成。root 与 KernelSU 均可用，重启后失效。
```

### 退出码

- **入口脚本 `root.sh`**：`0` 成功；`1` 两条通道都不可用；`2` 已执行但未达成 root。
- **设备端 `pudding-root.sh`**：
  - `0`：成功
  - `1`：资产缺失
  - `2`：本 boot 已 plant 过且仍无 root（拒绝重复 plant，需重启）
  - `3`：plant 结束但 root 不可用
  - `4`：超过 600 秒 / 管理器未加冕
  - `5`：符号表不覆盖所选 LKM 的未定义符号（未 plant，补齐后可直接重跑）

---

## 5. 执行流程、安全限制与已知边界

```
入口（App / Termux root.sh）
  → /data/local/tmp/pudding-root.sh（uid 2000 shell）
      → 1. 检查资产；选用版本号最高的 kernelsu-<ver>.ko，
           校验其未定义符号全部覆盖于 syms.txt（缺则以 rc=5 中止，不写 plant 标记），
           就位 ksu.ko / syms_min.txt
      → 2. 已有 root 则跳过 plant
      → 3. 检查每 boot 标记 /data/local/tmp/.pudding_planted
      → 4. plant（后台运行 + 600 秒看门狗 + 30 秒心跳）
           selinux → CapEff → uid（每步从 /proc 回读验证）
           按本次开机 KASLR slide 修补 ksu.ko → finit_module
           → /data/adb/ksud install → KSU_LOADED
      → 4b. 若本次 plant 新加载模块，确保 /data/adb/ksud 与所选 LKM 同版本并重跑 install
      → 5. am force-stop / am start 重启 KernelSU 管理器（获取 ksu_driver fd）
      → 6. su -c setenforce 1
      → 7. 验收并退出
```

- **一次开机只能 plant 一次**：plant 前写入当前 `boot_id` 标记，失败后再次运行会以退出码 `2` 拒绝，必须重启手机。
- **遇到 `PARKED` 或超时绝对不要 kill `timer-pudding`**：其持有僵尸进程，被强杀后 init 回收会走进已释放的红黑树节点导致内核 panic，只能直接重启手机。
- `stdbuf` 在 adb shell 默认 `PATH` 中通常不存在，脚本会自动跳过；exploit 输出可能按 stdio 缓冲成块出现，但阶段行与 30 秒心跳均为实时输出。

---

## 6. 重新编译 `timer-pudding`（仅开发 / 移植需要）

源码位于 `source/`（`timer_pudding.c`、`ko_patch.c`、`build.bat`、`profile.conf`、`pudding_profile.h`）：

- 工具链：Android NDK **r26d**，`aarch64-linux-android34-clang`（`source/build.bat` 默认查找 `..\..\ndk\android-ndk-r26d`，可调整 `NDK_ROOT`）。
- 编译参数：`-O2 -std=gnu11 -static -fno-stack-protector -fno-pic -pthread -Wl,--gc-sections -Wl,-s`。
- `ko_patch.c` 以 `-Dmain=ko_patch_cli` 编译后与 `timer_pudding.c` 链接进同一个静态二进制。
- 若换机型或内核版本，需先从目标机 `boot.img` 重新推导 `profile.conf`（仓库仅保留推导结果，不含推导脚本）。

---

## 7. 升级 KernelSU LKM 与校验

`syms.txt` 包含本机内核的完整 kallsyms，与 KernelSU 版本解耦。出新版本后在 PC 上运行：

```sh
python3 tools/update-kernelsu.py            # 拉取最新 release
python3 tools/update-kernelsu.py v3.3.2     # 指定版本
```

脚本会从 GitHub 下载 `lkm-aarch64-android16-6.12_kernelsu.ko` 与官方 APK，提取 `libksud.so`，对照 `syms.txt` 校验全部未定义符号覆盖；通过后写入 `device/cve98260-app/kernelsu-<ver>.ko`、`.und`、`ksud-<ver>`，更新本地 `manager/KernelSU.apk`（不入库），并重算 `SHA256SUMS.txt`。若缺符号则直接报错且不写入任何文件。

更新仓库文件后可通过以下命令校验完整性：

```sh
sha256sum -c SHA256SUMS.txt
```
