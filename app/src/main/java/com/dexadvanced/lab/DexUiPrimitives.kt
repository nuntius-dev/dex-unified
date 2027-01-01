package com.dexadvanced.lab

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.dexadvanced.notifications.HoverTooltips
import kotlinx.coroutines.delay

internal fun dexColors(dark: Boolean): ColorScheme {
    return if (dark) {
        darkColorScheme(
            primary = Color(0xFFADC6FF),
            onPrimary = Color(0xFF0B192B),
            primaryContainer = Color(0xFF253D63),
            onPrimaryContainer = Color(0xFFE0EBFF),
            secondaryContainer = Color(0xFF293A55),
            onSecondaryContainer = Color(0xFFDCE9FF),
            background = Color(0xFF0C1019),
            onBackground = Color(0xFFE2E8F4),
            surface = Color(0xFF111722),
            onSurface = Color(0xFFE2E8F4),
            surfaceContainer = Color(0xFF1A2333),
            surfaceContainerHigh = Color(0xFF1A2333),
            surfaceContainerHighest = Color(0xFF242D3E),
            surfaceVariant = Color(0xFF242D3E),
            onSurfaceVariant = Color(0xFFC1CADD),
            outline = Color(0xFF8C98AD),
            outlineVariant = Color(0xFF414D62),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF2857BA),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFDAE6FF),
            onPrimaryContainer = Color(0xFF142F5E),
            secondaryContainer = Color(0xFFDBE7FB),
            onSecondaryContainer = Color(0xFF172C49),
            background = Color(0xFFEFF3FA),
            onBackground = Color(0xFF192232),
            surface = Color(0xFFFBFCFF),
            onSurface = Color(0xFF192232),
            surfaceContainer = Color(0xFFE9EFF9),
            surfaceContainerHigh = Color(0xFFE9EFF9),
            surfaceContainerHighest = Color(0xFFE5EBF6),
            surfaceVariant = Color(0xFFE5EBF6),
            onSurfaceVariant = Color(0xFF414C60),
            outline = Color(0xFF727D90),
            outlineVariant = Color(0xFFC3CDDF),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HoverTooltip(tip: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val context = LocalContext.current
    var enabled by remember(context) { mutableStateOf(HoverTooltips.isEnabled(context)) }
    DisposableEffect(context) {
        val observer = HoverTooltips.observe(context) { enabled = it }
        enabled = HoverTooltips.isEnabled(context)
        onDispose { observer.close() }
    }
    var hovering by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(enabled, hovering, tip) {
        visible = false
        if (enabled && hovering && tip.isNotEmpty()) {
            delay(HoverTooltips.HOVER_DELAY_MS)
            visible = true
        }
    }
    val positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider()
    Box(
        modifier = modifier.pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    when (event.type) {
                        PointerEventType.Enter -> hovering = true
                        PointerEventType.Exit, PointerEventType.Press -> {
                            hovering = false
                            visible = false
                        }
                    }
                }
            }
        },
        propagateMinConstraints = true,
    ) {
        content()
        if (visible && enabled) {
            Popup(
                popupPositionProvider = positionProvider,
                properties = PopupProperties(
                    focusable = false,
                    dismissOnBackPress = false,
                    dismissOnClickOutside = false,
                ),
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    shadowElevation = 4.dp,
                    modifier = Modifier.widthIn(max = 260.dp),
                ) {
                    Text(
                        text = tip,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun StatusLine(label: String, value: String, tooltip: String? = null) {
    val line: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
            Text(value, style = MaterialTheme.typography.bodyLarge)
        }
    }
    if (!tooltip.isNullOrEmpty()) HoverTooltip(tooltip) { line() } else line()
}

@Composable
internal fun Page(title: String, @DrawableRes icon: Int, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.TopCenter,
    ) {
        val padding = if (maxWidth >= 680.dp) 32.dp else 18.dp
        Column(
            Modifier.widthIn(max = 1050.dp).fillMaxWidth().padding(horizontal = padding, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PageHeading(title, icon)
            content()
        }
    }
}

@Composable
internal fun PageHeading(title: String, @DrawableRes icon: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(26.dp),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
        Text(
            title,
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 26.sp),
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
internal fun Panel(
    title: String,
    @DrawableRes icon: Int? = null,
    modifier: Modifier = Modifier,
    updateAvailable: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (icon == null) {
                Text(title, style = MaterialTheme.typography.titleMedium)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    UpdateMarkedIcon(icon, null, updateAvailable, MaterialTheme.colorScheme.primary)
                    Text(title, style = MaterialTheme.typography.titleMedium)
                }
            }
            content()
        }
    }
}

@Composable
internal fun PairedPanels(first: @Composable () -> Unit, second: @Composable () -> Unit) {
    ResponsiveTwoColumn(breakpoint = 610.dp, spacing = 14.dp, first = first, second = second)
}

/** Places two blocks side-by-side in equal-width boxes above [breakpoint], or stacked vertically below it. */
@Composable
fun ResponsiveTwoColumn(
    breakpoint: Dp = 740.dp,
    spacing: Dp = 14.dp,
    first: @Composable () -> Unit,
    second: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= breakpoint) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
            ) {
                Box(Modifier.weight(1f)) { first() }
                Box(Modifier.weight(1f)) { second() }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                first()
                second()
            }
        }
    }
}

/** Wraps button or chip groups onto multiple rows on narrow windows or large font scales. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResponsiveActionRow(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 10.dp,
    verticalSpacing: Dp = 8.dp,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing, horizontalAlignment),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
    ) { content() }
}

@Composable
internal fun <T> Choices(values: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    Column(Modifier.selectableGroup()) {
        values.forEach { choice ->
            Row(
                Modifier.fillMaxWidth()
                    .selectable(selected = choice == selected, role = Role.RadioButton, onClick = { onSelect(choice) })
                    .padding(vertical = 13.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = choice == selected, onClick = null)
                Text(label(choice))
            }
        }
    }
}
