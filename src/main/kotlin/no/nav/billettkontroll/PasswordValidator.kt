package no.nav.billettkontroll

fun interface PasswordValidator {
    fun validate(username: String, password: String): Boolean
}
