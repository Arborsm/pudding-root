package dev.arborsm.puddingroot.manager

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.TreeSet
import java.util.zip.ZipFile

/**
 * 手机端 KernelSU 一体化更新（管理器 APK + 同版本 LKM 内核模块 + ksud）。
 *
 * 从 `tiann/KernelSU` 官方最新 Release 拉取：
 * 1. `KernelSU_v<ver>_<code>-release.apk`（校验 SHA-256 与包名后交给系统安装器）
 * 2. `lkm-aarch64-android16-6.12_kernelsu.ko` 与 APK 内的 `lib/arm64-v8a/libksud.so`
 * 3. 解析 LKM 的 ELF64 未定义符号，对照内置本机全量 `syms.txt` 做覆盖校验：
 *    - 完整覆盖：写入 `filesDir/ksu-lkm/`，下次获取 Root 时由 AssetDeployer 自动部署，
 *      `pudding-root.sh` 会自动选用最高版本 LKM 并同步同版本 `/data/adb/ksud`。
 *    - 存在本内核缺失符号：安全拦截不落盘，继续沿用旧版 LKM，不影响安装管理器 APK。
 */
object ManagerRelease {
    private const val API = "https://api.github.com/repos/tiann/KernelSU/releases/latest"
    private const val USER_AGENT = "pudding-root/1.0"
    private const val MAX_JSON = 1 shl 20
    private const val MAX_APK = 60L * 1024 * 1024
    private const val MAX_LKM = 16L * 1024 * 1024
    private const val MANAGER_PACKAGE = "me.weishu.kernelsu"
    private const val LKM_DIR_NAME = "ksu-lkm"
    private const val BUNDLED_DIR = "cve98260-app"
    private const val SYMS_ASSET = "$BUNDLED_DIR/syms.txt"

    private val APK_ASSET = Regex("""^KernelSU_v([\w.]+)_(\d+)-release\.apk$""")
    private val LKM_ASSET = Regex("""^lkm-aarch64-android16-6\.12_kernelsu\.ko$""")
    private val KO_FILE = Regex("""^kernelsu-([\w.]+)\.ko$""")

    private class Asset(val url: String, val sha256: String?)
    private class ReleaseBundle(val version: String, val apk: Asset, val lkm: Asset?)

    data class CheckResult(
        val latestVersion: String,
        val currentLkmVersion: String,
        val managerVersion: String?,
        val hasUpdate: Boolean,
        val hasLkmAsset: Boolean,
    )

    data class DownloadResult(
        val apk: File,
        val version: String,
        val lkmUpdated: Boolean,
        val notice: String? = null,
    )

    /** 查询 tiann/KernelSU 最新发行版，比对当前 LKM 与已安装管理器版本。 */
    @Throws(IOException::class)
    fun checkLatest(context: Context, installedManagerVersion: String?): CheckResult {
        val bundle = latest()
        val currentLkm = activeLkmVersion(context)
        val cleanMgr = installedManagerVersion?.removePrefix("v")?.takeWhile { it.isDigit() || it == '.' }
        val lkmOutdated = bundle.lkm != null && compareVersions(bundle.version, currentLkm) > 0
        val mgrOutdated = cleanMgr.isNullOrBlank() || compareVersions(bundle.version, cleanMgr) > 0
        return CheckResult(
            latestVersion = bundle.version,
            currentLkmVersion = currentLkm,
            managerVersion = installedManagerVersion,
            hasUpdate = lkmOutdated || mgrOutdated,
            hasLkmAsset = bundle.lkm != null,
        )
    }

    fun lkmOverrideDir(context: Context): File = File(context.filesDir, LKM_DIR_NAME)

    /** 当前实际会启用的最高 KernelSU LKM 版本（综合内置 assets 与手机端已下载更新）。 */
    fun activeLkmVersion(context: Context): String {
        var best = "3.3.2"
        val names = buildList {
            context.assets.list(BUNDLED_DIR)?.let { addAll(it) }
            lkmOverrideDir(context).list()?.let { addAll(it) }
        }
        for (name in names) {
            val ver = KO_FILE.matchEntire(name)?.groupValues?.getOrNull(1) ?: continue
            if (compareVersions(ver, best) > 0) best = ver
        }
        return best
    }

    /**
     * 下载并校验最新 KernelSU 管理器 APK，并同步在手机端更新适配的 LKM 与 ksud。
     */
    @Throws(IOException::class)
    fun download(context: Context, onProgress: (phase: String, progress: Float?) -> Unit): DownloadResult {
        onProgress("查询最新发行版", null)
        val bundle = latest()

        val apkBase = "KernelSU-${bundle.version}.apk"
        val apkTarget = File(context.cacheDir, apkBase)
        val apkPart = File(context.cacheDir, "$apkBase.part")
        downloadFile(
            url = bundle.apk.url,
            expectedSha256 = bundle.apk.sha256,
            maxBytes = MAX_APK,
            dest = apkPart,
        ) { pct ->
            onProgress("下载管理器 v${bundle.version}（$pct%）", pct / 100f * 0.72f)
        }
        onProgress("校验管理器安装包", 0.74f)
        try {
            verifyApk(context, apkPart)
        } catch (e: IOException) {
            apkPart.delete()
            throw e
        }
        if (apkTarget.exists()) apkTarget.delete()
        if (!apkPart.renameTo(apkTarget)) {
            apkPart.copyTo(apkTarget, overwrite = true)
            apkPart.delete()
        }

        // 同步更新同版本 LKM 内核模块与 ksud（纯手机端完成，无需电脑）
        val currentLkm = activeLkmVersion(context)
        var lkmUpdated = false
        var notice: String? = null
        val lkmAsset = bundle.lkm
        if (lkmAsset != null && compareVersions(bundle.version, currentLkm) > 0) {
            val lkmOutcome = runCatching {
                syncLkmAndKsud(
                    context = context,
                    version = bundle.version,
                    lkmAsset = lkmAsset,
                    apkFile = apkTarget,
                    onProgress = onProgress,
                )
            }
            lkmOutcome.onSuccess { missing ->
                if (missing.isEmpty()) {
                    lkmUpdated = true
                    notice = "LKM 与 ksud 已同步更新至 v${bundle.version}"
                } else {
                    notice = "LKM v${bundle.version} 缺少 ${missing.size} 个内核符号，继续使用 v$currentLkm"
                }
            }.onFailure { e ->
                notice = "LKM 同步跳过（${e.message ?: "下载失败"}），继续使用 v$currentLkm"
            }
        }

        onProgress("准备安装", 1f)
        return DownloadResult(
            apk = apkTarget,
            version = bundle.version,
            lkmUpdated = lkmUpdated,
            notice = notice,
        )
    }

    /**
     * 下载 LKM、从 APK 提取同版本 ksud、解析 ELF64 未定义符号并与内置 syms.txt 核对。
     * @return 缺失符号列表；为空表示校验全部通过并已落盘。
     */
    private fun syncLkmAndKsud(
        context: Context,
        version: String,
        lkmAsset: Asset,
        apkFile: File,
        onProgress: (phase: String, progress: Float?) -> Unit,
    ): List<String> {
        val koPart = File(context.cacheDir, "kernelsu-$version.ko.part")
        try {
            downloadFile(
                url = lkmAsset.url,
                expectedSha256 = lkmAsset.sha256,
                maxBytes = MAX_LKM,
                dest = koPart,
            ) { pct ->
                onProgress("下载 LKM v$version（$pct%）", 0.75f + pct / 100f * 0.15f)
            }

            onProgress("校验 LKM 内核符号", 0.92f)
            val koBytes = koPart.readBytes()
            val und = parseElf64UndefinedSymbols(koBytes)
            if (und.isEmpty()) throw IOException("LKM 符号表为空")

            val missing = findMissingSymbols(context, und)
            if (missing.isNotEmpty()) return missing

            onProgress("提取同版本 ksud", 0.96f)
            val ksudBytes = ZipFile(apkFile).use { zip ->
                val entry = zip.getEntry("lib/arm64-v8a/libksud.so")
                    ?: throw IOException("APK 内缺少 arm64-v8a libksud.so")
                zip.getInputStream(entry).use { it.readBytes() }
            }

            val dir = lkmOverrideDir(context).apply { mkdirs() }
            writeAtomically(File(dir, "kernelsu-$version.ko"), koBytes)
            writeAtomically(
                File(dir, "kernelsu-$version.ko.und"),
                (und.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8),
            )
            writeAtomically(File(dir, "ksud-$version"), ksudBytes)

            // 清理旧的已下载缓存版本（保留 APK 内置基线作为兜底）
            dir.listFiles()?.forEach { f ->
                val keep = f.name == "kernelsu-$version.ko" ||
                    f.name == "kernelsu-$version.ko.und" ||
                    f.name == "ksud-$version"
                if (!keep) f.delete()
            }
            return emptyList()
        } finally {
            koPart.delete()
        }
    }

    /**
     * 解析 ELF64 LE 可重定位目标文件（.ko）`.symtab` 中所有 `SHN_UNDEF` 且具名的符号。
     * 与 `pudding-root.sh` 的 `list_und` 保持完全一致。
     */
    internal fun parseElf64UndefinedSymbols(ko: ByteArray): List<String> {
        if (ko.size < 64 ||
            ko[0] != 0x7F.toByte() ||
            ko[1] != 'E'.code.toByte() ||
            ko[2] != 'L'.code.toByte() ||
            ko[3] != 'F'.code.toByte() ||
            ko[4] != 2.toByte() ||
            ko[5] != 1.toByte()
        ) {
            throw IOException("不是有效的 ELF64 LE 模块")
        }
        val buf = ByteBuffer.wrap(ko).order(ByteOrder.LITTLE_ENDIAN)
        val shoff = buf.getLong(0x28)
        val shentsize = buf.getShort(0x3A).toInt() and 0xFFFF
        val shnum = buf.getShort(0x3C).toInt() and 0xFFFF
        if (shoff <= 0 || shentsize < 64 || shnum <= 0 || shoff + shnum.toLong() * shentsize > ko.size) {
            throw IOException("ELF 节表头损坏")
        }

        var symOff = -1L
        var symSize = 0L
        var symLink = -1
        for (i in 0 until shnum) {
            val o = (shoff + i.toLong() * shentsize).toInt()
            val shType = buf.getInt(o + 4)
            if (shType == 2) { // SHT_SYMTAB
                symOff = buf.getLong(o + 24)
                symSize = buf.getLong(o + 32)
                symLink = buf.getInt(o + 40)
                break
            }
        }
        if (symOff < 0 || symSize <= 0 || symLink !in 0 until shnum) {
            throw IOException("LKM 缺少 .symtab")
        }
        val strHdr = (shoff + symLink.toLong() * shentsize).toInt()
        val strOff = buf.getLong(strHdr + 24).toInt()
        val strSize = buf.getLong(strHdr + 32).toInt()
        if (strOff < 0 || strSize <= 0 || strOff + strSize > ko.size) {
            throw IOException("LKM 缺少 .strtab")
        }

        val names = TreeSet<String>()
        val count = (symSize / 24L).toInt()
        for (i in 1 until count) {
            val e = (symOff + i.toLong() * 24L).toInt()
            if (e + 24 > ko.size) break
            val nameOff = buf.getInt(e)
            val shndx = buf.getShort(e + 6).toInt() and 0xFFFF
            if (shndx == 0 && nameOff > 0) {
                val start = strOff + nameOff
                if (start < ko.size) {
                    var end = start
                    while (end < ko.size && ko[end] != 0.toByte()) end++
                    if (end > start) {
                        names += String(ko, start, end - start, Charsets.UTF_8)
                    }
                }
            }
        }
        return names.toList()
    }

    /** 流式扫描内置完整 kallsyms（126k+ 行），仅保留未命中集合以最小化内存占用。 */
    private fun findMissingSymbols(context: Context, required: List<String>): List<String> {
        val missing = required.toMutableSet()
        context.assets.open(SYMS_ASSET).bufferedReader().use { reader ->
            while (missing.isNotEmpty()) {
                val line = reader.readLine() ?: break
                val trimmed = line.trimStart()
                if (trimmed.isEmpty()) continue
                val sep = trimmed.indexOfFirst { it == ' ' || it == '\t' }
                val sym = if (sep > 0) trimmed.substring(0, sep) else trimmed
                missing.remove(sym)
            }
        }
        return missing.sorted()
    }

    private fun writeAtomically(dest: File, data: ByteArray) {
        val tmp = File(dest.parentFile, "${dest.name}.tmp")
        tmp.writeBytes(data)
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    private fun downloadFile(
        url: String,
        expectedSha256: String?,
        maxBytes: Long,
        dest: File,
        onPercent: (Int) -> Unit,
    ) {
        val digest = MessageDigest.getInstance("SHA-256")
        val conn = open(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("下载失败（HTTP $code）")
            val total = conn.contentLengthLong
            var read = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        read += n
                        if (read > maxBytes) throw IOException("文件超过大小限制")
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                        if (total > 0) {
                            val pct = (read * 100 / total).toInt().coerceIn(0, 100)
                            if (pct != lastPercent) {
                                lastPercent = pct
                                onPercent(pct)
                            }
                        }
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha256 != null && !actual.equals(expectedSha256, ignoreCase = true)) {
                throw IOException("文件 SHA-256 校验失败")
            }
        } catch (e: IOException) {
            dest.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private fun verifyApk(context: Context, file: File) {
        val info = context.packageManager.getPackageArchiveInfo(file.path, 0)
            ?: throw IOException("下载的文件不是 APK")
        if (info.packageName != MANAGER_PACKAGE) throw IOException("发行包不是 KernelSU 管理器")
    }

    private fun latest(): ReleaseBundle {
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
        val root = JSONObject(text)
        val assets = root.optJSONArray("assets") ?: throw IOException("发行版没有资产")
        var apkVer: String? = null
        var apkAsset: Asset? = null
        var lkmAsset: Asset? = null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            val digest = asset.optString("digest")
                .takeIf { it.startsWith("sha256:") }
                ?.removePrefix("sha256:")
            val url = asset.optString("browser_download_url")
            if (url.isBlank()) continue

            val apkMatch = APK_ASSET.matchEntire(name)
            if (apkMatch != null && apkAsset == null) {
                apkVer = apkMatch.groupValues[1]
                apkAsset = Asset(url, digest)
                continue
            }
            if (LKM_ASSET.matches(name) && lkmAsset == null) {
                lkmAsset = Asset(url, digest)
            }
        }
        val finalApk = apkAsset ?: throw IOException("发行版里没有 KernelSU 管理器 APK")
        val finalVer = apkVer ?: root.optString("tag_name").removePrefix("v")
        return ReleaseBundle(version = finalVer, apk = finalApk, lkm = lkmAsset)
    }

    internal fun compareVersions(a: String, b: String): Int {
        val pa = a.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        val max = maxOf(pa.size, pb.size)
        for (i in 0 until max) {
            val d = pa.getOrElse(i) { 0 } - pb.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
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
