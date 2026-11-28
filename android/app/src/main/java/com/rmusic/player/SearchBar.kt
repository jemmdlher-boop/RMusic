package com.rmusic.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Height shared by every search box in the app. */
internal val SearchBarHeight = 50.dp

/**
 * The single search box of RMusic: slim, one line, a glass fill and a neon edge while typing.
 * Every screen uses it, so all search boxes have exactly the same size.
 */
@Composable
internal fun RMusicSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
    onClear: (() -> Unit)? = { onValueChange("") },
    trailing: (@Composable () -> Unit)? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(SearchBarHeight / 2)
    val accent = MaterialTheme.colorScheme.primary
    BasicTextField(
        value = value,
        onValueChange = { onValueChange(it.take(200)) },
        modifier = modifier.fillMaxWidth().height(SearchBarHeight),
        singleLine = true,
        textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
        cursorBrush = SolidColor(accent),
        interactionSource = interaction,
        keyboardOptions = KeyboardOptions(imeAction = if (onSearch != null) ImeAction.Search else ImeAction.Done),
        keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
        decorationBox = { field ->
            Row(
                Modifier.fillMaxSize().clip(shape)
                    .background(Color.White.copy(alpha = if (focused) .11f else .07f))
                    .border(1.dp, if (focused) accent else Color.White.copy(alpha = .14f), shape)
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Search, null, Modifier.size(20.dp), tint = Color.White.copy(.72f))
                Box(Modifier.weight(1f).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, color = Color.White.copy(.55f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    field()
                }
                when {
                    trailing != null -> trailing()
                    value.isNotEmpty() && onClear != null -> IconButton(onClear, Modifier.size(40.dp)) {
                        Icon(Icons.Default.Close, "Borrar búsqueda", Modifier.size(20.dp))
                    }
                }
            }
        }
    )
}
