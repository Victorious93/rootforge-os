// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.forward

/** One forwarding rule as `adb forward --list` / `adb reverse --list` shows it. */
data class ForwardRule(val reverse: Boolean, val local: String, val remote: String)

/**
 * Port forwarding through the host's adb (desktop client). `forward` makes a port on this
 * computer reach the phone (`adb forward tcp:8080 tcp:8080`); `reverse` makes a port on the
 * phone reach this computer, which is how a phone reaches a dev server on the PC.
 * Endpoints are limited to `tcp:<port>` and, on the phone side, `localabstract:<name>`.
 */
object PortForward {
    private val TCP = Regex("^tcp:(\\d{1,5})$")
    private val ABSTRACT = Regex("^localabstract:[A-Za-z0-9._-]{1,100}$")

    fun isValidPort(port: Int): Boolean = port in 1..65535

    /** `tcp:<port>` on either side; `localabstract:<name>` only on the phone's side. */
    fun isValidEndpoint(spec: String, phoneSide: Boolean): Boolean {
        TCP.matchEntire(spec)?.let { return isValidPort(it.groupValues[1].toInt()) }
        return phoneSide && ABSTRACT.matches(spec)
    }

    /** Normalises a bare port number to `tcp:<port>`. */
    fun endpoint(text: String): String = text.trim().let { if (it.all(Char::isDigit) && it.isNotEmpty()) "tcp:$it" else it }

    /** For forward, [local] is this computer and [remote] the phone; for reverse the other way round. */
    fun addArgs(reverse: Boolean, local: String, remote: String): List<String> {
        val computer = if (reverse) remote else local
        val phone = if (reverse) local else remote
        require(isValidEndpoint(computer, phoneSide = false)) { "This computer's side must be tcp:<port>" }
        require(isValidEndpoint(phone, phoneSide = true)) { "The phone's side must be tcp:<port> or localabstract:<name>" }
        return listOf(if (reverse) "reverse" else "forward", local, remote)
    }

    fun removeArgs(rule: ForwardRule): List<String> = listOf(if (rule.reverse) "reverse" else "forward", "--remove", rule.local)

    fun listArgs(reverse: Boolean): List<String> = listOf(if (reverse) "reverse" else "forward", "--list")

    /**
     * `adb forward --list` prints `<serial> <local> <remote>`; `adb reverse --list` prints
     * `<transport> <remote-on-phone> <local-on-pc>` (`UsbFfs tcp:8081 tcp:8081`). Only lines for
     * [serial] are kept from a forward list, which spans every device.
     */
    fun parseList(output: String, reverse: Boolean, serial: String?): List<ForwardRule> = output.lineSequence()
        .map { it.trim().split(Regex("\\s+")) }
        .filter { it.size == 3 }
        .filter { reverse || serial == null || it[0] == serial }
        .filter { isEndpointLike(it[1]) && isEndpointLike(it[2]) }
        .map { ForwardRule(reverse, it[1], it[2]) }
        .toList()

    private fun isEndpointLike(s: String) = TCP.matches(s) || ABSTRACT.matches(s)
}
