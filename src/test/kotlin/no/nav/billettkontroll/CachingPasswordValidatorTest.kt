package no.nav.billettkontroll

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.naming.CommunicationException

class CachingPasswordValidatorTest {
    @Test
    fun `cachetreff krever samme brukernavn og entydig credential-par`() {
        var calls = 0
        val validator = CachingPasswordValidator({ username, password ->
            calls++
            username == "service" && password == "password"
        })

        assertTrue(validator.validate("service", "password"))
        assertFalse(validator.validate("other-service", "password"))
        assertFalse(validator.validate("servicepass", "word"))
        assertTrue(validator.validate("service", "password"))
        assertEquals(3, calls)
    }

    @Test
    fun `cachetreff forlenger ikke absolutt levetid`() {
        var now = 0L
        var calls = 0
        val validator = CachingPasswordValidator(
            delegate = { _, _ -> calls++; true },
            nanoTime = { now }
        )

        assertTrue(validator.validate("service", "password"))
        now = Duration.ofMinutes(29).toNanos()
        assertTrue(validator.validate("service", "password"))
        assertEquals(1, calls)

        now = Duration.ofMinutes(30).toNanos()
        assertTrue(validator.validate("service", "password"))
        assertEquals(2, calls)
    }

    @Test
    fun `nytt gyldig passord erstatter gammelt og feil passord evicter ikke`() {
        var expectedPassword = "old-password"
        val attempts = mutableListOf<String>()
        val validator = CachingPasswordValidator({ _, password ->
            attempts.add(password)
            password == expectedPassword
        })

        assertTrue(validator.validate("service", "old-password"))
        expectedPassword = "new-password"
        assertTrue(validator.validate("service", "new-password"))
        assertFalse(validator.validate("service", "old-password"))
        assertFalse(validator.validate("service", "wrong-password"))
        assertTrue(validator.validate("service", "new-password"))
        assertEquals(listOf("old-password", "new-password", "old-password", "wrong-password"), attempts)
    }

    @Test
    fun `utlopt cache og LDAP-feil gir ingen fallback`() {
        var now = 0L
        var available = true
        val validator = CachingPasswordValidator(
            delegate = { _, _ ->
                if (!available) throw CommunicationException("LDAP unavailable")
                true
            },
            nanoTime = { now }
        )

        assertTrue(validator.validate("service", "password"))
        available = false
        assertThrows(CommunicationException::class.java) { validator.validate("service", "different-password") }
        assertTrue(validator.validate("service", "password"))

        now = Duration.ofMinutes(30).toNanos()
        assertThrows(CommunicationException::class.java) { validator.validate("service", "password") }
    }

    @Test
    fun `avvist passord blir ikke godkjent eller positivt mellomlagret`() {
        var calls = 0
        val validator = CachingPasswordValidator({ _, _ -> calls++; false })

        repeat(2) { assertFalse(validator.validate("service", "wrong-password")) }
        assertEquals(2, calls)
        assertFalse(validator.validate("service", ""))
        assertFalse(validator.validate("service", "   "))
        assertEquals(2, calls)
    }

    @Test
    fun `levetid regnes fra LDAP-forsokets start med monoton tid`() {
        var now = -Duration.ofMinutes(60).toNanos()
        var calls = 0
        val validator = CachingPasswordValidator(
            delegate = { _, _ ->
                calls++
                now += Duration.ofMinutes(1).toNanos()
                true
            },
            nanoTime = { now }
        )

        assertTrue(validator.validate("service", "password"))
        now = -Duration.ofMinutes(30).toNanos()
        assertTrue(validator.validate("service", "password"))
        assertEquals(2, calls)
    }

    @Test
    fun `samtidige kall med samme passord deler LDAP-validering`() {
        val binding = CountDownLatch(1)
        val release = CountDownLatch(1)
        var calls = 0
        val validator = CachingPasswordValidator({ _, _ ->
            calls++
            binding.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            true
        })

        Executors.newFixedThreadPool(2).use { executor ->
            val first = executor.submit<Boolean> { validator.validate("service", "password") }
            try {
                assertTrue(binding.await(5, TimeUnit.SECONDS))
                val second = executor.submit<Boolean> { validator.validate("service", "password") }
                release.countDown()
                assertTrue(first.get(5, TimeUnit.SECONDS))
                assertTrue(second.get(5, TimeUnit.SECONDS))
                assertEquals(1, calls)
            } finally {
                release.countDown()
            }
        }
    }
}
