package dev.arborsm.puddingroot.adb

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/**
 * 本机 adb 客户端：以 uid 2000 (shell) 身份在本机执行命令。
 *
 * 无线调试分两步，两个端口互不相干：
 *  - 配对：一次性，端口只在「使用配对码配对设备」对话框打开期间有效；
 *  - 连接：每次开关无线调试端口都会变，用 mDNS `_adb-tls-connect._tcp` 自动发现。
 *
 * adb 密钥对持久化在 filesDir/adb/。换密钥就要重新配对，所以一旦生成就不再动它。
 */
class LocalAdb(private val ctx: Context) : AbsAdbConnectionManager() {
    private val dir = File(ctx.filesDir, "adb").apply { mkdirs() }
    private val keyFile = File(dir, "adbkey.pk8")
    private val certFile = File(dir, "adbkey.x509.pem")

    private val key: PrivateKey by lazy { loadOrGenerate().first }
    private val cert: X509Certificate by lazy { loadOrGenerate().second }

    init {
        setApi(Build.VERSION.SDK_INT)
        setHostAddress(HOST)
        setTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
    }

    override fun getPrivateKey(): PrivateKey = key
    override fun getCertificate(): Certificate = cert
    override fun getDeviceName(): String = "PuddingRoot"

    fun pairWithCode(port: Int, code: String): Boolean = pair(HOST, port, code)

    /**
     * 找到无线调试的连接端口并连接。
     * @throws AdbNotRunning     无线调试没开（mDNS 在 [timeoutMs] 内没发现服务）
     * @throws AdbUnpaired       密钥没有和这台手机配对过（含 TLS 证书被 adbd 拒绝）
     */
    fun discoverAndConnect(timeoutMs: Long, onPort: (Int) -> Unit) {
        if (isConnected) return
        val port = PortDiscovery.awaitConnectPort(ctx, onPort, timeoutMs)
            ?: throw AdbNotRunning()
        onPort(port)
        try {
            connect(port)
        } catch (e: io.github.muntashirakon.adb.AdbPairingRequiredException) {
            throw AdbUnpaired()
        } catch (e: io.github.muntashirakon.adb.AdbAuthenticationFailedException) {
            throw AdbUnpaired()
        } catch (e: javax.net.ssl.SSLException) {
            // 无线调试删除已配对设备或撤销授权后，adbd 会在 TLS 握手阶段直接拒绝证书
            throw AdbUnpaired()
        }
        if (!isConnected) throw AdbNotRunning()
    }

    enum class ProbeResult { PAIRED, UNPAIRED, UNAVAILABLE }

    /** 轻量探测本机密钥是否仍被当前无线调试信任，不执行任何命令，测完即断开。 */
    fun probePaired(timeoutMs: Long = 2_500L): ProbeResult {
        return try {
            discoverAndConnect(timeoutMs) {}
            ProbeResult.PAIRED
        } catch (_: AdbUnpaired) {
            ProbeResult.UNPAIRED
        } catch (_: Exception) {
            ProbeResult.UNAVAILABLE
        } finally {
            runCatching { disconnect() }
        }
    }

    private fun loadOrGenerate(): Pair<PrivateKey, X509Certificate> {
        if (keyFile.exists() && certFile.exists()) {
            runCatching {
                val cert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(certFile.inputStream()) as X509Certificate
                val key = KeyFactory.getInstance("RSA")
                    .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                return key to cert
            }
            // 读不出来就当没有，重新生成（之后需要重新配对）
            keyFile.delete()
            certFile.delete()
        }
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val subject = X500Name("CN=PuddingRoot")
        val builder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger(64, java.security.SecureRandom()),
            Date(now - 86_400_000L),
            Date(now + 100L * 365 * 86_400_000L),
            subject,
            rsa.public,
        )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
        builder.addExtension(
            Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth)
        )
        // 不指定 provider：Android 运行时会拒绝注册第三方 provider（"BC"），
        // 显式要求 BC 会抛 NoSuchAlgorithmException。用系统默认 provider 签名即可。
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(rsa.private)
        // builder.build() 返回 holder，不是 java.security.cert.Certificate，要经 JcaX509CertificateConverter 转换
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        keyFile.writeBytes(rsa.private.encoded)
        certFile.writeBytes(cert.encoded)
        return rsa.private to cert
    }

    companion object {
        const val HOST = "127.0.0.1"
    }
}

class AdbNotRunning : Exception("wireless debugging is not running")
class AdbUnpaired : Exception("adb key is not paired with this device")
