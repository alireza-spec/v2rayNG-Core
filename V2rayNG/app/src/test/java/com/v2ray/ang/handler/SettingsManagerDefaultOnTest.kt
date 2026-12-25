package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsManagerDefaultOnTest {

    private fun migrate(store: MutableMap<String, Boolean>, failKey: String? = null) {
        SettingsManager.migrateSpeedDisplayAndAutoSortOn(
            readBool = { key, default -> store[key] ?: default },
            writeBool = { key, value ->
                if (key == failKey) false else {
                    store[key] = value
                    true
                }
            }
        )
    }

    @Test
    fun defaultsAreOn() {
        assertTrue(AppConfig.DEFAULT_SPEED_ENABLED)
        assertTrue(AppConfig.DEFAULT_AUTO_SORT_AFTER_TEST)
    }

    @Test
    fun freshInstallStoresBothOn() {
        val store = mutableMapOf<String, Boolean>()
        migrate(store)
        assertEquals(true, store[AppConfig.PREF_SPEED_ENABLED])
        assertEquals(true, store[AppConfig.PREF_AUTO_SORT_AFTER_TEST])
        assertEquals(true, store[SettingsManager.SPEED_AUTO_SORT_DEFAULT_ON_MIGRATED])
    }

    @Test
    fun existingFalseValuesAreTurnedOnOnce() {
        val store = mutableMapOf(
            AppConfig.PREF_SPEED_ENABLED to false,
            AppConfig.PREF_AUTO_SORT_AFTER_TEST to false
        )
        migrate(store)
        assertEquals(true, store[AppConfig.PREF_SPEED_ENABLED])
        assertEquals(true, store[AppConfig.PREF_AUTO_SORT_AFTER_TEST])
    }

    @Test
    fun laterUserToggleOffIsRespected() {
        val store = mutableMapOf<String, Boolean>()
        migrate(store)
        store[AppConfig.PREF_SPEED_ENABLED] = false
        store[AppConfig.PREF_AUTO_SORT_AFTER_TEST] = false
        migrate(store)
        assertEquals(false, store[AppConfig.PREF_SPEED_ENABLED])
        assertEquals(false, store[AppConfig.PREF_AUTO_SORT_AFTER_TEST])
    }

    @Test
    fun partialWriteFailureRollsBackWithoutMarker() {
        val store = mutableMapOf(
            AppConfig.PREF_SPEED_ENABLED to false,
            AppConfig.PREF_AUTO_SORT_AFTER_TEST to false
        )
        migrate(store, failKey = AppConfig.PREF_AUTO_SORT_AFTER_TEST)
        assertEquals(false, store[AppConfig.PREF_SPEED_ENABLED])
        assertEquals(false, store[AppConfig.PREF_AUTO_SORT_AFTER_TEST])
        assertEquals(null, store[SettingsManager.SPEED_AUTO_SORT_DEFAULT_ON_MIGRATED])
    }
}
