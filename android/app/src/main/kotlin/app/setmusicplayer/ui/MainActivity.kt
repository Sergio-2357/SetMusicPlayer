package app.setmusicplayer.ui

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.setmusicplayer.R
import app.setmusicplayer.databinding.ActivityMainBinding
import app.setmusicplayer.ui.common.Format
import app.setmusicplayer.ui.player.MiniPlayer
import app.setmusicplayer.ui.player.PlayerFragment
import app.setmusicplayer.ui.screens.AllSongsFragment
import app.setmusicplayer.ui.screens.DynamicEditorFragment
import app.setmusicplayer.ui.screens.SettingsFragment
import app.setmusicplayer.ui.screens.NewSongsFragment
import app.setmusicplayer.ui.screens.PlaylistFragment
import app.setmusicplayer.ui.screens.PlaylistsFragment
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch

/**
 * The only activity: three tabs at the bottom (Playlists, All songs, New) and
 * playlist screens opened on top of the Playlists tab. Tab fragments stay
 * alive while hidden, so each keeps its scroll position and search text.
 */
class MainActivity : AppCompatActivity(), Navigator {
    private lateinit var binding: ActivityMainBinding
    private lateinit var miniPlayer: MiniPlayer
    private val vm: MainViewModel by viewModels { MainViewModel.Factory }

    private val tabs = linkedMapOf(
        R.id.tab_playlists to ::PlaylistsFragment,
        R.id.tab_all_songs to ::AllSongsFragment,
        R.id.tab_new to ::NewSongsFragment,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyInsets()

        binding.nav.setOnItemSelectedListener { item ->
            showTab(item.itemId)
            true
        }
        binding.nav.setOnItemReselectedListener { closeDetail() }

        miniPlayer = MiniPlayer(binding.miniPlayer, vm.player, ::openPlayer).also { it.bind(this) }
        supportFragmentManager.addOnBackStackChangedListener(::updateMiniPlayer)
        updateMiniPlayer()
        if (savedInstanceState == null) showTab(R.id.tab_playlists)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.messages.collect(::showMessage)
            }
        }
    }

    /** Coming back, the screens ask the service what is playing now. */
    override fun onStart() {
        super.onStart()
        vm.player.connect()
        vm.player.refresh()
    }

    override fun onStop() {
        vm.player.disconnect()
        super.onStop()
    }

    /** System bars and the keyboard pad the whole screen (edge-to-edge is on). */
    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun showTab(tabId: Int) {
        closeDetail()
        val fm = supportFragmentManager
        fm.commit {
            setReorderingAllowed(true)
            for ((id, create) in tabs) {
                val tag = tag(id)
                val existing = fm.findFragmentByTag(tag)
                when {
                    id == tabId && existing == null -> add(R.id.content, create(), tag)
                    id == tabId -> show(existing!!)
                    existing != null -> hide(existing)
                }
            }
        }
    }

    private fun closeDetail() {
        supportFragmentManager.popBackStack(DETAIL, FragmentManager.POP_BACK_STACK_INCLUSIVE)
    }

    private fun currentTab(): Fragment? =
        tabs.keys.firstNotNullOfOrNull { id -> supportFragmentManager.findFragmentByTag(tag(id))?.takeIf { !it.isHidden } }

    override fun openPlaylist(playlistId: String) = push(PlaylistFragment.newInstance(playlistId))

    override fun openDynamicEditor(playlistId: String?) = push(DynamicEditorFragment.newInstance(playlistId))

    override fun openPlayCombination() = push(DynamicEditorFragment.playOnly())

    override fun openSettings() = push(SettingsFragment())

    override fun openPlayer() {
        if (supportFragmentManager.findFragmentByTag(PLAYER) == null) push(PlayerFragment(), PLAYER)
    }

    /** Opens [screen] on top of the current one; Back (or another tab) closes it. */
    private fun push(screen: Fragment, tag: String? = null) {
        val below = supportFragmentManager.fragments.lastOrNull { !it.isHidden && it.id == R.id.content } ?: currentTab()
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            below?.let(::hide)
            add(R.id.content, screen, tag)
            addToBackStack(DETAIL)
        }
    }

    private fun updateMiniPlayer() {
        miniPlayer.hiddenByScreen.value = supportFragmentManager.findFragmentByTag(PLAYER) != null
    }

    override fun back() {
        onBackPressedDispatcher.onBackPressed()
    }

    private fun showMessage(message: UiMessage) {
        val text = when (message) {
            is UiMessage.Text -> getString(message.res, *message.args.toTypedArray())
            is UiMessage.Error -> Format.error(this, message.error, vm.catalog.value)
        }
        val anchor = if (binding.miniPlayer.root.isShown) binding.miniPlayer.root else binding.nav
        Snackbar.make(binding.content, text, Snackbar.LENGTH_SHORT).setAnchorView(anchor).show()
    }

    private companion object {
        const val DETAIL = "detail"
        const val PLAYER = "player"

        fun tag(tabId: Int) = "tab-$tabId"
    }
}
