package no.nav.billettkontroll

import java.security.MessageDigest
import java.nio.ByteBuffer
import java.time.Duration
import javax.crypto.KeyGenerator
import javax.crypto.Mac

class CachingPasswordValidator(
    private val delegate: PasswordValidator,
    ttl: Duration = Duration.ofMinutes(30),
    private val nanoTime: () -> Long = System::nanoTime
) : PasswordValidator {
    private val ttlNanos = ttl.toNanos()
    private val key = KeyGenerator.getInstance("HmacSHA256").apply { init(256) }.generateKey()
    private val lock = Any()

    @Volatile
    private var cached: Entry? = null

    init {
        require(ttlNanos > 0) { "Cache TTL must be positive" }
    }

    override fun validate(username: String, password: String): Boolean {
        if (username.isBlank() || password.isBlank()) return false

        val fingerprint = fingerprint(username, password)
        if (matches(fingerprint)) return true

        return synchronized(lock) {
            if (matches(fingerprint)) return@synchronized true

            val startedAt = nanoTime()
            if (!delegate.validate(username, password)) return@synchronized false

            cached = Entry(fingerprint, startedAt)
            true
        }
    }

    private fun matches(fingerprint: ByteArray): Boolean {
        val entry = cached ?: return false
        return nanoTime() - entry.startedAt < ttlNanos &&
            MessageDigest.isEqual(entry.fingerprint, fingerprint)
    }

    private fun fingerprint(username: String, password: String): ByteArray {
        val usernameBytes = username.toByteArray(Charsets.UTF_8)
        val bytes = password.toByteArray(Charsets.UTF_8)
        return try {
            Mac.getInstance("HmacSHA256").apply {
                init(key)
                update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(usernameBytes.size).array())
                update(usernameBytes)
            }.doFinal(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private class Entry(val fingerprint: ByteArray, val startedAt: Long)
}
