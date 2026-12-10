package app.setmusicplayer.ui.common

import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import app.setmusicplayer.databinding.ViewSearchBinding
import kotlinx.coroutines.flow.MutableStateFlow

/** Connects a search field to [query] and shows the clear button while there is text. */
fun ViewSearchBinding.bindTo(query: MutableStateFlow<String>) {
    input.doAfterTextChanged {
        val text = it?.toString().orEmpty()
        clear.isVisible = text.isNotEmpty()
        query.value = text
    }
    clear.setOnClickListener { input.text.clear() }
}
