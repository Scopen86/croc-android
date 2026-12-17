package com.scopen86.crocandroid

/** Validation/parsing helpers for the custom relay settings (pure Kotlin). */
object RelaySettings {

    const val DEFAULT_PORTS_HINT = "9009–9013"

    /**
     * Validates a croc relay address in `host:port` form (IPv6 hosts must be
     * bracketed, e.g. `[::1]:9009`). Returns `null` when valid, or a
     * human-readable error message.
     */
    fun validateAddress(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return "Relay address is required"
        val host: String
        val portText: String
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close <= 1 || close + 1 >= value.length || value[close + 1] != ':') {
                return "Use host:port, e.g. [::1]:9009"
            }
            host = value.substring(1, close)
            portText = value.substring(close + 2)
        } else {
            val colon = value.lastIndexOf(':')
            if (colon <= 0 || colon == value.length - 1) {
                return "Use host:port, e.g. relay.example:9009"
            }
            host = value.substring(0, colon)
            portText = value.substring(colon + 1)
            if (host.contains(':')) {
                return "Wrap IPv6 addresses in brackets, e.g. [::1]:9009"
            }
        }
        if (host.isBlank() || host.any { it.isWhitespace() }) {
            return "Relay host is invalid"
        }
        val port = portText.toIntOrNull() ?: return "Relay port must be a number"
        if (port !in 1..65535) return "Relay port must be between 1 and 65535"
        return null
    }

    /**
     * Parses a comma/space-separated port list. Blank input returns an empty
     * list (the Go core then uses its default ports). Returns `null` when any
     * entry is not a valid TCP port.
     */
    fun parsePorts(raw: String): List<String>? {
        val parts = raw.trim().split(Regex("[,\\s]+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()
        val ports = ArrayList<String>(parts.size)
        for (part in parts) {
            val port = part.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            ports.add(port.toString())
        }
        return ports.distinct()
    }
}
