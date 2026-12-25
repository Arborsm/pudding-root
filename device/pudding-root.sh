#!/system/bin/sh
# =============================================================================
# pudding 一键临时 root（设备端）
#
#   用法:  sh /data/local/tmp/pudding-root.sh
#
# 前提: 当前 shell 必须是 uid 2000 (shell)，SELinux 任意状态均可。
#       在 Termux 里通过 `adb connect localhost:5555` 后执行即可纯手机运行。
#
# 做的事（按顺序，任一步失败即停并提示重启）:
#   1. 检查资产
#   2. 本 boot 是否已跑过一次（禁止重复 plant）
#   3. 已经 root 就跳过 plant，只修管理器
#   4. 跑 plant
#   5. 重启管理器 App 让它拿到 ksu_driver fd   ← 关键，别漏
#   6. SELinux 收回 Enforcing
#   7. 输出验收结果
#
# 一次开机只能跑一次 plant。失败会留下僵尸，必须重启，不要 kill 进程。
#
# KernelSU 版本自适应（见 prepare_ko）:
#   cve98260-app/ 下可放多个官方 LKM（kernelsu-<ver>.ko），脚本选版本最高的
#   一个，并确认它引用的每个未定义符号都在 syms.txt 里；缺符号则中止，
#   不写 plant 标记（补齐符号表后可直接重跑，无需重启）。
# =============================================================================
set -u

D=/data/local/tmp
H=$D/cve98260-app
BIN=$D/timer-pudding
MARK=$D/.pudding_planted
MANAGER=me.weishu.kernelsu
KREL=6.12.69-android16-6-g43b5ab7e247d-abogki561813157-4k

_T0=$(date +%s)
_el() { echo "$(( $(date +%s) - _T0 ))s"; }
say()  { echo "[$(_el)] [*] $*"; }
ok()   { echo "[$(_el)] [+] $*"; }
bad()  { echo "[$(_el)] [-] $*"; }

boot_id() { cat /proc/sys/kernel/random/boot_id 2>/dev/null; }

# ---- 1. 资产 ----
say "检查资产"
[ -x "$BIN" ]              || { bad "缺少 $BIN"; exit 1; }
[ -f "$H/syms.txt" ]       || { bad "缺少 $H/syms.txt"; exit 1; }
ok "资产齐备"

MYUID=$(id -u)
say "当前 uid=$MYUID"
[ "$MYUID" = 2000 ] || bad "警告: 不是 uid 2000，exploit 可能无效"

BOOT=$(boot_id)
say "boot_id=$BOOT"

# ---- 选 KernelSU LKM 并校验符号覆盖 ----
# exploit 写死读取 $H/ksu.ko 与 $H/syms_min.txt，所以这里把选中的 LKM 和符号表
# 以这两个名字就位（已有则不动，避免无谓的写放大）。
# 版本号比较: 按 '.' 切段逐段比数值（3.10.0 > 3.9.0）。
ver_gt() {
    a=${1#v}; b=${2#v}
    while [ -n "$a" ] || [ -n "$b" ]; do
        x=${a%%.*}; y=${b%%.*}
        [ "$x" = "$a" ] && a= || a=${a#*.}
        [ "$y" = "$b" ] && b= || b=${b#*.}
        [ "${x:-0}" -gt "${y:-0}" 2>/dev/null ] && return 0
        [ "${x:-0}" -lt "${y:-0}" 2>/dev/null ] && return 1
    done
    return 1
}
say "选择 KernelSU LKM"
BEST=""; BESTV=""
for f in "$H"/kernelsu-*.ko "$H/ksu.ko"; do
    [ -f "$f" ] || continue
    n=${f##*/}; v=${n#kernelsu-}; v=${v%.ko}
    [ "$n" = "ksu.ko" ] && v=${KSU_FALLBACK_VER:-0}
    if [ -z "$BEST" ] || ver_gt "$v" "$BESTV"; then BEST=$f; BESTV=$v; fi
done
[ -n "$BEST" ] || { bad "缺少 LKM: $H/kernelsu-<ver>.ko 或 $H/ksu.ko"; exit 1; }
ok "选用 $(basename "$BEST") (v$BESTV)"

# 列出 LKM 的未定义符号（ELF64 .symtab 中 shndx==0 且有名字的条目）。
# e_shoff@0x28(8B) e_shentsize@0x3a(2B) e_shnum@0x3c(2B)
list_und() {
    hdr=$(od -An -tx1 -j 40 -N 8 "$1" | tr -d ' \n')
    shoff=$(printf '%s' "${hdr:14:2}${hdr:12:2}${hdr:10:2}${hdr:8:2}${hdr:6:2}${hdr:4:2}${hdr:2:2}${hdr:0:2}")
    shoff=$((0x$shoff))
    ent=$(od -An -tu1 -j 58 -N 1 "$1" | tr -d ' ')
    [ -n "$ent" ] || ent=64
    nsec=$(od -An -tu1 -j 60 -N 1 "$1" | tr -d ' ')
    nsec2=$(od -An -tu1 -j 61 -N 1 "$1" | tr -d ' ')
    nsec=$((nsec + nsec2 * 256))
    [ "$nsec" -gt 0 ] && [ "$nsec" -lt 200 ] || { echo "ELF_BAD"; return 1; }
    # 找 .symtab(类型2) 和它 link 的 .strtab
    i=0; symoff=0; symsz=0; stroff=0; strsz=0
    while [ $i -lt $nsec ]; do
        o=$((shoff + i * 64))
        t=$(od -An -tu4 -j $((o + 4)) -N 4 "$1" | tr -d ' ')
        if [ "$t" = 2 ]; then
            symoff=$(od -An -tu8 -j $((o + 24)) -N 8 "$1" | tr -d ' ')
            symsz=$(od -An -tu8 -j $((o + 32)) -N 8 "$1" | tr -d ' ')
            lnk=$(od -An -tu4 -j $((o + 40)) -N 4 "$1" | tr -d ' ')
            so=$((shoff + lnk * 64))
            stroff=$(od -An -tu8 -j $((so + 24)) -N 8 "$1" | tr -d ' ')
            strsz=$(od -An -tu8 -j $((so + 32)) -N 8 "$1" | tr -d ' ')
            break
        fi
        i=$((i + 1))
    done
    [ -n "$symoff" ] && [ "$symoff" -gt 0 ] || { echo "NO_SYMTAB"; return 1; }
    dd if="$1" bs=4096 skip=$((symoff / 4096)) count=$(( (symsz + 4095) / 4096 + 1 )) 2>/dev/null \
        | dd bs=1 skip=$((symoff % 4096)) count=$symsz 2>/dev/null > "$D/.symtab.bin"
    dd if="$1" bs=4096 skip=$((stroff / 4096)) count=$(( (strsz + 4095) / 4096 + 1 )) 2>/dev/null \
        | dd bs=1 skip=$((stroff % 4096)) count=$strsz 2>/dev/null > "$D/.strtab.bin"
    # 每条符号 24 字节: st_name(4,LE @0) st_shndx(2,LE @6)
    # od -tx1 按地址顺序列出字节; little-endian -> 低位字节在后
    # 1) strtab 整体读成一行（NUL -> 换行），供按 st_name 偏移取名字。
    #    注意编译器会做后缀合并（_printk 复用 printk 的尾巴），所以偏移可能落在
    #    某个字符串中间，必须按字节偏移截取，不能按记录下标。
    tr '\0' '\n' < "$D/.strtab.bin" > "$D/.strtab.txt"
    # 2) symtab: 输出 UND 符号的 st_name 偏移
    # one-true-awk 没有 strtonum，手写 hex -> 数值（每个 $i 是一个字节 = 2 个 hex 字符）
    od -An -v -tx1 -w24 "$D/.symtab.bin" | awk '
        function h(b) { return index("0123456789abcdef", substr(b,1,1)) * 16 + index("0123456789abcdef", substr(b,2,1)) - 17 }
        { if (NF < 24) next
          no = h($4) * 16777216 + h($3) * 65536 + h($2) * 256 + h($1)
          sh = h($8) * 256 + h($7)
          if (sh == 0 && no != 0) print no }
    ' > "$D/.und_off.txt"
    # 3) 关联: 第一遍把 strtab 各行的累计偏移记下来，第二遍对每个 st_name 找到
    #    所在行并从行内取子串
    awk '
        NR == FNR { n = FNR; len[n] = length($0); line[n] = $0; next }
        { o = $1; p = 0
          for (i = 1; i <= n; i++) {
            if (o < p + len[i] + 1) { print substr(line[i], o - p + 1); next }
            p += len[i] + 1
          } }
    ' "$D/.strtab.txt" "$D/.und_off.txt"
    rm -f "$D/.symtab.bin" "$D/.strtab.bin" "$D/.strtab.txt" "$D/.und_off.txt"
}

UND=$D/.ksu_und.txt
if [ -f "$BEST.und" ]; then
    cp "$BEST.und" "$UND"
    say "未定义符号清单: $(basename "$BEST").und ($(wc -l < "$UND") 个)"
else
    say "解析 $(basename "$BEST") 的未定义符号"
    list_und "$BEST" > "$UND" || { bad "无法解析 LKM 符号表"; exit 1; }
    say "LKM 未定义符号 $(grep -c . "$UND") 个"
fi
grep -q -E '^(ELF_BAD|NO_SYMTAB)$' "$UND" && { bad "LKM 符号表无效"; exit 1; }
NU=$(grep -c . "$UND")
[ "$NU" -gt 0 ] || { bad "LKM 未定义符号清单为空"; exit 1; }

MISS=$D/.ksu_missing.txt
awk 'NR==FNR{u[$1]=1;next} ($1 in u){f[$1]=1} END{for(k in u) if(!(k in f)) print k}' "$UND" "$H/syms.txt" > "$MISS"
NM=$(grep -c . "$MISS")
if [ "$NM" -gt 0 ]; then
    bad "符号表缺少 $NM 个 LKM 需要的符号（前 10 个）:"
    head -10 "$MISS" | sed 's/^/      /'
    bad "请在 PC 上运行 tools/update-kernelsu.py 重新生成 syms.txt，然后重跑。未 plant，无需重启。"
    exit 5
fi
ok "符号覆盖完整（$NU/$NU）"
rm -f "$MISS"

# 就位: exploit 写死读 $H/ksu.ko 与 $H/syms_min.txt
if [ "$BEST" != "$H/ksu.ko" ]; then
    cp -f "$BEST" "$H/ksu.ko.tmp" && mv -f "$H/ksu.ko.tmp" "$H/ksu.ko"
fi
if ! cmp -s "$H/syms.txt" "$H/syms_min.txt"; then
    cp -f "$H/syms.txt" "$H/syms_min.txt.tmp" && mv -f "$H/syms_min.txt.tmp" "$H/syms_min.txt"
fi

# ---- 2. 已经 root 就跳过 plant（此时 plant 标记与本流程无关）----
HAVE_ROOT=0
if [ "$(id -u)" = 0 ]; then
    HAVE_ROOT=1
elif command -v su >/dev/null 2>&1 && su -c id 2>/dev/null | grep -q 'uid=0(root)'; then
    HAVE_ROOT=1
fi

if [ "$HAVE_ROOT" = 1 ]; then
    ok "本 boot 已有 root，跳过 plant"
else
    # ---- 3. 没有 root，才需要防止重复 plant ----
    if [ -f "$MARK" ] && [ "$(cat "$MARK" 2>/dev/null)" = "$BOOT" ]; then
        bad "本 boot 已经跑过 plant 但没拿到 root（marker 存在）。"
        bad "不允许重复 plant —— 必须重启手机后再试。"
        exit 2
    fi

    # ---- 4. 跑 plant ----
    echo "$BOOT" > "$MARK"
    say "开始 plant（通常几秒到几分钟，最长等 600 秒）"
    export CVE98260_HOME=$H
    # stdbuf -oL：强制行缓冲。否则输出到管道时是 4KB 块缓冲，
    # 终端会长时间一片空白，看起来像卡死。
    PLANT_LOG=$D/pudding-plant.log
    : > "$PLANT_LOG"
    # exploit 输出重定向到文件：PARKED 的子进程会一直活着，若它继承 adb
    # shell 的 stdout，Termux 入口会永远等不到 adb 返回（即使 root 已就绪）。
    if command -v stdbuf >/dev/null 2>&1; then
        stdbuf -oL -eL "$BIN" fake > "$PLANT_LOG" 2>&1 &
    else
        "$BIN" fake > "$PLANT_LOG" 2>&1 &
    fi
    PLANT_PID=$!
    WAITED=0
    PLANT_RUNNING=0
    while kill -0 "$PLANT_PID" 2>/dev/null; do
        # 有 plant 未命中时 exploit 会 PARKED 并一直不退出，但 root 与
        # KernelSU 往往已经就绪。不要 kill 它，继续后面的加冕与验收。
        if command -v su >/dev/null 2>&1 && su -c id 2>/dev/null | grep -q 'uid=0(root)'; then
            ok "检测到 root 已可用（exploit 仍在后台持有僵尸，不要 kill）"
            PLANT_RUNNING=1
            break
        fi
        if [ "$WAITED" -ge 600 ]; then
            bad "plant 超过 600 秒仍未结束，很可能已 PARKED"
            bad "不要 kill 进程！它持有僵尸，kill 会导致内核 panic。"
            bad "请重启手机。"
            exit 4
        fi
        sleep 5
        WAITED=$((WAITED + 5))
        if [ $((WAITED % 30)) -eq 0 ]; then
            say "  ... plant 运行中 ${WAITED}s"
        fi
    done
    if [ "$PLANT_RUNNING" = 1 ]; then
        RC="running"
    else
        wait "$PLANT_PID"
        RC=$?
    fi
    echo "----- plant 输出（$PLANT_LOG）-----"
    cat "$PLANT_LOG" 2>/dev/null
    echo "----- plant 输出结束 -----"
    # 不能只看退出码：root 是子进程拿到的，父进程自检必然失败，
    # 所以 exploit 正常成功时也可能返回 1。以真实状态为准。
    if command -v su >/dev/null 2>&1 && su -c id 2>/dev/null | grep -q 'uid=0(root)'; then
        ok "plant 成功（exploit 退出码 $RC，root 已可用）"
    else
        bad "plant 结束（退出码 $RC），但 root 仍不可用"
        bad "若上面出现 PARKED 字样，不要 kill 进程，必须重启手机。"
        exit 3
    fi
fi

# ---- 4b. ksud 与刚加载的 LKM 版本对齐（仅本次 plant 新加载时）----
# 内核模块与 ksud 通过 UAPI 版本耦合（3.3.1=uapi5, 3.3.2=uapi7），必须同版本。
# 本次 plant 加载的就是上面选中的 LKM，所以把 /data/adb/ksud 换成同版本并重跑 install。
# 若本 boot 早已 root（模块是上次加载的，版本未知），则不动 ksud，避免 uapi 错配。
if [ "$HAVE_ROOT" = 0 ] && [ -f "$H/ksud-$BESTV" ]; then
    KSUD_VER=$(su -c "/data/adb/ksud --version 2>/dev/null" | sed -n 's/^ksud \(v\{0,1\}[0-9.]*\).*/\1/p')
    if [ "v$KSUD_VER" != "v$BESTV" ]; then
        say "ksud v${KSUD_VER:-?} 与刚加载的 LKM v$BESTV 不一致，同步"
        if su -c "cp -f $H/ksud-$BESTV /data/adb/ksud.new && chmod 755 /data/adb/ksud.new && mv -f /data/adb/ksud.new /data/adb/ksud"; then
            su -c "/data/adb/ksud install" >/dev/null 2>&1
            ok "ksud 已更新到 v$BESTV"
        else
            bad "ksud 更新失败（管理器可能显示版本不匹配）"
        fi
    else
        ok "ksud 版本与 LKM 一致 (v$KSUD_VER)"
    fi
fi

# ---- 5. 重启管理器（必须，否则拿不到 driver fd）----
say "重启管理器（等待约 6 秒，这期间无输出是正常的）"
am force-stop $MANAGER >/dev/null 2>&1
sleep 1
am start -n $MANAGER/$MANAGER.ui.MainActivity >/dev/null 2>&1
sleep 5

MP=$(pidof $MANAGER)
FDLIST=""
if [ -n "$MP" ]; then
    # /proc/<pid>/fd of another app is not readable as uid 2000, so go via su
    # when it exists.  Falling back to a direct read only works if we are root.
    if su -c true 2>/dev/null; then
        FDLIST=$(su -c "ls -l /proc/$MP/fd" 2>/dev/null)
    else
        FDLIST=$(ls -l /proc/$MP/fd 2>/dev/null)
    fi
fi
if [ -n "$MP" ] && echo "$FDLIST" | grep -qi ksu_driver; then
    ok "管理器已加冕 (ksu_driver fd)"
    CROWNED=1
else
    bad "管理器未加冕（可能模块未正确加载）"
    CROWNED=0
fi

# ---- 6. SELinux 收回 ----
if su -c id 2>/dev/null | grep -q 'uid=0(root)'; then
    su -c setenforce 1 2>/dev/null
fi

# ---- 7. 验收 ----
echo
echo "================= 验收 ================="
echo -n "getenforce : "; getenforce
echo -n "su -c id   : "; su -c id 2>/dev/null || echo "(su 不可用)"
echo -n "manager    : "; [ "$CROWNED" = 1 ] && echo "CROWNED" || echo "NOT_CROWNED"
echo -n "module     : "; grep kernelsu /proc/modules 2>/dev/null || echo "(none)"
echo "========================================"
echo
if [ "$CROWNED" = 1 ]; then
    ok "完成。root 与 KernelSU 均可用，重启后失效。"
    exit 0
else
    bad "root 可用但管理器未加冕。"
    bad "试: am force-stop $MANAGER && am start -n $MANAGER/$MANAGER.ui.MainActivity"
    exit 4
fi
