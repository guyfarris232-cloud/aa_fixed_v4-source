package com.ytclip.app

data class UiState(
    val running: Boolean = false,
    val progress: Float = -1f,
    val status: String = "",
    val log: List<String> = emptyList(),
    val error: String? = null,
    val resultUri: String? = null,
    val resultName: String? = null,
    val resultMime: String? = null,
)
