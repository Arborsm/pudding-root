# 布丁 Root（Pudding Root）

面向 **Xiaomi 17（`pudding` / `25113PN0EC`）** 的一键内存态临时 Root 应用：无需电脑、无需 Termux，直接在手机上通过无线调试完成资产增量部署、KernelSU LKM 内存加载与管理器加冕。

> **严格机型与内核限制**  
> 本应用仅适用于下方完全匹配的机型、系统与内核版本；请勿在其他机型或不同内核版本上运行。
>
> | 项目 | 要求 |
> |---|---|
> | 机型 | Xiaomi 17（代号 `pudding`，型号 `25113PN0EC`） |
> | 系统 | HyperOS `OS4.0.6.0.XPCCNXM`（Android 17 / SDK 37） |
> | 内核 | `6.12.69-android16-6-g43b5ab7e247d-abogki561813157-4k` |
> | 内置模块 | KernelSU 官方 LKM `v3.3.2`（`lkm-aarch64-android16-6.12`） |

---

## 核心特性

- **零分区写入、重启还原**：仅在内存中加载 KernelSU 内核模块与临时提权，不动 Bootloader、不刷写任何系统分区；整机重启后自动失效，SELinux 在完成后自动恢复为 `Enforcing`。
- **开箱即用的纯手机流程**：设备端脚本、exploit 与符号表已内置于 APK 中，按 SHA-256 增量部署到 `/data/local/tmp`，无需安装 Termux 或连接 PC。
- **HyperOS 深度适配**：
  - **无线调试快速配对**：自动 mDNS 发现配对端口；推荐分屏 / 小窗使用应用内置的 **6 位九宫格数字键盘**，免弹输入法即可一键提交，也支持通知栏直接回复与配对成功后自动跳回应用。
  - **小米超级岛 / 实时更新**：获取 Root 期间在超级岛与状态栏实时展示阶段进度与耗时。
  - **权限一站式引导**：应用内统一检测并直达通知、超级岛 / 实时更新、后台弹出界面、安装未知应用等权限页。
  - **软重启状态持久化**：基于内核 `boot_id` 识别同一次内核启动，在 KernelSU 管理器内软重启（重启 zygote）后回到应用仍能正确保留「已生效」状态与日志。
- **自动更新与手机端一键升 KernelSU**：
  - 内置 GitHub Releases 应用自更新（自动比对版本号并校验 SHA-256）。
  - 一键检查并拉取官方 `tiann/KernelSU` 最新 Release，直接在手机端完成**管理器 APK + 同版本 LKM + `ksud`** 下载与 ELF64 内核符号覆盖校验，无需电脑。
  - 支持 Root 生效后自动关闭无线调试开关，并提供安全的 **HyperOS 系统更新弹窗屏蔽 / 一键恢复**（精准禁用后台检测与弹窗组件，不动包体、重启持久、防误升级丢 Root）。

---

## 下载与安装

前往本仓库的 [Releases 页面](https://github.com/Arborsm/pudding-root/releases/latest) 下载最新的签名版 `app-release.apk` 并直接安装。

---

## 使用指南

### 1. 首次准备（仅需一次）

1. **打开开发者选项与无线调试**：在系统「设置 → 开发者选项」中开启**无线调试**。
2. **授权基础权限**：进入布丁 Root，点击顶部权限提示或在「设置 → 权限引导」中开启通知权限、超级岛 / 实时更新、后台弹出界面与安装未知应用权限。
3. **配对本机无线调试**：
   - 推荐将布丁 Root 切换为**小窗**或与「设置」**上下分屏**。
   - 点击主界面中央按钮「开始配对」，在无线调试详情页点击「使用配对码配对设备」（保持系统弹窗不关闭）。
   - 应用自动发现配对端口后会切出内置九宫格数字键盘，直接点按 6 位配对码即可完成配对。
   - 配对信任长期保存在本机，后续重启手机无需重复配对（除非手动撤销 USB 调试授权）。
4. **安装 KernelSU 管理器**：若尚未安装，点击主界面按钮即可自动下载并拉起安装官方 KernelSU 管理器。

### 2. 日常一键获取 Root

1. 手机重启后，确认「无线调试」开关处于开启状态。
2. 打开 **布丁 Root**，点击中央陶瓷按钮 **「获取 Root」**。
3. 保持应用运行（可在设置中开启「执行期间保持常亮」），等待模块加载、管理器加冕与 SELinux 恢复完成即可。
4. 完成后可在「日志」页查看完整验收信息（`getenforce: Enforcing`、`manager: CROWNED`、`su -c id`），或直接点击按钮打开 KernelSU 管理器。

---

## 安全边界与注意事项

- **仅本次开机有效**：Root 权限与 KernelSU 模块均驻留于内存，整机重启后需重新打开无线调试并点击获取。
- **每次开机仅允许 plant 一次**：若本 boot 已尝试过但未成功，再次运行会直接提示需要重启手机，不会重复执行危险操作。
- **遇到 `PARKED` 或超时请直接重启**：若日志出现 `PARKED` 或超过 600 秒未结束，**切勿手动强杀后台进程**，直接重启手机即可恢复正常。
- **无线调试无响应处理**：部分情况下系统开关显示已开启但端口未监听，关闭再重新打开一次「无线调试」即可；若曾撤销授权，请在应用内点击「重新配对」。

---

## 从源码构建

### 本地编译

环境要求：JDK 21、Android SDK `platforms;android-37.2`、`build-tools;37.0.0`、Gradle 9.9.4。

```sh
# Debug 包
gradle -p app :app:assembleDebug

# 正式签名 Release 包（需提供签名环境变量）
KEYSTORE_PATH=/path/to/release.keystore \
KEYSTORE_PASSWORD=... \
KEY_ALIAS=... \
KEY_PASSWORD=... \
gradle -p app :app:assembleRelease
```

产物输出在 `app/app/build/outputs/apk/`。

### CI 自动构建与发布

仓库已配置 [`.github/workflows/build-app.yml`](.github/workflows/build-app.yml)：

- 推送到 `master` 或提交 PR 时自动编译并上传 Release APK 构建产物。
- 推送 `v*` 标签（如 `v1.0.0`）时自动使用仓库 Secrets 中的正式签名密钥构建并发布 GitHub Release。

---

## 非 App 文档（命令行 / Termux / 源码）

本仓库同时保留了完整的 Termux 命令行入口、Shizuku 兜底方案、设备端脚本说明以及 exploit C 源码编译方法，全部整理在独立文档中：

- **[命令行路线、底层原理与维护文档（docs/cli-and-internals.md）](docs/cli-and-internals.md)**
