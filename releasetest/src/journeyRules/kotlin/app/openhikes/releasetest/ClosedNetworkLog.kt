package app.openhikes.releasetest

/**
 * Everything the app asked of the release journey's closed network, for a failing step to say:
 * what was served, what was refused because the journey did not plan for it, what failed on the
 * way (a TLS handshake the app broke off, a connection that ended early), and every packet the app
 * sent outside the proxy, which the closed network's VPN drops.
 *
 * Requests are counted by [ServedAnswer.label], so a hundred tiles are one line.
 */
class ClosedNetworkLog {
    private val served = LinkedHashMap<String, Int>()
    private val refused = LinkedHashMap<String, Int>()
    private val failed = LinkedHashMap<String, Int>()
    private val dropped = LinkedHashMap<String, Int>()

    @Synchronized
    fun answered(answer: ServedAnswer) {
        if (answer.isPlanned) count(served, answer.label) else count(refused, "${answer.label} (${answer.status})")
    }

    /** A host the closed network does not serve, refused before any byte of the request was read. */
    @Synchronized
    fun refusedTunnel(authority: String) = count(refused, "CONNECT $authority (403)")

    @Synchronized
    fun failed(what: String) = count(failed, what)

    @Synchronized
    fun dropped(packet: String) = count(dropped, packet)

    /** How many times [label] (one of [ServedPlan]'s) was served. */
    @Synchronized
    fun servedCount(label: String): Int = served[label] ?: 0

    /** Everything so far, ready to append to a failure message. */
    @Synchronized
    fun report(): String = buildString {
        append("\nThe closed network ")
        append(if (served.isEmpty()) "served nothing" else "served " + served.lines())
        if (refused.isNotEmpty()) append("; refused, as not planned: ").append(refused.lines())
        if (failed.isNotEmpty()) append("; failed: ").append(failed.lines())
        append("; ")
        if (dropped.isEmpty()) {
            append("the app sent nothing outside its proxy")
        } else {
            append("dropped outside the proxy: ").append(dropped.lines())
        }
    }

    private fun count(into: LinkedHashMap<String, Int>, what: String) {
        if (what in into || into.size < MAX_DISTINCT) into[what] = (into[what] ?: 0) + 1
    }

    private fun Map<String, Int>.lines(): String = entries.joinToString { (what, times) ->
        if (times == 1) what else "$what ×$times"
    }

    private companion object {
        // Enough to tell what went wrong; past it a failure message only grows.
        const val MAX_DISTINCT = 40
    }
}

/**
 * Names an IP packet the closed network's VPN read: its protocol and where it was going. Only TCP
 * and UDP are named; the interface's own neighbour and router messages are not the app's.
 */
object PacketSummary {
    fun of(packet: ByteArray, length: Int): String? {
        if (length < 1) return null
        return when (packet[0].toInt() ushr VERSION_SHIFT) {
            IPV4 -> ipv4(packet, length)
            IPV6 -> ipv6(packet, length)
            else -> null
        }
    }

    private fun ipv4(packet: ByteArray, length: Int): String? {
        if (length < IPV4_MIN_HEADER) return null
        val headerLength = (packet[0].toInt() and LOW_NIBBLE) * WORD
        val destination = (IPV4_DESTINATION until IPV4_DESTINATION + IPV4_ADDRESS).joinToString(".") { index ->
            (packet[index].toInt() and BYTE).toString()
        }
        return transport(packet, length, packet[IPV4_PROTOCOL].toInt() and BYTE, headerLength, destination)
    }

    private fun ipv6(packet: ByteArray, length: Int): String? {
        if (length < IPV6_HEADER) return null
        val destination = (0 until IPV6_ADDRESS step 2).joinToString(":") { offset ->
            val high = packet[IPV6_DESTINATION + offset].toInt() and BYTE
            val low = packet[IPV6_DESTINATION + offset + 1].toInt() and BYTE
            Integer.toHexString(high shl BYTE_BITS or low)
        }
        return transport(packet, length, packet[IPV6_NEXT_HEADER].toInt() and BYTE, IPV6_HEADER, "[$destination]")
    }

    private fun transport(packet: ByteArray, length: Int, protocol: Int, offset: Int, destination: String): String? {
        val name = when (protocol) {
            TCP -> "TCP"
            UDP -> "UDP"
            else -> null
        }
        val port = if (length >= offset + PORTS) {
            ":" + ((packet[offset + 2].toInt() and BYTE) shl BYTE_BITS or (packet[offset + PORTS - 1].toInt() and BYTE))
        } else {
            ""
        }
        return name?.let { "$it to $destination$port" }
    }

    private const val VERSION_SHIFT = 4
    private const val IPV4 = 4
    private const val IPV6 = 6
    private const val IPV4_MIN_HEADER = 20
    private const val IPV4_PROTOCOL = 9
    private const val IPV4_DESTINATION = 16
    private const val IPV4_ADDRESS = 4
    private const val IPV6_HEADER = 40
    private const val IPV6_NEXT_HEADER = 6
    private const val IPV6_DESTINATION = 24
    private const val IPV6_ADDRESS = 16
    private const val TCP = 6
    private const val UDP = 17

    // Source port then destination port, two bytes each, at the start of both TCP and UDP headers.
    private const val PORTS = 4
    private const val WORD = 4
    private const val LOW_NIBBLE = 0x0F
    private const val BYTE = 0xFF
    private const val BYTE_BITS = 8
}
