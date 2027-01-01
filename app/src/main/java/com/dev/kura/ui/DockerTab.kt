package com.dev.kura.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dev.kura.data.model.CriticalityKind
import com.dev.kura.data.model.DockerContainerItem
import com.dev.kura.data.model.DockerStackItem
import com.dev.kura.data.model.ImageUpdateInfo
import com.dev.kura.data.model.ImageUpdateStatus
import com.dev.kura.data.network.ContainerPowerAction
import com.dev.kura.ui.theme.LocalLabSemanticColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DockerTab(
    state: HomelabUiState,
    vm: HomelabViewModel,
) {
    val context = LocalContext.current
    val stacksListState = rememberLazyListState()
    val containersListState = rememberLazyListState()

    val configured = state.config.portainerUrl.isNotBlank() && state.secrets.portainerApiKey.isNotBlank()
    if (!configured) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OpsPanel {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Portainer is not configured",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Add your Portainer URL and API key in Settings > Docker (Portainer).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OpsPrimaryButton(text = "Open Settings", onClick = { vm.selectTab(4) })
                }
            }
        }
        return
    }

    val filteredContainers = remember(state.containers, state.dockerQuery, state.dockerFilter) {
        val q = state.dockerQuery.trim().lowercase()
        state.containers.filter { c ->
            val matchFilter = when (state.dockerFilter) {
                DockerFilter.ALL -> true
                DockerFilter.RUNNING -> c.isRunning
                DockerFilter.STOPPED -> !c.isRunning
                DockerFilter.CRITICAL -> c.criticality != CriticalityKind.NONE
            }
            val matchQuery = q.isEmpty() ||
                c.name.lowercase().contains(q) ||
                c.image.lowercase().contains(q) ||
                c.composeProject.lowercase().contains(q)
            matchFilter && matchQuery
        }
    }

    val filteredStacks = remember(state.stacks, state.dockerQuery, state.dockerFilter) {
        val q = state.dockerQuery.trim().lowercase()
        state.stacks.filter { s ->
            val matchFilter = when (state.dockerFilter) {
                DockerFilter.ALL -> true
                DockerFilter.RUNNING -> s.isActive
                DockerFilter.STOPPED -> !s.isActive
                DockerFilter.CRITICAL -> s.criticality != CriticalityKind.NONE
            }
            val matchQuery = q.isEmpty() || s.name.lowercase().contains(q)
            matchFilter && matchQuery
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.endpoints.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.endpoints.forEach { ep ->
                            val selected = state.activeEndpointId == ep.id
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 44.dp)
                                    .clickable(role = Role.Tab) { vm.selectPortainerEndpoint(ep.id) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(
                                        0.75.dp,
                                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    ),
                                ) {
                                    Text(
                                        text = ep.name,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                OpsSegmentedSwitch(
                    items = DockerViewMode.entries,
                    selectedItem = state.dockerViewMode,
                    labelOf = { mode ->
                        val count = if (mode == DockerViewMode.STACKS) state.stacks.size else state.containers.size
                        "${mode.label} ($count)"
                    },
                    onSelect = vm::setDockerViewMode,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = state.dockerQuery,
                        onValueChange = vm::setDockerQuery,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        label = {
                            Text(
                                if (state.dockerViewMode == DockerViewMode.STACKS) "Search stacks"
                                else "Search container / image",
                            )
                        },
                        singleLine = true,
                    )
                    OpsOutlinedButton(
                        text = if (state.checkingUpdates) "Checking..." else "Check updates",
                        icon = Icons.Rounded.Update,
                        enabled = !state.checkingUpdates && state.containers.isNotEmpty(),
                        onClick = vm::checkImageUpdates,
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    DockerFilter.entries.forEach { f ->
                        val selected = state.dockerFilter == f
                        val label = when {
                            state.dockerViewMode == DockerViewMode.STACKS && f == DockerFilter.RUNNING -> "Active"
                            state.dockerViewMode == DockerViewMode.STACKS && f == DockerFilter.STOPPED -> "Inactive"
                            else -> f.label
                        }
                        val bg by animateColorAsState(
                            targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            animationSpec = tween(160, easing = FastOutSlowInEasing),
                            label = "docker_filter_bg",
                        )
                        val borderCol by animateColorAsState(
                            targetValue = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                            animationSpec = tween(160, easing = FastOutSlowInEasing),
                            label = "docker_filter_border",
                        )
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 44.dp)
                                .clickable(role = Role.Tab) { vm.setDockerFilter(f) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = bg,
                                border = BorderStroke(0.75.dp, borderCol),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }

                if (state.updateCheckStatus.isNotBlank()) {
                    Text(
                        text = state.updateCheckStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                state.diskSummary?.let { df ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${df.totalImages} images · ${df.unusedImages} unused · ${HomelabFormat.formatBytesCompact(df.reclaimableBytes)}",
                            style = tabularStyle(MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp)),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        OpsQuietButton(
                            text = if (state.pruningImages) "Pruning..." else "Prune",
                            color = if (df.unusedImages > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            enabled = !state.pruningImages && df.unusedImages > 0,
                            onClick = vm::requestPruneImages,
                        )
                    }
                }
            }

            state.dockerError?.let { err ->
                OpsPanel(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        OpsOutlinedButton(text = "Retry", onClick = vm::refreshDocker)
                    }
                }
            }

            AnimatedContent(
                targetState = state.dockerViewMode,
                transitionSpec = {
                    val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { (it * 0.08f * dir).toInt() } +
                        fadeIn(tween(180)))
                        .togetherWith(
                            slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { (-it * 0.06f * dir).toInt() } +
                                fadeOut(tween(120)),
                        )
                        .using(SizeTransform(clip = false))
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                label = "docker_view_mode",
            ) { mode ->
                if (mode == DockerViewMode.STACKS) {
                    LazyColumn(
                        state = stacksListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                    ) {
                        state.stacksError?.let { err ->
                            item(key = "stacks-error") {
                                Text(
                                    text = "Failed to load Stacks: $err",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        }

                        if (state.dockerLoading && state.stacks.isEmpty()) {
                            item(key = "stacks-loading") {
                                Text(
                                    text = "Loading stacks...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                                )
                            }
                        } else if (!state.dockerLoading && state.dockerError == null && state.stacksError == null && filteredStacks.isEmpty()) {
                            item(key = "stacks-empty") {
                                EmptyFilterPanel(
                                    message = if (state.stacks.isEmpty()) "No Compose stacks on this endpoint yet."
                                    else "No stacks match the current filter.",
                                    showReset = state.dockerQuery.isNotBlank() || state.dockerFilter != DockerFilter.ALL,
                                    onReset = {
                                        vm.setDockerQuery("")
                                        vm.setDockerFilter(DockerFilter.ALL)
                                    },
                                )
                            }
                        }

                        itemsIndexed(filteredStacks, key = { _, item -> "stack-${item.id}" }) { idx, stack ->
                            val stackContainers = state.containers
                                .filter { it.composeProject.equals(stack.name, ignoreCase = true) }
                            val stackUpdates = stackContainers.mapNotNull { state.imageUpdates[it.id] }
                            val updateAvailCount = stackUpdates.count { it.status == ImageUpdateStatus.UPDATE_AVAILABLE }
                            val allUpToDate = stackContainers.isNotEmpty() &&
                                stackUpdates.size == stackContainers.size &&
                                stackUpdates.all { it.status == ImageUpdateStatus.UP_TO_DATE }
                            val stackUpdateNote = when {
                                updateAvailCount > 0 -> "Update ($updateAvailCount)" to ImageUpdateStatus.UPDATE_AVAILABLE
                                allUpToDate -> "Up to date" to ImageUpdateStatus.UP_TO_DATE
                                else -> null
                            }
                            Box(modifier = Modifier.animateItem()) {
                                StackRow(
                                    stack = stack,
                                    isBusy = stack.id in state.busyStackIds,
                                    updateNote = stackUpdateNote,
                                    onStart = { vm.requestStackAction(stack, ContainerPowerAction.START) },
                                    onStop = { vm.requestStackAction(stack, ContainerPowerAction.STOP) },
                                    onUpdate = { vm.requestStackUpdate(stack) },
                                )
                            }
                            if (idx < filteredStacks.lastIndex) {
                                Box(modifier = Modifier.height(10.dp))
                            }
                        }
                        item(key = "stacks-footer") { Box(modifier = Modifier.height(16.dp + LocalBottomBarPadding.current)) }
                    }
                } else {
                    LazyColumn(
                        state = containersListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                    ) {
                        if (state.dockerLoading && state.containers.isEmpty()) {
                            item(key = "containers-loading") {
                                Text(
                                    text = "Loading containers...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                                )
                            }
                        } else if (!state.dockerLoading && state.dockerError == null && filteredContainers.isEmpty()) {
                            item(key = "containers-empty") {
                                EmptyFilterPanel(
                                    message = if (state.containers.isEmpty()) "No containers on this endpoint yet."
                                    else "No containers match the current filter.",
                                    showReset = state.dockerQuery.isNotBlank() || state.dockerFilter != DockerFilter.ALL,
                                    onReset = {
                                        vm.setDockerQuery("")
                                        vm.setDockerFilter(DockerFilter.ALL)
                                    },
                                )
                            }
                        }

                        itemsIndexed(filteredContainers, key = { _, item -> item.id }) { idx, container ->
                            val webUrl = container.preferredWebPort?.let { port ->
                                HomelabFormat.buildContainerWebUrl(state.config.portainerUrl, port)
                            }
                            Box(modifier = Modifier.animateItem()) {
                                ContainerRow(
                                    container = container,
                                    isBusy = container.id in state.busyContainerIds,
                                    updateInfo = state.imageUpdates[container.id],
                                    webUrl = webUrl,
                                    onOpenWeb = { url ->
                                        HomelabFormat.openInCustomTab(context, url).onFailure { err ->
                                            vm.postNotice(err.message ?: "Failed to open container Web UI.")
                                        }
                                    },
                                    onStart = { vm.requestContainerAction(container, ContainerPowerAction.START) },
                                    onStop = { vm.requestContainerAction(container, ContainerPowerAction.STOP) },
                                    onRestart = { vm.requestContainerAction(container, ContainerPowerAction.RESTART) },
                                    onLogs = { vm.openContainerLogs(container) },
                                    onUpdate = { vm.requestContainerUpdate(container) },
                                )
                            }
                            if (idx < filteredContainers.lastIndex) {
                                Box(modifier = Modifier.height(10.dp))
                            }
                        }
                        item(key = "containers-footer") { Box(modifier = Modifier.height(16.dp + LocalBottomBarPadding.current)) }
                    }
                }
            }
        }
        OpsOverlayProgress(
            visible = state.dockerLoading || state.checkingUpdates,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

@Composable
private fun EmptyFilterPanel(
    message: String,
    showReset: Boolean,
    onReset: () -> Unit,
) {
    OpsPanel {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (showReset) {
                OpsOutlinedButton(text = "Reset filter", onClick = onReset)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StackRow(
    stack: DockerStackItem,
    isBusy: Boolean,
    updateNote: Pair<String, ImageUpdateStatus>?,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onUpdate: () -> Unit,
) {
    val sem = LocalLabSemanticColors.current
    val isDeploying = stack.statusCode == HomelabViewModel.STACK_STATUS_DEPLOYING
    val inProgress = isBusy || isDeploying
    val hasUpdate = updateNote?.second == ImageUpdateStatus.UPDATE_AVAILABLE
    val isUpToDate = updateNote?.second == ImageUpdateStatus.UP_TO_DATE
    val dotColor = when {
        inProgress -> sem.warning
        stack.statusCode == 1 -> sem.ok
        stack.statusCode == 4 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.outline
    }
    val metaText = when {
        isBusy -> "Working · env ${stack.envCount}"
        isDeploying -> "Deploying (auto-refresh 3s)"
        else -> "${stack.statusLabel} · env ${stack.envCount}"
    }

    OpsPanel(loading = inProgress) {
        Column(
            modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                ) {
                    OpsStatusDot(color = dotColor)
                    Text(
                        text = stack.name,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (updateNote != null) {
                        OpsTag(
                            label = updateNote.first,
                            color = if (hasUpdate) sem.warning else sem.ok,
                        )
                    }
                    if (stack.criticality != CriticalityKind.NONE) {
                        OpsTag(
                            label = stack.criticality.label,
                            color = if (stack.criticality.blocksSelfUpdate) MaterialTheme.colorScheme.onSurfaceVariant else sem.warning,
                        )
                    }
                }
            }
            Text(
                text = metaText,
                style = tabularStyle(MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp)),
                color = if (inProgress) sem.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 15.dp),
            )
            if (stack.criticality.blocksSelfUpdate) {
                Text(
                    text = "Self-update blocked. Update Portainer via SSH (Status > Cmd).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 15.dp, bottom = 8.dp, top = 2.dp),
                )
            } else {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    modifier = Modifier.padding(top = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (stack.isActive) {
                        OpsQuietButton(
                            text = if (isBusy) "Stopping..." else "Stop",
                            icon = Icons.Rounded.Stop,
                            color = MaterialTheme.colorScheme.onSurface,
                            enabled = !inProgress,
                            onClick = onStop,
                        )
                    } else {
                        OpsPrimaryButton(
                            text = when {
                                isBusy -> "Starting..."
                                isDeploying -> "Deploying..."
                                else -> "Start"
                            },
                            icon = Icons.Rounded.PlayArrow,
                            enabled = !inProgress,
                            onClick = onStart,
                        )
                    }
                    if (!isUpToDate) {
                        if (hasUpdate) {
                            OpsPrimaryButton(
                                text = "Update stack",
                                icon = Icons.Rounded.SystemUpdateAlt,
                                enabled = !inProgress,
                                onClick = onUpdate,
                            )
                        } else {
                            OpsOutlinedButton(
                                text = "Update stack",
                                icon = Icons.Rounded.SystemUpdateAlt,
                                enabled = !inProgress,
                                onClick = onUpdate,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContainerRow(
    container: DockerContainerItem,
    isBusy: Boolean,
    updateInfo: ImageUpdateInfo?,
    webUrl: String?,
    onOpenWeb: (String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onLogs: () -> Unit,
    onUpdate: () -> Unit,
) {
    val sem = LocalLabSemanticColors.current
    val hasUpdate = updateInfo?.status == ImageUpdateStatus.UPDATE_AVAILABLE
    val isUpToDate = updateInfo?.status == ImageUpdateStatus.UP_TO_DATE
    val dotColor = when {
        isBusy -> sem.warning
        container.isRunning -> sem.ok
        container.state.equals("paused", ignoreCase = true) -> sem.warning
        else -> MaterialTheme.colorScheme.error
    }

    OpsPanel(loading = isBusy) {
        Column(
            modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                ) {
                    OpsStatusDot(color = dotColor)
                    Text(
                        text = container.name,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (updateInfo != null && updateInfo.status != ImageUpdateStatus.UNKNOWN) {
                        val (lbl, col) = when (updateInfo.status) {
                            ImageUpdateStatus.UPDATE_AVAILABLE -> "Update" to sem.warning
                            ImageUpdateStatus.UP_TO_DATE -> "Up to date" to sem.ok
                            ImageUpdateStatus.ERROR -> "Check failed" to MaterialTheme.colorScheme.error
                            ImageUpdateStatus.UNKNOWN -> "" to MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        if (lbl.isNotEmpty()) OpsTag(label = lbl, color = col)
                    }
                    if (container.criticality != CriticalityKind.NONE) {
                        OpsTag(
                            label = container.criticality.label,
                            color = if (container.criticality.blocksSelfUpdate) MaterialTheme.colorScheme.onSurfaceVariant else sem.warning,
                        )
                    }
                }
            }
            Text(
                text = container.image,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 15.dp),
            )
            val statusMeta = buildString {
                append(container.state.replaceFirstChar { it.uppercase() })
                if (container.statusText.isNotBlank()) append(" · ${container.statusText}")
                if (container.composeProject.isNotBlank()) append(" · ${container.composeProject}")
            }
            Text(
                text = statusMeta,
                style = tabularStyle(MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp)),
                color = if (!isBusy && !container.isRunning && !container.state.equals("paused", ignoreCase = true)) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 15.dp),
            )
            if (updateInfo?.status == ImageUpdateStatus.ERROR || updateInfo?.status == ImageUpdateStatus.UNKNOWN) {
                Text(
                    text = updateInfo.message,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (updateInfo.status == ImageUpdateStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 15.dp),
                )
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                modifier = Modifier.padding(top = 6.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                if (container.isRunning) {
                    OpsQuietButton(
                        text = "Stop",
                        icon = Icons.Rounded.Stop,
                        color = MaterialTheme.colorScheme.onSurface,
                        enabled = !isBusy,
                        onClick = onStop,
                    )
                } else {
                    OpsPrimaryButton(
                        text = "Start",
                        icon = Icons.Rounded.PlayArrow,
                        enabled = !isBusy,
                        onClick = onStart,
                    )
                }
                OpsQuietButton(
                    text = "Restart",
                    icon = Icons.Rounded.RestartAlt,
                    enabled = !isBusy,
                    onClick = onRestart,
                )
                OpsQuietButton(
                    text = "Logs",
                    icon = Icons.Rounded.Terminal,
                    onClick = onLogs,
                )
                if (webUrl != null && container.isRunning) {
                    OpsQuietButton(
                        text = ":${container.preferredWebPort}",
                        icon = Icons.Rounded.OpenInBrowser,
                        color = MaterialTheme.colorScheme.primary,
                        onClick = { onOpenWeb(webUrl) },
                    )
                }
                if (!container.criticality.blocksSelfUpdate && !isUpToDate) {
                    if (hasUpdate) {
                        OpsPrimaryButton(
                            text = "Update",
                            icon = Icons.Rounded.SystemUpdateAlt,
                            enabled = !isBusy,
                            onClick = onUpdate,
                        )
                    } else {
                        OpsOutlinedButton(
                            text = "Update",
                            icon = Icons.Rounded.SystemUpdateAlt,
                            enabled = !isBusy,
                            onClick = onUpdate,
                        )
                    }
                }
            }
        }
    }
}
