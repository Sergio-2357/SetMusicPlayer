package app.setmusicplayer.ui.common

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import app.setmusicplayer.databinding.SheetPickerBinding
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.ui.MainViewModel
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/**
 * Base of the pickers (sheet_picker.xml): a tall bottom sheet with a title,
 * search, a list and an optional confirm button.
 */
abstract class PickerSheet : BottomSheetDialogFragment() {
    protected val vm: MainViewModel by activityViewModels { MainViewModel.Factory }

    private var _binding: SheetPickerBinding? = null
    protected val binding: SheetPickerBinding get() = _binding!!
    protected val query = MutableStateFlow("")
    protected lateinit var adapter: RowAdapter
    protected lateinit var appContext: android.content.Context

    /** Extra state that changes the rows (e.g. the selection). */
    protected open val selection: MutableStateFlow<Set<String>> = MutableStateFlow(emptySet())

    protected abstract fun setUp()

    protected abstract fun content(catalog: Catalog, query: String, selection: Set<String>): ListContent

    protected abstract fun onRowClick(row: Row)

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        (super.onCreateDialog(savedInstanceState) as BottomSheetDialog).apply {
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetPickerBinding.inflate(inflater, container, false)
        // Tall enough for a useful list; the sheet itself wraps its content.
        binding.root.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.heightPixels * 0.85).toInt(),
        )
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        appContext = requireContext().applicationContext
        savedInstanceState?.getStringArray(KEY_SELECTION)?.let { selection.value = it.toSet() }
        adapter = RowAdapter(onClick = ::onRowClick)
        binding.list.layoutManager = LinearLayoutManager(requireContext())
        binding.list.adapter = adapter
        binding.search.bindTo(query)
        setUp()
        val contents = combine(vm.catalog.filterNotNull(), query, selection) { catalog, q, sel -> content(catalog, q, sel) }
            .flowOn(Dispatchers.Default)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                contents.collect { content ->
                    adapter.submit(content.rows)
                    binding.empty.text = content.emptyText
                    binding.empty.isVisible = content.rows.isEmpty()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArray(KEY_SELECTION, selection.value.toTypedArray())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        const val KEY_SELECTION = "selection"
    }
}
