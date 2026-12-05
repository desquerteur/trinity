package dev.trinity.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Design tokens: see style.md in the repository root.
val Accent = Color(0xFF5EE7FF)
val Surface1 = Color(0xFF0B0F12)
val Surface2 = Color(0xFF121820)
val TextDim = Color(0xFF8A9BA8)

@Composable
fun TrinityTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent, onPrimary = Color.Black, background = Color.Black, surface = Surface1,
            surfaceVariant = Surface2, onSurface = Color(0xFFE6EEF3), onBackground = Color(0xFFE6EEF3),
            secondary = Accent, outline = Color(0xFF2A3540),
        ),
        content = content,
    )
}

/** Scrollable page that stays readable in portrait and landscape and on tablets (max width). */
@Composable
fun Page(title: String, onBack: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) TextButton(onClick = onBack) { Text("‹ Back", color = Accent) }
                Text(title, fontSize = 24.sp, fontWeight = FontWeight.Light, color = Color.White, modifier = Modifier.padding(start = 4.dp))
            }
            content()
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Surface1, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title.uppercase(), color = TextDim, fontSize = 12.sp, letterSpacing = 1.5.sp)
        content()
    }
}

@Composable
fun Hint(text: String) = Text(text, color = TextDim, fontSize = 13.sp)

@Composable
fun PrimaryButton(text: String, enabled: Boolean = true, modifier: Modifier = Modifier.fillMaxWidth(), onClick: () -> Unit) =
    Button(onClick, modifier, enabled = enabled, shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black)) { Text(text) }

@Composable
fun SecondaryButton(text: String, enabled: Boolean = true, modifier: Modifier = Modifier.fillMaxWidth(), onClick: () -> Unit) =
    OutlinedButton(onClick, modifier, enabled = enabled, shape = RoundedCornerShape(14.dp)) { Text(text, color = Accent) }

@Composable
fun SwitchRow(label: String, checked: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Color.White)
            if (hint != null) Hint(hint)
        }
        Switch(checked, onChange)
    }
}

@Composable
fun <T> Choice(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column {
        options.forEach { (v, label) ->
            Row(Modifier.fillMaxWidth().clickable { onSelect(v) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = v == selected, onClick = { onSelect(v) })
                Text(label, color = Color.White)
            }
        }
    }
}

@Composable
fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, format: (Float) -> String, onChange: (Float) -> Unit) {
    Column {
        Row { Text(label, color = Color.White, modifier = Modifier.weight(1f)); Text(format(value), color = TextDim) }
        Slider(value, onChange, valueRange = range)
    }
}

fun mb(v: Long) = if (v >= 1024) "%.1f GB".format(v / 1024f) else "$v MB"
