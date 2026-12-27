package app.mystery0.ims.tensor.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val ALIAS = "app.mystery0.ims.tensor.ai.credentials.v1"

private val credentialJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
private class Credentials(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val stream: Boolean,
    val confirmed: String?,
    val lookupMode: String = AiLookupLimitMode.RECOMMENDED.name,
    val maxRequests: Int = AiLookupLimits.DEFAULT_MAX_REQUESTS,
    val maxTools: Int = AiLookupLimits.DEFAULT_MAX_TOOLS,
    val maxOutputKiB: Int = AiLookupLimits.DEFAULT_MAX_OUTPUT_KIB,
)

internal interface CredentialStorage {
    fun bytes(): ByteArray
    fun replace(bytes: ByteArray)
    fun delete()
}

private class AtomicCredentials(context: Context) : CredentialStorage {
    private val file = AtomicFile(File(context.noBackupFilesDir, "tensorims_ai_credentials.v1"))
    override fun delete() = file.delete()
    override fun bytes(): ByteArray = file.readFully()
    override fun replace(bytes: ByteArray) {
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

}

private fun androidKey(create: Boolean, replace: Boolean = false): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    if (!replace) (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
    check(create)
    val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
    return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply { init(spec) }.generateKey()
}
/** 在 IO 线程调用。没有配置时不生成密钥，也不提供隐式默认端点。 */
class AiProviderRepository internal constructor(
    private val file: CredentialStorage,
    packageName: String,
    private val replaceInvalidKey: (() -> SecretKey)? = null,
    private val secret: (Boolean) -> SecretKey,
) {
    internal constructor(context: Context) : this(
        AtomicCredentials(context), context.packageName,
        replaceInvalidKey = { androidKey(create = true, replace = true) },
        secret = { androidKey(create = it) },
    )
    private val aad = "$ALIAS:$packageName".toByteArray()

    private fun read(): Credentials? {
        val bytes = try { file.bytes() } catch (_: java.io.FileNotFoundException) { return null }
        require(bytes.size in 28..65536)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(false), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(aad)
        return credentialJson.decodeFromString<Credentials>(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString())
    }

    private fun write(config: AiProviderConfig, consent: String?) {
        val limits = config.lookupLimits
        val value = Credentials(
            config.baseUrl, config.apiKey, config.modelId, config.stream, consent,
            limits.mode.name, limits.maxRequests, limits.maxTools, limits.maxOutputKiB,
        )
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            cipher.init(Cipher.ENCRYPT_MODE, secret(true))
        } catch (e: java.security.GeneralSecurityException) {
            // 永久失效的别名仍可能返回密钥句柄。仅显式保存时允许用同名新密钥替换。
            if (!config.explicitKey || replaceInvalidKey == null ||
                (e !is InvalidKeyException && e !is UnrecoverableKeyException)) throw e
            cipher.init(Cipher.ENCRYPT_MODE, replaceInvalidKey())
        }
        cipher.updateAAD(aad)
        check(cipher.iv.size == 12)
        val bytes = cipher.iv + cipher.doFinal(credentialJson.encodeToString(value).toByteArray())
        file.replace(bytes)
    }

    // 读取、隐式复用及确认始终严格校验。显式替换时，旧记录不可解密就不继承密钥或知情确认。
    private inline fun <T> previous(explicitKey: Boolean, readOld: () -> T?): T? = try {
        readOld()
    } catch (e: Exception) {
        if (!explicitKey || e is java.util.concurrent.CancellationException) throw e
        null
    }

    @Synchronized fun load(): AiProviderConfig? = read()?.let {
        val endpoint = AiEndpointValidator.validateAndNormalize(it.baseUrl)
        check(endpoint.baseUrl == it.baseUrl)
        val limits = AiLookupLimits(AiLookupLimitMode.valueOf(it.lookupMode), it.maxRequests, it.maxTools, it.maxOutputKiB)
        AiProviderConfig(endpoint, it.model, it.apiKey, it.stream, lookupLimits = limits)
    }

    /** 保存、测试连接都用同一入口。null 表示沿用同地址密钥，空串表示显式清除。 */
    @Synchronized fun prepare(
        rawBaseUrl: String,
        model: String,
        newKey: String? = null,
        stream: Boolean = true,
        cleartextConfirmed: Boolean = false,
        lookupLimits: AiLookupLimits = AiLookupLimits.RECOMMENDED,
    ): AiProviderConfig {
        val endpoint = AiEndpointValidator.validateAndNormalize(rawBaseUrl)
        val saved = previous(newKey != null) { load() }
        val old = saved?.takeIf { it.baseUrl == endpoint.baseUrl }
        // 防止设置表单把旧输入框原样带到另一地址，无论点击的是测试还是保存。
        require(old != null || newKey.isNullOrEmpty() || newKey != saved?.apiKey) { "Key belongs to another endpoint" }
        val key = newKey ?: old?.apiKey.orEmpty()
        require(!endpoint.requiresKeyWarning(key) || cleartextConfirmed || old?.apiKey == key)
        return AiProviderConfig(endpoint, model.trim(), key, stream, explicitKey = newKey != null, lookupLimits = lookupLimits)
    }

    @Synchronized internal fun save(config: AiProviderConfig) {
        require(config.modelId.isNotBlank())
        val old = previous(config.explicitKey) { read() }
        write(config, old?.confirmed?.takeIf { it == config.providerSessionFingerprint })
    }

    @Synchronized fun isConfirmed(config: AiProviderConfig) = read()?.confirmed == config.providerSessionFingerprint

    @Synchronized fun confirm(fingerprint: String) {
        val current = requireNotNull(load())
        require(fingerprint == current.providerSessionFingerprint)
        write(current, fingerprint)
    }

    @Synchronized internal fun clear() = file.delete()
}
