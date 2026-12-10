package app.setmusicplayer.ui.common

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import app.setmusicplayer.R
import app.setmusicplayer.databinding.ItemRowBinding

/**
 * Adapter for [Row]s. Holds its own list (instead of ListAdapter) so rows can be
 * moved in place while dragging; [submit] diffs synchronously, which is cheap
 * for list sizes a music library has.
 */
class RowAdapter(
    private val onClick: ((Row) -> Unit)? = null,
    private val onAction: (Row, RowAction, View) -> Unit = { _, _, _ -> },
) : RecyclerView.Adapter<RowAdapter.Holder>() {
    private var rows: MutableList<Row> = mutableListOf()
    private var touchHelper: ItemTouchHelper? = null

    /** True while the user drags a row: incoming lists wait until the drop. */
    var dragging = false
        private set
    private var pending: List<Row>? = null

    val items: List<Row> get() = rows

    fun submit(newRows: List<Row>) {
        if (dragging) {
            pending = newRows
            return
        }
        val old = rows
        val diff = DiffUtil.calculateDiff(
            object : DiffUtil.Callback() {
                override fun getOldListSize() = old.size
                override fun getNewListSize() = newRows.size
                override fun areItemsTheSame(o: Int, n: Int) = old[o].id == newRows[n].id
                override fun areContentsTheSame(o: Int, n: Int) = old[o] == newRows[n]
            },
        )
        rows = newRows.toMutableList()
        diff.dispatchUpdatesTo(this)
    }

    /**
     * Enables drag & drop by the row's handle. [onMoved] gets the row and the
     * index it was dropped at (counted after taking it out, SEMANTICS §6).
     */
    fun enableDrag(recycler: RecyclerView, onMoved: (Row, Int) -> Unit) {
        var dragged: Row? = null
        var fromIndex = -1
        val helper = ItemTouchHelper(
            object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
                override fun isLongPressDragEnabled() = false

                override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                    val a = from.bindingAdapterPosition
                    val b = to.bindingAdapterPosition
                    if (a < 0 || b < 0) return false
                    rows.add(b, rows.removeAt(a))
                    notifyItemMoved(a, b)
                    return true
                }

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

                override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                    super.onSelectedChanged(viewHolder, actionState)
                    if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                        dragging = true
                        fromIndex = viewHolder.bindingAdapterPosition
                        dragged = rows.getOrNull(fromIndex)
                    }
                }

                override fun clearView(rv: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                    super.clearView(rv, viewHolder)
                    dragging = false
                    val row = dragged
                    val toIndex = rows.indexOfFirst { it.id == row?.id }
                    dragged = null
                    if (row != null && toIndex >= 0 && toIndex != fromIndex) onMoved(row, toIndex)
                    pending?.let { pending = null; submit(it) }
                }
            },
        )
        helper.attachToRecyclerView(recycler)
        touchHelper = helper
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rows[position])

    @SuppressLint("ClickableViewAccessibility")
    inner class Holder(private val b: ItemRowBinding) : RecyclerView.ViewHolder(b.root) {
        private var row: Row? = null

        init {
            if (onClick != null) b.root.setOnClickListener { row?.let(onClick) } else b.root.isClickable = false
            b.action1.setOnClickListener { v -> row?.let { r -> onAction(r, r.actions[0], v) } }
            b.action2.setOnClickListener { v -> row?.let { r -> onAction(r, r.actions[1], v) } }
            b.drag.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper?.startDrag(this)
                false
            }
        }

        fun bind(r: Row) {
            row = r
            val context = b.root.context
            b.icon.setImageResource(r.icon)
            b.icon.imageTintList = ContextCompat.getColorStateList(context, if (r.playing) R.color.accent else r.iconTint)
            b.title.text = r.title
            b.title.setTextColor(ContextCompat.getColor(context, if (r.playing) R.color.accent else R.color.text_primary))
            b.subtitle.text = r.subtitle
            b.subtitle.isVisible = r.subtitle.isNotEmpty() || r.isNew
            b.badge.isVisible = r.isNew
            b.check.isVisible = r.checked == true
            bindAction(b.action1, r.actions.getOrNull(0))
            bindAction(b.action2, r.actions.getOrNull(1))
            b.drag.isVisible = r.draggable
            b.root.isSelected = r.checked == true
        }

        private fun bindAction(view: android.widget.ImageButton, action: RowAction?) {
            view.isVisible = action != null
            if (action != null) {
                view.setImageResource(action.icon)
                view.contentDescription = view.context.getString(action.label)
            }
        }
    }
}
