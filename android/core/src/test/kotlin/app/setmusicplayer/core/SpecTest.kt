package app.setmusicplayer.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.io.File

/** Runs the shared test cases in /spec/testcases against the Kotlin core. */
class SpecTest {
    private val dir = File(System.getProperty("spec.testcases") ?: "../../spec/testcases")

    private fun load(name: String): JsonObject = Json.parseToJsonElement(File(dir, name).readText()).jsonObject

    private fun cases(name: String): List<JsonObject> = load(name).getValue("cases").jsonArray.map { it.jsonObject }

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonObject.strOrNull(key: String) = this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private fun named(name: String, block: (JsonObject) -> Unit): List<DynamicTest> =
        cases(name).map { c -> dynamicTest(c.strOrNull("name") ?: c.toString()) { block(c) } }

    private fun stateFrom(ops: JsonElement): LibraryState =
        LibraryState().also { s -> ops.jsonArray.forEach { Merge.apply(s, Codec.decodeOp(it)) } }

    private fun canonical(state: LibraryState) = Canonical.encode(JsonObject(Codec.encodeState(state)))

    // --- random -----------------------------------------------------------------------------

    @TestFactory
    fun random() = named("random.json") { c ->
        val rng = SplitMix64(c.str("seed").toULong().toLong())
        val expected = c.getValue("values").jsonArray
        val got: List<JsonElement> = List(expected.size) {
            when (c.str("kind")) {
                "u64" -> JsonPrimitive(rng.nextU64().toULong().toString(16).padStart(16, '0'))
                "nextInt" -> JsonPrimitive(rng.nextInt(c.getValue("bound").jsonPrimitive.int))
                "playlistId" -> JsonPrimitive(Ids.newPlaylistId(rng))
                else -> JsonPrimitive(Ids.newDeviceId(rng))
            }
        }
        assertEquals(expected.toList(), got)
    }

    // --- fingerprint ------------------------------------------------------------------------

    private fun buildBytes(segments: JsonArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (seg in segments.map { it.jsonObject }) {
            when {
                "ascii" in seg -> out.write(seg.str("ascii").toByteArray(Charsets.US_ASCII))
                "hex" in seg -> seg.str("hex").chunked(2).forEach { out.write(it.toInt(16)) }
                "fill" in seg -> repeat(seg.getValue("count").jsonPrimitive.int) { out.write(seg.getValue("fill").jsonPrimitive.int) }
                else -> {
                    val start = seg["start"]?.jsonPrimitive?.int ?: 0
                    repeat(seg.getValue("pattern").jsonPrimitive.int) { i -> out.write(((start + i) * 31 + 7) % 256) }
                }
            }
        }
        return out.toByteArray()
    }

    @TestFactory
    fun fingerprint() = named("fingerprint.json") { c ->
        val src = BytesSource(buildBytes(c.getValue("segments").jsonArray))
        val payload = c.getValue("payload").jsonArray.map { it.jsonPrimitive.long }
        assertEquals(payload[0] to payload[1], Fingerprint.payloadRange(src))
        assertEquals(c.str("songId"), Fingerprint.songId(src))
    }

    @Test
    fun fingerprintFileSourceMatchesBytes() {
        val data = buildBytes(Json.parseToJsonElement("""[{"ascii":"ID3"},{"hex":"04000000000014"},{"fill":0,"count":20},{"pattern":600000}]""").jsonArray)
        val tmp = File.createTempFile("fingerprint", ".mp3")
        try {
            tmp.writeBytes(data)
            assertEquals(Fingerprint.songId(BytesSource(data)), ChannelSource.open(tmp.path) { Fingerprint.songId(it) })
        } finally {
            tmp.delete()
        }
    }

    // --- clock --------------------------------------------------------------------------------

    @TestFactory
    fun clock() = named("clock.json") { c ->
        var wall = 0L
        val clock = HlcClock(c.str("device"), { wall }, c.strOrNull("last"))
        for (step in c.getValue("steps").jsonArray.map { it.jsonObject }) {
            if ("observe" in step) {
                clock.observe(step.str("observe"))
            } else {
                wall = step.getValue("wall").jsonPrimitive.long
                assertEquals(step.str("now"), clock.now())
            }
        }
    }

    @Test
    fun clockInvalid() {
        for (bad in load("clock.json").getValue("invalid").jsonArray) {
            assertThrows(IllegalArgumentException::class.java) { Hlc.parse(bad.jsonPrimitive.content) }
        }
    }

    // --- codec --------------------------------------------------------------------------------

    @Test
    fun codec() {
        val data = load("codec.json")
        for (op in data.getValue("roundtripOps").jsonArray) {
            assertEquals(op, Codec.encodeOp(Codec.decodeOp(op)))
        }
        for (case in data.getValue("invalidOps").jsonArray.map { it.jsonObject }) {
            val ex = assertThrows(FormatException::class.java, { Codec.decodeOp(case.getValue("op")) }, case.str("name"))
            assertTrue(ex !is UnsupportedFormatException, case.str("name"))
        }
        for (case in data.getValue("unsupportedOps").jsonArray.map { it.jsonObject }) {
            assertThrows(UnsupportedFormatException::class.java) { Codec.decodeOp(case.getValue("op")) }
        }
        for (state in data.getValue("roundtripStates").jsonArray) {
            assertEquals(state, Codec.encodeStateFile(Codec.decodeStateFile(state)))
        }
        for (batch in data.getValue("batches").jsonArray) {
            assertEquals(batch, Codec.encodeBatch(Codec.decodeBatch(batch)))
        }
        for (snap in data.getValue("snapshots").jsonArray) {
            assertEquals(snap, Codec.encodeSnapshot(Codec.decodeSnapshot(snap)))
        }
        for (case in data.getValue("unsupportedFiles").jsonArray.map { it.jsonObject }) {
            assertThrows(UnsupportedFormatException::class.java) {
                if (case.str("kind") == "batch") Codec.decodeBatch(case.getValue("file")) else Codec.decodeSnapshot(case.getValue("file"))
            }
        }
    }

    @Test
    fun canonicalMatchesPythonEscaping() {
        val value = Json.parseToJsonElement("""{"b":"é\"\\\n\u0001\u007f","a":[1,true,null]}""")
        assertEquals("{\"a\":[1,true,null],\"b\":\"é\\\"\\\\\\n\\u0001\u007f\"}", Canonical.encode(value))
    }

    // --- merge ----------------------------------------------------------------------------------

    @TestFactory
    fun merge() = named("merge.json") { c ->
        val ops = c.getValue("ops").jsonArray.map(Codec::decodeOp)
        val expected = Canonical.encode(c.getValue("expected"))

        val orders = if (ops.size <= 6) permutations(ops) else (0 until 200).map { shuffled(ops, it.toLong()) }
        for (order in orders) {
            assertEquals(expected, canonical(LibraryState().also { s -> order.forEach { Merge.apply(s, it) } }))
        }
        assertEquals(expected, canonical(LibraryState().also { s -> (ops + ops).forEach { Merge.apply(s, it) } }))

        for (cut in 0..ops.size) {
            val left = LibraryState().also { s -> ops.take(cut).forEach { Merge.apply(s, it) } }
            val right = LibraryState().also { s -> ops.drop(cut).forEach { Merge.apply(s, it) } }
            val a = LibraryState().also { Merge.state(it, left); Merge.state(it, right) }
            val b = LibraryState().also { Merge.state(it, right); Merge.state(it, left); Merge.state(it, a) }
            assertEquals(expected, canonical(a))
            assertEquals(expected, canonical(b))
        }
    }

    private fun <T> permutations(items: List<T>): List<List<T>> =
        if (items.size <= 1) listOf(items) else items.indices.flatMap { i ->
            permutations(items.take(i) + items.drop(i + 1)).map { listOf(items[i]) + it }
        }

    private fun <T> shuffled(items: List<T>, seed: Long): List<T> {
        val rng = SplitMix64(seed)
        val out = items.toMutableList()
        for (i in out.size - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            out[i] = out[j].also { out[j] = out[i] }
        }
        return out
    }

    // --- view and expressions ---------------------------------------------------------------------

    private fun strings(e: JsonElement) = e.jsonArray.map { it.jsonPrimitive.content }

    @TestFactory
    fun view() = named("view.json") { c ->
        val view = LibraryView(stateFrom(c.getValue("ops")))
        assertEquals(strings(c.getValue("allSongs")), view.allSongs)
        assertEquals(strings(c.getValue("playlists")), view.playlistOrder)
        for ((pl, songs) in c.getValue("members").jsonObject) assertEquals(strings(songs), view.memberIds(pl))
    }

    @TestFactory
    fun expr() = named("expr.json") { c ->
        val view = LibraryView(stateFrom(c.getValue("ops")))
        for ((ref, exp) in c.getValue("expected").jsonObject) {
            val result = view.evaluate(ref)
            assertEquals(strings(exp.jsonObject.getValue("songs")), result.songs, ref)
            assertEquals(exp.jsonObject.getValue("broken").jsonPrimitive.boolean, result.broken, ref)
        }
    }

    // --- positions ------------------------------------------------------------------------------

    @TestFactory
    fun positions() = named("positions.json") { c ->
        val a = c.strOrNull("a")
        val b = c.strOrNull("b")
        if (c["error"]?.jsonPrimitive?.booleanOrNull == true) {
            assertThrows(InvalidKeyException::class.java) { Positions.keyBetween(a, b) }
        } else {
            val key = Positions.keyBetween(a, b)
            assertEquals(c.str("expected"), key)
            if (a != null) assertTrue(a < key)
            if (b != null) assertTrue(key < b)
        }
    }

    @Test
    fun positionsAppendSequence() {
        val seq = load("positions.json").getValue("appendSequence").jsonObject
        var last: String? = null
        val keys = List(seq.getValue("count").jsonPrimitive.int) { Positions.keyBetween(last, null).also { last = it } }
        assertEquals(strings(seq.getValue("expected")), keys)
    }

    // --- commands ---------------------------------------------------------------------------------

    @TestFactory
    fun commands() = named("commands.json") { c ->
        val state = stateFrom(c.getValue("ops"))
        val wall = c.getValue("wall").jsonPrimitive.long
        val clock = HlcClock(c.str("device"), { wall })
        c.getValue("ops").jsonArray.forEach { clock.observe(it.jsonObject.str("c")) }
        val commands = Commands(clock, SplitMix64(c.str("seed").toLong()))
        val expected = c.getValue("expected").jsonObject
        when (val result = commands.execute(LibraryView(state), Commands.decode(c.getValue("command")))) {
            is CommandResult.Ok -> assertEquals(expected["ops"], JsonArray(result.ops.map(Codec::encodeOp)))
            is CommandResult.Failed -> assertEquals(expected["error"], result.error.toJson())
        }
    }

    // --- queue ------------------------------------------------------------------------------------

    @TestFactory
    fun queue() = named("queue.json") { c ->
        val q = PlayQueue(strings(c.getValue("songs")), PlayMode.fromJson(c.str("mode")), SplitMix64(c.str("seed").toLong()), c.strOrNull("start"))
        val got = mutableListOf(q.current)
        for (step in strings(c.getValue("steps"))) {
            when (step) {
                "next" -> q.next()
                "previous" -> q.previous()
                "ended" -> q.trackEnded()
                else -> q.setMode(PlayMode.fromJson(step.substringAfter(':')))
            }
            got.add(q.current)
        }
        assertEquals(strings(c.getValue("expected")), got)
    }

    @Test
    fun shuffleCyclesArePermutations() {
        val songs = List(9) { "s$it" }
        val q = PlayQueue(songs, PlayMode.SHUFFLE, SplitMix64(99), "s0")
        val played = listOf(q.current) + List(9 * 5 - 1) { q.next() }
        for (cycle in 0 until 5) assertEquals(songs.sorted(), played.subList(cycle * 9, (cycle + 1) * 9).sorted())
        played.zipWithNext().forEach { (a, b) -> assertNotEquals(a, b) }
    }

    // --- timer ------------------------------------------------------------------------------------

    @TestFactory
    fun timer() = named("timer.json") { c ->
        val timer = SleepTimer()
        for (ev in c.getValue("events").jsonArray.map { it.jsonObject }) {
            val now = ev.getValue("at").jsonPrimitive.long
            val effects = when (ev.str("event")) {
                "set" -> timer.set(ev.getValue("minutes").jsonPrimitive.int, now, ev.getValue("playing").jsonPrimitive.boolean)
                "cancel" -> timer.cancel(now)
                "playing" -> timer.onPlaying(now)
                "paused" -> timer.onPaused(now)
                else -> timer.tick(now)
            }
            val exp = ev.getValue("expect").jsonObject
            assertEquals(exp.str("state"), timer.state.json, ev.toString())
            assertEquals(exp["remainingMs"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.long, timer.remainingMs(now), ev.toString())
            assertEquals(exp.getValue("volume").jsonPrimitive.double, timer.volume(now).toDouble(), 1e-6, ev.toString())
            assertEquals(strings(exp.getValue("effects")), effects.map { it.json }, ev.toString())
        }
    }

    // --- search -----------------------------------------------------------------------------------

    @Test
    fun search() {
        val data = load("search.json")
        for (case in data.getValue("normalize").jsonArray.map { it.jsonObject }) {
            assertEquals(case.str("expected"), Search.normalize(case.str("input")), case.str("input"))
        }
        for (case in data.getValue("matches").jsonArray.map { it.jsonObject }) {
            assertEquals(
                case.getValue("expected").jsonPrimitive.boolean,
                Search.matches(Search.queryWords(case.str("query")), Search.normalize(case.str("text"))),
                case.str("query"),
            )
        }
    }

    // --- candidates ---------------------------------------------------------------------------

    @Test
    fun candidates() {
        val data = load("candidates.json")
        for (case in data.getValue("androidPaths").jsonArray.map { it.jsonObject }) {
            assertEquals(case.getValue("excluded").jsonPrimitive.boolean, Candidates.isExcludedAndroidPath(case.str("path")), case.str("path"))
        }
        for (case in data.getValue("pcFiles").jsonArray.map { it.jsonObject }) {
            val name = case.str("name")
            assertEquals(case.getValue("audio").jsonPrimitive.boolean, Candidates.isPcAudioFile(name), name)
            assertEquals(case.str("extension"), Candidates.extension(name), name)
            assertEquals(case.str("title"), Candidates.titleFromFileName(name), name)
        }
    }

    // --- plays (SEMANTICS §15) ---

    private fun section(name: String): List<JsonObject> = load("plays.json").getValue(name).jsonArray.map { it.jsonObject }

    private fun playsSection(name: String, block: (JsonObject) -> Unit): List<DynamicTest> =
        section(name).map { c -> dynamicTest(c.str("name")) { block(c) } }

    private fun playDevices(e: JsonElement): Map<String, Map<String, PlayStat>> = e.jsonObject.mapValues { (_, songs) ->
        songs.jsonObject.mapValues { (_, v) ->
            val o = v.jsonObject
            PlayStat(o.getValue("n").jsonPrimitive.long, o.getValue("s").jsonPrimitive.long, o.getValue("at").jsonPrimitive.long)
        }
    }

    @TestFactory
    fun playsRecord() = playsSection("record") { c ->
        var stat: PlayStat? = null
        for (step in c.getValue("steps").jsonArray.map { it.jsonObject }) {
            stat = Plays.record(stat, step.getValue("at").jsonPrimitive.long)
            val expect = step.getValue("expect").jsonObject
            assertEquals(
                PlayStat(expect.getValue("n").jsonPrimitive.long, expect.getValue("s").jsonPrimitive.long, expect.getValue("at").jsonPrimitive.long),
                stat,
            )
        }
    }

    @TestFactory
    fun playsWeights() = playsSection("weights") { c ->
        val devices = playDevices(c.getValue("devices"))
        val got = Plays.weights(devices)
        val expect = c.getValue("expect").jsonObject
        assertEquals(expect.keys, got.keys)
        for ((song, value) in expect) {
            val want = value.jsonPrimitive.double
            assertTrue(kotlin.math.abs(got.getValue(song) - want) <= 1e-12 * kotlin.math.abs(want), song)
        }
        assertEquals(c.getValue("counts").jsonObject.mapValues { it.value.jsonPrimitive.long }, Plays.counts(devices))
    }

    @TestFactory
    fun playsRank() = playsSection("rank") { c ->
        val weights = Plays.weights(playDevices(c.getValue("devices")))
        val songs = c.getValue("songs").jsonObject.mapValues { strings(it.value) }
        val root = c["root"]?.jsonPrimitive?.double ?: Plays.DEFAULT_SIZE_ROOT
        assertEquals(strings(c.getValue("expect")), Plays.rank(strings(c.getValue("order")), { songs.getValue(it) }, weights, root))
        for ((playlist, value) in c["playlistWeights"]?.jsonObject.orEmpty()) {
            val want = value.jsonPrimitive.double
            val got = Plays.playlistWeight(songs.getValue(playlist), weights, root)
            assertTrue(kotlin.math.abs(got - want) <= 1e-12 * kotlin.math.abs(want), playlist)
        }
    }

    @TestFactory
    fun playsFile() = playsSection("file") { c ->
        assertEquals(c.getValue("expect"), Plays.encodeFile(Plays.decodeFile(c.getValue("input"))))
    }
}
