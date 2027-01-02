package betterstreaming.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Menüs von unten innerhalb der App. Androids eigene liegen in einem Extrafenster und damit immer über dem kleinen Video;
 * diese hier liegen darunter und melden mit [top], wo sie beginnen, damit das Video ausweichen kann.
 */
internal class Sheets {
    class Entry(content: @Composable ColumnScope.() -> Unit, onClose: () -> Unit, color: Color) {
        var content by mutableStateOf(content)
        var onClose by mutableStateOf(onClose)
        var color by mutableStateOf(color)
    }

    val open = mutableStateListOf<Entry>()
    /** Oberkante des obersten Menüs in Pixeln, null ohne Menü. */
    var top by mutableStateOf<Float?>(null)
}

internal val LocalSheets = staticCompositionLocalOf<Sheets?> { null }

/** Menü von unten. Ohne [SheetHost], etwa beim Teilen aus einer anderen App, kommt Androids eigenes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(onClose: () -> Unit, color: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    // Standard ist die Seitenfarbe, sonst der dunkle Grund: kein Lila mehr.
    val base = color ?: PageTone.color ?: MaterialTheme.colorScheme.background
    val sheets = LocalSheets.current ?: return ModalBottomSheet(onDismissRequest = onClose, containerColor = base, contentColor = MaterialTheme.colorScheme.onSurface, content = content)
    val entry = remember { Sheets.Entry(content, onClose, base) }
    SideEffect { entry.content = content; entry.onClose = onClose; entry.color = base }
    DisposableEffect(sheets) { sheets.open += entry; onDispose { sheets.open -= entry; if (sheets.open.isEmpty()) sheets.top = null } }
}

/** [free]: so viel Platz bleibt oben für das kleine Video, solange das Menü noch lesbar ist. */
@Composable
internal fun SheetHost(sheets: Sheets, free: Dp, modifier: Modifier = Modifier) = Box(modifier.fillMaxSize()) {
    sheets.open.forEach { entry -> key(entry) { Shown(entry, free) { sheets.top = it } } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Shown(entry: Sheets.Entry, free: Dp, onTop: (Float) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val scope = rememberCoroutineScope()
    var height by remember { mutableIntStateOf(0) }
    val down = remember { Animatable(0f) }
    val come = remember { Animatable(1f) }
    LaunchedEffect(Unit) { come.animateTo(0f, tween(220)) }
    fun close() { scope.launch { down.animateTo(height.toFloat(), tween(160)); entry.onClose() } }
    fun settle(speed: Float) { if (down.value > height * 0.3f || speed > 1_500 && down.value > 0) close() else scope.launch { down.animateTo(0f, tween(160)) } }
    fun pull(by: Float) { scope.launch { down.snapTo((down.value + by).coerceAtLeast(0f)) } }
    val scroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y >= 0 || down.value <= 0) return Offset.Zero
                pull(available.y); return Offset(0f, available.y)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y <= 0 || source != NestedScrollSource.UserInput) return Offset.Zero
                pull(available.y); return Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: Velocity): Velocity { if (down.value <= 0) return Velocity.Zero; settle(available.y); return available }
        }
    }
    BackHandler { close() }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f * (1 - come.value)))
        .clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Menü schließen") { close() })
    val status = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
    // Ab Tablet ein Dialog in der Mitte, auf dem Handy von unten.
    val wide = maxWidth >= 760.dp && maxHeight >= 560.dp
    Surface(
        Modifier.align(if (wide) Alignment.Center else Alignment.BottomCenter).widthIn(max = if (wide) 560.dp else 640.dp).fillMaxWidth().heightIn(max = maxOf(maxHeight - status - maxOf(free, 24.dp), maxHeight * 0.45f))
            .offset { IntOffset(0, (down.value + come.value * height).roundToInt()) }
            .onSizeChanged { height = it.height }.onGloballyPositioned { onTop(it.positionInRoot().y - come.value * height) }
            .nestedScroll(scroll)
            .draggable(rememberDraggableState(::pull), Orientation.Vertical, onDragStopped = { settle(it) })
            .clickable(remember { MutableInteractionSource() }, null) {}
            .semantics { paneTitle = "Menü" },
        shape = if (wide) RoundedCornerShape(28.dp) else BottomSheetDefaults.ExpandedShape, color = entry.color, contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))) {
            Box(Modifier.align(Alignment.CenterHorizontally)) { BottomSheetDefaults.DragHandle() }
            entry.content(this)
        }
    }
}
