package no.nav.billettkontroll

import jakarta.xml.soap.SOAPFactory
import jakarta.xml.soap.SOAPMessage
import jakarta.xml.ws.handler.MessageContext
import jakarta.xml.ws.handler.soap.SOAPHandler
import jakarta.xml.ws.handler.soap.SOAPMessageContext
import jakarta.xml.ws.soap.SOAPFaultException
import net.logstash.logback.argument.StructuredArguments.kv
import org.slf4j.LoggerFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import javax.naming.NamingException
import javax.xml.namespace.QName

private val logger = LoggerFactory.getLogger(SecurityHeaderHandler::class.java)

private const val SAML2_NS = "urn:oasis:names:tc:SAML:2.0:assertion"
private const val SAML1_NS = "urn:oasis:names:tc:SAML:1.0:assertion"
private const val WSSE_NS = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
private const val WSU_NS = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd"
private const val PASSWORD_TEXT = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordText"
private const val SOAP_ENV_NS = "http://schemas.xmlsoap.org/soap/envelope/"

class SecurityHeaderHandler(
    private val allowedUsername: String,
    private val passwordValidator: PasswordValidator
) : SOAPHandler<SOAPMessageContext> {

    init {
        require(allowedUsername.isNotBlank() && ',' !in allowedUsername) {
            "ALLOWED_USERNAMES must contain exactly one service username"
        }
    }

    companion object {
        private val SECURITY_HEADER = QName(WSSE_NS, "Security")
    }

    override fun getHeaders(): Set<QName> = setOf(SECURITY_HEADER)

    override fun handleMessage(context: SOAPMessageContext): Boolean {
        val outbound = context[MessageContext.MESSAGE_OUTBOUND_PROPERTY] as Boolean
        if (!outbound) {
            validateSecurityHeader(context.message)
        }
        return true
    }

    override fun handleFault(context: SOAPMessageContext): Boolean = true

    override fun close(context: MessageContext) {}

    private fun validateSecurityHeader(message: SOAPMessage) {
        try {
            val header = requireNotNull(message.soapHeader)
            for (ns in listOf(SAML1_NS, SAML2_NS)) {
                require(header.getElementsByTagNameNS(ns, "Assertion").length == 0)
            }
            require(header.getElementsByTagNameNS(WSSE_NS, "BinarySecurityToken").length == 0)
            require(header.getElementsByTagNameNS(WSSE_NS, "Security").length == 1)
            require(header.getElementsByTagNameNS(WSSE_NS, "UsernameToken").length == 1)

            val security = header.childElements().single { it.hasName(WSSE_NS, "Security") }
            require(security.getAttributeNS(SOAP_ENV_NS, "actor").isEmpty())
            val token = security.childElements().single()
            require(token.hasName(WSSE_NS, "UsernameToken"))

            val children = token.childElements()
            val allowedChildren = setOf(
                QName(WSSE_NS, "Username"), QName(WSSE_NS, "Password"),
                QName(WSSE_NS, "Nonce"), QName(WSU_NS, "Created")
            )
            require(children.all { QName(it.namespaceURI, it.localName) in allowedChildren })
            require(children.map { QName(it.namespaceURI, it.localName) }.distinct().size == children.size)
            val usernameElement = children.single { it.hasName(WSSE_NS, "Username") }
            val passwordElement = children.single { it.hasName(WSSE_NS, "Password") }
            require(usernameElement.childElements().isEmpty() && passwordElement.childElements().isEmpty())
            require(passwordElement.getAttribute("Type") == PASSWORD_TEXT)

            val username = usernameElement.textContent
            val password = passwordElement.textContent
            if (username != allowedUsername || password.isBlank() || !passwordValidator.validate(username, password)) {
                logger.warn("Request rejected: invalid credentials")
                rejectWithFault("Request rejected: invalid credentials")
            }
            logger.info("Request authorized: {}", kv("wsse_username", username))
        } catch (e: SOAPFaultException) {
            throw e
        } catch (e: NamingException) {
            logger.warn(
                "Request rejected: LDAP unavailable: {}, {}",
                kv("auth_event", "ldap_bind_error"),
                kv("error_type", e.javaClass.simpleName)
            )
            rejectWithFault("Authentication service unavailable", "Server")
        } catch (e: Exception) {
            logger.warn("Request rejected: invalid security header ({})", e.javaClass.simpleName)
            rejectWithFault("Request rejected: invalid security header")
        }
    }

    private fun rejectWithFault(message: String, code: String = "Client"): Nothing {
        val fault = SOAPFactory.newInstance().createFault(
            message,
            QName(SOAP_ENV_NS, code)
        )
        throw SOAPFaultException(fault)
    }

    private fun Node.childElements(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private fun Element.hasName(namespace: String, name: String): Boolean =
        namespaceURI == namespace && localName == name
}
