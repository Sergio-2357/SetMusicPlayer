package app.setmusicplayer.ui.screens

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.LinearLayoutManager
import app.setmusicplayer.R
import app.setmusicplayer.core.Ids
import app.setmusicplayer.core.PlaylistKind
import app.setmusicplayer.core.SetOperators
import app.setmusicplayer.databinding.FragmentDynamicEditorBinding
import app.setmusicplayer.ui.MainViewModel
import app.setmusicplayer.ui.common.Row
import app.setmusicplayer.ui.common.RowAction
import app.setmusicplayer.ui.common.RowAdapter
import app.setmusicplayer.ui.common.SetFormula
import app.setmusicplayer.ui.navigator
import com.google.android.material.chip.Chip

/**
 * Creates or edits a dynamic playlist: a name, one set operation, and the
 * playlists it combines (order matters for Difference and for song order).
 */
class DynamicEditorFragment : Fragment() {
    private val vm: MainViewModel by activityViewModels { MainViewModel.Factory }
    private var _binding: FragmentDynamicEditorBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: RowAdapter

    /** Null when creating a new playlist. */
    private val playlistId: String? get() = arguments?.getString(ARG_ID)

    /** Play-only mode: builds a combination to play now, saves nothing (no name). */
    private val playOnly: Boolean get() = arguments?.getBoolean(ARG_PLAY_ONLY) == true
    private var op = SetOperators.UNION
    private var operands = mutableListOf<String>()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentDynamicEditorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val catalog = vm.catalog.value
        if (savedInstanceState != null) {
            op = savedInstanceState.getString(KEY_OP) ?: op
            operands = savedInstanceState.getStringArray(KEY_OPERANDS)?.toMutableList() ?: operands
        } else {
            val id = playlistId
            if (id != null && catalog != null) {
                val formula = SetFormula.from(catalog.view.playlists[id]?.expr)
                op = formula.op
                operands = formula.operands.toMutableList()
                binding.name.setText(catalog.playlist(id)?.name.orEmpty())
            }
        }

        binding.toolbar.title.setText(
            when {
                playOnly -> R.string.play_combination
                playlistId == null -> R.string.new_dynamic_playlist
                else -> R.string.edit_dynamic_playlist
            },
        )
        binding.nameLayout.isVisible = !playOnly
        if (playOnly) binding.save.setText(R.string.play)
        binding.toolbar.back.isVisible = true
        binding.toolbar.back.setOnClickListener { navigator.back() }

        for (operator in SetOperators.ALL) {
            binding.operators.addView(
                Chip(requireContext()).apply {
                    id = View.generateViewId()
                    tag = operator
                    setText(SetFormula.label(operator))
                    isCheckable = true
                    isChecked = operator == op
                    setOnClickListener { setOperator(operator) }
                },
            )
        }

        adapter = RowAdapter(onAction = { row, _, _ -> removeOperand(row.id) })
        binding.operandList.layoutManager = LinearLayoutManager(requireContext())
        binding.operandList.adapter = adapter
        adapter.enableDrag(binding.operandList) { row, toIndex ->
            operands.remove(row.id)
            operands.add(toIndex, row.id)
            showOperands()
        }

        binding.addOperand.setOnClickListener {
            OperandPickerSheet.newInstance(playlistId, operands).show(childFragmentManager, "operand-picker")
        }
        childFragmentManager.setFragmentResultListener(OperandPickerSheet.RESULT, viewLifecycleOwner) { _, result ->
            result.getString(OperandPickerSheet.RESULT_ID)?.let {
                if (it !in operands) operands.add(it)
                showOperands()
            }
        }
        binding.save.setOnClickListener { save() }
        setOperator(op)
    }

    private fun setOperator(operator: String) {
        op = operator
        binding.operatorHelp.setText(SetFormula.help(operator))
        showOperands()
    }

    private fun removeOperand(id: String) {
        operands.remove(id)
        showOperands()
    }

    private fun showOperands() {
        val catalog = vm.catalog.value ?: return
        val context = requireContext()
        adapter.submit(
            operands.mapIndexed { i, id ->
                val playlist = catalog.playlist(id)
                Row(
                    id = id,
                    icon = when {
                        id == Ids.ALL -> R.drawable.ic_all_songs
                        playlist?.kind == PlaylistKind.DYNAMIC -> R.drawable.ic_set
                        else -> R.drawable.ic_playlist
                    },
                    title = SetFormula.operandName(context, catalog, id),
                    subtitle = when {
                        op != SetOperators.DIFFERENCE -> ""
                        i == 0 -> getString(R.string.operand_keep)
                        else -> getString(R.string.operand_remove)
                    },
                    actions = listOf(RowAction(1, R.drawable.ic_close, R.string.remove)),
                    draggable = operands.size > 1,
                )
            },
        )
        binding.empty.isVisible = operands.isEmpty()
        binding.save.isEnabled = operands.size >= 2
    }

    private fun save() {
        if (playOnly) {
            vm.playCombination(SetFormula(op, operands.toList()).toExpr()) { if (isAdded) navigator.back() }
            return
        }
        val name = binding.name.text.toString()
        val formula = SetFormula(op, operands.toList())
        val id = playlistId
        val done = { if (isAdded) navigator.back() }
        if (id == null) vm.createDynamicPlaylist(name, formula.toExpr(), done) else vm.updateDynamicPlaylist(id, name, formula.toExpr(), done)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_OP, op)
        outState.putStringArray(KEY_OPERANDS, operands.toTypedArray())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_ID = "playlist"
        private const val ARG_PLAY_ONLY = "playOnly"
        private const val KEY_OP = "op"
        private const val KEY_OPERANDS = "operands"

        fun newInstance(playlistId: String?) = DynamicEditorFragment().apply {
            arguments = Bundle().apply { putString(ARG_ID, playlistId) }
        }

        fun playOnly() = DynamicEditorFragment().apply {
            arguments = Bundle().apply { putBoolean(ARG_PLAY_ONLY, true) }
        }
    }
}
