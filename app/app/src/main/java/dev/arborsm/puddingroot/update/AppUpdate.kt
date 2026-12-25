package dev.arborsm.puddingroot.update

import android.content.Context
import dev.arborsm.puddingroot.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 从 GitHub Releases 检查并下载「布丁 Root」自身的新版本发布包。
 *
 * 直接查询仓库的 latest release，自动在资产中搜寻 APK 文件并校验包名与摘要（如有）。
 */
object AppUpdate {
    private const val API = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest"
    private const val USER_AGENT = "pudding-root/${BuildConfig.VERSION_NAME}"
    private const val MAX_JSON = 1 shl 20
    private const val MAX_APK = 120L * 1024 * 1024

    data class Release(
        val version: String,
        val tagName: String,
        val notes: String,
        val htmlUrl: String,
        val apkName: String,
        val apkUrl: String,
        val apkSize: Long,
        val sha256: String?,
    )

    sealed interface CheckResult {
        data class UpdateAvailable(val release: Release) : CheckResult
        data class UpToDate(val latestVersion: String?) : CheckResult
    }

    /** 检查是否有比当前 [BuildConfig.VERSION_NAME] 更高版本的发布包。 */
    @Throws(IOException::class)
    fun checkLatest(): CheckResult {
        val conn = open(API)
        val text = try {
            val code = conn.responseCode
            if (code == 404) {
                // 仓库尚未发布任何 Release
                return CheckResult.UpToDate(null)
            }
            if (code !in 200..299) {
                throw IOException("检查更新失败（HTTP $code）")
            }
            conn.inputStream.bufferedReader().use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(8192)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    sb.append(buf, 0, n)
                    if (sb.length > MAX_JSON) throw IOException("发布信息过大")
                }
                sb.toString()
            }
        } finally {
            conn.disconnect()
        }

        val json = JSONObject(text)
        val tag = json.optString("tag_name").trim()
        val remoteVer = tag.removePrefix("v").removePrefix("V")
        if (remoteVer.isEmpty()) return CheckResult.UpToDate(null)

        if (!isNewer(remoteVer, BuildConfig.VERSION_NAME)) {
            return CheckResult.UpToDate(remoteVer)
        }

        val assets = json.optJSONArray("assets")
            ?: throw IOException("最新版本 $tag 未包含安装包")

        val apkAsset = pickApkAsset(assets)
            ?: throw IOException("最新版本 $tag 中未找到 APK 发布包")

        val digest = apkAsset.optString("digest")
            .takeIf { it.startsWith("sha256:") }
            ?.removePrefix("sha256:")

        return CheckResult.UpdateAvailable(
            Release(
                version = remoteVer,
                tagName = tag,
                notes = json.optString("body").trim(),
                htmlUrl = json.optString("html_url").trim(),
                apkName = apkAsset.getString("name"),
                apkUrl = apkAsset.getString("browser_download_url"),
                apkSize = apkAsset.optLong("size", -1L),
                sha256 = digest,
            ),
        )
    }

    /** 下载并校验指定发布包 APK，返回缓存目录中的文件。 */
    @Throws(IOException::class)
    fun download(
        context: Context,
        release: Release,
        onProgress: (phase: String, progress: Float?) -> Unit,
    ): File {
        onProgress("正在连接下载 v${release.version}", 0f)
        val safeName = "PuddingRoot-${release.version}.apk"
        val target = File(context.cacheDir, safeName)
        val part = File(context.cacheDir, "$safeName.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val conn = open(release.apkUrl)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("下载更新包失败（HTTP $code）")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
            var read = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        read += n
                        if (read > MAX_APK) throw IOException("更新包超过大小限制")
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                        if (total > 0) {
                            val percent = (read * 100 / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress("正在下载 v${release.version}（$percent%）", percent / 100f)
                            }
                        }
                    }
                }
            }
            onProgress("正在校验更新包", 1f)
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (release.sha256 != null && !actual.equals(release.sha256, ignoreCase = true)) {
                part.delete()
                throw IOException("更新包 SHA-256 校验失败")
            }
        } finally {
            conn.disconnect()
        }

        val info = context.packageManager.getPackageArchiveInfo(part.path, 0)
        if (info == null || info.packageName != context.packageName) {
            part.delete()
            throw IOException("下载的安装包签名或包名不匹配")
        }

        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        return target
    }

    private fun pickApkAsset(assets: org.json.JSONArray): JSONObject? {
        var fallback: JSONObject? = null
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val name = item.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            if (name.contains("release", ignoreCase = true) || name.startsWith("PuddingRoot", ignoreCase = true)) {
                return item
            }
            if (fallback == null) fallback = item
        }
        return fallback
    }

    /** 按数字段逐段比较语义化版本（例如 1.0.1 > 1.0.0，1.10.0 > 1.9.0）。 */
    fun isNewer(remote: String, current: String): Boolean {
        val r = parseSegments(remote)
        val c = parseSegments(current)
        val len = maxOf(r.size, c.size)
        for (i in 0 until len) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun parseSegments(version: String): List<Int> =
        version.removePrefix("v").removePrefix("V")
            .substringBefore('-')
            .split('.')
            .map { it.toIntOrNull() ?: 0 }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/vnd.github+json")
        }
}
