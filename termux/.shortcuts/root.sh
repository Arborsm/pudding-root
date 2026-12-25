#!/data/data/com.termux/files/usr/bin/bash
# =============================================================================
# pudding 一键 root —— 自适应执行入口（在 Termux 内运行）
#
# 注意：必须用 bash，不能用 sh。
#       Termux 的 /usr/bin/sh 指向 dash，dash 不支持 /dev/tcp，
#       端口扫描会静默失败（扫不到任何端口）。
#
# 通道优先级：
#   1. 本地 adb（android-tools + 无线调试）—— 端口自动发现
#   2. Shizuku 的 rish
#
# 端口发现三层降级：
#   1. 已连接        → 直接用
#   2. 缓存端口      → 瞬间连上
#   3. python 扫描   → 实测全段 18 秒，临时端口段约 10 秒
#
# 日志：每次运行都覆盖写入 ~/pudding.log（只保留最新一次，含完整输出）
#
# 退出码：0 成功；1 两条通道都不可用；2 跑到了但没成功
# =============================================================================
export PATH="$PREFIX/bin:$PATH"
export TMPDIR="$PREFIX/tmp"
SCRIPT=/data/local/tmp/pudding-root.sh
PORTFILE="$HOME/.pudding_adb_port"
LOG="$HOME/pudding.log"
START=$(date +%s)

log() { echo "[*] $*" | tee -a "$LOG"; }
err() { echo "[-] $*" | tee -a "$LOG"; }

elapsed() { echo "$(( $(date +%s) - START ))s"; }

# 开跑：清空日志并写头
banner() {
    : > "$LOG"
    {
        echo "=============================================="
        echo " pudding 一键 root"
        echo "----------------------------------------------"
        echo " 开始时间 : $(date '+%F %T')"
        echo " boot_id  : $(cat /proc/sys/kernel/random/boot_id 2>/dev/null)"
        echo " 身份     : uid=$(id -u)"
        echo " SELinux  : $(tr -d '\0' < /proc/self/attr/current 2>/dev/null)"
        echo " 日志     : $LOG"
        echo "=============================================="
    } | tee "$LOG"
}

# 收尾：写结果与耗时
finish() {
    {
        echo "----------------------------------------------"
        echo " 结果 : $1"
        echo " 耗时 : $(elapsed)"
        echo "=============================================="
    } | tee -a "$LOG"
}

judge() {
    # 只认设备端脚本最终的成功行。不能用 CROWNED 子串：
    # 失败时的 "NOT_CROWNED" 也包含它，会把异常误判成成功。
    case "$1" in
        *"完成。root"*) return 0 ;;
        *)              return 2 ;;
    esac
}

# 当前已连上的 localhost 设备名
current_serial() {
    adb devices 2>/dev/null | awk '/^localhost:.*device$/{print $1; exit}'
}

# 并行扫一段端口（python 不可用时的兜底）
scan_range() {
    _lo=$1; _hi=$2; _w=$3
    _tmpd=$(mktemp -d 2>/dev/null) || _tmpd="$TMPDIR/scan.$$"
    mkdir -p "$_tmpd" 2>/dev/null || return 1
    _span=$(( (_hi - _lo) / _w + 1 ))
    for _i in $(seq 0 $((_w - 1))); do
        (
            _a=$((_lo + _i * _span))
            _b=$((_a + _span - 1))
            [ "$_b" -gt "$_hi" ] && _b=$_hi
            [ "$_a" -le "$_hi" ] || exit 0
            for _p in $(seq "$_a" "$_b"); do
                { exec 3<>/dev/tcp/127.0.0.1/"$_p"; } 2>/dev/null && {
                    echo "$_p" >> "$_tmpd/$_i"
                    exec 3>&-
                }
            done
        ) &
    done
    wait
    cat "$_tmpd"/* 2>/dev/null | sort -n | tr '\n' ' '
    rm -rf "$_tmpd" 2>/dev/null
}

# 扫本机端口
scan_open_ports() {
    if command -v python3 >/dev/null 2>&1 && [ -f "$HOME/scan_ports.py" ]; then
        _found=$(python3 "$HOME/scan_ports.py" 32768 60999 2>/dev/null)
        if [ -z "$_found" ]; then
            _found=$(python3 "$HOME/scan_ports.py" 1024 65535 2>/dev/null)
        fi
        echo "$_found"
        return 0
    fi
    err "没有 python3，退回 bash 扫描（会慢很多）"
    _found=$(scan_range 32768 60999 8)
    if [ -z "$_found" ]; then
        _found=$(scan_range 1024 65535 16)
    fi
    echo "$_found"
}

# 带超时的 adb connect：扫到的端口里可能有别的应用，直接 adb connect 会卡死。
# 输出保留在 _CONNECT_MSG 里（"failed to connect"/"Connection refused" 等），
# 否则连不上时日志里只剩"找不到端口"，看不出是没扫到还是连不上。
_CONNECT_MSG=""
_adb_connect_timeout() {
    if command -v timeout >/dev/null 2>&1; then
        _CONNECT_MSG=$(timeout 4 adb connect "$1" 2>&1 | tr '\n' ' ')
    else
        _CONNECT_MSG=$(adb connect "$1" 2>&1 | tr '\n' ' ')
    fi
}

# ---------------- 通道 1：本地 adb ----------------
via_adb() {
    command -v adb >/dev/null 2>&1 || { err "adb 未安装"; return 1; }
    mkdir -p "$TMPDIR" 2>/dev/null
    adb start-server >/dev/null 2>&1

    _serial=$(current_serial)

    # --- 第 2 层：缓存端口 ---
    if [ -z "$_serial" ] && [ -f "$PORTFILE" ]; then
        _port=$(tr -dc '0-9' < "$PORTFILE" 2>/dev/null)
        if [ -n "$_port" ]; then
            log "尝试缓存端口 $_port"
            _adb_connect_timeout "localhost:$_port"
            sleep 1
            _serial=$(current_serial)
            [ -z "$_serial" ] && { err "缓存端口 $_port 失效: $_CONNECT_MSG"; rm -f "$PORTFILE"; }
        fi
    fi

    # --- 第 3 层：全端口扫描 ---
    if [ -z "$_serial" ]; then
        log "扫描本机端口（约 10 秒）..."
        _open=$(scan_open_ports)
        log "发现监听端口:$_open"
        for p in $_open; do
            case "$p" in
                5037) continue ;;   # 自己的 adb server
            esac
            _adb_connect_timeout "localhost:$p"
            sleep 1
            if current_serial | grep -q "^localhost:$p$"; then
                _serial="localhost:$p"
                echo "$p" > "$PORTFILE"
                log "命中 adb 端口 $p（已缓存）"
                break
            fi
            case "$_CONNECT_MSG" in
                *"failed to connect to"*|*"cannot connect"*|*"Connection refused"*)
                    err "connect localhost:$p -> $_CONNECT_MSG"
                    ;;
            esac
            adb disconnect "localhost:$p" >/dev/null 2>&1
        done
    fi

    if [ -z "$_serial" ]; then
        # Termux 读不到 adbd 的日志，分不清是「端口没在监听」还是「握手不过」。
        # 握手不过的常见原因：本机 adb 密钥没有和无线调试配对（撤销过调试授权会清掉配对）。
        err "adb 通道：没有可用的无线调试端口"
        err "  1) 关闭再打开一次无线调试，等 3 秒后重跑"
        err "  2) 仍失败则重新配对：开发者选项 → 无线调试 → 使用配对码配对设备，"
        err "     在 Termux 执行 adb pair localhost:<配对码对话框里的端口> <配对码> 后重跑"
        return 1
    fi

    log "adb 通道就绪：$_serial"
    adb -s "$_serial" shell sh "$SCRIPT" 2>&1 | tee -a "$LOG"
    judge "$(cat "$LOG" 2>/dev/null)" && return 0
    return 2
}

# ---------------- 通道 2：Shizuku rish ----------------
via_rish() {
    [ -x "$HOME/rish" ] || { err "rish 不存在"; return 1; }
    export RISH_APPLICATION_ID=com.termux
    _rish_out=$(printf 'sh %s\nexit\n' "$SCRIPT" | timeout 20 "$HOME/rish" 2>&1)
    echo "$_rish_out" | tee -a "$LOG"
    # rish 没能把命令交给 Shizuku 时（Shizuku 没运行、被省电策略拦住）会打印
    # Request timeout 之类的提示并正常退出，脚本根本没被执行。这种情况是通道
    # 不可用，不能报成"已执行但未达成 root"。
    case "$_rish_out" in
        *"Request timeout"*|*"Shizuku"*is*not*running*|*"failed to connect"*|*"Connection refused"*)
            err "rish 通道不可用：Shizuku 未运行或被系统拦截"
            return 1
            ;;
    esac
    judge "$(cat "$LOG" 2>/dev/null)" && return 0
    return 2
}

# ---------------- 主流程 ----------------
# 只有「通道不可用」(rc=1) 才回退到另一条通道。
# 若通道可用但脚本本身没成功 (rc=2)，换通道没有意义，直接退出，
# 避免同一个脚本被执行两次。
banner

via_adb
_adb_rc=$?
if [ "$_adb_rc" = 0 ]; then
    finish "成功（经 adb）"
    exit 0
fi
if [ "$_adb_rc" = 2 ]; then
    err "adb 通道执行完成，但未达成 root（见上方输出）"
    finish "失败：脚本已执行但未达成 root（经 adb）"
    exit 2
fi
echo

via_rish
_rish_rc=$?
if [ "$_rish_rc" = 0 ]; then
    finish "成功（经 Shizuku）"
    exit 0
fi
if [ "$_rish_rc" = 2 ]; then
    err "Shizuku 通道执行完成，但未达成 root（见上方输出）"
    finish "失败：脚本已执行但未达成 root（经 Shizuku）"
    exit 2
fi
echo

err "两条通道都不可用。"
err "  adb  : 无线调试是否开启？端口是否扫描到？"
err "  rish : Shizuku 是否在运行？"
finish "失败：两条通道都不可用"
exit 1
