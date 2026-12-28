package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsResetTest {

    @Test
    fun resetRemovesSettingsButKeepsPreservedKeys() {
        val keys = listOf(
            AppConfig.PREF_MODE,
            AppConfig.PREF_LANGUAGE,
            AppConfig.PREF_ROUTING_RULESET,
            "silco_psi_region",
            "silco_warp_endpoint",
            "silco_favourite_guids",
            "silco_warp_license",
            AppConfig.CACHE_SUBSCRIPTION_ID
        )
        val remove = MmkvManager.settingsKeysToRemove(
            keys,
            SettingsManager.SETTINGS_RESET_PRESERVE_KEYS
        )
        assertEquals(
            listOf(
                AppConfig.PREF_MODE,
                AppConfig.PREF_LANGUAGE,
                AppConfig.PREF_ROUTING_RULESET,
                "silco_psi_region",
                "silco_warp_endpoint"
            ),
            remove
        )
    }

    @Test
    fun preserveSetKeepsIdentityFavouritesAndMarkers() {
        val preserve = SettingsManager.SETTINGS_RESET_PRESERVE_KEYS
        assertTrue("silco_favourite_guids" in preserve)
        assertTrue("silco_emergency_source_hash" in preserve)
        assertTrue("silco_warp_reg_token" in preserve)
        assertTrue("silco_psi_inproxy_personal_ids" in preserve)
        assertTrue(AppConfig.PREF_APP_LOCALE_MIGRATED in preserve)
        // Real settings are not preserved.
        assertFalse(AppConfig.PREF_MODE in preserve)
        assertFalse("silco_psi_wild" in preserve)
        assertFalse("silco_warp_mtu" in preserve)
    }

    @Test
    fun laneResetRemovesOnlyThatSection() {
        val keys = listOf(
            "silco_psi_region", "silco_psi_wild", "silco_psi_inproxy_personal_ids",
            "silco_psi_cdn_transport",
            "silco_warp_mtu", "silco_warp_license", "silco_aether_protocol",
            "silco_aether_last_gateway",
            "silco_cdn_enabled", "silco_cdn_host_results",
            "pref_mode"
        )
        fun remove(scope: SettingsManager.LaneSettingsScope) =
            MmkvManager.settingsKeysToRemoveScoped(keys, scope.prefixes, scope.preserve)
        // Psiphon reset keeps identity, covers CDN Fronting on its
        // screen (incl. scan results), never touches WARP/app.
        assertEquals(
            listOf(
                "silco_psi_region", "silco_psi_wild", "silco_psi_cdn_transport",
                "silco_cdn_enabled", "silco_cdn_host_results"
            ),
            remove(SettingsManager.LaneSettingsScope.PSIPHON)
        )
        // WARP reset keeps account/license and learned gateway.
        assertEquals(
            listOf("silco_warp_mtu", "silco_aether_protocol"),
            remove(SettingsManager.LaneSettingsScope.WARP)
        )
        // CDN reset clears scan results too; Psiphon CDN keys are not CDN scope.
        assertEquals(
            listOf("silco_cdn_enabled", "silco_cdn_host_results"),
            remove(SettingsManager.LaneSettingsScope.CDN)
        )
    }
}
