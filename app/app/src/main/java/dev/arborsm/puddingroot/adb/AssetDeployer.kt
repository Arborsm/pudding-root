package dev.arborsm.puddingroot.adb

import android.content.res.AssetManager
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * 把 APK 内置资产与手机端下载更新的 KernelSU LKM/ksud 部署到 `/data/local/tmp`（uid 2000 可写）。
 *
 * SHA-256 已经一致的文件自动跳过；`pudding-root.sh` 会从 `/data/local/tmp/cve98260-app/`
 * 自动选用版本号最高的 `kernelsu-<ver>.ko` 并同步同版本 `/data/adb/ksud`。
 */
class AssetDeployer(
    private val assets: AssetManager,
    private val shell: ShellSession,
    private val extraLkmDir: File? = null,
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

    private class DeployItem(
        val name: String,
        val remotePath: String,
        val mode: String,
        val open: () -> InputStream,
    )

    /** 部署所有资源。每个文件开始前调用一次 [onProgress]。返回实际传输的字节数。 */
    @Throws(IOException::class, InterruptedException::class)
    fun deploy(onProgress: (Progress) -> Unit): Long {
        shell.exec("mkdir -p $REMOTE_APP && chmod 777 $REMOTE_APP", 10_000) {}

        val plan = buildList {
            for (entry in ENTRIES) {
                for (name in assets.list(entry.dir).orEmpty().sorted()) {
                    val assetPath = "${entry.dir}/$name"
                    add(
                        DeployItem(
                            name = name,
                            remotePath = "${entry.remoteDir}/$name",
                            mode = entry.mode(name),
                            open = { assets.open(assetPath) },
                        ),
                    )
                }
            }
            extraLkmDir?.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".tmp") }
                ?.sortedBy { it.name }
                ?.forEach { file ->
                    add(
                        DeployItem(
                            name = file.name,
                            remotePath = "$REMOTE_APP/${file.name}",
                            mode = if (file.name.startsWith("ksud-")) "755" else "644",
                            open = { file.inputStream() },
                        ),
                    )
                }
        }

        val total = plan.size
        var sent = 0L
        for ((idx, item) in plan.withIndex()) {
            val (hash, size) = digestStream(item.open)
            val current = shell.run("sha256sum '${item.remotePath}' 2>/dev/null | cut -d' ' -f1", 15_000).out.trim()
            val skipped = current == hash
            onProgress(Progress(item.name, size, skipped, idx + 1, total))
            if (skipped) {
                shell.exec("chmod ${item.mode} '${item.remotePath}'", 10_000) {}
                continue
            }
            item.open().use { input ->
                shell.write(item.remotePath, item.mode) { readChunk(input) }
            }
            val written = shell.run("sha256sum '${item.remotePath}' 2>/dev/null | cut -d' ' -f1", 15_000).out.trim()
            if (written != hash) throw VerifyException(item.name)
            sent += size
        }
        return sent
    }

    private fun digestStream(open: () -> InputStream): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        open().use { input ->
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
