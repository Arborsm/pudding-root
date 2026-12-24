#!/data/data/com.termux/files/usr/bin/python3
# =============================================================================
# 本机端口扫描器 —— 单进程非阻塞 connect
#
# 为什么需要它：
#   bash 的 /dev/tcp 是阻塞 connect，且没有超时控制。
#   Android 上有一部分端口是被 DROP（静默丢弃）而不是 RST，
#   这些端口会一直等到 TCP 重传超时，把扫描拖到几分钟。
#
# 做法：
#   一次创建一批非阻塞 socket，同时发 connect，再用 select 等可写。
#   DROP 的端口在 timeout 内不会变可写，直接丢弃，不阻塞后面。
#
# 用法：
#   python3 scan_ports.py [lo] [hi]
#   输出：空格分隔的开放端口，例： 53 5037 36051
# =============================================================================
import socket
import select
import sys

HOST = "127.0.0.1"
BATCH = 600          # 每批并发 socket 数（避免 fd 用尽）
TIMEOUT = 0.30       # 单批等待可写的时间（秒）


def scan(lo: int, hi: int):
    found = []
    for start in range(lo, hi + 1, BATCH):
        end = min(start + BATCH - 1, hi)
        socks = []
        for port in range(start, end + 1):
            s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            s.setblocking(False)
            try:
                s.connect_ex((HOST, port))
            except OSError:
                pass
            socks.append((port, s))

        pending = [s for _, s in socks]
        while pending:
            try:
                _, writable, _ = select.select([], pending, [], TIMEOUT)
            except OSError:
                break
            if not writable:
                break          # 剩下的都是 DROP，放弃这一批
            for s in writable:
                pending.remove(s)

        for port, s in socks:
            try:
                err = s.getsockopt(socket.SOL_SOCKET, socket.SO_ERROR)
            except OSError:
                err = -1
            if err == 0:
                found.append(port)
            s.close()
    return found


def main():
    lo = int(sys.argv[1]) if len(sys.argv) > 1 else 1024
    hi = int(sys.argv[2]) if len(sys.argv) > 2 else 65535
    print(" ".join(str(p) for p in scan(lo, hi)))


if __name__ == "__main__":
    main()
