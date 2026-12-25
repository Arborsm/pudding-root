package dev.arborsm.puddingroot.adb

import android.content.res.AssetManager
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * 把 APK 里的资源部署到 /data/local/tmp（uid 2000 可写的位置）。
 *
 * 设备上的目录结构和 Termux 方案完全一致，pudding-root.sh 不需要知道自己是被谁调用的：
 *   /data/local/tmp/pudding-root.sh           755
 *   /data/local/tmp/timer-pudding             755
 *   /data/local/tmp/cve98260-app/<LKM>.ko     644
 *   /data/local/tmp/cve98260-app/<LKM>.ko.und 644
 *   /data/local/tmp/cve98260-app/ksud-<ver>   755
 *   /data/local/tmp/cve98260-app/syms.txt     644
 *
 * sha256 已经一致的文件跳过，所以只有首次或升级后才需要传约 12 MB。
 */
class AssetDeployer(
    private val assets: AssetManager,
    private val shell: ShellSession,
) {
    /** 一个文件的部署进度。[skipped] 为 true 表示设备上已有相同内容，没有传输。 */
    data class Progress(
        val name: String,
        val bytes: Long,
        val skipped: Boolean,
        val index: Int,
        val total: Int,
    )

    class VerifyException(name: String) : IOException("sha256 mismatch after writing $name")

    /** 部署所有资源。每个文件开始前调用一次 [onProgress]。返回实际传输的字节数。 */
    @Throws(IOException::class, InterruptedException::class)
    fun deploy(onProgress: (Progress) -> Unit): Long {
        shell.exec("mkdir -p $REMOTE_APP && chmod 777 $REMOTE_APP", 10_000) {}
        val plan = ENTRIES.flatMap { entry ->
            assets.list(entry.dir).orEmpty().sorted().map { name -> entry to name }
        }
        val total = plan.size
        var sent = 0L
        for ((idx, item) in plan.withIndex()) {
            val (entry, name) = item
            val remote = "${entry.remoteDir}/$name"
            val mode = entry.mode(name)
            val asset = "${entry.dir}/$name"
            // APK 里的资源是压缩存放的，不能 openFd()；大小在读一遍算校验值时顺便统计
            val (hash, size) = digestAsset(asset)
            val current = shell.run("sha256sum '$remote' 2>/dev/null | cut -d' ' -f1", 15_000).out.trim()
            val skipped = current == hash
            onProgress(Progress(name, size, skipped, idx + 1, total))
            if (skipped) {
                shell.exec("chmod $mode '$remote'", 10_000) {}
                continue
            }
            val input = assets.open(asset)
            try {
                shell.write(remote, mode) { readChunk(input) }
            } finally {
                input.close()
            }
            val written = shell.run("sha256sum '$remote' 2>/dev/null | cut -d' ' -f1", 15_000).out.trim()
            if (written != hash) throw VerifyException(name)
            sent += size
        }
        return sent
    }

    /** @return (十六进制 sha256, 字节数) */
    private fun digestAsset(path: String): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        assets.open(path).use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
                size += n
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } to size
    }

    private fun readChunk(input: InputStream): ByteArray {
        val buf = ByteArray(256 * 1024)
        var n = 0
        // 读满一块或到 EOF；短读不等于结束，所以要循环
        while (n < buf.size) {
            val r = input.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        return if (n == 0) ByteArray(0) else buf.copyOf(n)
    }

    private class Entry(val dir: String, val remoteDir: String, val mode: (String) -> String)

    companion object {
        const val REMOTE_TMP = "/data/local/tmp"
        const val REMOTE_APP = "$REMOTE_TMP/cve98260-app"

        private val ENTRIES = listOf(
            Entry("root", REMOTE_TMP) { "755" },
            Entry("cve98260-app", REMOTE_APP) { name -> if (name.startsWith("ksud-")) "755" else "644" },
        )
    }
}
