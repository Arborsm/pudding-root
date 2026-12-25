#!/usr/bin/env python3
"""update-kernelsu.py —— 拉取最新 KernelSU 发行版并适配进本包。

在 PC 上运行（需要网络）:
    python3 tools/update-kernelsu.py              # 最新 release
    python3 tools/update-kernelsu.py v3.3.2       # 指定 tag
    python3 tools/update-kernelsu.py --sums-only  # 只重算 SHA256SUMS.txt（不联网）

做的事:
  1. 从 GitHub release 选出 android16-6.12 的 aarch64 LKM 和管理器 APK
  2. 从 APK 里抽出 lib/arm64-v8a/libksud.so 作为同版本 ksud
  3. 解析 LKM 的未定义符号，对照 device/cve98260-app/syms.txt 校验覆盖
     - 全部覆盖: 写入 kernelsu-<ver>.ko / .und / ksud-<ver>，更新 manager/KernelSU.apk
     - 有缺符号: 报出缺失列表并以 exit 1 结束，不写任何文件
  4. 重算 SHA256SUMS.txt

manager/KernelSU.apk 只是 PC 侧 `adb install` 用的本地副本（.gitignore 忽略）；
App 安装管理器时直接拉 GitHub 最新发行版，不使用这个文件。

syms.txt 是本机内核的完整 kallsyms（由 boot.img 提取），与 KernelSU 版本无关，
所以正常情况下任何版本的 LKM 都能覆盖；缺符号只会在 LKM 引用了本内核没有的
符号时出现（此时需要换内核或放弃该版本）。
"""
import hashlib
import io
import json
import os
import re
import struct
import subprocess
import sys
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APP = os.path.join(ROOT, "device", "cve98260-app")
MANAGER = os.path.join(ROOT, "manager", "KernelSU.apk")
SYMS = os.path.join(APP, "syms.txt")
API = "https://api.github.com/repos/tiann/KernelSU/releases/{}"
LKM_PATTERN = re.compile(r"^lkm-aarch64-android16-6\.12_kernelsu\.ko$")
APK_PATTERN = re.compile(r"^KernelSU_v(?P<ver>[\w.]+)_(?P<code>\d+)-release\.apk$")

# 只给需要随包分发的文件算校验和：排除构建产物、IDE/缓存目录、本机配置，
# 以及 manager/（管理器 APK 不入库，App 安装时自行从官方发行版下载）
SKIP_DIRS = {".git", ".gradle", ".kotlin", ".idea", "build", "captures",
             "manager", "__pycache__", ".externalNativeBuild", ".cxx"}
SKIP_FILES = {"SHA256SUMS.txt", "local.properties", ".DS_Store"}


def fetch(url, binary=True):
    req = urllib.request.Request(url, headers={"User-Agent": "pudding-root-update"})
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read() if binary else r.read().decode()


def release(tag):
    return json.loads(fetch(API.format(tag and f"tags/{tag}" or "latest", binary=False)))


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def und_symbols(ko):
    """ELF64 LE relocatable: names of defined-name SHN_UNDEF symbols in .symtab."""
    assert ko[:4] == b"\x7fELF" and ko[4] == 2 and ko[5] == 1, "not ELF64 LE"
    shoff = struct.unpack_from("<Q", ko, 0x28)[0]
    shentsize, shnum = struct.unpack_from("<HH", ko, 0x3A)
    # Elf64_Shdr: name(I) type(I) flags(Q) addr(Q) off(Q) size(Q) link(I) info(I) align(Q) entsize(Q)
    secs = [struct.unpack_from("<IIQQQQIIQQ", ko, shoff + i * shentsize) for i in range(shnum)]
    symtab = next(s for s in secs if s[1] == 2)  # SHT_SYMTAB
    strtab = secs[symtab[6]]
    names = []
    for i in range(1, symtab[5] // 24):
        e = symtab[4] + i * 24
        name_off, info, shndx = struct.unpack_from("<IBH", ko, e)
        if shndx == 0 and name_off:
            end = ko.index(b"\0", strtab[4] + name_off)
            names.append(ko[strtab[4] + name_off:end].decode())
    return sorted(set(names))


def write_sums():
    sums = []
    for dp, dns, fs in os.walk(ROOT):
        dns[:] = [d for d in dns if d not in SKIP_DIRS and not d.startswith(".")]
        for fn in sorted(fs):
            if fn in SKIP_FILES:
                continue
            p = os.path.join(dp, fn)
            sums.append(f"{sha256(open(p, 'rb').read())}  {os.path.relpath(p, ROOT)}")
    with open(os.path.join(ROOT, "SHA256SUMS.txt"), "w") as f:
        f.write("\n".join(sorted(sums, key=lambda s: s.split("  ")[1])) + "\n")
    print(f"[*] SHA256SUMS.txt 已更新 ({len(sums)} 个文件)")


def main():
    if sys.argv[1:2] == ["--sums-only"]:
        write_sums()
        return
    tag = sys.argv[1] if len(sys.argv) > 1 else None
    rel = release(tag)
    assets = {a["name"]: a for a in rel["assets"]}
    lkm_name = next((n for n in assets if LKM_PATTERN.match(n)), None)
    apk_name, apk_ver = next(
        ((n, m.group("ver")) for n in assets if (m := APK_PATTERN.match(n))), (None, None)
    )
    if not lkm_name or not apk_name:
        sys.exit(f"release {rel['tag_name']} 没有 android16-6.12 LKM 或 release APK")
    ver = apk_ver or rel["tag_name"].lstrip("v")
    print(f"[*] {rel['tag_name']} published {rel['published_at']}  ver={ver}")

    ko = fetch(assets[lkm_name]["browser_download_url"])
    apk = fetch(assets[apk_name]["browser_download_url"])
    with zipfile.ZipFile(io.BytesIO(apk)) as z:
        ksud = z.read("lib/arm64-v8a/libksud.so")

    und = und_symbols(ko)
    have = {l.split()[0] for l in open(SYMS) if l.strip()}
    missing = [n for n in und if n not in have]
    print(f"[*] LKM 未定义符号 {len(und)} 个, syms.txt {len(have)} 个")
    if missing:
        print(f"[-] syms.txt 缺 {len(missing)} 个符号（本内核没有，无法加载该版本）:")
        for n in missing:
            print(f"      {n}")
        sys.exit(1)
    print("[+] 符号覆盖完整")

    def put(name, data, mode=None):
        path = os.path.join(APP, name)
        with open(path, "wb") as f:
            f.write(data)
        if mode:
            os.chmod(path, mode)
        print(f"    {name:28s} {len(data):>9,d} B  {sha256(data)[:16]}")

    put(f"kernelsu-{ver}.ko", ko)
    put(f"kernelsu-{ver}.ko.und", ("\n".join(und) + "\n").encode())
    put(f"ksud-{ver}", ksud, 0o755)
    os.makedirs(os.path.dirname(MANAGER), exist_ok=True)
    with open(MANAGER, "wb") as f:
        f.write(apk)
    print(f"    manager/KernelSU.apk        {len(apk):>9,d} B  {sha256(apk)[:16]}")

    write_sums()
    print(f"[+] 完成。设备端脚本下次运行会自动选用 v{ver}")


if __name__ == "__main__":
    main()
