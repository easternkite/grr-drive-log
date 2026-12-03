package com.easternkite.grrdrivelog.core

/**
 * Reads the plain-text protocol an ELM327-style adapter speaks over a serial (BLE or classic) link.
 *
 * The adapter answers a command with ASCII text that ends in the `>` prompt. Depending on its
 * configuration the text may also contain the echoed command, blank lines, `SEARCHING...` chatter,
 * `NO DATA`, `?` for an unknown command, or a negative-response frame. A car on a CAN bus can
 * answer the same PID from more than one controller, so a response may carry several lines.
 *
 * Everything here is pure Kotlin so the framing and decoding rules are covered by host tests; the
 * Bluetooth transport lives in an `androidMain` source set.
 */
public object Elm327Protocol {
    /** Character the adapter prints when it has finished answering. */
    public const val PROMPT: Char = '>'

    /** Commands sent once after connecting: reset, then quiet the adapter for machine reading. */
    public val initCommands: List<String> = listOf(
        // Reset; the adapter reboots and answers with its identification.
        "ATZ",
        // Echo off, linefeeds off, spaces off, headers off: one clean hex line per answer.
        "ATE0",
        "ATL0",
        "ATS0",
        "ATH0",
        // ISO 15765-4 CAN, 11-bit identifier, 500 kbit/s (the bus a Grandeur IG OBD socket exposes).
        "ATSP6",
    )

    /** Protocol fallback: let the adapter detect the bus itself when [initCommands] is rejected. */
    public const val AUTO_PROTOCOL_COMMAND: String = "ATSP0"

    /**
     * Splits a framed response into the lines that carry an answer, dropping the echoed command and
     * the adapter's progress chatter.
     */
    public fun payloadLines(response: String, command: String): List<String> =
        response.split('\r', '\n')
            .map(String::trim)
            .filter(String::isNotEmpty)
            .filterNot { line -> line.equals(command, ignoreCase = true) }
            .filterNot { line -> line.uppercase().startsWith("SEARCHING") }
            .filterNot { line -> line.uppercase().startsWith("BUS INIT") }
            .filterNot { line -> line.uppercase().startsWith("STOPPED") }
            .filterNot { line -> line.equals("OK", ignoreCase = true) }

    /**
     * Decodes the value of [pid] from a framed [response] to [command], or `null` when the adapter
     * reported no data, rejected the command, or answered with a negative response.
     */
    public fun parsePid(response: String, command: String, pid: ObdPid): Double? {
        payloadLines(response, command).forEach { line ->
            val bytes = hexBytes(line) ?: return@forEach
            if (bytes.size < 2) return@forEach
            // 0x7F is a negative response: mode+1 followed by the NRC, never a measurement.
            if (bytes[0] == NEGATIVE_RESPONSE_MODE) return null
            val positiveMode = bytes[0]
            if (positiveMode != POSITIVE_MODE_1 || bytes[1] != pid.pidByte) return@forEach
            val value = pid.decode(bytes.drop(2))
            if (value != null) return value
        }
        return null
    }

    /** The adapter's identification line from a reset response (`ELM327 v2.2`), when present. */
    public fun parseAdapterIdentity(response: String): String? {
        val lines = payloadLines(response, "ATZ")
        lines.firstOrNull { line -> line.contains("ELM", ignoreCase = true) }?.let { return it }
        return lines.firstOrNull { line ->
            line.any(Char::isDigit) && hexBytes(line) == null
        }
    }

    private fun hexBytes(line: String): List<Int>? {
        val compact = line.replace(" ", "")
        if (compact.isEmpty() || compact.length % 2 != 0) return null
        val bytes = ArrayList<Int>(compact.length / 2)
        var index = 0
        while (index < compact.length) {
            val byte = compact.substring(index, index + 2).toIntOrNull(16) ?: return null
            bytes += byte
            index += 2
        }
        return bytes
    }

    private const val POSITIVE_MODE_1: Int = 0x41
    private const val NEGATIVE_RESPONSE_MODE: Int = 0x7F
}

/**
 * Buffers the chunks a serial link delivers and cuts them into complete adapter responses.
 *
 * A BLE notification can carry half a line or three answers at once, and the prompt is the only
 * reliable end marker. Feed every received chunk to [feed]; each returned string is one complete
 * response without the prompt.
 */
public class Elm327ResponseFramer {
    private val pending: StringBuilder = StringBuilder()

    /** Adds one chunk of adapter output and returns every response it completed, in order. */
    public fun feed(chunk: String): List<String> {
        if (chunk.isEmpty()) return emptyList()
        pending.append(chunk)
        if (pending.indexOf(Elm327Protocol.PROMPT.toString()) < 0) return emptyList()

        val responses = mutableListOf<String>()
        var start = 0
        while (true) {
            val end = pending.indexOf(Elm327Protocol.PROMPT.toString(), start)
            if (end < 0) break
            responses += pending.substring(start, end)
            start = end + 1
        }
        pending.delete(0, start)
        return responses
    }

    /** True when the buffer holds the beginning of a response that has not reached its prompt. */
    public val hasPartialResponse: Boolean
        get() = pending.isNotEmpty()

    /** Drops buffered text, for example before a new command so a late answer cannot be misread. */
    public fun reset() {
        pending.setLength(0)
    }
}
