package com.dev.hearth.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dev.hearth.data.model.CriticalityKind
import com.dev.hearth.data.model.DockerContainerItem
import com.dev.hearth.data.model.DockerStackItem
import com.dev.hearth.data.model.ImageUpdateInfo
import com.dev.hearth.data.model.ImageUpdateStatus
import com.dev.hearth.data.network.ContainerPowerAction
import com.dev.hearth.ui.theme.LocalLabSemanticColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DockerTab(
    state: HearthUiState,
    vm: HearthViewModel,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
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
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Portainer is not configured",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Add your Portainer URL and API key in Settings > Docker (Portainer) to view stacks, containers, logs, and image updates.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    OpsPrimaryButton(text = "Open Settings", onClick = { vm.selectTab(4) })
                }
            }
        }
        return
    }

    val updateContainerCount = remember(state.containers, state.imageUpdates) {
        state.containers.count { state.imageUpdates[it.id]?.status == ImageUpdateStatus.UPDATE_AVAILABLE }
    }
    val updateStackCount = remember(state.stacks, state.containers, state.imageUpdates) {
        state.stacks.count { stack ->
            state.containers.any { c ->
                c.composeProject.equals(stack.name, ignoreCase = true) &&
                    state.imageUpdates[c.id]?.status == ImageUpdateStatus.UPDATE_AVAILABLE
            }
        }
    }

    val filteredContainers = remember(state.containers, state.imageUpdates, state.dockerQuery, state.dockerFilter) {
        val q = state.dockerQuery.trim().lowercase()
        state.containers.filter { c ->
            val matchFilter = when (state.dockerFilter) {
                DockerFilter.ALL -> true
                DockerFilter.UPDATES -> state.imageUpdates[c.id]?.status == ImageUpdateStatus.UPDATE_AVAILABLE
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

    val filteredStacks = remember(state.stacks, state.containers, state.imageUpdates, state.dockerQuery, state.dockerFilter) {
        val q = state.dockerQuery.trim().lowercase()
        state.stacks.filter { s ->
            val matchFilter = when (state.dockerFilter) {
                DockerFilter.ALL -> true
                DockerFilter.UPDATES -> state.containers.any { c ->
                    c.composeProject.equals(s.name, ignoreCase = true) &&
                        state.imageUpdates[c.id]?.status == ImageUpdateStatus.UPDATE_AVAILABLE
                }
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
            // Keep only the primary Stacks / Containers mode switch fixed; scroll search and filters with the list.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.endpoints.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        state.endpoints.forEach { ep ->
                            HearthFilterChip(
                                label = ep.name,
                                selected = state.activeEndpointId == ep.id,
                                onClick = { vm.selectPortainerEndpoint(ep.id) },
                            )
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
                        item(key = "stacks-controls") {
                            DockerControlsHeader(
                                state = state,
                                vm = vm,
                                isStacks = true,
                                updateCount = updateStackCount,
                                totalContainerUpdates = updateContainerCount,
                            )
                        }

                        state.dockerError?.let { err ->
                            item(key = "stacks-docker-error") {
                                DockerErrorCard(error = err, onRetry = { vm.refreshDocker() })
                            }
                        }

                        state.stacksError?.let { err ->
                            item(key = "stacks-error") {
                                Text(
                                    text = "Failed to load stacks: $err",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.error,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        }

                        if (state.dockerLoading && state.stacks.isEmpty()) {
                            item(key = "stacks-loading") {
                                Text(
                                    text = "Loading stacks...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                                )
                            }
                        } else if (!state.dockerLoading && state.dockerError == null && state.stacksError == null && filteredStacks.isEmpty()) {
                            item(key = "stacks-empty") {
                                EmptyFilterPanel(
                                    message = when {
                                        state.stacks.isEmpty() -> "No Compose stacks on this endpoint yet."
                                        state.dockerFilter == DockerFilter.UPDATES -> "No pending image updates."
                                        else -> "No stacks match the current filter."
                                    },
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
                        item(key = "containers-controls") {
                            DockerControlsHeader(
                                state = state,
                                vm = vm,
                                isStacks = false,
                                updateCount = updateContainerCount,
                                totalContainerUpdates = updateContainerCount,
                            )
                        }

                        state.dockerError?.let { err ->
                            item(key = "containers-docker-error") {
                                DockerErrorCard(error = err, onRetry = { vm.refreshDocker() })
                            }
                        }

                        if (state.dockerLoading && state.containers.isEmpty()) {
                            item(key = "containers-loading") {
                                Text(
                                    text = "Loading containers...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                                )
                            }
                        } else if (!state.dockerLoading && state.dockerError == null && filteredContainers.isEmpty()) {
                            item(key = "containers-empty") {
                                EmptyFilterPanel(
                                    message = when {
                                        state.containers.isEmpty() -> "No containers on this endpoint yet."
                                        state.dockerFilter == DockerFilter.UPDATES -> "No pending image updates."
                                        else -> "No containers match the current filter."
                                    },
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
                                HearthFormat.buildContainerWebUrl(state.config.portainerUrl, port)
                            }
                            Box(modifier = Modifier.animateItem()) {
                                ContainerRow(
                                    container = container,
                                    isBusy = container.id in state.busyContainerIds,
                                    updateInfo = state.imageUpdates[container.id],
                                    webUrl = webUrl,
                                    onOpenWeb = { url ->
                                        HearthFormat.openInCustomTab(context, url).onFailure { err ->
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DockerControlsHeader(
    state: HearthUiState,
    vm: HearthViewModel,
    isStacks: Boolean,
    updateCount: Int,
    totalContainerUpdates: Int,
) {
    val cs = MaterialTheme.colorScheme
    val sem = LocalLabSemanticColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HearthSearchField(
            value = state.dockerQuery,
            onValueChange = vm::setDockerQuery,
            placeholder = if (isStacks) "Search stacks" else "Search container or image",
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DockerFilter.entries.forEach { f ->
                if (f == DockerFilter.UPDATES && updateCount == 0 && state.dockerFilter != DockerFilter.UPDATES) {
                    return@forEach
                }
                val label = when {
                    f == DockerFilter.UPDATES && updateCount > 0 -> "Updates ($updateCount)"
                    isStacks && f == DockerFilter.RUNNING -> "Active"
                    isStacks && f == DockerFilter.STOPPED -> "Inactive"
                    else -> f.label
                }
                HearthFilterChip(
                    label = label,
                    selected = state.dockerFilter == f,
                    onClick = { vm.setDockerFilter(f) },
                )
            }
        }

        // Compact maintenance card: stack disk summary above actions so narrow phones never crush text.
        HearthMetricWell(
            modifier = Modifier.fillMaxWidth(),
            containerColor = cs.surface,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val summaryText = state.diskSummary?.let { df ->
                "${df.totalImages} images · ${df.unusedImages} unused (${HearthFormat.formatBytesCompact(df.reclaimableBytes)})"
            } ?: "${state.containers.size} containers tracked"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = summaryText,
                    style = tabularStyle(MaterialTheme.typography.bodySmall),
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                if (totalContainerUpdates > 0) {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(
                                role = Role.Button,
                                onClick = {
                                    if (isStacks && updateCount == 0) {
                                        vm.setDockerViewMode(DockerViewMode.CONTAINERS)
                                    }
                                    vm.setDockerFilter(DockerFilter.UPDATES)
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        OpsTag(
                            label = "$totalContainerUpdates ${if (totalContainerUpdates == 1) "update" else "updates"}",
                            color = sem.warning,
                            containerColor = sem.warningContainer,
                        )
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OpsOutlinedButton(
                    text = if (state.checkingUpdates) "Checking..." else "Check updates",
                    icon = Icons.Rounded.Update,
                    enabled = !state.checkingUpdates && state.containers.isNotEmpty(),
                    onClick = { vm.checkImageUpdates(silent = false) },
                )
                val df = state.diskSummary
                if (df != null && df.unusedImages > 0) {
                    OpsQuietButton(
                        text = if (state.pruningImages) "Pruning..." else "Prune unused",
                        color = cs.primary,
                        enabled = !state.pruningImages,
                        onClick = vm::requestPruneImages,
                    )
                }
            }
            if (state.updateCheckStatus.isNotBlank()) {
                Text(
                    text = state.updateCheckStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DockerErrorCard(
    error: String,
    onRetry: () -> Unit,
) {
    OpsPanel(modifier = Modifier.padding(bottom = 10.dp)) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            OpsOutlinedButton(text = "Retry", onClick = onRetry)
        }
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
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
    val cs = MaterialTheme.colorScheme
    val sem = LocalLabSemanticColors.current
    val isDeploying = stack.statusCode == HearthViewModel.STACK_STATUS_DEPLOYING
    val inProgress = isBusy || isDeploying
    val hasUpdate = updateNote?.second == ImageUpdateStatus.UPDATE_AVAILABLE
    val dotColor = when {
        inProgress -> sem.warning
        stack.statusCode == 1 -> sem.ok
        stack.statusCode == 4 -> cs.error
        else -> cs.outline
    }
    val metaText = when {
        isBusy -> "Working · ${stack.envCount} env"
        isDeploying -> "Deploying (auto-refresh 3s)"
        else -> "${stack.statusLabel} · ${stack.envCount} env"
    }

    OpsPanel(loading = inProgress) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                ) {
                    OpsStatusDot(color = dotColor, size = 8.dp)
                    Text(
                        text = stack.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (updateNote != null) {
                        OpsTag(
                            label = updateNote.first,
                            color = if (hasUpdate) sem.warning else sem.ok,
                            containerColor = if (hasUpdate) sem.warningContainer else sem.okContainer,
                        )
                    }
                    if (stack.criticality != CriticalityKind.NONE) {
                        OpsTag(
                            label = stack.criticality.label,
                            color = if (stack.criticality.blocksSelfUpdate) cs.onSurfaceVariant else sem.warning,
                            containerColor = if (stack.criticality.blocksSelfUpdate) cs.surfaceContainerHigh else sem.warningContainer,
                        )
                    }
                }
            }
            Text(
                text = metaText,
                style = tabularStyle(MaterialTheme.typography.bodySmall),
                color = if (inProgress) sem.warning else cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 18.dp),
            )
            if (stack.criticality.blocksSelfUpdate) {
                Text(
                    text = "Self-update blocked. Update Portainer via SSH (Status > Cmd).",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(start = 18.dp, top = 2.dp, bottom = 4.dp),
                )
            } else {
                FlowRow(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (stack.isActive) {
                        OpsOutlinedButton(
                            text = if (isBusy) "Stopping..." else "Stop",
                            icon = Icons.Rounded.Stop,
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
                    if (hasUpdate) {
                        OpsPrimaryButton(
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
    val cs = MaterialTheme.colorScheme
    val sem = LocalLabSemanticColors.current
    val hasUpdate = updateInfo?.status == ImageUpdateStatus.UPDATE_AVAILABLE
    val dotColor = when {
        isBusy -> sem.warning
        container.isRunning -> sem.ok
        container.state.equals("paused", ignoreCase = true) -> sem.warning
        else -> cs.error
    }

    OpsPanel(loading = isBusy) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                ) {
                    OpsStatusDot(color = dotColor, size = 8.dp)
                    Text(
                        text = container.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (updateInfo != null && updateInfo.status != ImageUpdateStatus.UNKNOWN) {
                        when (updateInfo.status) {
                            ImageUpdateStatus.UPDATE_AVAILABLE -> OpsTag("Update", sem.warning, containerColor = sem.warningContainer)
                            ImageUpdateStatus.UP_TO_DATE -> OpsTag("Up to date", sem.ok, containerColor = sem.okContainer)
                            ImageUpdateStatus.ERROR -> OpsTag("Check failed", cs.onErrorContainer, containerColor = cs.errorContainer)
                            ImageUpdateStatus.UNKNOWN -> Unit
                        }
                    }
                    if (container.criticality != CriticalityKind.NONE) {
                        OpsTag(
                            label = container.criticality.label,
                            color = if (container.criticality.blocksSelfUpdate) cs.onSurfaceVariant else sem.warning,
                            containerColor = if (container.criticality.blocksSelfUpdate) cs.surfaceContainerHigh else sem.warningContainer,
                        )
                    }
                }
            }
            Text(
                text = container.image,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                ),
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 18.dp),
            )
            val statusMeta = buildString {
                append(container.state.replaceFirstChar { it.uppercase() })
                if (container.statusText.isNotBlank()) append(" · ${container.statusText}")
                if (container.composeProject.isNotBlank()) append(" · ${container.composeProject}")
            }
            Text(
                text = statusMeta,
                style = tabularStyle(MaterialTheme.typography.labelSmall),
                color = if (!isBusy && !container.isRunning && !container.state.equals("paused", ignoreCase = true)) {
                    cs.error
                } else {
                    cs.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 18.dp),
            )
            if (updateInfo?.status == ImageUpdateStatus.ERROR || updateInfo?.status == ImageUpdateStatus.UNKNOWN) {
                Text(
                    text = updateInfo.message,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (updateInfo.status == ImageUpdateStatus.ERROR) cs.error else cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 18.dp),
                )
            }
            FlowRow(
                modifier = Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                if (container.isRunning) {
                    OpsOutlinedButton(
                        text = "Stop",
                        icon = Icons.Rounded.Stop,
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
                if (!container.criticality.blocksSelfUpdate && hasUpdate) {
                    OpsPrimaryButton(
                        text = "Update",
                        icon = Icons.Rounded.SystemUpdateAlt,
                        enabled = !isBusy,
                        onClick = onUpdate,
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
                        color = cs.primary,
                        onClick = { onOpenWeb(webUrl) },
                    )
                }
            }
        }
    }
}
