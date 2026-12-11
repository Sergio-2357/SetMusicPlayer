"""PlayQueue.upcoming (SEMANTICS §7)."""

from setmusicplayer.core.playqueue import IN_ORDER, REPEAT_ONE, SHUFFLE, PlayQueue
from setmusicplayer.core.rng import SplitMix64

SONGS = ["a", "b", "c"]


def test_upcoming_tells_what_plays_next_without_changing_anything():
    in_order = PlayQueue(SONGS, IN_ORDER, SplitMix64(1), "c")
    assert in_order.upcoming() == "a"
    assert in_order.current == "c"
    assert PlayQueue(SONGS, REPEAT_ONE, SplitMix64(1), "b").upcoming() == "b"

    shuffle = PlayQueue(SONGS, SHUFFLE, SplitMix64(7))
    twin = PlayQueue(SONGS, SHUFFLE, SplitMix64(7))
    assert shuffle.upcoming() == twin.next()
    shuffle.next()
    assert shuffle.upcoming() == twin.next()
    shuffle.next()
    assert shuffle.upcoming() is None
    assert shuffle.next() == twin.next()
