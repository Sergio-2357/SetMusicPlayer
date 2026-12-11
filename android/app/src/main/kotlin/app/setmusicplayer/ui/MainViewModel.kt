package app.setmusicplayer.ui

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import android.app.PendingIntent
import android.content.Intent
import app.setmusicplayer.App
import app.setmusicplayer.data.auth.GoogleAuth
import app.setmusicplayer.sync.SyncStatus
import app.setmusicplayer.AppContainer
import app.setmusicplayer.R
import app.setmusicplayer.core.Command
import app.setmusicplayer.core.CommandError
import app.setmusicplayer.core.CommandResult
import app.setmusicplayer.core.Expr
import app.setmusicplayer.core.Ids
import app.setmusicplayer.core.Op
import app.setmusicplayer.ui.player.PlayerRemote
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.library.ScanProgress
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** Something to tell the user once (shown as a snackbar). */
sealed interface UiMessage {
    data class Text(@StringRes val res: Int, val args: List<Any> = emptyList()) : UiMessage
    data class Error(val error: CommandError) : UiMessage
}

/**
 * The screens' single entry point to the library: what to show ([catalog],
 * [scanProgress]) and every action, phrased as the user sees it. Shared by all
 * fragments of the activity.
 */
class MainViewModel(private val container: AppContainer) : ViewModel() {
    val catalog: StateFlow<Catalog?> = container.catalog
    val scanProgress: StateFlow<ScanProgress> = container.scanner.progress

    private val _messages = Channel<UiMessage>(Channel.BUFFERED)
    val messages: Flow<UiMessage> = _messages.receiveAsFlow()

    fun requestScan() = container.scanner.requestScan()

    /** Playback; connected by the activity only while it is visible. */
    val player: PlayerRemote = container.createPlayerRemote()

    /** The song playing now, for highlighting it in lists. */
    val playingSongId: Flow<String?> = player.state.map { it.songId }.distinctUntilChanged()

    /** Plays a playlist, or All songs ([Ids.ALL]), from [startSongId]. */
    fun play(listId: String, startSongId: String? = null) {
        player.playList(listId, startSongId) { ok -> if (!ok) message(R.string.nothing_to_play) }
    }

    /** Plays a combination without saving it; [onPlaying] runs if something plays. */
    fun playCombination(expr: Expr, onPlaying: () -> Unit) {
        player.playExpression(expr) { ok -> if (ok) onPlaying() else message(R.string.nothing_to_play) }
    }

    /** Marks a New file as a song (adds it to All songs). */
    fun addToLibrary(songId: String) {
        val catalog = catalog.value ?: return
        val meta = catalog.candidateMeta(songId) ?: return
        run(Command.MarkSong(songId, meta)) { message(R.string.added_to_library, meta.title) }
    }

    /** Unmarks a song everywhere (the UI has confirmed first). */
    fun deleteFromLibrary(songId: String) = run(Command.UnmarkSong(songId))

    /** Adds songs (marked or New) to a normal playlist; New ones get marked. */
    fun addSongs(playlistId: String, songIds: Collection<String>) {
        val name = catalog.value?.playlist(playlistId)?.name ?: return
        run(Command.AddSongs(playlistId, songsToAdd(songIds))) { message(R.string.added_to_playlist, name) }
    }

    /** Creates a normal playlist, then adds [songIds] to it, if any. */
    fun createPlaylist(name: String, songIds: Collection<String> = emptyList()) {
        run(Command.CreateStaticPlaylist(name)) { result ->
            val id = result.ops.filterIsInstance<Op.PlaylistCreate>().first().pl
            if (songIds.isNotEmpty()) {
                run(Command.AddSongs(id, songsToAdd(songIds))) { message(R.string.added_to_playlist, name.trim()) }
            }
        }
    }

    /** Creates a dynamic playlist; [onDone] runs if it worked (errors become messages). */
    fun createDynamicPlaylist(name: String, expr: Expr, onDone: () -> Unit) =
        run(Command.CreateDynamicPlaylist(name, expr)) { onDone() }

    /** Saves the editor: the sets first (they are checked), then the name if it changed. */
    fun updateDynamicPlaylist(playlistId: String, name: String, expr: Expr, onDone: () -> Unit) {
        run(Command.SetExpression(playlistId, expr)) {
            val current = catalog.value?.playlist(playlistId)?.name
            if (name.trim() != current) run(Command.RenamePlaylist(playlistId, name)) { onDone() } else onDone()
        }
    }

    fun renamePlaylist(playlistId: String, name: String) = run(Command.RenamePlaylist(playlistId, name))

    fun deletePlaylist(playlistId: String) = run(Command.DeletePlaylist(playlistId))

    /** Turns a dynamic playlist into a normal one; [onDone] gets the new playlist's id. */
    fun materializePlaylist(playlistId: String, onDone: (String) -> Unit) =
        run(Command.MaterializePlaylist(playlistId)) { ok ->
            (ok.ops.first() as? Op.PlaylistCreate)?.let { onDone(it.pl) }
        }

    fun removeSong(playlistId: String, songId: String) = run(Command.RemoveSong(playlistId, songId))

    fun moveSong(playlistId: String, songId: String, toIndex: Int) = run(Command.MoveSong(playlistId, songId, toIndex))

    /** New files carry the metadata they are marked with (SEMANTICS §6 addSongs). */
    private fun songsToAdd(songIds: Collection<String>): List<Command.SongToAdd> {
        val catalog = catalog.value
        return songIds.map { id ->
            val isNew = catalog != null && !catalog.view.isMarked(id)
            Command.SongToAdd(id, if (isNew) catalog.candidateMeta(id) else null)
        }
    }

    // --- Drive sync ---

    /** The playlist order's k (Settings, SEMANTICS §15). */
    val playlistSizeRoot: Flow<Double> = container.settings.flow.map { it.playlistSizeRoot }.distinctUntilChanged()

    fun setPlaylistSizeRoot(k: Double) = container.settings.update { it.copy(playlistSizeRoot = k) }

    val syncStatus: StateFlow<SyncStatus> = container.sync.status

    private val _signingIn = MutableStateFlow(false)

    /** True from [signIn] until sync is on or sign-in has failed. */
    val signingIn: StateFlow<Boolean> = _signingIn

    /**
     * Starts Google sign-in. Calls [needsUser] with the account screen to show if
     * Google needs the user; otherwise sync turns on right away.
     */
    fun signIn(needsUser: (PendingIntent) -> Unit) {
        _signingIn.value = true
        viewModelScope.launch {
            try {
                when (val outcome = container.auth.authorize()) {
                    is GoogleAuth.Outcome.Granted -> signedIn()
                    is GoogleAuth.Outcome.NeedsUser -> needsUser(outcome.intent)
                }
            } catch (e: Exception) {
                signInFailed()
            }
        }
    }

    /** The answer of the account screen started by [signIn]. */
    fun signInResult(data: Intent?) {
        val granted = runCatching { container.auth.resultFrom(data).accessToken != null }.getOrDefault(false)
        if (granted) signedIn() else signInFailed()
    }

    private fun signedIn() {
        container.sync.enable()
        _signingIn.value = false
    }

    private fun signInFailed() {
        _signingIn.value = false
        message(R.string.sync_sign_in_failed)
    }

    fun syncNow() = container.sync.request()

    fun signOut() = container.sync.disable()

    private fun run(command: Command, onOk: (CommandResult.Ok) -> Unit = {}) {
        viewModelScope.launch {
            when (val result = container.library.execute(command)) {
                is CommandResult.Ok -> onOk(result)
                is CommandResult.Failed -> _messages.send(UiMessage.Error(result.error))
            }
        }
    }

    private fun message(@StringRes res: Int, vararg args: Any) {
        _messages.trySend(UiMessage.Text(res, args.toList()))
    }

    override fun onCleared() {
        player.disconnect()
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { MainViewModel((this[APPLICATION_KEY] as App).container) }
        }
    }
}
