"""JSON ↔ model (FORMAT §3–6) and canonical JSON.

Encoders return plain JSON values (dict/list/str/int/bool/None). Decoders
validate and raise `FormatError` on anything malformed.
"""

from __future__ import annotations

import json
from typing import Any

from . import FORMAT_VERSION
from .clock import is_hlc
from .model import (
    KIND_DYNAMIC,
    KIND_STATIC,
    Expr,
    LibraryState,
    Member,
    Op,
    PlaylistAddSong,
    PlaylistCreate,
    PlaylistDelete,
    PlaylistMoveSong,
    PlaylistRecord,
    PlaylistRemoveSong,
    PlaylistRename,
    PlaylistSetExpression,
    Ref,
    Register,
    SetOp,
    SongMark,
    SongMeta,
    SongRecord,
    SongRename,
    SongUnmark,
)

Json = Any


class FormatError(ValueError):
    pass


class UnsupportedFormatError(FormatError):
    """The data was written by a newer app version (SYNC §7)."""


def canonical(value: Json) -> str:
    """Sorted keys, no whitespace, non-ASCII kept as-is (Kotlin: `Canonical.encode`)."""
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


# --- helpers -------------------------------------------------------------------


def _obj(value: Json, what: str) -> dict[str, Json]:
    if not isinstance(value, dict):
        raise FormatError(f"{what}: expected object")
    return value


def _str(obj: dict[str, Json], key: str) -> str:
    value = obj.get(key)
    if not isinstance(value, str):
        raise FormatError(f"{key}: expected string")
    return value


def _int(obj: dict[str, Json], key: str) -> int:
    value = obj.get(key)
    if not isinstance(value, int) or isinstance(value, bool):
        raise FormatError(f"{key}: expected integer")
    return value


def _bool(value: Json, what: str) -> bool:
    if not isinstance(value, bool):
        raise FormatError(f"{what}: expected boolean")
    return value


def _hlc(value: Json, what: str) -> str:
    if not is_hlc(value):
        raise FormatError(f"{what}: invalid clock")
    return value


def check_format(obj: dict[str, Json]) -> None:
    version = obj.get("format")
    if not isinstance(version, int) or isinstance(version, bool):
        raise FormatError("format: expected integer")
    if version > FORMAT_VERSION:
        raise UnsupportedFormatError(f"format {version} > {FORMAT_VERSION}")


# --- registers -------------------------------------------------------------------


def _enc_reg(reg: Register[Any], enc) -> Json:
    return {"v": enc(reg.v), "c": reg.c}


def _dec_reg(value: Json, dec, what: str) -> Register[Any]:
    obj = _obj(value, what)
    return Register(dec(obj.get("v")), _hlc(obj.get("c"), what + ".c"))


def _identity(v: Json) -> Json:
    return v


# --- song meta ----------------------------------------------------------------------

_META_KEYS = ("title", "artist", "durationMs", "ext", "originalName")


def encode_meta(meta: SongMeta) -> Json:
    out = dict(meta.extra)
    out.update(
        title=meta.title,
        artist=meta.artist,
        durationMs=meta.duration_ms,
        ext=meta.ext,
        originalName=meta.original_name,
    )
    return out


def decode_meta(value: Json) -> SongMeta:
    obj = _obj(value, "meta")
    return SongMeta(
        title=_str(obj, "title"),
        artist=_str(obj, "artist"),
        duration_ms=_int(obj, "durationMs"),
        ext=_str(obj, "ext"),
        original_name=_str(obj, "originalName"),
        extra={k: v for k, v in obj.items() if k not in _META_KEYS},
    )


# --- expressions -------------------------------------------------------------------------


def encode_expr(expr: Expr | None) -> Json:
    if expr is None:
        return None
    if isinstance(expr, Ref):
        return {"ref": expr.id}
    return {"op": expr.op, "args": [encode_expr(a) for a in expr.args]}


def decode_expr(value: Json) -> Expr:
    obj = _obj(value, "expr")
    if "ref" in obj:
        return Ref(_str(obj, "ref"))
    args = obj.get("args")
    if not isinstance(args, list):
        raise FormatError("expr.args: expected array")
    return SetOp(_str(obj, "op"), tuple(decode_expr(a) for a in args))


def _decode_expr_or_none(value: Json) -> Expr | None:
    return None if value is None else decode_expr(value)


# --- state ------------------------------------------------------------------------------------


def encode_state(state: LibraryState) -> dict[str, Json]:
    songs: dict[str, Json] = {}
    for song_id, rec in state.songs.items():
        s: dict[str, Json] = {}
        if rec.meta is not None:
            s["meta"] = _enc_reg(rec.meta, encode_meta)
        if rec.marked is not None:
            s["marked"] = _enc_reg(rec.marked, _identity)
        if rec.unmarked_at is not None:
            s["unmarkedAt"] = rec.unmarked_at
        if rec.title is not None:
            s["title"] = _enc_reg(rec.title, _identity)
        songs[song_id] = s
    playlists: dict[str, Json] = {}
    for pl_id, rec in state.playlists.items():
        p: dict[str, Json] = {}
        if rec.kind is not None:
            p["kind"] = rec.kind
        if rec.created_at is not None:
            p["createdAt"] = rec.created_at
        if rec.name is not None:
            p["name"] = _enc_reg(rec.name, _identity)
        if rec.deleted is not None:
            p["deleted"] = _enc_reg(rec.deleted, _identity)
        if rec.expr is not None:
            p["expr"] = _enc_reg(rec.expr, encode_expr)
        if rec.members:
            members: dict[str, Json] = {}
            for song_id, m in rec.members.items():
                mj: dict[str, Json] = {}
                if m.in_ is not None:
                    mj["in"] = _enc_reg(m.in_, _identity)
                if m.pos is not None:
                    mj["pos"] = _enc_reg(m.pos, _identity)
                members[song_id] = mj
            p["members"] = members
        playlists[pl_id] = p
    return {"songs": songs, "playlists": playlists}


def decode_state(value: Json) -> LibraryState:
    obj = _obj(value, "state")
    state = LibraryState()
    for song_id, sj in _obj(obj.get("songs", {}), "songs").items():
        sj = _obj(sj, "song")
        rec = SongRecord()
        if "meta" in sj:
            rec.meta = _dec_reg(sj["meta"], decode_meta, "meta")
        if "marked" in sj:
            rec.marked = _dec_reg(sj["marked"], lambda v: _bool(v, "marked"), "marked")
        if sj.get("unmarkedAt") is not None:
            rec.unmarked_at = _hlc(sj["unmarkedAt"], "unmarkedAt")
        if "title" in sj:
            rec.title = _dec_reg(sj["title"], lambda v: _strv(v, "title"), "title")
        state.songs[song_id] = rec
    for pl_id, pj in _obj(obj.get("playlists", {}), "playlists").items():
        pj = _obj(pj, "playlist")
        rec = PlaylistRecord()
        if "kind" in pj:
            rec.kind = _kind(pj["kind"])
        if "createdAt" in pj:
            rec.created_at = _hlc(pj["createdAt"], "createdAt")
        if "name" in pj:
            rec.name = _dec_reg(pj["name"], lambda v: _strv(v, "name"), "name")
        if "deleted" in pj:
            rec.deleted = _dec_reg(pj["deleted"], lambda v: _bool(v, "deleted"), "deleted")
        if "expr" in pj:
            rec.expr = _dec_reg(pj["expr"], _decode_expr_or_none, "expr")
        for song_id, mj in _obj(pj.get("members", {}), "members").items():
            mj = _obj(mj, "member")
            m = Member()
            if "in" in mj:
                m.in_ = _dec_reg(mj["in"], lambda v: _bool(v, "in"), "in")
            if "pos" in mj:
                m.pos = _dec_reg(mj["pos"], lambda v: _strv(v, "pos"), "pos")
            rec.members[song_id] = m
        state.playlists[pl_id] = rec
    return state


def _strv(value: Json, what: str) -> str:
    if not isinstance(value, str):
        raise FormatError(f"{what}: expected string")
    return value


def _kind(value: Json) -> str:
    if value not in (KIND_STATIC, KIND_DYNAMIC):
        raise FormatError(f"unknown playlist kind: {value!r}")
    return value


# --- ops ---------------------------------------------------------------------------------------


def encode_op(op: Op) -> dict[str, Json]:
    out: dict[str, Json] = {"t": op.t, "c": op.c}
    if isinstance(op, SongMark):
        out.update(song=op.song, meta=encode_meta(op.meta))
    elif isinstance(op, SongUnmark):
        out.update(song=op.song)
    elif isinstance(op, SongRename):
        out.update(song=op.song, title=op.title)
    elif isinstance(op, PlaylistCreate):
        out.update(pl=op.pl, kind=op.kind, name=op.name)
        if op.expr is not None:
            out["expr"] = encode_expr(op.expr)
    elif isinstance(op, PlaylistRename):
        out.update(pl=op.pl, name=op.name)
    elif isinstance(op, PlaylistDelete):
        out.update(pl=op.pl)
    elif isinstance(op, PlaylistSetExpression):
        out.update(pl=op.pl, expr=encode_expr(op.expr))
    elif isinstance(op, (PlaylistAddSong, PlaylistMoveSong)):
        out.update(pl=op.pl, song=op.song, pos=op.pos)
    elif isinstance(op, PlaylistRemoveSong):
        out.update(pl=op.pl, song=op.song)
    else:  # pragma: no cover
        raise TypeError(op)
    return out


def decode_op(value: Json) -> Op:
    o = _obj(value, "op")
    t = o.get("t")
    c = _hlc(o.get("c"), "op.c")
    if t == "song.mark":
        return SongMark(c, _str(o, "song"), decode_meta(o.get("meta")))
    if t == "song.unmark":
        return SongUnmark(c, _str(o, "song"))
    if t == "song.rename":
        return SongRename(c, _str(o, "song"), _str(o, "title"))
    if t == "playlist.create":
        kind = _kind(o.get("kind"))
        expr = decode_expr(o["expr"]) if o.get("expr") is not None else None
        if kind == KIND_DYNAMIC and expr is None:
            raise FormatError("dynamic playlist.create needs expr")
        return PlaylistCreate(c, _str(o, "pl"), kind, _str(o, "name"), expr)
    if t == "playlist.rename":
        return PlaylistRename(c, _str(o, "pl"), _str(o, "name"))
    if t == "playlist.delete":
        return PlaylistDelete(c, _str(o, "pl"))
    if t == "playlist.setExpression":
        return PlaylistSetExpression(c, _str(o, "pl"), decode_expr(o.get("expr")))
    if t == "playlist.addSong":
        return PlaylistAddSong(c, _str(o, "pl"), _str(o, "song"), _str(o, "pos"))
    if t == "playlist.removeSong":
        return PlaylistRemoveSong(c, _str(o, "pl"), _str(o, "song"))
    if t == "playlist.moveSong":
        return PlaylistMoveSong(c, _str(o, "pl"), _str(o, "song"), _str(o, "pos"))
    raise UnsupportedFormatError(f"unknown op type: {t!r}")


# --- files --------------------------------------------------------------------------------------


def encode_batch(device: str, seq: int, ops: list[Op]) -> dict[str, Json]:
    return {
        "format": FORMAT_VERSION,
        "device": device,
        "seq": seq,
        "ops": [encode_op(op) for op in ops],
    }


def decode_batch(value: Json) -> tuple[str, int, list[Op]]:
    obj = _obj(value, "batch")
    check_format(obj)
    ops = obj.get("ops")
    if not isinstance(ops, list):
        raise FormatError("ops: expected array")
    return _str(obj, "device"), _int(obj, "seq"), [decode_op(o) for o in ops]


def encode_snapshot(device: str, covers: dict[str, int], state: LibraryState) -> dict[str, Json]:
    out: dict[str, Json] = {"format": FORMAT_VERSION, "device": device, "covers": dict(covers)}
    out.update(encode_state(state))
    return out


def decode_snapshot(value: Json) -> tuple[str, dict[str, int], LibraryState]:
    obj = _obj(value, "snapshot")
    check_format(obj)
    covers = _obj(obj.get("covers"), "covers")
    for k, v in covers.items():
        if not isinstance(v, int) or isinstance(v, bool):
            raise FormatError("covers: expected integers")
    return _str(obj, "device"), dict(covers), decode_state(obj)


def encode_state_file(state: LibraryState) -> dict[str, Json]:
    out: dict[str, Json] = {"format": FORMAT_VERSION}
    out.update(encode_state(state))
    return out


def decode_state_file(value: Json) -> LibraryState:
    obj = _obj(value, "state file")
    check_format(obj)
    return decode_state(obj)
