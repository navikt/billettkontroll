package no.nav.billettkontroll

import net.logstash.logback.argument.StructuredArguments.kv
import org.slf4j.LoggerFactory
import java.net.URI
import java.time.Duration
import java.util.Hashtable
import javax.naming.AuthenticationException
import javax.naming.Context
import javax.naming.ldap.InitialLdapContext

class LdapPasswordValidator(
    private val url: String,
    private val domain: String,
    connectTimeout: Duration = Duration.ofSeconds(3),
    readTimeout: Duration = Duration.ofSeconds(5),
    private val createContext: (Hashtable<String, Any>) -> Context = { InitialLdapContext(it, null) }
) : PasswordValidator {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val connectTimeoutMillis = connectTimeout.toMillis()
    private val readTimeoutMillis = readTimeout.toMillis()

    init {
        val uri = URI.create(url)
        require(uri.scheme == "ldaps" && uri.host != null && uri.userInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && uri.path.orEmpty() in setOf("", "/")) {
            "LDAP_URL must be a single ldaps:// server URL without credentials or a search base"
        }
        require(domain.isNotBlank() && domain.none { it.isWhitespace() || it in "@\\/\u0000" }) {
            "LDAP_DOMAIN must contain a domain without a username"
        }
        require(connectTimeoutMillis in 1..Int.MAX_VALUE.toLong()) { "Invalid LDAP connect timeout" }
        require(readTimeoutMillis in 1..Int.MAX_VALUE.toLong()) { "Invalid LDAP read timeout" }
    }

    override fun validate(username: String, password: String): Boolean {
        if (username.isBlank() || username.any { it.isWhitespace() || it in "@\\/\u0000" } ||
            password.isBlank()) return false

        val environment = Hashtable<String, Any>().apply {
            put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory")
            put(Context.PROVIDER_URL, url)
            put(Context.SECURITY_AUTHENTICATION, "simple")
            put(Context.SECURITY_PRINCIPAL, "$username@$domain")
            put(Context.SECURITY_CREDENTIALS, password)
            put(Context.REFERRAL, "ignore")
            put("com.sun.jndi.ldap.connect.pool", "false")
            put("com.sun.jndi.ldap.connect.timeout", connectTimeoutMillis.toString())
            put("com.sun.jndi.ldap.read.timeout", readTimeoutMillis.toString())
        }

        return try {
            // InitialLdapContext performs the bind during construction.
            createContext(environment).close()
            logger.info(
                "LDAP bind succeeded: {}, {}",
                kv("auth_event", "ldap_bind_success"),
                kv("wsse_username", username)
            )
            true
        } catch (_: AuthenticationException) {
            logger.warn(
                "LDAP bind rejected: {}, {}",
                kv("auth_event", "ldap_bind_rejected"),
                kv("wsse_username", username)
            )
            false
        } finally {
            environment.remove(Context.SECURITY_CREDENTIALS)
        }
    }
}
