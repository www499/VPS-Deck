package dev.vpsdeck.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.vpsdeck.core.*

val Accent = Color(0xff81d9cf)
val Amber = Color(0xffe9bd77)
val Danger = Color(0xffff9295)
val Muted = Color(0xff9baeb7)
val Ink = Color(0xffe5eef2)
val Sky = Color(0xff86c1ee)
val Hair = Color(0xff29353d)
val Mono = FontFamily.Monospace
val Curve = RoundedCornerShape(12.dp)

@Composable
fun DeckTheme(oled: Boolean, body: @Composable () -> Unit) {
    val scheme =
        darkColorScheme(
            primary = Accent,
            onPrimary = Color(0xff042e2c),
            secondary = Sky,
            onSecondary = Color(0xff062b43),
            primaryContainer = Color(0xff143b3b),
            onPrimaryContainer = Accent,
            secondaryContainer = Color(0xff203943),
            onSecondaryContainer = Color(0xffbdeeff),
            surface = if (oled) Color(0xff090c0e) else Color(0xff151d23),
            background = if (oled) Color.Black else Color(0xff0c1115),
            onSurface = Ink,
            onBackground = Ink,
            onSurfaceVariant = Muted,
            outline = Color(0xff486069),
            outlineVariant = Hair,
            surfaceVariant = Color(0xff1d282e),
            surfaceContainer = Color(0xff162229),
            surfaceContainerHigh = Color(0xff1c2931),
            surfaceContainerHighest = Color(0xff24343c),
            error = Danger,
            onError = Color(0xff380609),
        )
    MaterialTheme(
        colorScheme = scheme,
        shapes =
            Shapes(
                small = RoundedCornerShape(8.dp),
                medium = Curve,
                large = RoundedCornerShape(16.dp),
                extraLarge = RoundedCornerShape(18.dp),
            ),
        content = body,
    )
}

enum class Glyph(val d: String) {
    Server(
        "M5,3H19Q21,3 21,5V9Q21,11 19,11H5Q3,11 3,9V5Q3,3 5,3Z M5,13H19Q21,13 21,15V19Q21,21 19,21H5Q3,21 3,19V15Q3,13 5,13Z M7,7H7.3 M7,17H7.3 M12,7H17 M12,17H17"
    ),
    Terminal("M5,4H19Q22,4 22,7V17Q22,20 19,20H5Q2,20 2,17V7Q2,4 5,4Z M6,9L9,12L6,15 M12,15H17"),
    Folder("M3,19V5Q3,3 5,3H10L13,6H19Q21,6 21,8V18Q21,20 19,20H5Z M3,10H21"),
    Chart("M2,12H7L10,4L14,20L17,12H22"),
    Settings(
        "M3,6H13 M17,6H21 M3,12H7 M11,12H21 M3,18H14 M18,18H21 M13,6A2,2 0,1 0,17 6A2,2 0,1 0,13 6 M7,12A2,2 0,1 0,11 12A2,2 0,1 0,7 12 M14,18A2,2 0,1 0,18 18A2,2 0,1 0,14 18"
    ),
    Lock(
        "M6,10H18Q20,10 20,12V19Q20,21 18,21H6Q4,21 4,19V12Q4,10 6,10Z M7,10V7A5,5 0,0 1,17 7V10 M12,14V17"
    ),
    Add("M4,12H20 M12,4V20"),
    Close("M6,6L18,18 M18,6L6,18"),
    Shield("M12,2L21,6V11Q21,18 12,22Q3,18 3,11V6Z M8,12L11,15L16,9"),
    Back("M20,12H4L11,5 M4,12L11,19"),
    Next("M9,5L16,12L9,19"),
    Search("M17,10.5A6.5,6.5 0,1 0,4 10.5A6.5,6.5 0,1 0,17 10.5 M15,15L21,21"),
    More("M5,12H5.6 M11.7,12H12.3 M18.4,12H19"),
    Star("M12,2L15,8.5L22,9.2L16.8,14L18.2,21L12,17.5L5.8,21L7.2,14L2,9.2L9,8.5Z"),
    Edit("M4,16L16,4Q17,3 18,4L20,6Q21,7 20,8L8,20L3,21Z M14,6L18,10"),
    Route(
        "M5,8A3,3 0,1 0,5 2A3,3 0,1 0,5 8 M19,22A3,3 0,1 0,19 16A3,3 0,1 0,19 22 M8,5H16Q20,5 20,8.5Q20,12 16,12H8Q4,12 4,15.5Q4,19 8,19H16"
    ),
    Sort("M4,6H20 M4,12H15 M4,18H10"),
    Refresh("M20,9A8,8 0,1 0,20 16 M20,4V9H15"),
    Clipboard("M8,5H5V21H19V5H16 M8,3H16V7H8Z M8,12H16 M8,16H14"),
    Copy("M8,8H21V21H8Z M15,5V3H3V15H5"),
    Keyboard(
        "M2,5H22V19H2Z M5,9H5.4 M9,9H9.4 M13,9H13.4 M17,9H18 M5,12H5.4 M9,12H9.4 M13,12H13.4 M17,12H18 M8,15H16"
    ),
    Layers("M2,7L12,2L22,7L12,12Z M2,12L12,17L22,12 M2,17L12,22L22,17"),
    File("M5,2H14L20,8V22H5Z M14,2V8H20 M9,12H16 M9,16H14"),
    Upload("M12,16V3L6,9 M12,3L18,9 M4,16V21H20V16"),
    Download("M12,3V16L6,10 M12,16L18,10 M4,17V21H20V17"),
    Trash("M3,6H21 M9,6V3H15V6 M6,6L7,21H17L18,6 M10,10V17 M14,10V17"),
    Expand("M8,3H3V8 M16,3H21V8 M3,16V21H8 M16,21H21V16"),
    Check("M4,12L10,18L20,6"),
    Box("M12,2L21,7V17L12,22L3,17V7Z M3,7L12,12L21,7 M12,12V22"),
}

@Composable
fun Mark(
    glyph: Glyph,
    color: Color = LocalContentColor.current,
    size: Int = 22,
    fill: Boolean = false,
) {
    val path = remember(glyph) { PathParser().parsePathString(glyph.d).toPath() }
    Canvas(Modifier.size(size.dp)) {
        scale(
            this.size.width / 24,
            this.size.height / 24,
            androidx.compose.ui.geometry.Offset.Zero,
        ) {
            if (fill) drawPath(path, color)
            drawPath(
                path,
                color,
                style =
                    Stroke(
                        width = if (glyph == Glyph.More) 3f else 1.75f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
            )
        }
    }
}

@Composable
fun Action(g: Glyph, label: String, color: Color = Muted, run: () -> Unit) {
    IconButton(onClick = run, modifier = Modifier.semantics { contentDescription = label }) {
        Mark(g, color)
    }
}

@Composable
fun Heading(
    title: String,
    back: (() -> Unit)? = null,
    extra: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth()
            .padding(start = if (back == null) 20.dp else 4.dp, end = 6.dp)
            .heightIn(min = 60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null) Action(Glyph.Back, "返回", Ink, back)
        Text(
            title,
            Modifier.weight(1f),
            fontSize = if (back == null) 24.sp else 19.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        extra()
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(Curve)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, Hair, Curve)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
fun Hint(value: String, color: Color = Muted, modifier: Modifier = Modifier) {
    Text(value, modifier, fontSize = 13.sp, lineHeight = 20.sp, color = color)
}

@Composable
fun Section(title: String) {
    Text(
        title,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = Accent,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
fun Primary(
    title: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    run: () -> Unit,
) {
    Button(
        onClick = run,
        enabled = enabled,
        shape = RoundedCornerShape(9.dp),
        modifier = modifier.heightIn(min = 46.dp),
    ) {
        Text(title, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Pick(label: String, chosen: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = chosen,
        onClick = onClick,
        label = { Text(label) },
        shape = RoundedCornerShape(8.dp),
        colors =
            FilterChipDefaults.filterChipColors(
                selectedContainerColor = Color(0xff183c3d),
                selectedLabelColor = Accent,
            ),
    )
}

@Composable
fun ScrollRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
fun Toggle(title: String, on: Boolean, note: String? = null, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, fontSize = 15.sp)
            if (note != null) Hint(note)
        }
        Switch(checked = on, onCheckedChange = change)
    }
}

@Composable
fun Field(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
    number: Boolean = false,
    lines: Int = 1,
    placeholder: String = "",
    update: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = update,
        label = { Text(label) },
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(9.dp),
        singleLine = lines == 1,
        minLines = lines,
        maxLines = if (lines == 1) 1 else 8,
        visualTransformation =
            if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        placeholder = { if (placeholder.isNotEmpty()) Text(placeholder, color = Muted) },
        keyboardOptions =
            KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType =
                    when {
                        number -> KeyboardType.Number
                        secret -> KeyboardType.Password
                        else -> KeyboardType.Text
                    },
            ),
    )
}

@Composable
fun Verify(
    title: String,
    detail: String,
    confirm: String,
    danger: Boolean = false,
    dismiss: () -> Unit,
    ok: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(detail) },
        confirmButton = {
            TextButton(onClick = ok) { Text(confirm, color = if (danger) Danger else Accent) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
fun Status(state: ConnectionState) {
    val color =
        when (state.phase) {
            Phase.ONLINE -> Accent
            Phase.CLOSED,
            Phase.OFFLINE -> Muted
            Phase.BLOCKED,
            Phase.PROXY_ERROR -> Danger
            Phase.TUNNEL -> Sky
            else -> Amber
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(7.dp).background(color, CircleShape))
        Text(state.phase.title, fontSize = 12.sp, color = color, maxLines = 1)
    }
}
