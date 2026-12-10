package app.setmusicplayer.ui.common

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import app.setmusicplayer.R
import app.setmusicplayer.databinding.FragmentListBinding
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** What a list screen shows for one catalog + query. */
data class ListContent(val rows: List<Row>, val emptyText: String)

/**
 * Base of every list screen (fragment_list.xml): toolbar, search, list, empty
 * text. Subclasses say what rows to show and what tapping them does. Rows are
 * built off the main thread, and only while the screen is visible.
 */
abstract class ListScreen : Fragment() {
    protected val vm: MainViewModel by activityViewModels { MainViewModel.Factory }

    private var _binding: FragmentListBinding? = null
    protected val binding: FragmentListBinding get() = _binding!!

    protected val query = MutableStateFlow("")
    private val shown = MutableStateFlow(true)
    protected lateinit var adapter: RowAdapter

    /** For text built off the main thread (the application context: no theme needed). */
    protected lateinit var appContext: Context

    /**
     * Builds the rows for [catalog] filtered by [query]; [playing] is the song
     * playing now, if any. Runs on a background thread.
     */
    protected abstract fun content(catalog: Catalog, query: String, playing: String?): ListContent

    protected open fun onRowClick(row: Row) = Unit

    protected open val rowsClickable = true

    protected open fun onRowAction(row: Row, action: RowAction, anchor: View) = Unit

    /** Sets up the toolbar, FAB and header. */
    protected abstract fun setUp()

    /** Called on the main thread after each catalog change, for screen-specific views. */
    protected open fun onCatalog(catalog: Catalog) = Unit

    final override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentListBinding.inflate(inflater, container, false)
        return binding.root
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    final override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        appContext = requireContext().applicationContext
        adapter = RowAdapter(
            onClick = if (rowsClickable) ::onRowClick else null,
            onAction = ::onRowAction,
        )
        binding.list.layoutManager = LinearLayoutManager(requireContext())
        binding.list.adapter = adapter
        binding.search.bindTo(query)
        shown.value = !isHidden
        setUp()

        val contents = shown.flatMapLatest { visible ->
            if (!visible) emptyFlow()
            else combine(vm.catalog.filterNotNull(), query, vm.playingSongId) { catalog, q, playing -> catalog to content(catalog, q, playing) }
                .flowOn(Dispatchers.Default)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                contents.collect { (catalog, content) ->
                    adapter.submit(content.rows)
                    binding.empty.text = content.emptyText
                    binding.empty.isVisible = content.rows.isEmpty() && content.emptyText.isNotEmpty()
                    onCatalog(catalog)
                }
            }
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        shown.value = !hidden
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    /** The empty text: [whenEmpty] for an empty list, "nothing matches" while searching. */
    protected fun emptyText(query: String, whenEmpty: Int): String =
        appContext.getString(if (query.isBlank()) whenEmpty else R.string.no_results)
}
