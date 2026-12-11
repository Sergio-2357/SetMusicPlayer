"""Runs the shared test cases in /spec/testcases against the Python core."""

from __future__ import annotations

import itertools
import json
from pathlib import Path

import pytest

from setmusicplayer.core import codec
from setmusicplayer.core.clock import HlcClock, parse_hlc
from setmusicplayer.core.commands import CommandError, Commands, decode_command
from setmusicplayer.core.fingerprint import BytesSource, fingerprint, payload_range
from setmusicplayer.core.ids import new_device_id, new_playlist_id
from setmusicplayer.core.merge import apply_op, merge_state
from setmusicplayer.core.model import LibraryState
from setmusicplayer.core.playqueue import PlayQueue
from setmusicplayer.core.positions import InvalidKeyError, key_between
from setmusicplayer.core.rng import SplitMix64
from setmusicplayer.core.search import matches, normalize, query_words
from setmusicplayer.core.timer import SleepTimer
from setmusicplayer.core.view import LibraryView

CASES = Path(__file__).resolve().parents[2] / "spec" / "testcases"


def load(name: str) -> dict:
    return json.loads((CASES / name).read_text(encoding="utf-8"))


def cases(name: str) -> list:
    data = load(name)["cases"]
    return [pytest.param(c, id=c.get("name", str(i))) for i, c in enumerate(data)]


def state_from(ops_json: list) -> LibraryState:
    state = LibraryState()
    for o in ops_json:
        apply_op(state, codec.decode_op(o))
    return state


def canonical_state(state: LibraryState) -> str:
    return codec.canonical(codec.encode_state(state))


# --- random ---------------------------------------------------------------------------------


@pytest.mark.parametrize("case", cases("random.json"))
def test_random(case):
    rng = SplitMix64(int(case["seed"]))
    n = len(case["values"])
    kind = case["kind"]
    if kind == "u64":
        got = [format(rng.next_u64(), "016x") for _ in range(n)]
    elif kind == "nextInt":
        got = [rng.next_int(case["bound"]) for _ in range(n)]
    elif kind == "playlistId":
        got = [new_playlist_id(rng) for _ in range(n)]
    else:
        got = [new_device_id(rng) for _ in range(n)]
    assert got == case["values"]


# --- fingerprint ----------------------------------------------------------------------------


def build_bytes(segments: list) -> bytes:
    out = bytearray()
    for s in segments:
        if "ascii" in s:
            out += s["ascii"].encode("ascii")
        elif "hex" in s:
            out += bytes.fromhex(s["hex"])
        elif "fill" in s:
            out += bytes([s["fill"]]) * s["count"]
        else:
            start = s.get("start", 0)
            out += bytes(((start + i) * 31 + 7) % 256 for i in range(s["pattern"]))
    return bytes(out)


@pytest.mark.parametrize("case", cases("fingerprint.json"))
def test_fingerprint(case):
    src = BytesSource(build_bytes(case["segments"]))
    assert list(payload_range(src)) == case["payload"]
    assert fingerprint(src) == case["songId"]


def test_fingerprint_same_as():
    data = load("fingerprint.json")["cases"]
    by_name = {c["name"]: c["songId"] for c in data}
    for c in data:
        if "sameAs" in c:
            assert c["songId"] == by_name[c["sameAs"]], c["name"]


# --- clock ----------------------------------------------------------------------------------


@pytest.mark.parametrize("case", cases("clock.json"))
def test_clock(case):
    wall = [0]
    clock = HlcClock(case["device"], lambda: wall[0], case["last"])
    for step in case["steps"]:
        if "observe" in step:
            clock.observe(step["observe"])
        else:
            wall[0] = step["wall"]
            assert clock.now() == step["now"]


@pytest.mark.parametrize("bad", load("clock.json")["invalid"])
def test_clock_invalid(bad):
    with pytest.raises(ValueError):
        parse_hlc(bad)


# --- codec ----------------------------------------------------------------------------------


@pytest.mark.parametrize("op_json", load("codec.json")["roundtripOps"])
def test_codec_roundtrip_op(op_json):
    assert codec.encode_op(codec.decode_op(op_json)) == op_json


@pytest.mark.parametrize("case", load("codec.json")["invalidOps"], ids=lambda c: c["name"])
def test_codec_invalid_op(case):
    with pytest.raises(codec.FormatError):
        codec.decode_op(case["op"])


@pytest.mark.parametrize("case", load("codec.json")["unsupportedOps"], ids=lambda c: c["name"])
def test_codec_unsupported_op(case):
    with pytest.raises(codec.UnsupportedFormatError):
        codec.decode_op(case["op"])


def test_codec_files():
    data = load("codec.json")
    for state in data["roundtripStates"]:
        assert codec.encode_state_file(codec.decode_state_file(state)) == state
    for batch in data["batches"]:
        assert codec.encode_batch(*codec.decode_batch(batch)) == batch
    for snap in data["snapshots"]:
        assert codec.encode_snapshot(*codec.decode_snapshot(snap)) == snap
    for case in data["unsupportedFiles"]:
        decode = codec.decode_batch if case["kind"] == "batch" else codec.decode_snapshot
        with pytest.raises(codec.UnsupportedFormatError):
            decode(case["file"])


# --- merge ----------------------------------------------------------------------------------


@pytest.mark.parametrize("case", cases("merge.json"))
def test_merge(case):
    ops = [codec.decode_op(o) for o in case["ops"]]
    expected = codec.canonical(case["expected"])

    # every order
    perms = (
        list(itertools.permutations(ops))
        if len(ops) <= 6
        else [_shuffled(ops, seed) for seed in range(200)]
    )
    for perm in perms:
        state = LibraryState()
        for op in perm:
            apply_op(state, op)
        assert canonical_state(state) == expected

    # idempotent
    state = LibraryState()
    for op in ops + ops:
        apply_op(state, op)
    assert canonical_state(state) == expected

    # split into two replicas, merge both ways
    for cut in range(len(ops) + 1):
        left, right = LibraryState(), LibraryState()
        for op in ops[:cut]:
            apply_op(left, op)
        for op in ops[cut:]:
            apply_op(right, op)
        a, b = LibraryState(), LibraryState()
        merge_state(a, left)
        merge_state(a, right)
        merge_state(b, right)
        merge_state(b, left)
        merge_state(b, a)
        assert canonical_state(a) == expected
        assert canonical_state(b) == expected


def _shuffled(ops, seed):
    rng = SplitMix64(seed)
    out = list(ops)
    for i in range(len(out) - 1, 0, -1):
        j = rng.next_int(i + 1)
        out[i], out[j] = out[j], out[i]
    return out


# --- view and expressions ----------------------------------------------------------------------


@pytest.mark.parametrize("case", cases("view.json"))
def test_view(case):
    view = LibraryView(state_from(case["ops"]))
    assert list(view.all_songs) == case["allSongs"]
    assert list(view.playlist_order) == case["playlists"]
    for pl, songs in case["members"].items():
        assert view.member_ids(pl) == songs


@pytest.mark.parametrize("case", cases("expr.json"))
def test_expr(case):
    view = LibraryView(state_from(case["ops"]))
    for ref, exp in case["expected"].items():
        result = view.evaluate(ref)
        assert {"songs": list(result.songs), "broken": result.broken} == exp, ref


# --- positions --------------------------------------------------------------------------------


@pytest.mark.parametrize("case", cases("positions.json"))
def test_positions(case):
    if case.get("error"):
        with pytest.raises(InvalidKeyError):
            key_between(case["a"], case["b"])
    else:
        key = key_between(case["a"], case["b"])
        assert key == case["expected"]
        if case["a"] is not None:
            assert case["a"] < key
        if case["b"] is not None:
            assert key < case["b"]


def test_positions_append_sequence():
    seq = load("positions.json")["appendSequence"]
    keys, last = [], None
    for _ in range(seq["count"]):
        last = key_between(last, None)
        keys.append(last)
    assert keys == seq["expected"]


# --- commands ---------------------------------------------------------------------------------


@pytest.mark.parametrize("case", cases("commands.json"))
def test_commands(case):
    state = state_from(case["ops"])
    clock = HlcClock(case["device"], lambda: case["wall"])
    for o in case["ops"]:
        clock.observe(o["c"])
    commands = Commands(clock, SplitMix64(int(case["seed"])))
    cmd = decode_command(case["command"])
    if "error" in case["expected"]:
        with pytest.raises(CommandError) as err:
            commands.execute(LibraryView(state), cmd)
        assert err.value.to_json() == case["expected"]["error"]
    else:
        ops = commands.execute(LibraryView(state), cmd)
        assert [codec.encode_op(o) for o in ops] == case["expected"]["ops"]


# --- queue ------------------------------------------------------------------------------------


@pytest.mark.parametrize("case", cases("queue.json"))
def test_queue(case):
    q = PlayQueue(case["songs"], case["mode"], SplitMix64(int(case["seed"])), case["start"])
    got = [q.current]
    for step in case["steps"]:
        if step == "next":
            q.next()
        elif step == "previous":
            q.previous()
        elif step == "ended":
            q.track_ended()
        else:
            q.set_mode(step.split(":", 1)[1])
        got.append(q.current)
    assert got == case["expected"]


def test_shuffle_cycles_are_permutations():
    songs = [f"s{i}" for i in range(9)]
    q = PlayQueue(songs, "shuffle", SplitMix64(99), "s0")
    played = [q.current] + [q.next() for _ in range(9 * 5 - 1)]
    for cycle in range(5):
        assert sorted(played[cycle * 9 : (cycle + 1) * 9]) == sorted(songs)
    for a, b in zip(played, played[1:]):
        assert a != b


# --- timer ------------------------------------------------------------------------------------


@pytest.mark.parametrize("case", cases("timer.json"))
def test_timer(case):
    timer = SleepTimer()
    for ev in case["events"]:
        now, kind = ev["at"], ev["event"]
        if kind == "set":
            effects = timer.set(ev["minutes"], now, ev["playing"])
        elif kind == "cancel":
            effects = timer.cancel(now)
        elif kind == "playing":
            effects = timer.on_playing(now)
        elif kind == "paused":
            effects = timer.on_paused(now)
        else:
            effects = timer.tick(now)
        exp = ev["expect"]
        assert timer.state == exp["state"], ev
        assert timer.remaining_ms(now) == exp["remainingMs"], ev
        assert timer.volume(now) == pytest.approx(exp["volume"]), ev
        assert effects == exp["effects"], ev


# --- search -----------------------------------------------------------------------------------


@pytest.mark.parametrize("case", load("search.json")["normalize"], ids=lambda c: c["input"])
def test_normalize(case):
    assert normalize(case["input"]) == case["expected"]


@pytest.mark.parametrize("case", load("search.json")["matches"], ids=lambda c: c["query"])
def test_matches(case):
    assert matches(query_words(case["query"]), normalize(case["text"])) == case["expected"]


# --- candidates -------------------------------------------------------------------------------

from setmusicplayer.core import candidates  # noqa: E402


@pytest.mark.parametrize("case", load("candidates.json")["androidPaths"], ids=lambda c: c["path"])
def test_android_exclusions(case):
    assert candidates.is_excluded_android_path(case["path"]) == case["excluded"]


@pytest.mark.parametrize("case", load("candidates.json")["pcFiles"], ids=lambda c: c["name"])
def test_pc_files(case):
    assert candidates.is_pc_audio_file(case["name"]) == case["audio"]
    assert candidates.extension(case["name"]) == case["extension"]
    assert candidates.title_from_file_name(case["name"]) == case["title"]


# --- plays (SEMANTICS §15) ---------------------------------------------------------------------

from setmusicplayer.core import plays  # noqa: E402


def _plays_devices(devices: dict) -> dict:
    return {
        d: {s: plays.PlayStat(v["n"], v["s"], v["at"]) for s, v in songs.items()}
        for d, songs in devices.items()
    }


@pytest.mark.parametrize("case", load("plays.json")["record"], ids=lambda c: c["name"])
def test_plays_record(case):
    stat = None
    for step in case["steps"]:
        stat = plays.record(stat, step["at"])
        assert {"n": stat.count, "s": stat.score, "at": stat.at} == step["expect"]


@pytest.mark.parametrize("case", load("plays.json")["weights"], ids=lambda c: c["name"])
def test_plays_weights(case):
    devices = _plays_devices(case["devices"])
    got = plays.weights(devices)
    assert got.keys() == case["expect"].keys()
    for song, expected in case["expect"].items():
        assert got[song] == pytest.approx(expected, rel=1e-12)
    assert plays.counts(devices) == case["counts"]


@pytest.mark.parametrize("case", load("plays.json")["rank"], ids=lambda c: c["name"])
def test_plays_rank(case):
    w = plays.weights(_plays_devices(case["devices"]))
    root = case.get("root", plays.DEFAULT_SIZE_ROOT)
    assert plays.rank(case["order"], lambda p: case["songs"][p], w, root) == case["expect"]
    for p, expected in case.get("playlistWeights", {}).items():
        got = plays.playlist_weight(case["songs"][p], w, root)
        assert got == pytest.approx(expected, rel=1e-12)


@pytest.mark.parametrize("case", load("plays.json")["file"], ids=lambda c: c["name"])
def test_plays_file(case):
    assert plays.encode_file(plays.decode_file(case["input"])) == case["expect"]
