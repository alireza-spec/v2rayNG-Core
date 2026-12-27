package com.v2ray.ang.dto

data class LocateTarget(
    val groupId: String,
    val serverGuid: String,
    // Distinct per request so a repeat sort to the same first
    // config still scrolls (equal targets would not retrigger).
    val requestId: Long = 0L,
)
