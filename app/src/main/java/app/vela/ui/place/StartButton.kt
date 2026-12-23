package app.vela.ui.place

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.ui.icons.Sym

/** Sizes of the two buttons a drive begins with, Directions and Start: big enough for a finger at
 *  arm's length on a car screen (the Hongqi build). */
internal object StartButtonSize {
    val MIN_HEIGHT = 64.dp
    val ICON = 30.dp
}

/** The Start button of the route pickers. */
@Composable
internal fun StartButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = StartButtonSize.MIN_HEIGHT),
        contentPadding = PaddingValues(horizontal = 32.dp),
    ) {
        Icon(Sym.Navigation, contentDescription = null, modifier = Modifier.size(StartButtonSize.ICON))
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.place_start), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
