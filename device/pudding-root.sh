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
# =============================================================================
set -u

D=/data/local/tmp
H=$D/cve98260-app
BIN=$D/timer-pudding
MARK=$D/.pudding_planted
MANAGER=me.weishu.kernelsu

_T0=$(date +%s)
_el() { echo "$(( $(date +%s) - _T0 ))s"; }
say()  { echo "[$(_el)] [*] $*"; }
ok()   { echo "[$(_el)] [+] $*"; }
bad()  { echo "[$(_el)] [-] $*"; }

boot_id() { cat /proc/sys/kernel/random/boot_id 2>/dev/null; }

# ---- 1. 资产 ----
say "检查资产"
[ -x "$BIN" ]              || { bad "缺少 $BIN"; exit 1; }
[ -f "$H/ksu.ko" ]         || { bad "缺少 $H/ksu.ko"; exit 1; }
[ -f "$H/syms_min.txt" ]   || { bad "缺少 $H/syms_min.txt"; exit 1; }
ok "资产齐备"

MYUID=$(id -u)
say "当前 uid=$MYUID"
[ "$MYUID" = 2000 ] || bad "警告: 不是 uid 2000，exploit 可能无效"

BOOT=$(boot_id)
say "boot_id=$BOOT"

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
