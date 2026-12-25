package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.RulesetItem
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoutingPresetsTest {

    /** The exact Iran preset shipped before the Iran default. */
    private fun legacyIranPreset(): MutableList<RulesetItem> = mutableListOf(
        RulesetItem(remarks = "Block udp443", outboundTag = "block", port = "443", network = "udp"),
        RulesetItem(remarks = "Direct LAN IP", outboundTag = "direct", ip = listOf("geoip:private")),
        RulesetItem(remarks = "Direct LAN domains", outboundTag = "direct", domain = listOf("geosite:private")),
        RulesetItem(
            remarks = "Bypass Iran domains",
            outboundTag = "direct",
            domain = listOf("domain:ir", "geosite:category-ir")
        ),
        RulesetItem(remarks = "Bypass Iran IP", outboundTag = "direct", ip = listOf("geoip:ir")),
    )

    @Test
    fun exactLegacyPresetIsRecognized() {
        assertTrue(RoutingPresets.isExactLegacyDefault(legacyIranPreset()))
    }

    @Test
    fun addedCustomRuleBlocksReplacement() {
        val rules = legacyIranPreset()
        rules.add(RulesetItem(remarks = "Mine", outboundTag = "proxy", domain = listOf("domain:example.com")))
        assertFalse(RoutingPresets.isExactLegacyDefault(rules))
    }

    @Test
    fun editedRuleBlocksReplacement() {
        val rules = legacyIranPreset()
        rules[3] = rules[3].copy(domain = listOf("domain:ir"))
        assertFalse(RoutingPresets.isExactLegacyDefault(rules))
    }

    @Test
    fun disabledOrLockedRuleBlocksReplacement() {
        val disabled = legacyIranPreset()
        disabled[0] = disabled[0].copy(enabled = false)
        assertFalse(RoutingPresets.isExactLegacyDefault(disabled))

        val locked = legacyIranPreset()
        locked[1] = locked[1].copy(locked = true)
        assertFalse(RoutingPresets.isExactLegacyDefault(locked))
    }

    @Test
    fun renamedRuleBlocksReplacement() {
        val rules = legacyIranPreset()
        rules[4] = rules[4].copy(remarks = "Iran direct, my way")
        assertFalse(RoutingPresets.isExactLegacyDefault(rules))
    }

    @Test
    fun emptyAndCustomListsAreNotLegacyDefaults() {
        assertFalse(RoutingPresets.isExactLegacyDefault(emptyList()))
        assertFalse(
            RoutingPresets.isExactLegacyDefault(
                listOf(RulesetItem(remarks = "Mine", outboundTag = "direct", domain = listOf("domain:ir")))
            )
        )
    }
}
