package com.avathon.routebook.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.avathon.routebook.di.AppContainer
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.Stop

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StopDetailScreen(
    container: AppContainer,
    stopId: String,
    onBack: () -> Unit,
    viewModel: StopDetailViewModel = viewModel(factory = StopDetailViewModel.factory(container, stopId)),
) {
    val stop by viewModel.stop.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    var showDelivered by rememberSaveable { mutableStateOf(false) }
    var showFailed by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    // The stop can go read-only (synced in the background) while a dialog is open. Close the
    // dialogs when that happens so the courier can't keep tapping Confirm on a stop they can no
    // longer change, and show a rejected-write message as a one-shot snackbar.
    val editable = stop?.isEditable == true
    LaunchedEffect(editable) {
        if (!editable) { showDelivered = false; showFailed = false }
    }
    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.messageShown()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Stop detail") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val current = stop
        if (current == null) {
            Text("Loading…", Modifier.padding(padding).padding(16.dp))
            return@Scaffold
        }

        Column(
            Modifier.padding(padding).padding(16.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Field("Customer", current.customerName)
            Field("Phone", current.phone)
            Field("Address", "${current.addressLine}, ${current.city} ${current.postcode}")
            Field("Parcels", current.parcels.toString())
            current.note?.let { Field("Delivery note", it) }
            Field("Status", current.status.name + if (current.isPendingSync) " (not synced)" else "")
            current.recipientName?.let { Field("Received by", it) }
            current.failureReason?.let { Field("Failure reason", it.name) }
            current.failureNote?.let { Field("Failure note", it) }
            if (current.isPendingSync) {
                Text(
                    "Saved on this phone. It will upload automatically when you're online.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.size(16.dp))

            if (current.isEditable) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { showDelivered = true }) { Text("Mark delivered") }
                    OutlinedButton(onClick = { showFailed = true }) { Text("Mark failed") }
                }
            } else {
                Text(
                    "This stop has synced and is now read-only.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showDelivered) {
        DeliveredDialog(
            viewModel = viewModel,
            onDismiss = { showDelivered = false },
            onConfirmed = { showDelivered = false; onBack() },
        )
    }
    if (showFailed) {
        FailedDialog(
            viewModel = viewModel,
            onDismiss = { showFailed = false },
            onConfirmed = { showFailed = false; onBack() },
        )
    }
}

@Composable
private fun Field(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun DeliveredDialog(
    viewModel: StopDetailViewModel,
    onDismiss: () -> Unit,
    onConfirmed: () -> Unit,
) {
    val recipient by viewModel.recipientInput.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mark delivered") },
        text = {
            OutlinedTextField(
                value = recipient,
                onValueChange = viewModel::setRecipient,
                label = { Text("Recipient's name (required)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = recipient.trim().isNotEmpty(),
                onClick = { viewModel.markDelivered(onConfirmed) },
            ) { Text("Confirm") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun FailedDialog(
    viewModel: StopDetailViewModel,
    onDismiss: () -> Unit,
    onConfirmed: () -> Unit,
) {
    val reasonName by viewModel.selectedReason.collectAsStateWithLifecycle()
    val note by viewModel.noteInput.collectAsStateWithLifecycle()
    val selected = reasonName?.let { FailureReason.valueOf(it) }
    val noteRequired = selected == FailureReason.OTHER
    val canConfirm = selected != null && (!noteRequired || note.trim().isNotEmpty())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mark failed") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FailureReason.entries.forEach { reason ->
                    Row(
                        Modifier.fillMaxWidth().selectable(
                            selected = selected == reason,
                            onClick = { viewModel.setReason(reason) },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected == reason, onClick = { viewModel.setReason(reason) })
                        Text(reason.label())
                    }
                }
                if (noteRequired) {
                    OutlinedTextField(
                        value = note,
                        onValueChange = viewModel::setNote,
                        label = { Text("Note (required for Other)") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = canConfirm, onClick = { viewModel.markFailed(onConfirmed) }) {
                Text("Confirm")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun FailureReason.label(): String = when (this) {
    FailureReason.NOBODY_HOME -> "Nobody home"
    FailureReason.WRONG_ADDRESS -> "Wrong address"
    FailureReason.REFUSED -> "Refused by customer"
    FailureReason.OTHER -> "Other"
}
