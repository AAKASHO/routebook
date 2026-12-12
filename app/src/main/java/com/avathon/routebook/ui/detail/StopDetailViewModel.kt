package com.avathon.routebook.ui.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.avathon.routebook.di.AppContainer
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.Stop
import com.avathon.routebook.data.repo.StopRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * In-progress input (half-typed recipient name, note, chosen reason) lives in [SavedStateHandle],
 * so it survives rotation and process death as the brief requires.
 */
class StopDetailViewModel(
    private val handle: SavedStateHandle,
    private val repository: StopRepository,
    private val stopId: String,
) : ViewModel() {

    val stop: StateFlow<Stop?> =
        repository.observeStop(stopId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val recipientInput: StateFlow<String> = handle.getStateFlow(KEY_RECIPIENT, "")
    val noteInput: StateFlow<String> = handle.getStateFlow(KEY_NOTE, "")
    val selectedReason: StateFlow<String?> = handle.getStateFlow(KEY_REASON, null)

    /**
     * One-shot message for a write the repository rejected (the stop synced and went read-only
     * while the dialog was open). Non-null means "show it once"; the UI calls [messageShown] after.
     */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    fun messageShown() { _message.value = null }

    fun setRecipient(value: String) { handle[KEY_RECIPIENT] = value }
    fun setNote(value: String) { handle[KEY_NOTE] = value }
    fun setReason(reason: FailureReason) { handle[KEY_REASON] = reason.name }

    /**
     * [onDone] (navigate away) fires ONLY when the write was actually recorded. A stop can go
     * read-only — synced by a background push or a refresh — while this dialog is open; the
     * repository then rejects the write and returns false. Navigating back regardless, as this
     * used to, silently discarded the courier's action and looked like success. Now a rejected
     * write keeps the courier on the stop and surfaces why.
     */
    fun markDelivered(onDone: () -> Unit) {
        val recipient = recipientInput.value.trim()
        if (recipient.isEmpty()) return // recipient name is required
        viewModelScope.launch {
            if (repository.markDelivered(stopId, recipient)) onDone() else _message.value = READ_ONLY_MESSAGE
        }
    }

    fun markFailed(onDone: () -> Unit) {
        val reasonName = selectedReason.value ?: return
        val reason = FailureReason.valueOf(reasonName)
        val note = noteInput.value.trim().ifEmpty { null }
        if (reason == FailureReason.OTHER && note == null) return // note required for OTHER
        viewModelScope.launch {
            if (repository.markFailed(stopId, reason, note)) onDone() else _message.value = READ_ONLY_MESSAGE
        }
    }

    companion object {
        private const val KEY_RECIPIENT = "recipient_name"
        private const val KEY_NOTE = "failure_note"
        private const val KEY_REASON = "failure_reason"

        const val READ_ONLY_MESSAGE =
            "This stop just synced and is now read-only, so your change wasn't saved."

        fun factory(container: AppContainer, stopId: String) = viewModelFactory {
            initializer {
                StopDetailViewModel(createSavedStateHandle(), container.repository, stopId)
            }
        }
    }
}
