package no.nav.billettkontroll

import net.logstash.logback.argument.StructuredArguments.kv
import org.slf4j.LoggerFactory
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
    private val logger = LoggerFactory.getLogger(javaClass)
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
        if (matches(username, fingerprint)) return true

        return synchronized(lock) {
            if (matches(username, fingerprint)) return@synchronized true

            val startedAt = nanoTime()
            if (!delegate.validate(username, password)) return@synchronized false

            cached = Entry(fingerprint, startedAt)
            true
        }
    }

    private fun matches(username: String, fingerprint: ByteArray): Boolean {
        val entry = cached ?: return false
        val ageNanos = nanoTime() - entry.startedAt
        if (ageNanos >= ttlNanos || !MessageDigest.isEqual(entry.fingerprint, fingerprint)) return false

        logger.info(
            "LDAP authentication cache hit: {}, {}, {}",
            kv("auth_event", "ldap_cache_hit"),
            kv("wsse_username", username),
            kv("cache_age_seconds", Duration.ofNanos(ageNanos).seconds)
        )
        return true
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
