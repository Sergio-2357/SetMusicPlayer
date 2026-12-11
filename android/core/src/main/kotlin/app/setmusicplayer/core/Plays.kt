package app.setmusicplayer.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.math.floor
import kotlin.math.pow

/**
 * One device's listens of one song (SEMANTICS §15): [count] listens, and
 * [score], the listens decayed to the time [at] of the last one, in millionths.
 */
data class PlayStat(val count: Long, val score: Long, val at: Long)

/** Play counts and the playlist order they give (SEMANTICS §15, FORMAT §5.4). */
object Plays {
    /**
     * The playlist order's k (a setting, SEMANTICS §15): a playlist's total is divided
     * by |p|^(1/k); k goes from 1 to 5 in steps of 0.5.
     */
    const val DEFAULT_SIZE_ROOT = 2.0
    const val MIN_SIZE_ROOT = 1.0
    const val MAX_SIZE_ROOT = 5.0
    const val SIZE_ROOT_STEP = 0.5

    /** The nearest allowed k: rounded to a half (halves up), then into 1–5 (FORMAT §7). */
    fun clampSizeRoot(value: Double): Double =
        (Math.floor(value / SIZE_ROOT_STEP + 0.5) * SIZE_ROOT_STEP).coerceIn(MIN_SIZE_ROOT, MAX_SIZE_ROOT)

    /** A listen weighs half as much every 30 days. */
    const val HALF_LIFE_MS = 30L * 24 * 60 * 60 * 1000

    /** 2026-01-01T00:00:00Z: weights are compared as of this moment. */
    const val EPOCH_MS = 1_767_225_600_000L

    private val BY_CODE_POINT = Comparator(Canonical::compare)

    /** [PlayStat.score] unit: one listen = 1 000 000. */
    const val UNIT = 1_000_000L

    /** [prev] (or nothing) plus one listen at [at] (Unix ms). */
    fun record(prev: PlayStat?, at: Long): PlayStat {
        if (prev == null) return PlayStat(1, UNIT, at)
        val elapsed = (at - prev.at).coerceAtLeast(0)
        val decayed = floor(prev.score * 2.0.pow(-elapsed.toDouble() / HALF_LIFE_MS) + 0.5).toLong()
        return PlayStat(prev.count + 1, decayed + UNIT, maxOf(at, prev.at))
    }

    /** A stat's weight as of [EPOCH_MS] (the same scale for every song and device). */
    fun weight(stat: PlayStat): Double = stat.score.toDouble() / UNIT * 2.0.pow((stat.at - EPOCH_MS).toDouble() / HALF_LIFE_MS)

    /** songId → weight, adding up every device's stats ([byDevice]: device → songId → stat) in device order. */
    fun weights(byDevice: Map<String, Map<String, PlayStat>>): Map<String, Double> {
        val total = HashMap<String, Double>()
        for (device in byDevice.keys.sortedWith(BY_CODE_POINT)) {
            for ((song, stat) in byDevice.getValue(device)) total[song] = (total[song] ?: 0.0) + weight(stat)
        }
        return total
    }

    /** Total listens of each song, all devices together. */
    fun counts(byDevice: Map<String, Map<String, PlayStat>>): Map<String, Long> {
        val total = HashMap<String, Long>()
        for (stats in byDevice.values) for ((song, stat) in stats) total[song] = (total[song] ?: 0) + stat.count
        return total
    }

    /** n^(1/root): exactly n for 1, the correctly rounded square root for 2. */
    fun sizeDivisor(n: Int, root: Double): Double = when (root) {
        1.0 -> n.toDouble()
        2.0 -> Math.sqrt(n.toDouble())
        else -> Math.pow(n.toDouble(), 1.0 / root)
    }

    /**
     * A playlist's weight: its songs' weights, added in songId order, divided by the
     * [root]-th root of its number of songs; 0 if empty.
     */
    fun playlistWeight(songs: Collection<String>, weights: Map<String, Double>, root: Double = DEFAULT_SIZE_ROOT): Double {
        val distinct = songs.toSortedSet(BY_CODE_POINT)
        if (distinct.isEmpty()) return 0.0
        return distinct.sumOf { weights[it] ?: 0.0 } / sizeDivisor(distinct.size, root)
    }

    /** [order] (the name order) re-sorted by weight, heaviest first; equal weights keep [order]. */
    fun rank(
        order: List<String>,
        songsOf: (String) -> Collection<String>,
        weights: Map<String, Double>,
        root: Double = DEFAULT_SIZE_ROOT,
    ): List<String> {
        val weight = order.associateWith { playlistWeight(songsOf(it), weights, root) }
        return order.sortedByDescending { weight.getValue(it) }
    }

    // --- plays/<deviceId>.json (FORMAT §5.4) ---

    data class File(val device: String, val songs: Map<String, PlayStat>)

    fun encodeFile(file: File): JsonObject = JsonObject(
        linkedMapOf(
            "format" to JsonPrimitive(FORMAT_VERSION),
            "device" to JsonPrimitive(file.device),
            "songs" to encodeStats(file.songs),
        ),
    )

    /** Reads a plays file; songs with missing or bad fields are skipped. */
    fun decodeFile(e: JsonElement): File {
        val o = e as? JsonObject ?: throw FormatException("plays file: not an object")
        Codec.checkFormat(o)
        val device = (o["device"] as? JsonPrimitive)?.content ?: throw FormatException("plays file: no device")
        return File(device, decodeStats(o["songs"]))
    }

    /** The `songs` object of a plays file. */
    fun encodeStats(songs: Map<String, PlayStat>): JsonObject = JsonObject(
        songs.toSortedMap(BY_CODE_POINT).mapValues { (_, s) ->
            JsonObject(linkedMapOf("n" to JsonPrimitive(s.count), "s" to JsonPrimitive(s.score), "at" to JsonPrimitive(s.at)))
        },
    )

    fun decodeStats(e: JsonElement?): Map<String, PlayStat> = (e as? JsonObject).orEmpty().mapNotNull { (id, v) ->
        val s = v as? JsonObject ?: return@mapNotNull null
        fun long(k: String) = (s[k] as? JsonPrimitive)?.longOrNull
        val count = long("n")?.takeIf { it > 0 } ?: return@mapNotNull null
        id to PlayStat(count, long("s")?.coerceAtLeast(0) ?: return@mapNotNull null, long("at") ?: return@mapNotNull null)
    }.toMap()
}
