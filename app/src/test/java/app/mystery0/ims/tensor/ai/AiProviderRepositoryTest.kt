package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.AEADBadTagException

class AiProviderRepositoryTest {

    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()
    private val file get() = temp.root.resolve("credentials")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val url = "https://127.0.0.1/v1"
    private val token = "fixture-secret-123456789"
    private fun repository(pkg: String = "app.mystery0.ims.tensor") = AiProviderRepository(DiskCredentials(file), pkg) { key }
    private val repo by lazy { repository() }
    private fun save() = repo.prepare(url, "model", token).also(repo::save)

    @Test
    fun emptyRepositoryHasNoDefaultProvider() {
        assertNull(repo.load())
        assertFalse(file.exists())
    }

    @Test
    fun roundTripsEncryptedCredentials() {
        save()
        assertEquals(32, key.encoded.size)
        assertFalse(file.readBytes().decodeToString().contains(token))
        val config = repository().load()!!
        assertEquals(url, config.baseUrl)
        assertEquals("model", config.modelId)
        assertEquals(token, config.apiKey)
        assertEquals(AiLookupLimits.RECOMMENDED, config.lookupLimits)
        for (limits in listOf(AiLookupLimits.custom(120, 300, 2048), AiLookupLimits.UNLIMITED)) {
            repo.save(repo.prepare(url, "model", lookupLimits = limits))
            assertEquals(limits, repository().load()!!.lookupLimits)
        }

        // 用旧版明文结构独立生成 v1 密文，避免新序列化器自动补齐字段。
        val legacy = """{"baseUrl":"$url","apiKey":"$token","model":"model","stream":true,"confirmed":null}"""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD("app.mystery0.ims.tensor.ai.credentials.v1:app.mystery0.ims.tensor".toByteArray())
        file.writeBytes(cipher.iv + cipher.doFinal(legacy.toByteArray()))
        assertEquals(AiLookupLimits.RECOMMENDED, repository().load()!!.lookupLimits)
    }

    @Test
    fun retainsKeyForEquivalentNormalizedEndpoint() {
        save()
        assertEquals(token, repo.prepare("$url/chat/completions/", "model").apiKey)
    }

    @Test
    fun invalidatesKeyWhenEndpointChanges() {
        save()
        for (address in listOf("http://127.0.0.1/v1", "https://example.org/v1", "https://127.0.0.1:8443/v1", "$url/proxy")) {
            assertFalse(repo.prepare(address, "model").hasKey)
        }
    }

    @Test
    fun rejectsStaleKeyCopiedToNewHost() {
        save()
        assertThrows(IllegalArgumentException::class.java) { repo.prepare("https://example.org", "model", token) }
        assertEquals(url, repo.load()!!.baseUrl)
    }

    @Test
    fun emptyKeyRemovesAuthorization() {
        save()
        repo.save(repo.prepare(url, "model", ""))
        assertFalse(repository().load()!!.hasKey)
    }

    @Test
    fun requiresExplicitCleartextConfirmation() {
        val address = "http://10.0.0.1"
        assertThrows(IllegalArgumentException::class.java) { repo.prepare(address, "model", token) }
        assertTrue(repo.prepare(address, "model", token, cleartextConfirmed = true).hasKey)
    }

    @Test
    fun bindsConsentToFingerprint() {
        for ((base, model, secret) in listOf(Triple("https://example.org", "model", ""), Triple(url, "other", token), Triple(url, "model", "other"))) {
            repo.clear()
            val saved = save()
            repo.confirm(saved.providerSessionFingerprint)
            assertTrue(repo.isConfirmed(saved))
            val next = repo.prepare(base, model, secret)
            repo.save(next)
            assertFalse(repo.isConfirmed(next))
            assertThrows(IllegalArgumentException::class.java) { repo.confirm(saved.providerSessionFingerprint) }
        }
    }

    @Test
    fun streamToggleKeepsFingerprint() {
        val before = save()
        repo.confirm(before.providerSessionFingerprint)
        val after = repo.prepare(url, "model", stream = false)
        repo.save(after)
        assertEquals(before.providerSessionFingerprint, after.providerSessionFingerprint)
        assertTrue(repo.isConfirmed(after))
        for (limits in listOf(AiLookupLimits.custom(100, 200, 1024), AiLookupLimits.UNLIMITED)) {
            repo.save(repo.prepare(url, "model", stream = false, lookupLimits = limits))
            val updated = repo.load()!!
            assertEquals(before.providerSessionFingerprint, updated.providerSessionFingerprint)
            assertTrue(repo.isConfirmed(updated))
        }
    }

    @Test
    fun rejectsTamperedCiphertext() {
        val originalConfig = save()
        repo.confirm(originalConfig.providerSessionFingerprint)
        val reused = repo.prepare(url, "model")
        assertThrows(AEADBadTagException::class.java) { repository("io.github.vvb2060.ims").load() }
        val original = file.readBytes()
        for (index in listOf(12, original.lastIndex)) {
            file.writeBytes(original.clone().apply { this[index] = (this[index].toInt() xor 1).toByte() })
            assertThrows(AEADBadTagException::class.java) { repo.load() }
            assertThrows(AEADBadTagException::class.java) { repo.prepare(url, "model") }
            assertThrows(AEADBadTagException::class.java) { repo.save(reused) }
        }
        for (replacement in listOf(token, "new-secret", "")) {
            file.writeBytes(original.clone().apply { this[12] = (this[12].toInt() xor 1).toByte() })
            val prepared = repo.prepare(url, "model", replacement)
            assertThrows(AEADBadTagException::class.java) { repo.load() }
            repo.save(prepared)
            val recovered = repository().load()!!
            assertEquals(replacement, recovered.apiKey)
            assertFalse(repo.isConfirmed(recovered))
        }
        file.writeBytes(byteArrayOf(1, 2))
        repo.clear()
        assertFalse(file.exists())
        assertNull(repo.load())
    }
}

internal class DiskCredentials(private val file: java.io.File) : CredentialStorage {
    override fun bytes() = file.readBytes()
    override fun replace(bytes: ByteArray) = file.writeBytes(bytes)
    override fun delete() { file.delete() }
}
