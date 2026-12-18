package com.ytclip.app

import kotlinx.coroutines.flow.MutableStateFlow

object ClipBus {
    val state: MutableStateFlow<UiState> = MutableStateFlow(UiState())
    val engine: MutableStateFlow<String> = MutableStateFlow("Starting engine…")

    @Volatile
    var pending: ClipJob? = null

    @Volatile
    var processId: String? = null
}
