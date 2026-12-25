package dev.arborsm.puddingroot.manager

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * KernelSU 管理器不随 APK 内置：每次安装时从官方仓库拉最新 release。
 *
 * 只接受 `tiann/KernelSU` 的 release 资产；落盘前用 GitHub 资产摘要（有的话）
 * 和包名校验，避免把错误或损坏的文件交给安装器。管理器与已加载 LKM 的版本
 * 不要求一致（KernelSU 按签名识别管理器），但联网失败时安装不可用。
 */
object ManagerRelease {
    private const val API = "https://api.github.com/repos/tiann/KernelSU/releases/latest"
    private const val USER_AGENT = "pudding-root/0.1"
    private const val MAX_JSON = 1 shl 20
    private const val MAX_APK = 60L * 1024 * 1024
    private const val MANAGER_PACKAGE = "me.weishu.kernelsu"
    // Android 的 java.util.regex 不支持 (?P<name>)，这里只用按序分组
    private val APK_ASSET = Regex("""^KernelSU_v([\w.]+)_(\d+)-release\.apk$""")

    private class Asset(val version: String, val url: String, val sha256: String?)

    /** 下载并校验最新管理器 APK，返回缓存目录里的文件。[onProgress] 接收阶段文案与可选进度（0..1）。 */
    @Throws(IOException::class)
    fun download(context: Context, onProgress: (phase: String, progress: Float?) -> Unit): File {
        onProgress("获取最新发行版", null)
        val asset = latest()
        onProgress("下载 KernelSU ${asset.version}", 0f)
        val base = "KernelSU-${asset.version}.apk"
        val target = File(context.cacheDir, base)
        val part = File(context.cacheDir, "$base.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val conn = open(asset.url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("下载失败（HTTP $code）")
            val total = conn.contentLengthLong
            var read = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        read += n
                        if (read > MAX_APK) throw IOException("安装包超过 ${MAX_APK / 1024 / 1024} MB")
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                        if (total > 0) {
                            val percent = (read * 100 / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress("下载 KernelSU ${asset.version}（$percent%）", percent / 100f)
                            }
                        }
                    }
                }
            }
            onProgress("校验安装包", 1f)
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (asset.sha256 != null && actual != asset.sha256) throw IOException("下载内容校验失败")
        } finally {
            conn.disconnect()
        }
        try {
            verifyApk(context, part)
        } catch (e: IOException) {
            part.delete()
            throw e
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        return target
    }

    private fun verifyApk(context: Context, file: File) {
        val info = context.packageManager.getPackageArchiveInfo(file.path, 0)
            ?: throw IOException("下载的文件不是 APK")
        if (info.packageName != MANAGER_PACKAGE) throw IOException("发行包不是 KernelSU 管理器")
    }

    private fun latest(): Asset {
        val conn = open(API)
        val text = try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("查询最新版本失败（HTTP $code）")
            conn.inputStream.bufferedReader().use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(8192)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    sb.append(buf, 0, n)
                    if (sb.length > MAX_JSON) throw IOException("发行信息过大")
                }
                sb.toString()
            }
        } finally {
            conn.disconnect()
        }
        val assets = JSONObject(text).optJSONArray("assets") ?: throw IOException("发行版没有资产")
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            val match = APK_ASSET.matchEntire(name) ?: continue
            val digest = asset.optString("digest")
                .takeIf { it.startsWith("sha256:") }
                ?.removePrefix("sha256:")
            return Asset(match.groupValues[1], asset.getString("browser_download_url"), digest)
        }
        throw IOException("发行版里没有 KernelSU 管理器 APK")
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/vnd.github+json")
        }
}
