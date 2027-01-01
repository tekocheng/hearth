package com.dev.kura.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dev.kura.BuildConfig
import com.dev.kura.R
import com.dev.kura.ui.theme.LocalLabSemanticColors
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private data class NavDest(val label: String, val icon: ImageVector)

private val NAV_DESTS = listOf(
    NavDest("Status", Icons.Rounded.Lan),
    NavDest("Docker", Icons.Rounded.Inventory2),
    NavDest("Network", Icons.Rounded.Dns),
    NavDest("Terminal", Icons.Rounded.Terminal),
    NavDest("Settings", Icons.Rounded.Tune),
)

private val TERM_CHROME_BG = Color(0xFF0B0E11)

internal val LocalBottomBarPadding = staticCompositionLocalOf { 0.dp }

@Composable
fun HomelabRoot(
    state: HomelabUiState,
    vm: HomelabViewModel,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val pagerState = rememberPagerState(initialPage = state.selectedTab) { NAV_DESTS.size }
    val jumpAlpha = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(state.noticeMessage) {
        val msg = state.noticeMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearNotice()
    }

    LaunchedEffect(state.selectedTab) {
        val target = state.selectedTab.coerceIn(0, NAV_DESTS.lastIndex)
        if (pagerState.isScrollInProgress || pagerState.currentPage == target) return@LaunchedEffect
        if (abs(pagerState.currentPage - target) == 1) {
            pagerState.animateScrollToPage(
                page = target,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            )
        } else {
            // Avoid whipping visually through unrelated intermediate tabs on distant jumps.
            jumpAlpha.snapTo(0.76f)
            pagerState.scrollToPage(target)
            jumpAlpha.animateTo(1f, tween(durationMillis = 160, easing = FastOutSlowInEasing))
        }
    }

    val latestTab by rememberUpdatedState(state.selectedTab)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                if (page != latestTab) {
                    vm.selectTab(page)
                }
            }
    }

    val onlineDevices = state.devices.count { it.configured && it.online }
    val configuredDevices = state.devices.count { it.configured }
    val terminalBlend by remember(pagerState) {
        derivedStateOf {
            val pos = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                .coerceIn(0f, NAV_DESTS.lastIndex.toFloat())
            (1f - abs(pos - 3f)).coerceIn(0f, 1f)
        }
    }
    val isTerminalHeaderHidden = terminalBlend > 0.5f
    val baseBg = MaterialTheme.colorScheme.background
    val density = LocalDensity.current
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val imeOpen = WindowInsets.ime.getBottom(density) > 0
    val floatingBarClearance = if (imeOpen) 0.dp else 70.dp + navBarBottom

    CompositionLocalProvider(LocalBottomBarPadding provides floatingBarClearance) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // Blend root backdrop in draw phase so horizontal swipes never recompose the screen shell.
                .drawBehind {
                    val pos = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                        .coerceIn(0f, NAV_DESTS.lastIndex.toFloat())
                    val blend = (1f - abs(pos - 3f)).coerceIn(0f, 1f)
                    drawRect(lerp(baseBg, TERM_CHROME_BG, blend))
                },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
            ) {
                AnimatedVisibility(
                    visible = !isTerminalHeaderHidden,
                    enter = expandVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    ) + fadeIn(tween(180)),
                    exit = shrinkVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                    ) + fadeOut(tween(140)),
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                RackMark()
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Hearth",
                                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp),
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val subtitle = when (state.selectedTab) {
                                        0 -> if (configuredDevices > 0) "$onlineDevices/$configuredDevices nodes online" else "Not configured"
                                        1 -> state.endpoints.firstOrNull { it.id == state.activeEndpointId }?.name
                                            ?.let { "Portainer / $it" } ?: "Portainer Docker"
                                        2 -> "Pi-hole v6, AdGuard Home, OpenWrt"
                                        else -> "v${BuildConfig.VERSION_NAME} · Local config"
                                    }
                                    AnimatedContent(
                                        targetState = subtitle,
                                        transitionSpec = {
                                            fadeIn(tween(160)).togetherWith(fadeOut(tween(120)))
                                                .using(SizeTransform(clip = false))
                                        },
                                        label = "header_subtitle",
                                    ) { text ->
                                        Text(
                                            text = text,
                                            style = tabularStyle(MaterialTheme.typography.bodySmall),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                            AnimatedVisibility(
                                visible = state.selectedTab != 4,
                                enter = fadeIn(tween(160)),
                                exit = fadeOut(tween(120)),
                            ) {
                                OpsIconButton(
                                    icon = Icons.Rounded.Refresh,
                                    contentDescription = "Refresh active tab",
                                    onClick = vm::refreshCurrentTab,
                                )
                            }
                        }
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                        )
                    }
                }

                // Keep all 5 lightweight tabs composed so swiping never re-inflates lists or traps the user on Terminal.
                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 4,
                    userScrollEnabled = true,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .graphicsLayer { alpha = jumpAlpha.value },
                ) { page ->
                    Box(modifier = Modifier.fillMaxSize()) {
                        when (page) {
                            0 -> StatusTab(state = state, vm = vm)
                            1 -> DockerTab(state = state, vm = vm)
                            2 -> NetworkTab(state = state, vm = vm)
                            3 -> TerminalTab(state = state, vm = vm)
                            4 -> SettingsTab(state = state, vm = vm)
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = if (imeOpen) 12.dp else 70.dp + navBarBottom),
            )

            AnimatedVisibility(
                visible = !imeOpen,
                enter = slideInVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ) { it } + fadeIn(tween(160)),
                exit = slideOutVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                ) { it } + fadeOut(tween(120)),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                OpsBottomBar(
                    pagerState = pagerState,
                    terminalBlend = terminalBlend,
                    sshConnected = state.sshTerminal.connected,
                    onSelect = { target ->
                        vm.selectTab(target)
                        // Scroll directly from tap handler so mid-fling taps override instead of being dropped.
                        scope.launch {
                            if (abs(pagerState.currentPage - target) == 1) {
                                pagerState.animateScrollToPage(
                                    page = target,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMedium,
                                    ),
                                )
                            } else if (pagerState.currentPage != target) {
                                jumpAlpha.snapTo(0.76f)
                                pagerState.scrollToPage(target)
                                jumpAlpha.animateTo(1f, tween(durationMillis = 160, easing = FastOutSlowInEasing))
                            }
                        }
                    },
                )
            }
        }
    }

    state.pendingConfirm?.let { pending ->
        ConfirmDialog(
            pending = pending,
            onDismiss = vm::dismissConfirm,
            onConfirm = vm::confirmPendingAction,
        )
    }

    state.taskProgress?.let { progress ->
        TaskProgressDialog(
            progress = progress,
            onClose = vm::dismissTaskProgress,
        )
    }

    state.logDialog?.let { log ->
        ContainerLogDialog(
            log = log,
            onClose = vm::dismissLogDialog,
        )
    }

    state.pendingSshTrust?.let { trust ->
        SshHostKeyTrustDialog(
            pending = trust,
            onDismiss = vm::dismissSshTrustDialog,
            onTrust = vm::trustAndContinueSsh,
        )
    }

    if (state.showSetupWizard) {
        SetupWizardSheet(
            state = state,
            vm = vm,
            onDismiss = { vm.dismissSetupWizard(markCompleted = true) },
        )
    }
}

@Composable
private fun OpsBottomBar(
    pagerState: PagerState,
    terminalBlend: Float,
    sshConnected: Boolean,
    onSelect: (Int) -> Unit,
) {
    val sem = LocalLabSemanticColors.current
    val density = LocalDensity.current
    val cs = MaterialTheme.colorScheme
    val isDark = cs.background.luminance() < 0.5f

    // Compact floating frosted capsule tinted from MaterialTheme colorScheme so Monet dynamic color applies.
    val dockSurface = lerp(
        cs.surfaceContainer.copy(alpha = if (isDark) 0.88f else 0.90f),
        Color(0xFF141920).copy(alpha = 0.88f),
        terminalBlend,
    )
    val rimTop = lerp(
        if (isDark) cs.outlineVariant.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.92f),
        Color.White.copy(alpha = 0.22f),
        terminalBlend,
    )
    val rimBottom = lerp(
        if (isDark) cs.outline.copy(alpha = 0.22f) else cs.outlineVariant.copy(alpha = 0.55f),
        Color.White.copy(alpha = 0.06f),
        terminalBlend,
    )
    val activePillBg = lerp(
        cs.primaryContainer.copy(alpha = if (isDark) 0.78f else 0.88f),
        Color.White.copy(alpha = 0.14f),
        terminalBlend,
    )
    val activePillBorder = lerp(
        cs.primary.copy(alpha = if (isDark) 0.28f else 0.18f),
        Color.White.copy(alpha = 0.16f),
        terminalBlend,
    )
    val selectedTint = lerp(
        cs.onPrimaryContainer,
        Color.White,
        terminalBlend,
    )
    val unselectedTint = lerp(
        cs.onSurfaceVariant,
        Color(0xFFB4BEC9),
        terminalBlend,
    )
    val pagePos by remember(pagerState) {
        derivedStateOf {
            (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                .coerceIn(0f, NAV_DESTS.lastIndex.toFloat())
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 6.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = CircleShape,
            color = dockSurface,
            border = BorderStroke(0.75.dp, Brush.verticalGradient(listOf(rimTop, rimBottom))),
            shadowElevation = 0.dp,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(3.dp),
            ) {
                val slotWidth = maxWidth / NAV_DESTS.size
                val slotWidthPx = with(density) { slotWidth.toPx() }
                // Track pager position directly inside layout phase for 1:1 swipe sync with zero lag.
                Box(
                    modifier = Modifier
                        .offset {
                            val pos = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                                .coerceIn(0f, NAV_DESTS.lastIndex.toFloat())
                            IntOffset((pos * slotWidthPx).roundToInt(), 0)
                        }
                        .width(slotWidth)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(activePillBg)
                        .border(0.5.dp, activePillBorder, CircleShape),
                )
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NAV_DESTS.forEachIndexed { idx, dest ->
                        val selection = (1f - abs(pagePos - idx)).coerceIn(0f, 1f)
                        val selected = selection > 0.5f
                        val tint = lerp(unselectedTint, selectedTint, selection)
                        val iconScale = 1f + 0.05f * selection
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = { onSelect(idx) },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(1.dp),
                            ) {
                                Box {
                                    Icon(
                                        imageVector = dest.icon,
                                        contentDescription = null,
                                        tint = tint,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .graphicsLayer {
                                                scaleX = iconScale
                                                scaleY = iconScale
                                            },
                                    )
                                    // Show active dot only when a live SSH session stays open in the background.
                                    if (idx == 3 && sshConnected) {
                                        OpsStatusDot(
                                            color = sem.ok,
                                            modifier = Modifier.align(Alignment.TopEnd),
                                        )
                                    }
                                }
                                Text(
                                    text = dest.label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = tint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// Minimalist homeserver mark matching the adaptive launcher icon.
@Composable
private fun RackMark() {
    Box(
        modifier = Modifier.size(26.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_homeserver_mark),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp),
        )
    }
}

internal fun tabularStyle(base: TextStyle): TextStyle =
    base.copy(fontFeatureSettings = "tnum")

@Composable
internal fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

@Composable
internal fun OpsPanel(
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Box {
            Column(content = content)
            OpsOverlayProgress(
                visible = loading,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

@Composable
internal fun OpsOverlayProgress(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(140)),
        exit = fadeOut(tween(180)),
        modifier = modifier.fillMaxWidth(),
    ) {
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp),
        )
    }
}

@Composable
internal fun <T> OpsSegmentedSwitch(
    items: List<T>,
    selectedItem: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    indicatorColor: Color = MaterialTheme.colorScheme.surface,
    selectedTextColor: Color = MaterialTheme.colorScheme.onSurface,
    unselectedTextColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
) {
    val selectedIdx = items.indexOf(selectedItem).coerceAtLeast(0)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(0.75.dp, borderColor),
        modifier = modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(3.dp),
        ) {
            val slotWidth = maxWidth / items.size.coerceAtLeast(1)
            val offset by animateDpAsState(
                targetValue = slotWidth * selectedIdx,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "segment_indicator",
            )
            Surface(
                modifier = Modifier
                    .offset { IntOffset(offset.roundToPx(), 0) }
                    .width(slotWidth)
                    .fillMaxHeight(),
                shape = RoundedCornerShape(9.dp),
                color = indicatorColor,
                shadowElevation = 1.dp,
            ) {}
            Row(modifier = Modifier.fillMaxSize()) {
                items.forEach { item ->
                    val selected = item == selectedItem
                    val textColor by animateColorAsState(
                        targetValue = if (selected) selectedTextColor else unselectedTextColor,
                        animationSpec = tween(160, easing = FastOutSlowInEasing),
                        label = "segment_text_color",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(9.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelect(item) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = labelOf(item),
                            style = tabularStyle(MaterialTheme.typography.labelMedium),
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun OpsMeterBar(
    fraction: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val animatedFraction by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "meter_fill",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(5.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(animatedFraction)
                .fillMaxHeight()
                .clip(RoundedCornerShape(3.dp))
                .background(color),
        )
    }
}

@Composable
internal fun OpsTag(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(0.75.dp, color.copy(alpha = 0.3f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            fontWeight = FontWeight.Medium,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
internal fun OpsStatusDot(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(7.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(color),
    )
}

@Composable
internal fun OpsPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
) {
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = containerColor,
        ) {
            Row(
                modifier = Modifier
                    .height(36.dp)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (icon != null) {
                    Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(16.dp))
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun OpsOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    accentColor: Color? = null,
) {
    val fg = accentColor ?: MaterialTheme.colorScheme.onSurface
    val border = accentColor?.copy(alpha = 0.55f) ?: MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f)
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(0.75.dp, border),
        ) {
            Row(
                modifier = Modifier
                    .height(36.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (icon != null) {
                    Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun OpsQuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(15.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                fontWeight = FontWeight.Medium,
                color = color,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun OpsIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(8.dp)
                    .size(18.dp),
            )
        }
    }
}
