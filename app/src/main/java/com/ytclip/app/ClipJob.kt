package com.ytclip.app

data class ClipJob(
    val url: String,
    val startSec: Long,
    val endSec: Long?,
    val mode: Mode,
    val videoHeight: Int,
    val audioFormat: String,
    val audioQuality: String,
    val subLang: String,
    val timestamps: Boolean,
    val exactCut: Boolean,
    val extraArgs: String,
    val cookies: String,
)
