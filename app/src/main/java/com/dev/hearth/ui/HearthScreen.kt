package com.dev.hearth.ui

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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Snackbar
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dev.hearth.BuildConfig
import com.dev.hearth.R
import com.dev.hearth.data.model.ImageUpdateStatus
import com.dev.hearth.ui.theme.LocalLabSemanticColors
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

internal val LocalBottomBarPadding = staticCompositionLocalOf { 0.dp }

@Composable
fun HearthRoot(
    state: HearthUiState,
    vm: HearthViewModel,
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
    val dockerUpdateCount = remember(state.containers, state.imageUpdates) {
        if (state.containers.isNotEmpty()) {
            state.containers.count { state.imageUpdates[it.id]?.status == ImageUpdateStatus.UPDATE_AVAILABLE }
        } else {
            state.imageUpdates.values.count { it.status == ImageUpdateStatus.UPDATE_AVAILABLE }
        }
    }
    val isTerminalHeaderHidden by remember(pagerState) {
        derivedStateOf {
            val pos = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                .coerceIn(0f, NAV_DESTS.lastIndex.toFloat())
            abs(pos - 3f) < 0.5f
        }
    }
    val density = LocalDensity.current
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val imeOpen = WindowInsets.ime.getBottom(density) > 0
    val floatingBarClearance = if (imeOpen) 0.dp else 78.dp + navBarBottom

    CompositionLocalProvider(LocalBottomBarPadding provides floatingBarClearance) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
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
                        HearthTopHeader(
                            selectedTab = state.selectedTab,
                            onlineDevices = onlineDevices,
                            configuredDevices = configuredDevices,
                            activeEndpointName = state.endpoints.firstOrNull { it.id == state.activeEndpointId }?.name,
                            onRefresh = vm::refreshCurrentTab,
                        )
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
                        .padding(bottom = if (imeOpen) 12.dp else 78.dp + navBarBottom),
                ) { data ->
                    Snackbar(
                        snackbarData = data,
                        shape = RoundedCornerShape(14.dp),
                        containerColor = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        actionColor = MaterialTheme.colorScheme.inversePrimary,
                    )
                }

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
                        sshConnected = state.sshTerminal.connected,
                        dockerUpdateCount = dockerUpdateCount,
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
private fun HearthTopHeader(
    selectedTab: Int,
    onlineDevices: Int,
    configuredDevices: Int,
    activeEndpointName: String?,
    onRefresh: () -> Unit,
) {
    val title = when (selectedTab) {
        0 -> "Hearth"
        1 -> "Docker"
        2 -> "Network"
        4 -> "Settings"
        else -> "Hearth"
    }
    val subtitle = when (selectedTab) {
        0 -> if (configuredDevices > 0) "$onlineDevices of $configuredDevices nodes responding" else "Home lab monitor"
        1 -> activeEndpointName?.let { "Portainer · $it" } ?: "Portainer CE"
        2 -> "Pi-hole v6, AdGuard, OpenWrt"
        else -> "v${BuildConfig.VERSION_NAME} · Local keystore"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            if (selectedTab == 0) {
                RackMark()
            }
            AnimatedContent(
                targetState = title to subtitle,
                transitionSpec = {
                    fadeIn(tween(160)).togetherWith(fadeOut(tween(110)))
                        .using(SizeTransform(clip = false))
                },
                modifier = Modifier.weight(1f),
                label = "header_identity",
            ) { (t, sub) ->
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = t,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = sub,
                        style = tabularStyle(MaterialTheme.typography.bodySmall),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = selectedTab != 4,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(120)),
        ) {
            OpsIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "Refresh active tab",
                onClick = onRefresh,
            )
        }
    }
}

@Composable
private fun OpsBottomBar(
    pagerState: PagerState,
    sshConnected: Boolean,
    dockerUpdateCount: Int,
    onSelect: (Int) -> Unit,
) {
    val sem = LocalLabSemanticColors.current
    val density = LocalDensity.current
    val cs = MaterialTheme.colorScheme

    val pagePos by remember(pagerState) {
        derivedStateOf {
            (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                .coerceIn(0f, NAV_DESTS.lastIndex.toFloat())
        }
    }

    // Elevated tonal dock: the single floating navigation shell lifts cleanly above scrolling tabs without fake glass.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            color = cs.surfaceContainer,
            border = BorderStroke(0.5.dp, cs.outlineVariant.copy(alpha = 0.55f)),
            shadowElevation = 6.dp,
            tonalElevation = 2.dp,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .padding(4.dp),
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
                        .clip(RoundedCornerShape(24.dp))
                        .background(cs.primaryContainer),
                )
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NAV_DESTS.forEachIndexed { idx, dest ->
                        val selection = (1f - abs(pagePos - idx)).coerceIn(0f, 1f)
                        val selected = selection > 0.5f
                        val tint = lerp(cs.onSurfaceVariant, cs.onPrimaryContainer, selection)
                        val iconScale = 1f + 0.06f * selection
                        val navDescription = when {
                            idx == 1 && dockerUpdateCount > 0 ->
                                "${dest.label}, $dockerUpdateCount ${if (dockerUpdateCount == 1) "update" else "updates"} available"
                            idx == 3 && sshConnected -> "${dest.label}, connected"
                            else -> dest.label
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(24.dp))
                                .semantics { contentDescription = navDescription }
                                .clickable(
                                    role = Role.Tab,
                                    onClick = { onSelect(idx) },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Box {
                                    Icon(
                                        imageVector = dest.icon,
                                        contentDescription = null,
                                        tint = tint,
                                        modifier = Modifier
                                            .size(20.dp)
                                            .graphicsLayer {
                                                scaleX = iconScale
                                                scaleY = iconScale
                                            },
                                    )
                                    // Show count badge on Docker only when pending image updates exist.
                                    if (idx == 1 && dockerUpdateCount > 0) {
                                        Surface(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .offset(x = 9.dp, y = (-5).dp)
                                                .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp),
                                            shape = CircleShape,
                                            color = sem.warning,
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(horizontal = 4.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = if (dockerUpdateCount > 9) "9+" else dockerUpdateCount.toString(),
                                                    style = tabularStyle(MaterialTheme.typography.labelSmall).copy(
                                                        fontSize = 9.5.sp,
                                                        lineHeight = 11.sp,
                                                        fontWeight = FontWeight.Bold,
                                                    ),
                                                    color = sem.onWarning,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                    // Show active dot only when a live SSH session stays open in the background.
                                    if (idx == 3 && sshConnected) {
                                        OpsStatusDot(
                                            color = sem.ok,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .offset(x = 3.dp, y = (-2).dp),
                                        )
                                    }
                                }
                                Text(
                                    text = dest.label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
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

// Minimalist homeserver emblem framed in a warm ember badge matching the adaptive launcher icon.
@Composable
internal fun RackMark(
    size: Dp = 36.dp,
    iconSize: Dp = 20.dp,
) {
    Surface(
        modifier = Modifier.size(size),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(R.drawable.ic_homeserver_mark),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

@Composable
internal fun HearthIconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
    cornerRadius: Dp = 12.dp,
) {
    Surface(
        modifier = modifier.size(size),
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(iconSize),
            )
        }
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
            .padding(start = 4.dp, end = 2.dp, top = 20.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

// Clean borderless tonal container: separates content groups through stone surface depth instead of hairline borders.
@Composable
internal fun OpsPanel(
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    cornerRadius: Dp = 20.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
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
internal fun HearthMetricWell(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = verticalArrangement,
            content = content,
        )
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
            strokeCap = StrokeCap.Round,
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
) {
    val selectedIdx = items.indexOf(selectedItem).coerceAtLeast(0)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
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
                shape = RoundedCornerShape(11.dp),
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
                            .clip(RoundedCornerShape(11.dp))
                            .clickable(
                                role = Role.Tab,
                                onClick = { onSelect(item) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = labelOf(item),
                            style = tabularStyle(MaterialTheme.typography.labelLarge),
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
internal fun HearthFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        targetValue = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
        animationSpec = tween(150, easing = FastOutSlowInEasing),
        label = "chip_bg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
        animationSpec = tween(150, easing = FastOutSlowInEasing),
        label = "chip_fg",
    )
    Surface(
        onClick = onClick,
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .semantics { role = Role.Tab },
        shape = RoundedCornerShape(12.dp),
        color = bg,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = fg,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun HearthSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        singleLine = true,
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(19.dp),
            )
        },
        trailingIcon = if (value.isNotEmpty()) {
            {
                IconButton(onClick = { onValueChange("") }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear search",
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else {
            null
        },
        placeholder = {
            Text(
                text = placeholder,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = cs.surface,
            unfocusedContainerColor = cs.surfaceContainerHigh.copy(alpha = 0.72f),
            focusedBorderColor = cs.primary,
            unfocusedBorderColor = Color.Transparent,
            cursorColor = cs.primary,
        ),
    )
}

@Composable
internal fun OpsMeterBar(
    fraction: Float,
    color: Color,
    modifier: Modifier = Modifier,
    trackColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    height: Dp = 6.dp,
) {
    val animatedFraction by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "meter_fill",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(trackColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(animatedFraction)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(color),
        )
    }
}

@Composable
internal fun OpsTag(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    containerColor: Color = color.copy(alpha = 0.14f),
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun OpsStatusDot(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 8.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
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
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .alpha(if (enabled) 1f else 0.42f),
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(17.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1,
            )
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
    val cs = MaterialTheme.colorScheme
    val fg = accentColor ?: cs.onSurface
    val bg = accentColor?.copy(alpha = 0.13f) ?: cs.surfaceContainerHigh
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .alpha(if (enabled) 1f else 0.42f),
        shape = RoundedCornerShape(12.dp),
        color = bg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = fg,
                maxLines = 1,
            )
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
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = color,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun OpsIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .size(44.dp)
            .semantics { this.contentDescription = contentDescription },
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
