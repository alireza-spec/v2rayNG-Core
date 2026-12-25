package com.v2ray.ang.dto

import java.io.Serializable

data class TestServiceMessage(
    val key: Int,
    val subscriptionId: String = "",
    val serverGuids: List<String> = emptyList(),
    val onlyTcp: Boolean = false,
    /** Auto test after adding: only [serverGuids] are tested, the
     *  group is sorted afterwards (Auto sort), and invalid configs
     *  are never removed by an auto batch. */
    val autoTest: Boolean = false
) : Serializable

