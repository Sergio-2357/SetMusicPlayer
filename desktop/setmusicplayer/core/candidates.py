"""Which audio files become candidates (SEMANTICS §10)."""

from __future__ import annotations

ANDROID_EXCLUDED_DIRS = (
    "/whatsapp/",
    "/com.whatsapp/",
    "/telegram/",
    "/org.telegram.messenger/",
    "/recordings/",
    "/call/",
    "/miui/sound_recorder/",
    "/notifications/",
    "/ringtones/",
    "/alarms/",
)

PC_AUDIO_EXTENSIONS = ("mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav")


def is_excluded_android_path(relative_path: str) -> bool:
    """`relative_path` is MediaStore's RELATIVE_PATH, e.g. "Download/Songs/"."""
    path = "/" + relative_path.strip("/").lower() + "/"
    return any(d in path for d in ANDROID_EXCLUDED_DIRS)


def extension(file_name: str) -> str:
    dot = file_name.rfind(".")
    return file_name[dot + 1 :].lower() if dot > 0 else ""


def is_pc_audio_file(file_name: str) -> bool:
    return extension(file_name) in PC_AUDIO_EXTENSIONS


def title_from_file_name(file_name: str) -> str:
    dot = file_name.rfind(".")
    return file_name[:dot] if dot > 0 else file_name
