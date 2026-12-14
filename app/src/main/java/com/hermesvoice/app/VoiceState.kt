package com.hermesvoice.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Shared status so the screen can show what the service is doing. */
object VoiceState {
    private val _status = MutableStateFlow("Stopped")
    val status: StateFlow<String> = _status

    private val _last = MutableStateFlow("")
    val last: StateFlow<String> = _last

    fun set(s: String) { _status.value = s }
    fun exchange(you: String, hermes: String) { _last.value = "You: $you\nHermes: $hermes" }
}
