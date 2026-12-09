package com.easternkite.grrdrivelog.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Current schema version for a read-only ECU probe report. */
public const val UDS_PROBE_SCHEMA_VERSION: Int = 1

/** Current schema version for a two-step (resting vs operated) diff scan report. */
public const val UDS_DIFF_SCHEMA_VERSION: Int = 1

/** One read-only request sent to a specific CAN identifier. */
public data class UdsProbeQuery(
    /** CAN identifier the adapter transmits on, as ELM327 `ATSH` prints it: `7DF`, `7C6`, `7E0`. */
    public val header: String,
    /** Read-only service request: a mode `01`, `21` or `22` PDU in hex, without spaces. */
    public val command: String,
    /** Short English name of what the query asks for. */
    public val description: String,
)

/**
 * Ordered read-only query plan for standard PIDs and selected Hyundai/Kia ECU identifiers.
 *
 * `7E1 2201A0` is the transmission controller's DID `01A0`, the Hyundai/Kia block that carries the
 * selector position and the current and commanded gear. It is in the plan because the standard
 * `01A4` gear PID turned out to be unsupported on the car (`7DF NO DATA`, `7E1 7F 01 12`), which
 * leaves that block as the one read-only contender for a gear value.
 */
public object UdsProbePlan {
    /** Functional broadcast header used by the normal poller. */
    public const val STANDARD_HEADER: String = "7DF"

    /** Every query in the exact order the probe sends it. */
    public val queries: List<UdsProbeQuery> = listOf(
        UdsProbeQuery("7DF", "0100", "supported PIDs 01-20"),
        UdsProbeQuery("7DF", "0120", "supported PIDs 21-40"),
        UdsProbeQuery("7DF", "0140", "supported PIDs 41-60"),
        UdsProbeQuery("7DF", "0111", "throttle position"),
        UdsProbeQuery("7DF", "0149", "accelerator pedal D"),
        UdsProbeQuery("7DF", "014A", "accelerator pedal E"),
        UdsProbeQuery("7DF", "01A4", "transmission actual gear"),
        UdsProbeQuery("7C6", "2101", "cluster local identifier 01"),
        UdsProbeQuery("7C6", "2102", "cluster local identifier 02"),
        UdsProbeQuery("7C6", "2103", "cluster local identifier 03"),
        UdsProbeQuery("7C6", "22B002", "cluster identifier B002"),
        UdsProbeQuery("7C6", "22B003", "cluster identifier B003"),
        UdsProbeQuery("7D1", "2101", "ABS local identifier 01"),
        UdsProbeQuery("7D1", "2102", "ABS local identifier 02"),
        UdsProbeQuery("7D1", "2103", "ABS local identifier 03"),
        UdsProbeQuery("7D1", "220101", "ABS identifier 0101"),
        UdsProbeQuery("7D1", "220104", "ABS identifier 0104"),
        UdsProbeQuery("7D1", "22C101", "ABS identifier C101"),
        UdsProbeQuery("7D1", "22C102", "ABS identifier C102"),
        UdsProbeQuery("7D1", "22C103", "ABS identifier C103"),
        UdsProbeQuery("7D1", "22F400", "ABS identifier F400"),
        UdsProbeQuery("7D4", "2101", "EPS local identifier 01"),
        UdsProbeQuery("7D4", "2102", "EPS local identifier 02"),
        UdsProbeQuery("7D4", "220101", "EPS identifier 0101"),
        UdsProbeQuery("7D4", "22C101", "EPS identifier C101"),
        UdsProbeQuery("7D4", "22F010", "EPS identifier F010"),
        UdsProbeQuery("7D0", "2101", "brake local identifier 01"),
        UdsProbeQuery("7D0", "2102", "brake local identifier 02"),
        UdsProbeQuery("7D0", "2103", "brake local identifier 03"),
        UdsProbeQuery("7D0", "220101", "brake identifier 0101"),
        UdsProbeQuery("7D0", "22C101", "brake identifier C101"),
        UdsProbeQuery("7D0", "22F400", "brake identifier F400"),
        UdsProbeQuery("7B3", "2101", "steering local identifier 01"),
        UdsProbeQuery("7B3", "2102", "steering local identifier 02"),
        UdsProbeQuery("7B3", "22F400", "steering identifier F400"),
        UdsProbeQuery("7B0", "2101", "MDPS local identifier 01"),
        UdsProbeQuery("7B0", "2102", "MDPS local identifier 02"),
        UdsProbeQuery("7B0", "22F400", "MDPS identifier F400"),
        UdsProbeQuery("7E0", "2101", "engine local identifier 01"),
        UdsProbeQuery("7E0", "2102", "engine local identifier 02"),
        UdsProbeQuery("7E0", "2103", "engine local identifier 03"),
        UdsProbeQuery("7E0", "22E013", "brake booster pressure"),
        UdsProbeQuery("7E0", "22E001", "engine identifier E001"),
        UdsProbeQuery("7E0", "22E002", "engine identifier E002"),
        UdsProbeQuery("7E0", "22F40C", "engine identifier F40C"),
        UdsProbeQuery("7E0", "22F40D", "engine identifier F40D"),
        UdsProbeQuery("7E0", "22F449", "engine identifier F449"),
        UdsProbeQuery("7E1", "01A4", "transmission actual gear"),
        UdsProbeQuery("7E1", "2201A0", "transmission selector and gear (DID 01A0)"),
        UdsProbeQuery("7E1", "2101", "transmission local identifier 01"),
        UdsProbeQuery("7E1", "2102", "transmission local identifier 02"),
        UdsProbeQuery("7E1", "220101", "transmission identifier 0101"),
        UdsProbeQuery("7E1", "22C101", "transmission identifier C101"),
        UdsProbeQuery("7E1", "22E001", "transmission identifier E001"),
        UdsProbeQuery("7E1", "22E002", "transmission identifier E002"),
        UdsProbeQuery("7E1", "22E003", "transmission identifier E003"),
        UdsProbeQuery("7E1", "221101", "transmission identifier 1101"),
        UdsProbeQuery("7E1", "22F010", "transmission identifier F010"),
    )

    /** Headers the plan searches, in the order it searches them. */
    public val searchedHeaders: List<String> = listOf("7DF", "7C6", "7D1", "7D4", "7D0", "7B3", "7B0", "7E0", "7E1")
}

/**
 * Short read-only plan for the two-step diff scan.
 *
 * The full probe walks 58 queries and takes far too long to hold a steering wheel, a brake pedal and
 * an accelerator at the same time, so the scan asks only the identifiers that a 2017 Grandeur IG is
 * known to answer and that carry steering, brake, pedal and selector state: `7DF 0149`/`014A`
 * (pedal), the ABS block at `7D1`, the EPS controller at `7D4`, the body controller at `7A0` (whose
 * `22B008` is the brake switch bit, not a steering identifier), the engine at `7E0`, the transmission
 * at `730`, and the engine controller's TCM block at `7E1`. Two passes of this list fit in a couple
 * of seconds each.
 *
 * `7D1 22C101` turned out to carry the analog brake pressure (payload byte 34, with the pedal switch
 * in bit `0x04` of byte 21), so the live poller reads the brake from that one answer and no longer
 * asks `7A0 22B008`. The scan keeps the old switch, the `7D1`/`7E0` block identifiers and the
 * `22C102`, `22C103`, `22E013`, `22E001`, `22E002` candidates so a later comparison can still map
 * whatever else moves under a pedal press. The `7E1` transmission identifiers `22C101` and `22E001`
 * were added for the PRND hunt, because `22F010` held `F0 10 FE 00 00 00` through P/R/N/D. The
 * 2026-12-06 gear scan then had `7E1` refuse `2101`/`2102` (`7F 21 11`) and `220101`/`22C101`/
 * `22E001` (`7F 22 31`), so the scan now also asks the standard `01A4` gear PID on both `7DF` and
 * `7E1`, and the neighbouring TCU identifiers `22E002`/`22E003`.
 *
 * The 2026-12-09 car scan settled `01A4` as unsupported (`7DF NO DATA`, `7E1 7F 01 12`), so the plan
 * now asks the TCM DID `22 01A0` as well: one answer carries the selector (`payload[22]`) together
 * with the current and commanded gear (`payload[23]`, `[24]`), which makes it the remaining
 * read-only candidate for a gear value once `01A4` is out.
 */
public object UdsDiffProbePlan {
    /** Every query in the exact order the scan sends it, grouped by transmit header. */
    public val queries: List<UdsProbeQuery> = listOf(
        UdsProbeQuery("7DF", "0149", "accelerator pedal D"),
        UdsProbeQuery("7DF", "014A", "accelerator pedal E"),
        UdsProbeQuery("7DF", "01A4", "transmission actual gear"),
        UdsProbeQuery("7D1", "2101", "ABS local identifier 01"),
        UdsProbeQuery("7D1", "220101", "ABS identifier 0101"),
        UdsProbeQuery("7D1", "22C101", "ABS identifier C101"),
        UdsProbeQuery("7D1", "220104", "ABS identifier 0104"),
        UdsProbeQuery("7D1", "22C102", "ABS identifier C102"),
        UdsProbeQuery("7D1", "22C103", "ABS identifier C103"),
        UdsProbeQuery("7D4", "2101", "EPS local identifier 01"),
        UdsProbeQuery("7D4", "2102", "EPS local identifier 02"),
        UdsProbeQuery("7D4", "220101", "EPS identifier 0101"),
        UdsProbeQuery("7D4", "22C101", "EPS identifier C101"),
        UdsProbeQuery("7D4", "22F010", "EPS identifier F010"),
        UdsProbeQuery("7A0", "22B008", "body controller identifier B008 (brake switch)"),
        UdsProbeQuery("730", "22F010", "transmission identifier F010"),
        UdsProbeQuery("7E0", "22E013", "brake booster pressure"),
        UdsProbeQuery("7E0", "22E001", "engine identifier E001"),
        UdsProbeQuery("7E0", "22E002", "engine identifier E002"),
        UdsProbeQuery("7E1", "01A4", "transmission actual gear"),
        UdsProbeQuery("7E1", "2201A0", "transmission selector and gear (DID 01A0)"),
        UdsProbeQuery("7E1", "2101", "transmission local identifier 01"),
        UdsProbeQuery("7E1", "2102", "transmission local identifier 02"),
        UdsProbeQuery("7E1", "220101", "transmission identifier 0101"),
        UdsProbeQuery("7E1", "22C101", "transmission identifier C101"),
        UdsProbeQuery("7E1", "22E001", "transmission identifier E001"),
        UdsProbeQuery("7E1", "22E002", "transmission identifier E002"),
        UdsProbeQuery("7E1", "22E003", "transmission identifier E003"),
        UdsProbeQuery("7E1", "221101", "transmission identifier 1101"),
        UdsProbeQuery("7E1", "22F010", "transmission identifier F010"),
    )

    /** Headers the scan searches, in the order it searches them. */
    public val searchedHeaders: List<String> = listOf("7DF", "7D1", "7D4", "7A0", "730", "7E0", "7E1")

    /**
     * Answer budget for one query of the scan. A controller on a live bus answers in tens of
     * milliseconds, and a missing one must not stall the pass the driver is holding the wheel for.
     */
    public const val QUERY_TIMEOUT_MILLIS: Long = 700L
}

/** ELM327 command vocabulary and response parsing for a read-only probe. */
public object UdsProbeProtocol {
    /** Enables CAN headers on answer lines during the probe. */
    public const val HEADERS_ON_COMMAND: String = "ATH1"

    /** Restores header-free answers expected by normal polling. */
    public const val HEADERS_OFF_COMMAND: String = "ATH0"

    /**
     * Turns spaces between answer bytes back on. Normal polling runs `ATS0`, and a spaceless answer
     * has no token boundary between the CAN header and the ISO-TP bytes.
     */
    public const val SPACES_ON_COMMAND: String = "ATS1"

    /** Spaces-off state `Elm327Protocol.initCommands` leaves the adapter in. */
    public const val SPACES_OFF_COMMAND: String = "ATS0"

    /**
     * Clears the receive-address filter. The argument-less form restores the adapter's default
     * range (`7E8`-`7EF` with header `7DF`), which is what normal polling needs.
     */
    public const val CLEAR_RECEIVE_FILTER_COMMAND: String = "ATCRA"

    /** Returns receive-address matching to automatic mode. */
    public const val AUTO_RECEIVE_ADDRESS_COMMAND: String = "ATAR"

    /** Header expected by the standard telemetry poller. */
    public const val RESTORE_HEADER: String = "7DF"

    /** Builds the ELM327 command that selects a CAN transmit header. */
    public fun headerSwitchCommand(header: String): String = "ATSH $header"

    /**
     * Builds the ELM327 command that listens only to [responder] while [header] is transmitted.
     *
     * A physical request to `7C6` is answered from `7CE`, and `ATCRA` filters in the adapter, so a
     * wrong or default filter would drop the answer before the app ever sees it.
     */
    public fun receiveFilterCommand(responder: String): String = "$CLEAR_RECEIVE_FILTER_COMMAND $responder"

    /**
     * Response address of a physical 11-bit request header (ISO 15765-4: request + 8), or `null`
     * when [header] is the functional broadcast header or not a three-digit CAN id.
     */
    public fun responderHeader(header: String): String? {
        if (header == UdsProbePlan.STANDARD_HEADER) return null
        if (header.length != 3 || header.any { !it.isHexDigit() }) return null
        val id = header.toIntOrNull(16) ?: return null
        return (id + 8).toString(16).uppercase().padStart(3, '0')
    }

    /** Commands that restore the header, filter and formatting used by the standard poller. */
    public val restoreCommands: List<String> = listOf(
        headerSwitchCommand(RESTORE_HEADER),
        CLEAR_RECEIVE_FILTER_COMMAND,
        AUTO_RECEIVE_ADDRESS_COMMAND,
        HEADERS_OFF_COMMAND,
        SPACES_OFF_COMMAND,
    )

    /** Returns the positive response service for a supported request mode, or `null`. */
    public fun expectedPositiveService(command: String): Int? {
        if (command.length < 2 || command.length % 2 != 0 || command.any { !it.isHexDigit() }) return null
        val mode = command.substring(0, 2).toIntOrNull(16) ?: return null
        return when (mode) {
            0x01 -> 0x41
            0x21 -> 0x61
            0x22 -> 0x62
            else -> null
        }
    }

    /** Interprets positive and negative services without decoding any ECU payload values. */
    public fun answer(rawResponse: String, command: String): UdsProbeAnswer {
        val expectedService = expectedPositiveService(command)
        var foundPositive = false
        // A controller that only rejects the request still tells the driver which address exists, so
        // its header is reported too; a positive answer from any controller wins.
        var firstAnsweringHeader: String? = null
        var firstNegativeResponseCode: Int? = null

        Elm327Protocol.payloadLines(rawResponse, command).forEach { line ->
            val parsed = parseLine(line) ?: return@forEach
            if (expectedService != null && parsed.service == expectedService &&
                hasMatchingRequestData(parsed, command) && !foundPositive
            ) {
                foundPositive = true
                firstAnsweringHeader = parsed.header
            } else if (parsed.service == NEGATIVE_RESPONSE_SERVICE) {
                if (firstNegativeResponseCode == null) firstNegativeResponseCode = parsed.negativeResponseCode
                if (!foundPositive && firstAnsweringHeader == null) firstAnsweringHeader = parsed.header
            }
        }

        return UdsProbeAnswer(
            isPositive = foundPositive,
            respondentHeader = firstAnsweringHeader,
            negativeResponseCode = if (foundPositive) null else firstNegativeResponseCode,
        )
    }

    /**
     * Bytes of the first positive answer to [command] in [rawResponse], counted from the byte right
     * after the positive service.
     *
     * The identifier bytes of a `22` request stay in the answer, so an index into the returned list
     * is also the offset a raw dump shows minus the service byte. Consecutive ISO-TP frames are
     * joined, which keeps a long block such as the ABS chassis answer whole.
     */
    public fun positiveResponsePayload(rawResponse: String, command: String): List<Int>? {
        val expectedService = expectedPositiveService(command) ?: return null
        val requestBytes = parseHexBytes(command) ?: return null
        val expectedData = requestBytes.drop(1)

        val assembled = ArrayList<Int>()
        var started = false
        Elm327Protocol.payloadLines(rawResponse, command).forEach { line ->
            val frame = parseFrame(line)?.bytes ?: return@forEach
            if (frame.isEmpty()) return@forEach
            when (frame[0] ushr 4) {
                // Single and first frame: the length nibble and byte sit before the service.
                0 -> if (!started) {
                    assembled += frame.drop(1)
                    started = true
                }

                1 -> if (!started) {
                    assembled += frame.drop(2)
                    started = true
                }
                // Consecutive frame: one sequence byte, then the rest of the answer.
                2 -> if (started) assembled += frame.drop(1)
                else -> Unit
            }
        }

        if (!started) return null
        if (assembled.firstOrNull() != expectedService) return null
        if (assembled.drop(1).take(expectedData.size) != expectedData) return null
        return assembled.drop(1)
    }

    /**
     * Data bytes of the first positive answer to [command], when the adapter's header and
     * ISO-TP formatting are unknown. Works for ATH0/ATS0 polling and ATH1/ATS1 probe framing.
     */
    public fun payloadBytes(rawResponse: String, command: String): List<Int>? {
        val expectedService = expectedPositiveService(command) ?: return null
        val requestBytes = parseHexBytes(command) ?: return null
        val expectedPrefix = listOf(expectedService) + requestBytes.drop(1)

        val assembled = ArrayList<Int>()
        var mode = PayloadFrameMode.NONE
        var activeHeader: String? = null

        for (line in Elm327Protocol.payloadLines(rawResponse, command)) {
            val indexedBytes = parseElmIndexedLine(line)
            if (indexedBytes != null) {
                if (mode == PayloadFrameMode.NONE) {
                    if (indexedBytes.startsWithBytes(expectedPrefix)) {
                        assembled += indexedBytes
                        mode = PayloadFrameMode.ELM_INDEXED
                    }
                } else if (mode == PayloadFrameMode.ELM_INDEXED) {
                    assembled += indexedBytes
                }
                continue
            }

            val frame = parseStrictFrame(line) ?: continue
            val bytes = frame.bytes
            if (mode == PayloadFrameMode.NONE) {
                val pciType = bytes[0] ushr 4
                when {
                    // Headerless / PCI-free response (`ATH0` single frame or pre-assembled line).
                    bytes.startsWithBytes(expectedPrefix) -> {
                        assembled += bytes
                        mode = PayloadFrameMode.SINGLE
                        break
                    }
                    // ISO-TP first frame: 2-byte PCI (`1x yy`) before the positive service byte.
                    pciType == 1 && bytes.drop(2).startsWithBytes(expectedPrefix) -> {
                        assembled += bytes.drop(2)
                        mode = PayloadFrameMode.ISO_TP_MULTI
                        activeHeader = frame.header
                    }
                    // ISO-TP single frame (`0x`) or generic 1-byte PCI prefix before the service.
                    bytes.drop(1).startsWithBytes(expectedPrefix) -> {
                        assembled += bytes.drop(1)
                        mode = PayloadFrameMode.SINGLE
                        break
                    }
                }
            } else if (mode == PayloadFrameMode.ISO_TP_MULTI) {
                val pciType = bytes[0] ushr 4
                val headerMatches = activeHeader == null || frame.header == null || frame.header == activeHeader
                if (pciType == 2 && headerMatches) {
                    assembled += bytes.drop(1)
                }
            }
        }

        if (mode == PayloadFrameMode.NONE) return null
        return assembled.drop(1)
    }

    private enum class PayloadFrameMode { NONE, SINGLE, ISO_TP_MULTI, ELM_INDEXED }

    private fun List<Int>.startsWithBytes(prefix: List<Int>): Boolean =
        size >= prefix.size && prefix.indices.all { index -> this[index] == prefix[index] }

    /** Parses an ELM327 `ATH0` multi-frame line such as `0:620101...` or `1: 19 00 00...`. */
    private fun parseElmIndexedLine(line: String): List<Int>? {
        val colonIndex = line.indexOf(':')
        if (colonIndex !in 1..2) return null
        val prefix = line.substring(0, colonIndex)
        if (prefix.any { !it.isHexDigit() }) return null
        val compact = line.substring(colonIndex + 1).replace(WHITESPACE, "")
        return parseHexBytes(compact)
    }

    /** Like [parseFrame], but rejects lines containing any non-hex payload token. */
    private fun parseStrictFrame(line: String): Frame? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        val tokens = trimmed.split(WHITESPACE).filter(String::isNotEmpty)
        if (tokens.isEmpty()) return null

        val compact = tokens.singleOrNull()
        val header: String?
        val payloadTokens: List<String>
        if (compact != null && compact.length > HEADER_LENGTHS.min() && compact.length % 2 == 1 &&
            compact.take(COMPACT_HEADER_LENGTH).all { it.isHexDigit() }
        ) {
            header = compact.take(COMPACT_HEADER_LENGTH).uppercase()
            payloadTokens = listOf(compact.drop(COMPACT_HEADER_LENGTH))
        } else {
            val hasHeader = tokens.size > 1 && tokens.first().let { token ->
                token.length in HEADER_LENGTHS && token.all { it.isHexDigit() }
            }
            header = if (hasHeader) tokens.first().uppercase() else null
            payloadTokens = if (hasHeader) tokens.drop(1) else tokens
        }
        val bytes = ArrayList<Int>()
        for (token in payloadTokens) {
            val parsed = parseHexBytes(token) ?: return null
            bytes += parsed
        }
        if (bytes.isEmpty()) return null
        return Frame(header, bytes)
    }

    private fun parseLine(line: String): ParsedLine? {
        val frame = parseFrame(line) ?: return null
        val bytes = frame.bytes
        val firstByte = bytes.first()
        val pciType = firstByte ushr 4
        val serviceIndex = when (pciType) {
            0 -> 1
            1 -> 2
            // Consecutive and flow-control frames carry no service byte of their own.
            2, 3 -> return null
            else -> 0
        }
        val service = bytes.getOrNull(serviceIndex) ?: return null
        val negativeResponseCode = if (service == NEGATIVE_RESPONSE_SERVICE) {
            bytes.getOrNull(serviceIndex + 2)
        } else {
            null
        }
        return ParsedLine(frame.header, service, negativeResponseCode, bytes.drop(serviceIndex + 1))
    }

    /**
     * Hex bytes of one adapter answer line with the optional CAN header split off.
     *
     * `ATS1` (the state the probe leaves behind) prints `7E8 06 41 00 BE 3E B8 13`, and a spaceless
     * line such as `7E8064100BE3EB813` is the same answer without token boundaries.
     */
    private fun parseFrame(line: String): Frame? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        val tokens = trimmed.split(WHITESPACE).filter(String::isNotEmpty)
        if (tokens.isEmpty()) return null

        val compact = tokens.singleOrNull()
        val header: String?
        val payloadTokens: List<String>
        if (compact != null && compact.length > HEADER_LENGTHS.min() && compact.length % 2 == 1 &&
            compact.take(COMPACT_HEADER_LENGTH).all { it.isHexDigit() }
        ) {
            header = compact.take(COMPACT_HEADER_LENGTH).uppercase()
            payloadTokens = listOf(compact.drop(COMPACT_HEADER_LENGTH))
        } else {
            val hasHeader = tokens.size > 1 && tokens.first().let { token ->
                token.length in HEADER_LENGTHS && token.all { it.isHexDigit() }
            }
            header = if (hasHeader) tokens.first().uppercase() else null
            payloadTokens = if (hasHeader) tokens.drop(1) else tokens
        }
        val bytes = payloadTokens.mapNotNull(::parseHexBytes).flatten()
        if (bytes.isEmpty()) return null
        return Frame(header, bytes)
    }

    private data class Frame(
        val header: String?,
        val bytes: List<Int>,
    )

    private fun hasMatchingRequestData(parsed: ParsedLine, command: String): Boolean {
        val requestBytes = parseHexBytes(command) ?: return false
        val expectedData = requestBytes.drop(1)
        return parsed.data.size >= expectedData.size && parsed.data.take(expectedData.size) == expectedData
    }

    private fun parseHexBytes(token: String): List<Int>? {
        if (token.isEmpty() || token.length % 2 != 0 || token.any { !it.isHexDigit() }) return null
        return token.chunked(2).mapNotNull { byte -> byte.toIntOrNull(16) }
    }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this.uppercaseChar() in 'A'..'F'

    private data class ParsedLine(
        val header: String?,
        val service: Int,
        val negativeResponseCode: Int?,
        val data: List<Int>,
    )

    private val WHITESPACE: Regex = Regex("\\s+")
    private val HEADER_LENGTHS: Set<Int> = setOf(3, 8)
    private const val COMPACT_HEADER_LENGTH: Int = 3
    private const val NEGATIVE_RESPONSE_SERVICE: Int = 0x7F
}

/** Parsed positive/negative state for one probe query. */
public data class UdsProbeAnswer(
    public val isPositive: Boolean,
    public val respondentHeader: String?,
    public val negativeResponseCode: Int?,
)

/** One captured ECU query result. */
@Serializable
public data class UdsProbeResult(
    public val header: String,
    public val command: String,
    public val rawResponse: String,
    public val isPositiveResponse: Boolean,
    public val elapsedMs: Long,
    public val respondentHeader: String? = null,
    public val negativeResponseCode: Int? = null,
)

/** Shareable, versioned report from one UDS probe. */
@Serializable
public data class UdsProbeReport(
    public val schemaVersion: Int = UDS_PROBE_SCHEMA_VERSION,
    public val createdAtMillis: Long,
    public val adapterIdentity: String? = null,
    public val vehicleName: String? = null,
    public val results: List<UdsProbeResult>,
) {
    /** Queries that came back positive. */
    public val answeredCount: Int get() = results.count { it.isPositiveResponse }

    /**
     * Controllers that answered at least one query, in plan order. A controller that only returned a
     * negative response is listed as well: its address is reachable, which is what the probe is for.
     */
    public val respondedHeaders: List<String>
        get() = results.asSequence()
            .mapNotNull(UdsProbeResult::respondentHeader)
            .distinct()
            .toList()
}

/** JSON codec and file naming for shareable UDS probe reports. */
public object UdsProbeReportCodec {
    /** Stable, readable JSON with optional null fields omitted. */
    public val json: Json = Json {
        encodeDefaults = false
        explicitNulls = false
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    /** Encodes [report] as pretty JSON. */
    public fun encode(report: UdsProbeReport): String =
        json.encodeToString(UdsProbeReport.serializer(), report)

    /** Decodes a supported, non-empty probe report. */
    public fun decode(text: String): UdsProbeReport {
        val report = json.decodeFromString(UdsProbeReport.serializer(), text)
        require(report.schemaVersion == UDS_PROBE_SCHEMA_VERSION) {
            "Unsupported UDS probe schema ${report.schemaVersion}; expected $UDS_PROBE_SCHEMA_VERSION"
        }
        require(report.results.isNotEmpty()) { "UDS probe report must contain at least one result" }
        return report
    }

    /** Creates a stable UTC filename for a probe report. */
    public fun fileName(createdAtMillis: Long): String = "uds-probe-${utcStamp(createdAtMillis)}.json"
}

/** Byte offset inside an answer payload that moved between the resting and the operated scan. */
@Serializable
public data class UdsByteChange(
    /** Offset counted from the first byte after the positive service, so a `22` identifier byte is included. */
    public val index: Int,
    /** Value in the resting scan, uppercase hex, or empty when the operated answer is longer. */
    public val before: String,
    /** Value in the operated scan, uppercase hex, or empty when the resting answer was longer. */
    public val after: String,
)

/** Values [UdsDiffUncompared] writes where a pass has no raw answer line to quote. */
public object UdsDiffNote {
    /** That pass answered positively and the payload decoded; listed only when the other pass did not. */
    public const val ANSWERED: String = "ANSWERED"

    /** The query was not part of that pass at all. */
    public const val NOT_ASKED: String = "NOT ASKED"

    /** The adapter returned nothing before the timeout. */
    public const val TIMEOUT: String = "TIMEOUT"
}

/**
 * One diff-scan query the two passes could not compare, with what each pass answered instead.
 *
 * This is where an unsupported identifier shows up: `01A4` on this car answers `NO DATA` on the
 * broadcast and `7F 01 12` to the transmission, and neither answer produces a payload to diff, so the
 * query would otherwise disappear from the report entirely.
 */
@Serializable
public data class UdsDiffUncompared(
    public val header: String,
    public val command: String,
    public val description: String? = null,
    /** Resting pass: a short raw answer line (`NO DATA`), `7F 22 31`, or a [UdsDiffNote] value. */
    public val baseline: String,
    /** Operated pass, in the same form as [baseline]. */
    public val action: String,
) {
    /** True when neither pass answered, so the obstacle is the car's support, not the operated state. */
    public val unansweredInBothPasses: Boolean
        get() = baseline != UdsDiffNote.ANSWERED && action != UdsDiffNote.ANSWERED

    /** True when exactly one pass answered, which is the case a diff can never settle. */
    public val answeredInOnePassOnly: Boolean
        get() = (baseline == UdsDiffNote.ANSWERED) != (action == UdsDiffNote.ANSWERED)
}

/** Comparison of the resting and the operated answer to one query. */
@Serializable
public data class UdsDiffEntry(
    public val header: String,
    public val command: String,
    public val description: String? = null,
    /** Whole resting payload, uppercase hex, so a reader can check a byte index by eye. */
    public val baselineHex: String,
    /** Whole operated payload, uppercase hex. */
    public val actionHex: String,
    public val changes: List<UdsByteChange> = emptyList(),
) {
    /** True when at least one payload byte differs. */
    public val hasChanges: Boolean get() = changes.isNotEmpty()
}

/** Both passes of the diff scan, the byte changes between them, and the raw answers behind them. */
@Serializable
public data class UdsDiffReport(
    public val schemaVersion: Int = UDS_DIFF_SCHEMA_VERSION,
    public val createdAtMillis: Long,
    public val baselineAtMillis: Long? = null,
    public val adapterIdentity: String? = null,
    public val vehicleName: String? = null,
    /**
     * One entry per query both passes answered; a query only one pass answered is listed in
     * [UdsDiffReport.uncompared] instead.
     */
    public val entries: List<UdsDiffEntry>,
    /**
     * Queries the two passes could not compare, with what each pass answered instead.
     *
     * Unlike [entries] this keeps the negative cases: a `NO DATA`, a `7F <service> <nrc>` rejection,
     * a query one pass never asked, and an identifier neither pass answered (which is how an
     * unsupported PID such as `01A4` becomes visible in a shared report).
     */
    public val uncompared: List<UdsDiffUncompared> = emptyList(),
    /** Resting answers, exactly as the probe captured them. */
    public val baseline: List<UdsProbeResult> = emptyList(),
    /** Operated answers, exactly as the probe captured them. */
    public val action: List<UdsProbeResult> = emptyList(),
) {
    /** Number of payload bytes that moved in total. */
    public val changedByteCount: Int get() = entries.sumOf { entry -> entry.changes.size }

    /** Number of queries whose answer changed at all. */
    public val changedEntryCount: Int get() = entries.count(UdsDiffEntry::hasChanges)

    /** Queries both passes answered, whether or not their bytes moved. */
    public val comparedCount: Int get() = entries.size

    /** Queries the two passes could not compare, whatever the reason. */
    public val uncomparedCount: Int get() = uncompared.size

    /** Queries neither pass answered: the car does not expose them, whatever the operated state. */
    public val unansweredInBothPassesCount: Int
        get() = uncompared.count(UdsDiffUncompared::unansweredInBothPasses)
}

/** Compares two passes of the diff scan byte by byte. */
public object UdsDiff {
    /**
     * Aligns the positive answers of [baseline] and [action] by `(header, command)` and records
     * every payload offset whose value changed. A query missing from either pass, or answered
     * negatively in either one, is not compared.
     */
    public fun compare(
        baseline: List<UdsProbeResult>,
        action: List<UdsProbeResult>,
    ): List<UdsDiffEntry> {
        val resting = baseline
            .filter { result ->
                result.isPositiveResponse &&
                    UdsProbeProtocol.positiveResponsePayload(result.rawResponse, result.command) != null
            }
            .associateBy { result -> result.header to result.command }
        return action
            .filter { result -> result.isPositiveResponse }
            .mapNotNull { operated ->
                val before = resting[operated.header to operated.command] ?: return@mapNotNull null
                val beforeBytes = UdsProbeProtocol.positiveResponsePayload(before.rawResponse, before.command)
                    ?: return@mapNotNull null
                val afterBytes = UdsProbeProtocol.positiveResponsePayload(operated.rawResponse, operated.command)
                    ?: return@mapNotNull null
                val size = maxOf(beforeBytes.size, afterBytes.size)
                val changes = (0 until size).mapNotNull { index ->
                    val rest = beforeBytes.getOrNull(index)
                    val moved = afterBytes.getOrNull(index)
                    if (rest == moved) null else UdsByteChange(index, rest.toHexOrEmpty(), moved.toHexOrEmpty())
                }
                UdsDiffEntry(
                    header = operated.header,
                    command = operated.command,
                    description = describe(operated.header, operated.command),
                    baselineHex = beforeBytes.joinToString(" ") { byte -> byte.toHexByte() },
                    actionHex = afterBytes.joinToString(" ") { byte -> byte.toHexByte() },
                    changes = changes,
                )
            }
    }

    /**
     * The queries of [baseline] and [action] that [compare] could not compare, in capture order, with
     * what each pass answered instead.
     *
     * A query neither pass answered is kept, which is the difference between "nothing moved" and
     * "this identifier is not supported": the shared report names it instead of staying silent.
     */
    public fun uncompared(
        baseline: List<UdsProbeResult>,
        action: List<UdsProbeResult>,
    ): List<UdsDiffUncompared> {
        val resting = baseline.associateBy { result -> result.header to result.command }
        val operated = action.associateBy { result -> result.header to result.command }
        val keys = (baseline.map { result -> result.header to result.command } +
            action.map { result -> result.header to result.command }).distinct()
        return keys.mapNotNull { key ->
            val before = resting[key]
            val after = operated[key]
            if (before.isComparable() && after.isComparable()) return@mapNotNull null
            UdsDiffUncompared(
                header = key.first,
                command = key.second,
                description = describe(key.first, key.second),
                baseline = noteOf(before),
                action = noteOf(after),
            )
        }
    }

    /** True when [this] is a positive answer whose payload decodes, which is what a diff needs. */
    private fun UdsProbeResult?.isComparable(): Boolean =
        this != null && isPositiveResponse &&
            UdsProbeProtocol.positiveResponsePayload(rawResponse, command) != null

    /** Short, quotable statement of what one pass did with a query. */
    private fun noteOf(result: UdsProbeResult?): String {
        if (result == null) return UdsDiffNote.NOT_ASKED
        if (result.isComparable()) return UdsDiffNote.ANSWERED
        val negativeCode = result.negativeResponseCode
        if (negativeCode != null) {
            return "7F ${result.command.take(2).uppercase()} ${negativeCode.toHexByte()}"
        }
        val line = result.rawResponse.lines()
            .map { line -> line.replace(">", "").trim() }
            .lastOrNull { line -> line.isNotEmpty() }
        return line?.take(RAW_NOTE_LIMIT) ?: UdsDiffNote.TIMEOUT
    }

    /** What the diff plan says the query is about, for a report a reader can follow without the plan. */
    private fun describe(header: String, command: String): String? =
        UdsDiffProbePlan.queries
            .firstOrNull { query -> query.header == header && query.command == command }
            ?.description

    private fun Int?.toHexOrEmpty(): String = this?.toHexByte().orEmpty()

    private fun Int.toHexByte(): String = toString(16).uppercase().padStart(2, '0')

    /** Longest raw answer line kept in a report: enough to recognise `NO DATA`, not a whole dump. */
    private const val RAW_NOTE_LIMIT: Int = 48
}

/** JSON codec and file naming for a two-step diff scan report. */
public object UdsDiffReportCodec {
    /** Stable, readable JSON with optional null fields omitted. */
    public val json: Json = Json {
        encodeDefaults = false
        explicitNulls = false
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    /** Encodes [report] as pretty JSON. */
    public fun encode(report: UdsDiffReport): String =
        json.encodeToString(UdsDiffReport.serializer(), report)

    /** Decodes a supported diff report. */
    public fun decode(text: String): UdsDiffReport {
        val report = json.decodeFromString(UdsDiffReport.serializer(), text)
        require(report.schemaVersion == UDS_DIFF_SCHEMA_VERSION) {
            "Unsupported UDS diff schema ${report.schemaVersion}; expected $UDS_DIFF_SCHEMA_VERSION"
        }
        return report
    }

    /** Creates a stable UTC filename for a diff report. */
    public fun fileName(createdAtMillis: Long): String = "uds-diff-${utcStamp(createdAtMillis)}.json"
}

/** One command the probe writes; [query] is null for setup and restore commands. */
public data class UdsProbeStep(
    public val command: String,
    public val query: UdsProbeQuery? = null,
)

/** Expands a plan into the exact command order the adapter sees. */
public fun udsProbeSteps(queries: List<UdsProbeQuery> = UdsProbePlan.queries): List<UdsProbeStep> = buildList {
    add(UdsProbeStep(UdsProbeProtocol.HEADERS_ON_COMMAND))
    // Spaced answers are what the parser reads and what a three-digit header needs.
    add(UdsProbeStep(UdsProbeProtocol.SPACES_ON_COMMAND))
    // Pin the transmit header before the first query so the walk does not depend on what the adapter
    // was left with; the same command also restores it at the end.
    add(UdsProbeStep(UdsProbeProtocol.headerSwitchCommand(UdsProbePlan.STANDARD_HEADER)))
    // Functional `7DF` requests are answered from `7E8` and up, which auto addressing covers.
    add(UdsProbeStep(UdsProbeProtocol.AUTO_RECEIVE_ADDRESS_COMMAND))
    var previousHeader = UdsProbePlan.STANDARD_HEADER
    queries.forEach { query ->
        if (query.header != previousHeader) {
            add(UdsProbeStep(UdsProbeProtocol.headerSwitchCommand(query.header)))
            // A physical request is answered from request + 8; the adapter's default filter would
            // drop that frame before the app could see it.
            add(
                UdsProbeStep(
                    UdsProbeProtocol.responderHeader(query.header)
                        ?.let(UdsProbeProtocol::receiveFilterCommand)
                        ?: UdsProbeProtocol.AUTO_RECEIVE_ADDRESS_COMMAND,
                ),
            )
            previousHeader = query.header
        }
        add(UdsProbeStep(query.command, query))
    }
    UdsProbeProtocol.restoreCommands.forEach { command -> add(UdsProbeStep(command)) }
}
