package com.avathon.routebook.ui.list

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.avathon.routebook.di.AppContainer
import com.avathon.routebook.domain.Stop
import com.avathon.routebook.domain.StopStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StopsListScreen(
    container: AppContainer,
    onStopClick: (String) -> Unit,
    viewModel: StopsListViewModel = viewModel(factory = StopsListViewModel.factory(container)),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // Network callbacks may not reach a backgrounded app, so re-read connectivity on return.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { container.connectivity.recheck() }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Today's stops") }) }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {

            if (!state.isOnline) {
                OfflineBanner()
            }

            LastSyncedLine(state.lastSyncedAt)

            PullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = viewModel::refresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    state.showInitialLoading -> Column(
                        Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("Loading today's stops…", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "This can take a few seconds the first time.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.showEmptyState -> EmptyState(isOnline = state.isOnline, onRetry = viewModel::refresh)
                    else -> LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.stops, key = { it.id }) { stop ->
                            StopRow(stop = stop, onClick = { onStopClick(stop.id) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineBanner() {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "You're offline. Changes will sync when you're back online.",
            color = MaterialTheme.colorScheme.onErrorContainer,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun LastSyncedLine(lastSyncedAt: Long?) {
    val text = lastSyncedAt?.let {
        "Last synced ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it))}"
    } ?: "Not synced yet"
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun EmptyState(isOnline: Boolean, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("No stops yet", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.size(8.dp))
        Text(
            if (isOnline) "The server didn't respond. Tap Retry to try again."
            else "You're offline and nothing is stored yet. Stops load automatically once you're back online.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(16.dp))
        Button(onClick = onRetry) { Text("Retry") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StopRow(stop: Stop, onClick: () -> Unit) {
    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stop.sequence.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(end = 12.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(stop.customerName, style = MaterialTheme.typography.titleSmall)
                Text(
                    "${stop.addressLine}, ${stop.city}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (stop.isRetrying) {
                    Text(
                        "Sync failed, retrying…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (stop.isPendingSync) {
                Icon(
                    imageVector = Icons.Default.CloudOff,
                    contentDescription = "Not synced",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp).padding(end = 8.dp),
                )
            }
            StatusChip(stop.status)
        }
    }
}

@Composable
private fun StatusChip(status: StopStatus) {
    val (label, bg, fg) = when (status) {
        StopStatus.PENDING -> Triple("Pending", Color(0xFFFFF3CD), Color(0xFF8A6D00))
        StopStatus.DELIVERED -> Triple("Delivered", Color(0xFFD7F5DD), Color(0xFF1B5E20))
        StopStatus.FAILED -> Triple("Failed", Color(0xFFFADBD8), Color(0xFFB71C1C))
    }
    Surface(color = bg, shape = MaterialTheme.shapes.small) {
        Text(
            text = label,
            color = fg,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
