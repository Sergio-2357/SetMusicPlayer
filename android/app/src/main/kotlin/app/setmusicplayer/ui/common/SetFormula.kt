package app.setmusicplayer.ui.common

import android.content.Context
import androidx.annotation.StringRes
import app.setmusicplayer.R
import app.setmusicplayer.core.Expr
import app.setmusicplayer.core.Ids
import app.setmusicplayer.core.SetOperators
import app.setmusicplayer.library.Catalog

/**
 * A dynamic playlist as the editor shows it: one set operation over a list of
 * playlists. Nesting comes from using dynamic playlists as operands, so the
 * editor (here and on PC) only ever writes this flat form.
 */
data class SetFormula(val op: String, val operands: List<String>) {
    fun toExpr(): Expr = Expr.SetOp(op, operands.map(Expr::Ref))

    companion object {
        /** An expression made elsewhere that isn't flat keeps its operator and the playlists it names. */
        fun from(expr: Expr?): SetFormula = when (expr) {
            null -> SetFormula(SetOperators.UNION, emptyList())
            is Expr.Ref -> SetFormula(SetOperators.UNION, listOf(expr.id))
            is Expr.SetOp -> SetFormula(expr.op, expr.refs().distinct())
        }

        @StringRes
        fun label(op: String): Int = when (op) {
            SetOperators.INTERSECTION -> R.string.op_intersection
            SetOperators.DIFFERENCE -> R.string.op_difference
            SetOperators.SYMMETRIC_DIFFERENCE -> R.string.op_symmetric_difference
            else -> R.string.op_union
        }

        @StringRes
        fun help(op: String): Int = when (op) {
            SetOperators.INTERSECTION -> R.string.op_intersection_help
            SetOperators.DIFFERENCE -> R.string.op_difference_help
            SetOperators.SYMMETRIC_DIFFERENCE -> R.string.op_symmetric_difference_help
            else -> R.string.op_union_help
        }

        /** A playlist's name as an operand ("All songs" for the built-in list). */
        fun operandName(context: Context, catalog: Catalog, id: String): String = when {
            id == Ids.ALL -> context.getString(R.string.tab_all_songs)
            else -> catalog.playlist(id)?.name ?: context.getString(R.string.deleted_playlist)
        }

        /** "Union of Gym, Chill" */
        fun describe(context: Context, catalog: Catalog, expr: Expr?): String {
            val f = from(expr)
            val names = f.operands.joinToString(", ") { operandName(context, catalog, it) }
            return context.getString(R.string.playlist_formula, context.getString(label(f.op)), names)
        }
    }
}
