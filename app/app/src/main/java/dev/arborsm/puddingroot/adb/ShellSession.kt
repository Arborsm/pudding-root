package dev.arborsm.puddingroot.adb

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * 通过已连接的 adb 执行 shell 命令。
 *
 * libadb 只给原始字节流、不解析 shell v2 分包，所以用非交互的 `shell:<命令>`
 * （单路输出，stderr 用 2>&1 合并），退出码用哨兵带回：
 *
 *     (<命令>) 2>&1; echo __RC=$?
 */
class ShellSession(private val adb: LocalAdb) {

    class Result(val out: String, val rc: Int)

    class Timeout(message: String) : IOException(message)

    /** 执行一条命令并等待结束，输出一次性返回。 */
    @Throws(IOException::class, InterruptedException::class)
    fun run(cmd: String, timeoutMs: Long = 60_000): Result {
        val text = StringBuilder()
        val rc = exec(cmd, timeoutMs) { line -> text.append(line).append('\n') }
        return Result(text.toString(), rc)
    }

    /**
     * 执行命令，每读到一行调用一次 [onLine]，返回命令的退出码。
     * 超过 [timeoutMs] 抛 [Timeout]（命令本身仍在设备上运行）。
     * 超时在两次 read() 之间检查；设备端长时间不输出时 read() 会阻塞到有数据或流关闭。
     * pudding-root.sh 运行期间每隔几秒输出一行，所以实际能按时超时。
     */
    @Throws(IOException::class, InterruptedException::class)
    fun exec(cmd: String, timeoutMs: Long = 60_000, onLine: (String) -> Unit): Int =
        withStream("$SHELL_PREFIX($cmd) 2>&1; echo $RC_TAG\$?") { input, _ ->
            readLines(input, onLine, timeoutMs)
        }

    /**
     * 把数据写到设备上的 [path]：经标准输入交给设备端的 `base64 -d`，然后设置权限。
     * 只依赖 toybox 自带的 base64。[producer] 每次产出一块原始字节，返回空数组表示结束。
     * 分块编码，不需要把整个文件放进内存。
     */
    @Throws(IOException::class, InterruptedException::class)
    fun write(
        path: String,
        mode: String,
        timeoutMs: Long = 180_000,
        producer: () -> ByteArray,
    ) {
        val stream = adb.openStream("$SHELL_PREFIX base64 -d > '$path'")
        try {
            val out = stream.openOutputStream()
            val encoder = java.util.Base64.getMimeEncoder(76, "\n".toByteArray(StandardCharsets.US_ASCII))
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                if (System.currentTimeMillis() > deadline) throw Timeout("write $path timed out")
                val chunk = producer()
                if (chunk.isEmpty()) break
                out.write(encoder.encode(chunk))
            }
            out.close()
            // stdin 关闭后 base64 -d 才会结束；读到 EOF 即写入完成
            val input = stream.openInputStream()
            val buf = ByteArray(8192)
            while (true) {
                if (System.currentTimeMillis() > deadline) throw Timeout("write $path timed out")
                if (input.read(buf) < 0) break
            }
        } finally {
            runCatching { stream.close() }
        }
        val rc = exec("chmod $mode '$path'", 10_000) {}
        if (rc != 0) throw IOException("chmod $mode $path failed: rc=$rc")
    }

    /** 一次性写入 [data]。 */
    @Throws(IOException::class, InterruptedException::class)
    fun write(path: String, data: ByteArray, mode: String, timeoutMs: Long = 180_000) {
        var sent = false
        write(path, mode, timeoutMs) {
            if (sent) ByteArray(0) else { sent = true; data }
        }
    }

    /** 读取设备上文本文件的前若干行（用于状态检查）。 */
    @Throws(IOException::class, InterruptedException::class)
    fun readText(cmd: String, timeoutMs: Long = 10_000): String = run(cmd, timeoutMs).out

    /** 删除设备上的文件（不存在也算成功）。 */
    @Throws(IOException::class, InterruptedException::class)
    fun delete(path: String) {
        exec("rm -f '$path'", 10_000) {}
    }

    @Throws(IOException::class, InterruptedException::class)
    private fun <T> withStream(service: String, block: (InputStream, OutputStream) -> T): T {
        val stream = adb.openStream(service)
        try {
            return block(stream.openInputStream(), stream.openOutputStream())
        } finally {
            runCatching { stream.close() }
        }
    }

    @Throws(IOException::class)
    private fun readLines(input: InputStream, onLine: (String) -> Unit, timeoutMs: Long): Int {
        val deadline = System.currentTimeMillis() + timeoutMs
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
        var pending = ByteArray(0)
        val buf = ByteArray(64 * 1024)
        var rc: Int? = null
        while (true) {
            if (System.currentTimeMillis() > deadline) throw Timeout("shell timed out")
            val n = input.read(buf)
            if (n < 0) break
            pending += buf.copyOf(n)
            var nl = indexOf(pending, '\n'.code.toByte())
            while (nl >= 0) {
                val line = decodeLine(pending, 0, nl, decoder)
                pending = pending.copyOfRange(nl + 1, pending.size)
                if (line.startsWith(RC_TAG)) {
                    rc = line.removePrefix(RC_TAG).trim().toIntOrNull()
                    // 收到结束标记就说明命令已经退出，立刻返回。
                    // 不能等流关闭：脚本最后会拉起 KernelSU 管理器，之后 adb 的这条
                    // shell 通道不再收到关闭通知，等下去会一直卡在「运行中」。
                    return rc ?: throw IOException("bad exit code marker: $line")
                }
                onLine(line)
                nl = indexOf(pending, '\n'.code.toByte())
            }
        }
        if (pending.isNotEmpty()) {
            val last = decodeLine(pending, 0, pending.size, decoder)
            if (last.startsWith(RC_TAG)) rc = last.removePrefix(RC_TAG).trim().toIntOrNull()
            else onLine(last)
        }
        return rc ?: throw IOException("shell stream closed without exit code")
    }

    private fun decodeLine(bytes: ByteArray, from: Int, to: Int, decoder: java.nio.charset.CharsetDecoder): String {
        var end = to
        if (end > from && bytes[end - 1] == '\r'.code.toByte()) end--
        return decoder.decode(java.nio.ByteBuffer.wrap(bytes, from, end - from)).toString()
    }

    private fun indexOf(bytes: ByteArray, value: Byte): Int {
        for (i in bytes.indices) if (bytes[i] == value) return i
        return -1
    }

    @Throws(IOException::class)
    private fun drain(input: InputStream) {
        val buf = ByteArray(8192)
        while (input.read(buf) >= 0) Unit
    }

    private companion object {
        const val RC_TAG = "__RC="

        /**
         * adb 服务的名字。`shell:` 前缀不能少：openStream() 把整串文字原样当作
         * 服务名发给手机，没有前缀时手机会把命令文字当成服务名并拒绝
         *（Stream open actively rejected by remote peer）。
         */
        const val SHELL_PREFIX = "shell:"
    }
}
