package no.nav.billettkontroll

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.every
import io.mockk.mockk
import jakarta.xml.soap.MessageFactory
import jakarta.xml.ws.handler.MessageContext
import jakarta.xml.ws.handler.soap.SOAPMessageContext
import jakarta.xml.ws.soap.SOAPFaultException
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.slf4j.LoggerFactory
import javax.naming.CommunicationException

private const val WSSE = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
private const val PASSWORD_TYPE = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordText"

class SecurityHeaderHandlerTest {
    @Test
    fun `passordets mellomrom og XML-escaping bevares ved validering`() {
        val handler = SecurityHeaderHandler("test-system") { username, password ->
            assertEquals("test-system", username)
            assertEquals(" p&ssword ", password)
            true
        }

        assertTrue(handler.handleMessage(context(security(usernameToken(password = " p&amp;ssword ")))))
    }

    @TestFactory
    fun `ugyldig sikkerhetsinnhold avvises for passordvalidering`() =
        listOf(
            "manglende sikkerhetsheader" to "",
            "tom sikkerhetsheader" to security(""),
            "manglende passord" to security(
                "<wsse:UsernameToken><wsse:Username>test-system</wsse:Username></wsse:UsernameToken>"
            ),
            "tomt passord" to security(usernameToken(password = "")),
            "blankt passord" to security(usernameToken(password = "   ")),
            "ukjent bruker" to security(usernameToken(username = "unknown")),
            "manglende passordtype" to security(usernameToken().replace(""" Type="$PASSWORD_TYPE"""", "")),
            "PasswordDigest" to security(usernameToken().replace("#PasswordText", "#PasswordDigest")),
            "duplisert token" to security(usernameToken() + usernameToken()),
            "duplisert sikkerhetsheader" to security() + security(),
            "pakket inn token" to security("<wrapper>${usernameToken()}</wrapper>"),
            "duplisert brukernavn" to security(usernameToken().replace(
                "</wsse:Username>", "</wsse:Username><wsse:Username>test-system</wsse:Username>"
            )),
            "duplisert passord" to security(usernameToken().replace(
                "</wsse:Password>", "</wsse:Password><wsse:Password Type=\"$PASSWORD_TYPE\">other</wsse:Password>"
            )),
            "nestet passord" to security(usernameToken(password = "<value>test-password</value>")),
            "SAML 1" to security("""<Assertion xmlns="urn:oasis:names:tc:SAML:1.0:assertion"/>"""),
            "SAML 2" to security("""<Assertion xmlns="urn:oasis:names:tc:SAML:2.0:assertion"/>"""),
            "SAML sammen med UsernameToken" to security(
                usernameToken() + """<Assertion xmlns="urn:oasis:names:tc:SAML:2.0:assertion"/>"""
            )
        ).map { (name, header) ->
            DynamicTest.dynamicTest(name) {
                val handler = SecurityHeaderHandler("test-system") { _, _ ->
                    fail("Invalid header must not reach LDAP")
                }

                assertThrows(SOAPFaultException::class.java) { handler.handleMessage(context(header)) }
            }
        }

    @Test
    fun `avviser naar passordvalidering feiler`() {
        val handler = SecurityHeaderHandler("test-system") { _, _ -> false }

        assertThrows(SOAPFaultException::class.java) { handler.handleMessage(context(security())) }
    }

    @Test
    fun `LDAP-feil gir serverfault uten interne detaljer`() {
        val handler = SecurityHeaderHandler("test-system") { _, _ ->
            throw CommunicationException("sensitive-ldap-details")
        }
        val logger = LoggerFactory.getLogger(SecurityHeaderHandler::class.java) as Logger
        val logs = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(logs)

        try {
            val fault = assertThrows(SOAPFaultException::class.java) { handler.handleMessage(context(security())) }

            assertEquals("Server", fault.fault.faultCodeAsQName.localPart)
            assertFalse(fault.message.orEmpty().contains("sensitive-ldap-details"))
            val event = logs.list.single()
            assertTrue(event.formattedMessage.contains("auth_event=ldap_bind_error"))
            assertTrue(event.formattedMessage.contains("error_type=CommunicationException"))
            assertFalse(event.formattedMessage.contains("sensitive-ldap-details"))
            assertFalse(event.formattedMessage.contains("test-password"))
            assertNull(event.throwableProxy)
        } finally {
            logger.detachAppender(logs)
            logs.stop()
        }
    }

    private fun usernameToken(
        username: String = "test-system",
        password: String = "test-password"
    ): String = """
        <wsse:UsernameToken>
          <wsse:Username>$username</wsse:Username>
          <wsse:Password Type="$PASSWORD_TYPE">$password</wsse:Password>
        </wsse:UsernameToken>
    """.trimIndent()

    private fun security(content: String = usernameToken()): String =
        """<wsse:Security xmlns:wsse="$WSSE">$content</wsse:Security>"""

    private fun context(header: String): SOAPMessageContext {
        val xml = """
            <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
              <soapenv:Header>$header</soapenv:Header>
              <soapenv:Body/>
            </soapenv:Envelope>
        """.trimIndent()
        val message = MessageFactory.newInstance().createMessage(null, xml.byteInputStream())
        return mockk<SOAPMessageContext>().also {
            every { it[MessageContext.MESSAGE_OUTBOUND_PROPERTY] } returns false
            every { it.message } returns message
        }
    }
}
