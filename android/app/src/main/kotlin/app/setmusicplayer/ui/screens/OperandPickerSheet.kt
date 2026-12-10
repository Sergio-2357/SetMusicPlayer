package app.setmusicplayer.ui.screens

import android.os.Bundle
import app.setmusicplayer.R
import app.setmusicplayer.core.Ids
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.library.searchPlaylists
import app.setmusicplayer.ui.common.ListContent
import app.setmusicplayer.ui.common.PickerSheet
import app.setmusicplayer.ui.common.Row
import app.setmusicplayer.ui.common.Rows

/**
 * Picks a playlist to combine in a dynamic playlist: All songs, then every
 * playlist except the one being edited, those already picked, and those built
 * from it (which would make a loop).
 */
class OperandPickerSheet : PickerSheet() {
    override fun setUp() {
        binding.title.setText(R.string.pick_operand_title)
    }

    override fun content(catalog: Catalog, query: String, selection: Set<String>): ListContent {
        val args = requireArguments()
        val self = args.getString(ARG_SELF)
        val taken = args.getStringArray(ARG_TAKEN).orEmpty().toSet()
        val playlists = catalog.playlists
            .filter { it.id != self && it.id !in taken && (self == null || !catalog.view.reaches(it.id, self)) }
            .searchPlaylists(query)
            .map { Rows.playlist(appContext, it) }
        val all = Row(Ids.ALL, R.drawable.ic_all_songs, appContext.getString(R.string.tab_all_songs), "")
        val showAll = Ids.ALL !in taken && app.setmusicplayer.core.Search.matches(
            app.setmusicplayer.core.Search.queryWords(query),
            app.setmusicplayer.core.Search.normalize(all.title),
        )
        return ListContent(
            rows = (if (showAll) listOf(all) else emptyList()) + playlists,
            emptyText = appContext.getString(if (query.isBlank()) R.string.no_static_playlists else R.string.no_results),
        )
    }

    override fun onRowClick(row: Row) {
        parentFragmentManager.setFragmentResult(RESULT, Bundle().apply { putString(RESULT_ID, row.id) })
        dismiss()
    }

    companion object {
        const val RESULT = "operand"
        const val RESULT_ID = "id"
        private const val ARG_SELF = "self"
        private const val ARG_TAKEN = "taken"

        fun newInstance(self: String?, taken: List<String>) = OperandPickerSheet().apply {
            arguments = Bundle().apply {
                putString(ARG_SELF, self)
                putStringArray(ARG_TAKEN, taken.toTypedArray())
            }
        }
    }
}
