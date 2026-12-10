package app.setmusicplayer.core

import java.util.Locale

/** Which audio files become candidates (SEMANTICS §10). */
object Candidates {
    val ANDROID_EXCLUDED_DIRS: List<String> = listOf(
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

    val PC_AUDIO_EXTENSIONS: List<String> = listOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav")

    /** [relativePath] is MediaStore's RELATIVE_PATH, e.g. "Download/Songs/". */
    fun isExcludedAndroidPath(relativePath: String): Boolean {
        val path = "/" + relativePath.trim('/').lowercase(Locale.ROOT) + "/"
        return ANDROID_EXCLUDED_DIRS.any { it in path }
    }

    fun extension(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(dot + 1).lowercase(Locale.ROOT) else ""
    }

    fun isPcAudioFile(fileName: String): Boolean = extension(fileName) in PC_AUDIO_EXTENSIONS

    fun titleFromFileName(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(0, dot) else fileName
    }
}
