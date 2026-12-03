package no.nav.billettkontroll

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.Hashtable
import javax.naming.AuthenticationException
import javax.naming.CommunicationException
import javax.naming.Context

class LdapPasswordValidatorTest {
    private val logger = LoggerFactory.getLogger(LdapPasswordValidator::class.java) as Logger
    private lateinit var logs: ListAppender<ILoggingEvent>

    @BeforeEach
    fun captureLogs() {
        logs = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(logs)
    }

    @AfterEach
    fun stopCapturingLogs() {
        logger.detachAppender(logs)
        logs.stop()
    }

    @Test
    fun `binder med innkommende brukernavn og konfigurert domene og uendret passord`() {
        val context = mockk<Context>()
        every { context.close() } returns Unit
        lateinit var environment: Hashtable<String, Any>
        var username = "service"
        val validator = LdapPasswordValidator(
            url = "ldaps://ldap.example.test:636",
            domain = "example.test",
            connectTimeout = Duration.ofSeconds(2),
            readTimeout = Duration.ofSeconds(4),
            createContext = {
                environment = it
                assertEquals("ldaps://ldap.example.test:636", it[Context.PROVIDER_URL])
                assertEquals("$username@example.test", it[Context.SECURITY_PRINCIPAL])
                assertEquals(" password ", it[Context.SECURITY_CREDENTIALS])
                assertEquals("simple", it[Context.SECURITY_AUTHENTICATION])
                assertEquals("ignore", it[Context.REFERRAL])
                assertEquals("false", it["com.sun.jndi.ldap.connect.pool"])
                assertEquals("2000", it["com.sun.jndi.ldap.connect.timeout"])
                assertEquals("4000", it["com.sun.jndi.ldap.read.timeout"])
                context
            }
        )

        assertTrue(validator.validate(username, " password "))
        assertFalse(environment.containsKey(Context.SECURITY_CREDENTIALS))
        username = "other-service"
        assertTrue(validator.validate(username, " password "))
        verify(exactly = 2) { context.close() }
        assertFalse(environment.containsKey(Context.SECURITY_CREDENTIALS))
        assertEquals(2, logs.list.size)
        assertTrue(logs.list.all { it.formattedMessage.contains("auth_event=ldap_bind_success") })
        assertTrue(logs.list.last().formattedMessage.contains("wsse_username=other-service"))
        assertFalse(logs.list.any { it.formattedMessage.contains(" password ") })
    }

    @Test
    fun `klienten kan ikke velge eget domene eller bindformat`() {
        val validator = LdapPasswordValidator(
            url = "ldaps://ldap.example.test",
            domain = "example.test",
            createContext = { fail("Invalid username must not reach LDAP") }
        )

        for (username in listOf("", "service@other.test", "DOMAIN\\service", "service/user", " service")) {
            assertFalse(validator.validate(username, "password"))
        }
    }

    @Test
    fun `feil credentials avvises og passord fjernes ogsa etter feil`() {
        lateinit var environment: Hashtable<String, Any>
        val validator = LdapPasswordValidator(
            url = "ldaps://ldap.example.test",
            domain = "example.test",
            createContext = {
                environment = it
                throw AuthenticationException("Invalid credentials: wrong-password")
            }
        )

        assertFalse(validator.validate("service", "wrong-password"))
        assertFalse(environment.containsKey(Context.SECURITY_CREDENTIALS))
        val event = logs.list.single()
        assertTrue(event.formattedMessage.contains("auth_event=ldap_bind_rejected"))
        assertFalse(event.formattedMessage.contains("wrong-password"))
        assertNull(event.throwableProxy)
    }

    @Test
    fun `LDAP-feil viderefores uten a godkjenne`() {
        val validator = LdapPasswordValidator(
            url = "ldaps://ldap.example.test",
            domain = "example.test",
            createContext = { throw CommunicationException("Connection timed out") }
        )

        assertThrows(CommunicationException::class.java) { validator.validate("service", "password") }
        assertFalse(logs.list.any { it.formattedMessage.contains("ldap_bind_success") })
    }

    @Test
    fun `tomme passord gir aldri LDAP-bind`() {
        val validator = LdapPasswordValidator(
            url = "ldaps://ldap.example.test",
            domain = "example.test",
            createContext = { fail("Must not bind with an empty password") }
        )

        assertFalse(validator.validate("service", ""))
        assertFalse(validator.validate("service", " \t\n"))
    }

    @Test
    fun `krever en enkelt LDAPS-server uten credentials eller sok`() {
        for (url in listOf(
            "ldap://ldap.example.test",
            "ldaps://user:password@ldap.example.test",
            "ldaps://ldap.example.test ldaps://other.example.test",
            "ldaps://ldap.example.test/dc=example",
            "ldaps://ldap.example.test/?cn",
            ""
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                LdapPasswordValidator(url, "example.test")
            }
        }
    }
}
