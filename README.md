# pudding 一键临时 root —— 最终版脚本包

适用机型：**Xiaomi 17（pudding / 25113PN0EC）**，HyperOS `OS4.0.6.0.XPCCNXM`。

本包基于 2026-12-06 真机验证通过的最终版本；打包时顺手把入口脚本的成功判定收紧了一处（见 §7），包含：

- Termux 里跑的入口脚本（adb 优先，Shizuku `rish` 兜底）
- 设备端主流程脚本（plant → 验证 → 加载 KernelSU → 重启管理器加冕 → 收 SELinux → 验收）
- 配套的 exploit 二进制、KernelSU 模块与符号表、端口扫描器、KernelSU 管理器 APK
- 全部源码与 profile（便于审计或重新编译）

> 当前手机已经部署好本包的设备端脚本、资源与 Termux 入口；与包内唯一差别是入口脚本 `root.sh` 里刚收紧的一行成功判定（见 §7）。本包用于备份、核对或恢复。
> 开箱即用范围**仅限上面这款机型 + 系统版本 + 内核版本**，见下文「兼容性」。

---

## 1. 包内文件与部署位置

| 包内路径 | 部署到手机 | 权限 | 说明 |
|---|---|---|---|
| `termux/.shortcuts/root.sh` | `~/.shortcuts/root.sh` | `700` | Termux 入口 `termux-root-dispatch.sh` |
| `termux/bashrc.block` | `~/.bashrc`（追加或整文件替换） | `644` | 打开 Termux 自动执行的块 `termux-autoroot-block.sh` |
| `termux/scan_ports.py` | `~/scan_ports.py` | `755` | 单进程非阻塞端口扫描（仅标准库） |
| `device/pudding-root.sh` | `/data/local/tmp/pudding-root.sh` | `755` | 设备端主流程（以 uid 2000 shell 运行） |
| `device/timer-pudding` | `/data/local/tmp/timer-pudding` | `755` | aarch64 静态 exploit 二进制，已内置 `ko_patch` |
| `device/cve98260-app/kernelsu-<ver>.ko` | `/data/local/tmp/cve98260-app/` | `644` | KernelSU 官方 LKM（`lkm-aarch64-android16-6.12`），可同时放多个版本，脚本自动选用版本最高的一个（当前带 v3.3.1、v3.3.2） |
| `device/cve98260-app/kernelsu-<ver>.ko.und` | 同上 | `644` | 该 LKM 的未定义符号清单（缓存；缺失时脚本会现场解析 LKM） |
| `device/cve98260-app/ksud-<ver>` | 同上 | `755` | 与该 LKM 同版本的 ksud（APK 内 `lib/arm64-v8a/libksud.so`）。内核模块与 ksud 的 UAPI 版本必须一致 |
| `device/cve98260-app/syms.txt` | `/data/local/tmp/cve98260-app/syms.txt` | `644` | 本机内核**完整** kallsyms（126,592 个符号，5.9 MB），从 boot.img 提取；与 KernelSU 版本无关，任何版本 LKM 引用的符号都能解析 |
| `manager/KernelSU.apk` | 安装到手机 | — | KernelSU 管理器（包名 `me.weishu.kernelsu`），与选用的 LKM 同版本 |
| `tools/update-kernelsu.py` | 不需要部署 | — | PC 端：拉取最新 KernelSU 发行版并适配进包（见 §8） |
| `source/*` | 不需要部署 | — | `timer_pudding.c`、`ko_patch.c`、`build.bat`、`profile.conf`、`pudding_profile.h` |
| `SHA256SUMS.txt` | — | — | 本包所有文件的 SHA-256（由 `tools/update-kernelsu.py` 自动重算） |

`~/` 指 `/data/data/com.termux/files/home`。

运行时会自动生成（不要手动创建）：

- `/data/local/tmp/.pudding_planted`：每 boot 一次的 plant 标记（写入当前 `boot_id`）
- `/data/local/tmp/cve98260-app/ksu.ko`、`syms_min.txt`：脚本从选中的 LKM 与 `syms.txt` 就位的副本（exploit 二进制写死读这两个文件名）
- `/data/local/tmp/cve98260-app/ksu_patched.ko`：按本次开机 KASLR slide 修补后的 ko
- `/data/local/tmp/ksu_stage.sh`、`/data/local/tmp/ksu_result`
- `~/.pudding_adb_port`：上次成功的无线调试端口缓存
- `~/.pudding_auto_<boot_id>`：本 boot 是否已自动执行过
- `~/pudding.log`：唯一日志，每次运行**覆盖**，只保留最新一次

---

## 2. 依赖清单

### 2.1 硬性前提：设备/内核必须完全匹配

| 项 | 要求 |
|---|---|
| 机型 | Xiaomi 17，代号 `pudding`，型号 `25113PN0EC` |
| 系统 | HyperOS `OS4.0.6.0.XPCCNXM`，Android 17（SDK 37） |
| 内核 | `6.12.69-android16-6-g43b5ab7e247d-abogki561813157-4k` |
| 架构 | aarch64，4 KB 页，8 核 |
| Bootloader | 已解锁（全程不写分区、不改锁状态） |

`timer-pudding` 里的符号地址、结构体偏移、slab 尺寸都是**针对这套内核**从 boot 镜像反推的。
其他机型或其他系统/内核版本**不要运行**（会写坏内存）；重新移植需要按那台设备的内核重新推导 profile 并重编译。

### 2.2 手机上的应用

| 应用 | 是否必需 | 说明 |
|---|---|---|
| Termux | 必需 | 已验证版本：GitHub 签名 `v0.118.3` arm64-v8a。`~/.shortcuts/root.sh` 的 shebang 指向 `/data/data/com.termux/files/usr/bin/bash` |
| KernelSU 管理器 | 必需 | 包名 `me.weishu.kernelsu`，本包 `manager/KernelSU.apk`。加载模块后脚本会强制重启它，以便它拿到 `ksu_driver` fd（`CROWNED`），之后才能给其他应用授权 root |
| Shizuku | 可选 | 仅在 adb 通道不可用时兜底。需要 `~/{rish,rish_shizuku.dex}`，运行时 `RISH_APPLICATION_ID=com.termux`；Shizuku 进程必须在运行（用 Shizuku 自己的无线调试引导启动） |
| Termux:Widget | 可选 | 只用于把 `~/.shortcuts/root.sh` 放到桌面 |

### 2.3 Termux 内安装的包

| 包 / 命令 | 是否必需 | 用途 |
|---|---|---|
| `bash` | 必需 | 入口脚本是 bash 脚本；Termux 的 `sh` 是 dash，**不支持** `/dev/tcp` |
| `android-tools`（`adb`） | 必需* | 首选通道：Termux 里直接连本机无线调试。该版 adb **不带 mDNS**，所以脚本自己扫端口 |
| `python`（`python3`） | 强烈建议 | `scan_ports.py` 只用标准库；有它时全端口扫描约 10–18 秒，没有则退回纯 bash 扫描，慢很多 |
| `coreutils` | 默认已装 | 提供 `tee`、`stdbuf`、`date`、`seq`、`mktemp`、`tr`、`sort` 等；`stdbuf` 可用时设备端会用它强制行缓冲，不可用时自动跳过 |
| `awk`（`gawk`） | 需要 | `adb devices` 输出过滤 |

在 Termux 中安装：

```sh
pkg update
pkg install bash android-tools python coreutils gawk
```

\* 如果不用 adb、只走 Shizuku，`android-tools` 可以没有，但 Shizuku 必须已启动且 `rish` 已就位。

### 2.4 无线调试 / 权限（adb 通道）

1. 开发者选项 → **无线调试** 打开，手机与 Termux 在同一 Wi-Fi（本机场景就是本机回环）。
2. 首次需要配对：`adb pair localhost:<配对端口>`，输入 6 位配对码。配对后 Termux 的 adb 公钥进入系统信任列表，之后重启/换端口**不需要重新配对**。
3. Android 17 的本地网络权限：确保 Termux 被允许访问本地网络（附近设备/本地网络权限组）。没有该权限时 TCP 连接会超时，端口扫描将找不到任何端口。
4. 重启后需确认无线调试开关是开的；若关着且 Shizuku 也没运行，两条通道都会不可用（脚本会明确报错，不会卡死）。

脚本的端口发现顺序：已连接 → `~/.pudding_adb_port` 缓存 → `python3 scan_ports.py`（先 32768–60999，没结果再 1024–65535）→ 逐个 `adb connect` 直到 `adb devices` 出现 `localhost:<port> device`。

### 2.5 Shizuku 通道（可选）

```sh
# 需要 ~/rish 和 ~/rish_shizuku.dex（由 Shizuku 应用提供），且 Shizuku 正在运行
export RISH_APPLICATION_ID=com.termux
```

入口脚本只有在 adb 通道**完全不可用**（adb 没装、找不到端口等）时才会尝试 Shizuku；
如果 adb 通道已经执行了设备端脚本但没拿到 root，会直接以 `rc=2` 退出，**不会**再用 rish 跑第二遍。

### 2.6 设备端运行时依赖

`pudding-root.sh` 由 Android 自带的 `/system/bin/sh`（mksh）执行，只需系统自带命令：
`id`、`cat`、`grep`、`sleep`、`am`、`pidof`、`ls`、`getenforce`。`su` 在 KernelSU 加载后出现。
`timer-pudding` 是静态链接的 aarch64 二进制，不依赖 Termux 的库。

需要 libc/内核环境具备（本机已验证）：`/proc` 可读、`/proc/slabinfo` 可读、uid 2000 shell 可写 `/data/local/tmp` 及其子目录。

### 2.7 仅重新编译需要（使用时不需要）

- Android NDK **r26d**（`source/build.bat` 默认按原工程相对路径 `..\..\ndk\android-ndk-r26d` 查找，换位置改 `NDK_ROOT` 即可）
- 编译器 `aarch64-linux-android34-clang`，静态链接，见 `source/build.bat`：
  `-O2 -std=gnu11 -static -fno-stack-protector -fno-pic -pthread -Wl,--gc-sections -Wl,-s`
- `ko_patch.c` 以 `-Dmain=ko_patch_cli` 编译后与 `timer_pudding.c` 链接进同一个二进制
- 若换机型/内核，需要重新从本机 `boot.img` 推导 `profile.conf`（本包只带推导结果，不带推导脚本）

---

## 3. 部署 / 恢复步骤

当前手机已经部署完毕，通常不需要执行。仅在重装或迁移时参考。

**先决条件**：有一台能对手机执行 adb 的机器（PC 已开 USB 调试，或 Termux 里已配对无线调试），准备好本包解压后的目录。

### 3.1 设备端资产（`/data/local/tmp`，shell 权限即可写）

```sh
adb push device/pudding-root.sh /data/local/tmp/pudding-root.sh
adb push device/timer-pudding /data/local/tmp/timer-pudding
adb push device/cve98260-app /data/local/tmp/
adb shell chmod 755 /data/local/tmp/pudding-root.sh /data/local/tmp/timer-pudding
adb shell chmod 644 /data/local/tmp/cve98260-app/*.ko /data/local/tmp/cve98260-app/*.und /data/local/tmp/cve98260-app/syms.txt
adb shell chmod 755 /data/local/tmp/cve98260-app/ksud-*
```

`/data/local/tmp/cve98260-app` 目录必须让 uid 2000（shell）可写，以便运行时生成 `ksu_patched.ko`。

### 3.2 管理器与 ksud

```sh
adb install -r manager/KernelSU.apk
```

`/data/adb/ksud` 需要 root 才能放进 `/data/adb`。首次部署时用与 `cve98260-app/` 里最新 LKM 同版本的 ksud：

```sh
su -c 'cp /data/local/tmp/cve98260-app/ksud-3.3.2 /data/adb/ksud && chmod 755 /data/adb/ksud'
```

它在本机早已就位且**重启后仍然保留**。首次运行 `timer-pudding` 时，模块加载后会自动执行 `/data/adb/ksud install`，由它建立 `/data/adb/ksu/bin/su` 和系统 `su`。

之后若包里的 LKM 升级了版本，`pudding-root.sh` 在**本次 plant 新加载模块**后会把 `/data/adb/ksud` 换成同版本并重跑 `install`（内核模块与 ksud 的 UAPI 版本必须一致：3.3.1=uapi 5，3.3.2=uapi 7）。若本 boot 早已 root（模块是之前加载的，版本未知），脚本不会动 ksud。

:::note
「无线调试」开关显示为开启，不代表端口在监听。撤销 USB 调试授权会同时清掉已配对的密钥并停掉无线调试；之后即使开关仍显示开启，脚本也会扫不到端口。此时先关闭再打开无线调试；仍然失败，就在「无线调试 → 使用配对码配对设备」里重新配对。
:::

### 3.3 Termux 侧（在 Termux 内执行）

```sh
# 假定包已解压到 ~/pudding-pkg
cd ~/pudding-pkg

mkdir -p ~/.shortcuts
cp termux/.shortcuts/root.sh ~/.shortcuts/root.sh
chmod 700 ~/.shortcuts/root.sh

cp termux/scan_ports.py ~/scan_ports.py
chmod 755 ~/scan_ports.py

# 如果 ~/.bashrc 里没有别的内容，可直接 cp；已有内容则追加这段自动执行块
cat termux/bashrc.block >> ~/.bashrc
```

**不要**同时把该块追加到 `~/.profile`：虽然块内有 `_PUDDING_BLOCKED` 守卫，但本机只放在 `~/.bashrc` 一个位置，行为最确定。

Shizuku 兜底（可选）：把 Shizuku 应用提供的 `rish` 和 `rish_shizuku.dex` 放到 `~/`：

```sh
chmod 700 ~/rish
chmod 400 ~/rish_shizuku.dex
```

---

## 4. 使用

### 4.1 自动模式

满足以下条件时，**打开 Termux 即自动执行**：

- 是交互式 shell（设置了 `PS1`）
- `~/.shortcuts/root.sh` 存在且可执行
- 没有设置 `PUDDING_SKIP`
- 当前 `boot_id` 对应的 `~/.pudding_auto_<boot_id>` 标记不存在

成功（`rc=0`）后会写入该标记，本 boot 内再次打开 Termux 只会打印「本 boot 已完成过 root，跳过」。
失败不会写标记，下次打开 Termux 会重新尝试（设备端有每 boot 一次 plant 的硬保护）。

临时跳过自动执行：

```sh
PUDDING_SKIP=1 bash
```

### 4.2 手动执行

```sh
bash ~/.shortcuts/root.sh
```

### 4.3 看进度与日志

- 终端实时显示带耗时戳的进度：`[0s] [*] 检查资产`、`[6s] [+] 管理器已加冕`……
- 唯一日志文件：`~/pudding.log`，**每次运行覆盖**，只保留最新一次。
- plant 阶段最多等 600 秒，每 30 秒打印一次 `... plant 运行中 Ns`；超过 600 秒会明确提示 `PARKED`。

```sh
tail -f ~/pudding.log     # 运行中实时跟踪
cat ~/pudding.log         # 运行后看完整日志
```

日志结构：头部（开始时间、boot_id、身份、SELinux 上下文、日志路径）→ 设备端逐行输出（每行带 `[Ns]` 耗时）→ 尾部（结果与总耗时）。

成功时日志末尾应出现：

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

### 4.4 退出码

入口脚本 `root.sh`：`0` 成功；`1` 两条通道都不可用；`2` 已执行但未达成 root。

设备端 `pudding-root.sh`：`0` 成功；`1` 资产缺失；`2` 本 boot 已 plant 过且仍无 root（拒绝重复 plant，需重启）；`3` plant 结束但 root 不可用；`4` 超过 600 秒 / 管理器未加冕；`5` 符号表不覆盖所选 LKM 的未定义符号（未 plant，无需重启，补齐后可直接重跑）。

---

## 5. 执行流程与安全限制

```
打开 Termux → ~/.bashrc 自动块
  → bash ~/.shortcuts/root.sh（覆盖写 ~/pudding.log）
  → 通道：adb 优先 / rish 兜底
  → /data/local/tmp/pudding-root.sh（uid 2000 shell）
      → 1. 检查资产；选用版本最高的 kernelsu-<ver>.ko，
           校验其未定义符号全部在 syms.txt 中（缺则中止，不写 plant 标记），
           就位 ksu.ko / syms_min.txt（exploit 写死读这两个名字）
      → 2. 已有 root？有则跳过 plant
      → 3. 无 root 才检查每 boot 标记 /data/local/tmp/.pudding_planted
      → 4. plant（后台运行 + 600 秒看门狗 + 30 秒心跳）
           selinux → CapEff → uid 三步，每步从 /proc 回读验证
           按本次开机 slide 修补 ksu.ko → finit_module
           → /data/adb/ksud install → KSU_LOADED
      → 4b. 若模块是本次 plant 新加载的: 让 /data/adb/ksud 与所选 LKM 同版本（不同则替换并重跑 install）
      → 5. am force-stop / am start 重启 KernelSU 管理器（获取 ksu_driver fd）
      → 6. su -c setenforce 1
      → 7. 验收并退出
```

- **仅本次开机有效**：root、KernelSU 模块都是内存态，重启即消失。
- **不写任何分区**、不动 bootloader、不清数据。
- **一次开机只能 plant 一次**。脚本在 plant 前写入当前 `boot_id` 标记；若失败，再次运行会直接以退出码 2 拒绝，必须重启手机。
- **看到 PARKED 或超过 600 秒：绝对不要 kill `timer-pudding`**。它持有僵尸进程，被 kill 后 init 回收会走进已释放的红黑树节点，导致内核 panic；只能重启手机。
- 成功后 SELinux 会恢复为 `Enforcing`。
- 重启后 root 消失，Termux 中会再次自动执行；但要先有可用通道：**打开无线调试**，或**先启动 Shizuku**。
- 本机实测（2026-12-06）：从全新重启、无 root、无 Shizuku 的状态出发，`01:51:06` 开始，`01:51:17` 完成（11 秒），拿到 `uid=0(root) context=u:r:ksu:s0`、`CapEff=000001ffffffffff`、`kernelsu Live (O)`，管理器 `CROWNED`（fd 指向 `anon_inode:[ksu_driver]`），`getenforce` 为 `Enforcing`。
- 修复记录：旧版把「父进程自检失败但子进程已成功」误判为失败、把 plant 标记检查放在 root 检查之前、输出被三层缓冲导致看起来卡死；本包均已修复（真实状态判定、root 优先、`stdbuf`/`tee` 流式 + 时间戳 + 心跳 + 日志）。

---

## 6. 校验

```sh
sha256sum -c SHA256SUMS.txt        # Linux / Termux
Get-FileHash ...                    # Windows 可对照 SHA256SUMS.txt 逐项核对
```

---

## 7. 已知边界

- `stdbuf` 在 adb shell 的默认 `PATH` 中通常不存在，设备端脚本会自动跳过它，不影响功能；exploit 自身输出可能按 stdio 缓冲成块出现，但 shell 的阶段行和每 30 秒心跳是实时的，完整输出最终都会进 `~/pudding.log`。
- **成功判定已收紧（打包时改动，尚未在真机重跑）**：入口脚本原来用 `*CROWNED*` 匹配整份日志，而失败时的 `manager : NOT_CROWNED` 也包含这个子串，会把「root 可用但管理器未加冕」误报为成功。本包的 `root.sh` 现在只认设备端最终成功行 `完成。root`（正常成功路径一定打印它）。手机上的 `~/.shortcuts/root.sh` 是 2026-12-06 02:00 左右部署的旧判定；要同步，把 `termux/.shortcuts/root.sh` 重新复制到 `~/.shortcuts/root.sh` 并 `chmod 700` 即可。仍建议以 `~/pudding.log` 里 `manager : CROWNED` 与 `su -c id` 交叉确认。
- 2026-12-17 真机补丁（已同步到 `device/pudding-root.sh` 与设备 `/data/local/tmp/pudding-root.sh`）：管理器 fd 列表超过 128 KiB 时 `printf '%s' "$FDLIST"` 会触发 `Argument list too long` 而误报 `NOT_CROWNED`，已改用 shell 内建 `echo`；plant 有未命中而进入 PARKED、但 `su -c id` 已能拿到 `u:r:ksu:s0` 时，等待循环现在会继续执行管理器加冕与验收，不再干等 600 秒（PARKED 进程仍不得 kill）；exploit 的 stdout/stderr 改写入 `/data/local/tmp/pudding-plant.log` 并在结束时回显到日志，避免 PARKED 子进程继承 adb shell 管道导致 Termux 入口一直等不到返回。
- 2026-12-17 真机补丁（`termux/.shortcuts/root.sh`）：端口扫描会把本机其他监听端口排在无线调试端口前面，直接 `adb connect` 到非 adb 端口会无限挂起（现象是停在「发现监听端口」）。现对缓存端口与扫描端口统一使用 `timeout 4 adb connect`，失败后依次尝试下一个端口；同时 `log`/`err` 也写入 `~/pudding.log`，便于排查。
- 2026-12-24 真机补丁（`termux/.shortcuts/root.sh`）：无线调试端口能扫到、但 `adb connect` 失败时，日志里只有一句「找不到无线调试端口」，看不出是没扫到还是连不上。现在每个端口的 `adb connect` 返回内容（`Connection refused` 等）都会写进日志，缓存端口失效时也带原因；扫不到可用端口时提示改为两步：先关闭再打开一次无线调试；仍失败则重新配对（撤销过调试授权会清掉配对，Termux 读不到 adbd 的日志，脚本分不清这两种情况，所以两条都列出）。另外 Shizuku 没在运行时 `rish` 只打印 `Request timeout`、脚本并没有被执行，旧版把它报成「已执行但未达成 root」并以退出码 `2` 结束；现在归为通道不可用（退出码 `1`）。手机上的 `~/.shortcuts/root.sh` 已同步，旧版留在同目录的 `root.sh.bak-<时间戳>`。
- 本包不包含 Termux、Shizuku 的安装包，也不包含重新推导 profile 所需的 Python 脚本。

---

## 8. 升级 KernelSU 版本

KernelSU 的 LKM 引用大量**未导出**的内核符号（`commit_creds`、`kallsyms_lookup_name` 等），所以不能走常规模块加载，必须按本机内核的地址逐个改写成绝对地址。因此每个新版本能否使用，取决于它引用的符号在本机内核里是否都存在。

本包的处理方式：

- `syms.txt` 是本机内核的**完整** kallsyms，不再按版本手工维护 226 个符号。新版本 LKM 引用任何本内核有的符号都能解析。
- 设备端脚本在 plant **之前**列出所选 LKM 的全部未定义符号并逐一核对；有缺的就中止（退出码 `5`），**不写 plant 标记**，修复后直接重跑即可，不需要重启。以前缺符号只会在 `finit_module` 时报 `Unknown symbol`，而此时已经 plant 过，只能重启。
- `cve98260-app/` 下可以同时放多个 `kernelsu-<ver>.ko`，脚本自动选用版本号最高的一个。

出新版本后在 PC 上执行：

```sh
python3 tools/update-kernelsu.py            # 最新 release
python3 tools/update-kernelsu.py v3.3.2     # 指定版本
```

脚本会从 GitHub 下载 `lkm-aarch64-android16-6.12_kernelsu.ko` 和 release APK，抽出 `libksud.so`，对照 `syms.txt` 校验符号覆盖，通过后写入 `kernelsu-<ver>.ko`、`.und`、`ksud-<ver>` 并更新 `manager/KernelSU.apk`，最后重算 `SHA256SUMS.txt`。缺符号时只报出缺失列表，不写任何文件。

然后把新文件推到手机并安装管理器：

```sh
adb push device/cve98260-app/ /data/local/tmp/
adb install -r manager/KernelSU.apk
```

- 管理器 APK 是官方签名，升级用 `install -r` 即可；内核模块按签名识别管理器，与版本无关。
- 本机验证（2026-12-24）：v3.3.2 的 LKM 有 242 个未定义符号，`syms.txt` 全部覆盖；三个结构性补丁（`track_throne` 改用 `init_cred`、`setenforce` 调用改 NOP、改写 `vermagic`）对 v3.3.2 同样命中。v3.3.2 管理器安装后能被当前已加载的 v3.3.1 模块加冕。
- 真机验证（2026-12-24，重启后首次 plant）：v3.3.2 的 LKM 加载成功，内核日志 `KernelSU version 32767`，243 个符号全部解析、无缺失；脚本随后把 `/data/adb/ksud` 从 v3.3.1 同步到 v3.3.2（uapi 7），管理器加冕，`su -c id` 为 root，`getenforce` 为 `Enforcing`，全程 12 秒。
- 若某新版本 LKM 的符号在本内核里不存在（例如换了更新的内核才会有的函数），`update-kernelsu.py` 会直接报错，该版本不能在本机使用。
