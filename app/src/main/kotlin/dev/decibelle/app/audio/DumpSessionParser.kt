package dev.decibelle.app.audio

/**
 * One playback audio session discovered in `dumpsys audio` (or `dumpsys media.audio_flinger`)
 * output.
 *
 * @property sessionId Android audio session id (always `> 0`).
 * @property packageName Owning package when it could be resolved, otherwise `null`.
 * @property uid Owning uid when present in the dump, otherwise `null`.
 * @property state Lower-case player state (`"started"`, `"paused"`, ...) or `null` when the
 *   source section carries no state (e.g. audio_flinger session refs).
 */
data class DumpAudioSession(
    val sessionId: Int,
    val packageName: String?,
    val uid: Int?,
    val state: String?,
)

/**
 * Pure-Kotlin, allocation-light parser for the textual output of `dumpsys audio`.
 *
 * Understands the formats Android has used for playback activity since API 28:
 *
 * ```
 * ID:15 -- type:android.media.AudioTrack -- u/pid:10123/4567 -- state:started -- attr:... -- session:1234
 * AudioPlaybackConfiguration piid:15 deviceId:3 type:android.media.AudioTrack u/pid:10123/4567 state:started attr:... sessionId:1234
 * ```
 *
 * plus audio-focus stack lines (`pack: com.foo -- ... -- uid: 10123`) used to resolve
 * uid → package, and the audio_flinger `Global session refs:` table.
 *
 * Only sessions `> 0` in an active playback state are returned; recording configurations,
 * released / stopped / idle players and malformed lines are ignored. Never throws.
 */
object DumpSessionParser {

    /** Hard bounds so a pathological dump can never stall the caller. */
    const val MAX_LINES: Int = 50_000
    const val MAX_LINE_LENGTH: Int = 4_096

    private val SESSION_REGEX = Regex("""\b(?:sessionId|session)\s*[:=]\s*(-?\d{1,10})\b""")
    private val STATE_REGEX = Regex("""\bstate\s*[:=]\s*([A-Za-z_]{1,32})""")
    private val PACKAGE_REGEX =
        Regex("""\b(?:packageName|package|pack|pkg)\s*[:=]\s*([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)""")
    private val UPID_REGEX = Regex("""\bu/pid\s*:\s*(\d{1,10})\s*/\s*(\d{1,10})""")
    private val UID_REGEX = Regex("""\buid\s*[:=]\s*(\d{1,10})\b""")
    private val PLAYER_TYPE_REGEX = Regex("""\btype\s*[:=]\s*([A-Za-z0-9_.$]{1,96})""")
    private val PACKAGE_TOKEN_REGEX = Regex("""^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+$""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    private const val SESSION_REFS_HEADER = "global session refs"

    private val ACTIVE_STATES = setOf("started", "playing", "active")
    private val PAUSED_STATES = setOf("paused")

    /**
     * Parses [dump] and returns de-duplicated active playback sessions in first-seen order.
     *
     * @param includePaused also return paused players (they can resume at any time).
     */
    fun parse(dump: String?, includePaused: Boolean = false): List<DumpAudioSession> {
        if (dump.isNullOrBlank()) return emptyList()

        val uidToPackage = HashMap<Int, String>()
        val candidates = ArrayList<DumpAudioSession>()
        var inSessionRefs = false
        var lineCount = 0

        for (rawLine in dump.lineSequence()) {
            if (++lineCount > MAX_LINES) break
            val line = if (rawLine.length > MAX_LINE_LENGTH) rawLine.substring(0, MAX_LINE_LENGTH) else rawLine
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                inSessionRefs = false
                continue
            }

            // audio_flinger "Global session refs:" table: "session cnt pid uid [name]" rows.
            if (trimmed.startsWith(SESSION_REFS_HEADER, ignoreCase = true)) {
                inSessionRefs = true
                continue
            }
            if (inSessionRefs) {
                val row = parseSessionRefRow(trimmed)
                when {
                    row != null -> {
                        if (row.sessionId > 0) candidates += row
                        continue
                    }
                    trimmed.startsWith("session", ignoreCase = true) -> continue // column header
                    else -> inSessionRefs = false // fall through: a new section started
                }
            }

            val pkg = PACKAGE_REGEX.find(line)?.groupValues?.get(1)
            val uid = UPID_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()
                ?: UID_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()
            if (pkg != null && uid != null && !uidToPackage.containsKey(uid)) {
                uidToPackage[uid] = pkg
            }

            val sessionMatch = SESSION_REGEX.find(line) ?: continue
            val sessionId = sessionMatch.groupValues[1].toIntOrNull() ?: continue
            if (sessionId <= 0) continue
            if (isRecordingLine(line)) continue

            // Playback activity lines always carry a player state; lines without one
            // (recording configs, effect dumps, ...) are not playback evidence.
            val state = STATE_REGEX.find(line)?.groupValues?.get(1)?.lowercase() ?: continue
            val accepted = state in ACTIVE_STATES || (includePaused && state in PAUSED_STATES)
            if (!accepted) continue

            candidates += DumpAudioSession(sessionId = sessionId, packageName = pkg, uid = uid, state = state)
        }

        // Resolve packages via uid, then de-duplicate (prefer entries with a package, then "started").
        val merged = LinkedHashMap<Int, DumpAudioSession>()
        for (candidate in candidates) {
            val resolved = if (candidate.packageName == null && candidate.uid != null) {
                candidate.copy(packageName = uidToPackage[candidate.uid])
            } else {
                candidate
            }
            val existing = merged[resolved.sessionId]
            merged[resolved.sessionId] = if (existing == null) resolved else preferred(existing, resolved)
        }
        return merged.values.toList()
    }

    /** Convenience view: `sessionId -> packageName` (package may be `null`). */
    fun parseSessionMap(dump: String?, includePaused: Boolean = false): Map<Int, String?> {
        val out = LinkedHashMap<Int, String?>()
        for (session in parse(dump, includePaused)) out[session.sessionId] = session.packageName
        return out
    }

    private fun preferred(a: DumpAudioSession, b: DumpAudioSession): DumpAudioSession {
        val packageName = a.packageName ?: b.packageName
        val uid = a.uid ?: b.uid
        val state = when {
            a.state in ACTIVE_STATES -> a.state
            b.state in ACTIVE_STATES -> b.state
            else -> a.state ?: b.state
        }
        return DumpAudioSession(sessionId = a.sessionId, packageName = packageName, uid = uid, state = state)
    }

    private fun isRecordingLine(line: String): Boolean {
        val type = PLAYER_TYPE_REGEX.find(line)?.groupValues?.get(1)
        if (type != null && type.contains("AudioRecord", ignoreCase = true)) return true
        return line.contains("riid", ignoreCase = true) ||
            line.contains("source:") ||
            line.contains("source client", ignoreCase = true)
    }

    /** `"   1234    1   4567  10123  com.spotify.music"` → session 1234 (pkg optional). */
    private fun parseSessionRefRow(trimmed: String): DumpAudioSession? {
        val parts = trimmed.split(WHITESPACE_REGEX)
        if (parts.size < 4) return null
        val sessionId = parts[0].toIntOrNull() ?: return null
        if (parts[1].toIntOrNull() == null || parts[2].toIntOrNull() == null) return null
        val uid = parts[3].toIntOrNull() ?: return null
        if (sessionId <= 0) return SKIPPED_ROW
        val pkg = parts.getOrNull(4)?.takeIf { PACKAGE_TOKEN_REGEX.matches(it) }
        return DumpAudioSession(sessionId = sessionId, packageName = pkg, uid = uid, state = null)
    }

    /** Marker for a well-formed session-ref row with an invalid session id (filtered later). */
    private val SKIPPED_ROW = DumpAudioSession(sessionId = 0, packageName = null, uid = null, state = null)
}
