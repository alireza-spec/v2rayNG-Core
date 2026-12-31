package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SilcoEmergencyNamingTest {

    @Test
    fun stripsProviderSuffixAndAppendsBracket() {
        assertEquals(
            "Tun PRO 🇩🇪 (SilcoNG Emergency ¹)",
            SilcoConnect.emergencyRemarks("Tun PRO 🇩🇪-refgift_290795587_1798114098", 1)
        )
        assertEquals(
            "CloudFlare 🟠 (SilcoNG Emergency ¹)",
            SilcoConnect.emergencyRemarks("CloudFlare 🟠-refgift_290795587_1798114098", 1)
        )
        assertEquals(
            "Tun PRO 🇩🇪 (SilcoNG Emergency ¹)",
            SilcoConnect.emergencyRemarks("Tun PRO 🇩🇪-refgift_290795587_1798114098|2GB|29D", 1)
        )
        assertEquals(
            "Tunnel ⚡ (SilcoNG Emergency ²)",
            SilcoConnect.emergencyRemarks("Tunnel ⚡-refgift_290795587_1798114098", 2)
        )
    }

    @Test
    fun refgiftCleanedInEveryPosition() {
        assertEquals(
            "Tun PRO (SilcoNG Emergency ¹)",
            SilcoConnect.emergencyRemarks("Tun PRO-refgift_290795587_1798114098|2GB|29D", 1)
        )
        assertEquals(
            "Tun PRO (SilcoNG Emergency ²)",
            SilcoConnect.emergencyRemarks("Tun PRO - RefGift_290795587_1798114098", 2)
        )
        assertEquals(
            "Tun PRO (SilcoNG Emergency ³)",
            SilcoConnect.emergencyRemarks("Tun PRO_refgift_290795587", 3)
        )
        assertEquals(
            "Emergency Server (SilcoNG Emergency ⁴)",
            SilcoConnect.emergencyRemarks("-refgift_290795587_1798114098", 4)
        )
    }

    @Test
    fun bracketNeverStacksAndPlainDigitsBecomeSuperscript() {
        assertEquals(
            "Tun PRO 🇩🇪 (SilcoNG Emergency ¹¹)",
            SilcoConnect.emergencyRemarks("Tun PRO 🇩🇪 (SilcoNG Emergency 1)", 11)
        )
        assertEquals(
            "Tun PRO 🇩🇪 (SilcoNG Emergency ¹¹)",
            SilcoConnect.emergencyRemarks("Tun PRO 🇩🇪 (SilcoNG Emergency ¹)", 11)
        )
        assertEquals(11, SilcoConnect.emergencyBracketNumber("Tun PRO (SilcoNG Emergency ¹¹)"))
        assertEquals(3, SilcoConnect.emergencyBracketNumber("Tun PRO (SilcoNG Emergency 3)"))
        assertEquals("¹", SilcoConnect.superscript(0))
    }

    @Test
    fun keepsInitialNameUnchanged() {
        assertEquals(
            "Some Other Server (SilcoNG Emergency ³)",
            SilcoConnect.emergencyRemarks("Some Other Server", 3)
        )
    }

    @Test
    fun multiDigitSuperscript() {
        assertEquals("¹¹", SilcoConnect.superscript(11))
        assertEquals("¹⁰⁰", SilcoConnect.superscript(100))
    }

    @Test
    fun numbersNeverRestart() {
        // Encrypted era: fresh numbers start at 43, never reuse
        // the leaked plaintext-era 1..42.
        val registry = "43\thttps://a.example/sub\n44\thttps://b.example/sub\n"
        val numbers = SilcoConnect.emergencyNumbers(
            listOf("https://c.example/sub", "https://a.example/sub"),
            registry
        )
        assertEquals(45, numbers["https://c.example/sub"])
        assertEquals(43, numbers["https://a.example/sub"])
        // No registry at all: first fresh sub is 43, not 1.
        assertEquals(
            43,
            SilcoConnect.emergencyNumbers(
                listOf("https://c.example/sub"), null
            )["https://c.example/sub"]
        )
        // A stale leaked-era registry number is not reused.
        assertEquals(
            43,
            SilcoConnect.emergencyNumbers(
                listOf("https://a.example/sub"),
                "12\thttps://a.example/sub\n"
            )["https://a.example/sub"]
        )
    }

    @Test
    fun deadSubDecision() {
        val now = 1_800_000_000L
        // Exhausted 2GiB sub.
        org.junit.jupiter.api.Assertions.assertTrue(
            SilcoConnect.emergencySubDead(
                "upload=100; download=2147483548; total=2147483648; expire=0", now))
        // Expired.
        org.junit.jupiter.api.Assertions.assertTrue(
            SilcoConnect.emergencySubDead(
                "upload=0; download=0; total=2147483648; expire=1700000000", now))
        // Healthy: volume and time remain.
        org.junit.jupiter.api.Assertions.assertFalse(
            SilcoConnect.emergencySubDead(
                "upload=100; download=200; total=2147483648; expire=1900000000", now))
        // Unknown / no header / unlimited: never dead.
        org.junit.jupiter.api.Assertions.assertFalse(SilcoConnect.emergencySubDead(null, now))
        org.junit.jupiter.api.Assertions.assertFalse(SilcoConnect.emergencySubDead("", now))
        org.junit.jupiter.api.Assertions.assertFalse(
            SilcoConnect.emergencySubDead("upload=999; download=999; total=0; expire=0", now))
    }

    @Test
    fun wholeSubPresenceRule() {
        fun remarks(n: Int) = "Server (SilcoNG Emergency ${SilcoConnect.superscript(n)})"
        // Had 1-10, mother now 1,2,3,5,6,7,8,9,10,11: only 11 missing.
        val present = SilcoConnect.emergencyPresentNumbers((1..10).map { remarks(it) })
        assertEquals(
            listOf(11),
            SilcoConnect.emergencyMissingNumbers(present, listOf(1,2,3,5,6,7,8,9,10,11)))
        // Deleted everything: all 10 missing again, no limit.
        assertEquals(
            (1..10).toList(),
            SilcoConnect.emergencyMissingNumbers(emptySet(), (1..10).toList()))
        // Deleted 5 whole subs: only those 5 missing.
        val half = SilcoConnect.emergencyPresentNumbers(listOf(1,2,3,4,5).map { remarks(it) })
        assertEquals(
            listOf(6,7,8,9,10),
            SilcoConnect.emergencyMissingNumbers(half, (1..10).toList()))
        // Partial delete: 2 of sub 3's configs remain -> sub 3 present,
        // never re-added.
        val partial = SilcoConnect.emergencyPresentNumbers(
            listOf(remarks(3), remarks(3), remarks(4)))
        assertEquals(setOf(3,4), partial)
        assertEquals(
            emptyList<Int>(),
            SilcoConnect.emergencyMissingNumbers(partial, listOf(3,4)))
    }

    @Test
    fun registryMustCoverEveryMotherLink() {
        val links = listOf("https://a.example/sub", "https://b.example/sub")
        val full = "13\thttps://a.example/sub\n14\thttps://b.example/sub\n"
        org.junit.jupiter.api.Assertions.assertTrue(
            SilcoConnect.emergencyRegistryCoversAll(links, full))
        // Failed fetch / stale registry missing the new sub: abort.
        org.junit.jupiter.api.Assertions.assertFalse(
            SilcoConnect.emergencyRegistryCoversAll(links, null))
        org.junit.jupiter.api.Assertions.assertFalse(
            SilcoConnect.emergencyRegistryCoversAll(links, ""))
        org.junit.jupiter.api.Assertions.assertFalse(
            SilcoConnect.emergencyRegistryCoversAll(
                links, "13\thttps://a.example/sub\n"))
        // Suffix lookalike is not coverage; exact link required.
        org.junit.jupiter.api.Assertions.assertFalse(
            SilcoConnect.emergencyRegistryCoversAll(
                links,
                "13\thttps://x.example/https://a.example/sub\n" +
                    "14\thttps://b.example/sub\n"))
        // Two links sharing one permanent number: not trustworthy.
        org.junit.jupiter.api.Assertions.assertFalse(
            SilcoConnect.emergencyRegistryCoversAll(
                links,
                "13\thttps://a.example/sub\n13\thttps://b.example/sub\n"))
        // No mother links: nothing to cover, sync proceeds.
        org.junit.jupiter.api.Assertions.assertTrue(
            SilcoConnect.emergencyRegistryCoversAll(emptyList(), null))
    }

    @Test
    fun removedSubNumbersPruned() {
        // Mother renewed 13-22, group still holds old sub 12 only:
        // 12 is removed, 13-22 are all missing.
        assertEquals(setOf(12),
            SilcoConnect.emergencyRemovedNumbers(setOf(12), (13..22).toList()))
        assertEquals((13..22).toList(),
            SilcoConnect.emergencyMissingNumbers(setOf(12), (13..22).toList()))
        // Current subs are never removed.
        assertEquals(emptySet<Int>(),
            SilcoConnect.emergencyRemovedNumbers(setOf(13, 22), (13..22).toList()))
    }

    @Test
    fun localRegistryStoresHashesNotLinks() {
        val links = listOf("https://a.example/sub", "https://b.example/sub")
        val (numbers, localOut) =
            SilcoConnect.emergencyNumbersWithLocal(links, null, null)
        assertEquals(mapOf(links[0] to 43, links[1] to 44), numbers)
        // Persisted local registry must never carry the sub links.
        org.junit.jupiter.api.Assertions.assertFalse(localOut.contains("http"))
        // Round-trip keeps the same permanent numbers.
        val (again, _) =
            SilcoConnect.emergencyNumbersWithLocal(links, null, localOut)
        assertEquals(numbers, again)
        // Legacy raw-link entries migrate to hashes, same numbers.
        // Legacy raw-link entries migrate to hashes; leaked-era
        // numbers (< 43) are burned and reassigned fresh.
        val legacy = "7\thttps://a.example/sub\n49\thttps://b.example/sub"
        val (migrated, migratedOut) =
            SilcoConnect.emergencyNumbersWithLocal(links, null, legacy)
        assertEquals(mapOf(links[0] to 50, links[1] to 49), migrated)
        org.junit.jupiter.api.Assertions.assertFalse(migratedOut.contains("http"))
    }

    @Test
    fun suffixCleanupNeverGuessesOrDeletes() {
        // Regression 2026-12-31: mother import landed 119
        // suffix-less rows with subs 23-42 absent and cleanup
        // deleted every one, leaving Emergency at 0. Several
        // absent subs -> no honest suffix -> keep rows as-is.
        org.junit.jupiter.api.Assertions.assertNull(
            SilcoConnect.emergencySuffixNumber((23..42).toSet()))
        org.junit.jupiter.api.Assertions.assertNull(
            SilcoConnect.emergencySuffixNumber(emptySet()))
        // Exactly one absent sub: its rows take that suffix.
        assertEquals(29, SilcoConnect.emergencySuffixNumber(setOf(29)))
        // Suffix-less rows do not fake presence for any sub, so
        // a later clean fetch still imports bracketed configs
        // and dedupe then removes the unbracketed twins.
        assertEquals(emptySet<Int>(),
            SilcoConnect.emergencyPresentNumbers(
                listOf("Tunnel ⚡", "Tun PRO 🇩🇪")))
        assertEquals(listOf(23, 24),
            SilcoConnect.emergencyMissingNumbers(emptySet(), listOf(23, 24)))
    }

    @Test
    fun motherSuffixesZipCredentialGroupsToAbsentSubs() {
        // 119 mother rows, 17 subs x 7 configs sharing one
        // credential each: exact group/absent match assigns.
        val credentials = (1..17).flatMap { n -> List(7) { "cred$n" } }
        val assigned = SilcoConnect.emergencyMotherSuffixes(
            credentials, (23..39).toList())
        assertEquals(23, assigned["cred1"])
        assertEquals(39, assigned["cred17"])
        // Mismatch assigns nothing rather than guessing.
        assertEquals(emptyMap<String, Int>(),
            SilcoConnect.emergencyMotherSuffixes(
                credentials, (23..42).toList()))
    }
}
