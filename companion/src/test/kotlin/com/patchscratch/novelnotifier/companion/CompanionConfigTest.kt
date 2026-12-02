package com.patchscratch.novelnotifier.companion

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The companion's pairing file with several phones: round-tripped, the old
 * single-phone shape read as one phone with a fixed id, a damaged file
 * copied aside before anything is written.
 */
class CompanionConfigTest {

    @get:Rule val temporaryFolder = TemporaryFolder()

    /** Run [block] with a scratch home, so the user's own pairing file is never touched. */
    private fun withHome(block: () -> Unit) {
        val original = System.getProperty("user.home")
        try {
            System.setProperty("user.home", temporaryFolder.root.absolutePath)
            block()
        } finally {
            System.setProperty("user.home", original)
        }
    }

    /** The pairing file in the scratch home. */
    private fun file() = File(temporaryFolder.root, ".novelnotifier-companion.json")

    @Test
    fun severalPhonesRoundTripWithOneActive() = withHome {
        val config = CompanionConfig(
            devices = listOf(
                PairedDevice("d1", "Phone", "192.168.0.217", 8790, "t1", "lib1", addedAt = 1L, lastSeen = 2L),
                PairedDevice("d2", "Tablet", "192.168.0.162", 8790, "t2")
            ),
            activeId = "d2",
            uiScale = 1.5,
            libraryFolder = "/books"
        )
        CompanionConfig.save(config)
        assertEquals(config, CompanionConfig.load())
        assertEquals("Tablet", CompanionConfig.load().active?.name)
        // No phone chosen: the first there is.
        assertEquals("Phone", config.copy(activeId = "gone").active?.name)
        assertNull("no phones, none active", CompanionConfig().active)
    }

    @Test
    fun aNewPhoneBecomesTheActiveOneAndAKnownOneKeepsItsPlace() = withHome {
        val config = CompanionConfig(devices = listOf(PairedDevice("d1", "Phone", "h", 8790, "t1")), activeId = "d1")
        val added = config.withDevice(PairedDevice("d2", "Tablet", "h2", 8790, "t2"))
        assertEquals("d2", added.activeId)
        assertEquals(listOf("d1", "d2"), added.devices.map { it.id })
        val replaced = added.withDevice(PairedDevice("d1", "Phone 2", "h", 8790, "t1"))
        assertEquals("d2", replaced.activeId)
        assertEquals("Phone 2", replaced.devices.first().name)
        assertEquals(2, replaced.devices.size)
    }

    @Test
    fun theOldSinglePhoneFileReadsAsOnePhoneWithAFixedId() = withHome {
        file().writeText("""{"host":"192.168.0.217:8790","token":"t","libraryId":"l","uiScale":1.25}""")
        val config = CompanionConfig.load()
        assertEquals(1, config.devices.size)
        val phone = config.devices.single()
        assertEquals(CompanionConfig.LEGACY_DEVICE_ID, phone.id)
        assertEquals("192.168.0.217", phone.host)
        assertEquals(8790, phone.port)
        assertEquals("t", phone.token)
        assertEquals("l", phone.libraryId)
        assertEquals(phone.id, config.activeId)
        assertEquals(1.25, config.uiScale, 0.0)
        assertFalse(config.recovered)
        // …and takes the new shape at the next save, losing nothing.
        CompanionConfig.save(config)
        assertEquals(config, CompanionConfig.load())
        assertTrue(file().readText().contains("\"v\":2"))
    }

    @Test
    fun anAddressWithoutAPortTakesThePhonesUsualOne() {
        assertEquals("192.168.0.217" to 8790, CompanionConfig.splitAddress("192.168.0.217"))
        assertEquals("192.168.0.217" to 8790, CompanionConfig.splitAddress("192.168.0.217:8790"))
        assertEquals("192.168.0.217" to 9000, CompanionConfig.splitAddress(" 192.168.0.217:9000/ "))
        assertEquals("my.phone.local" to 8790, CompanionConfig.splitAddress("my.phone.local"))
        assertNotEquals(CompanionConfig.newDeviceId(), CompanionConfig.newDeviceId())
    }

    @Test
    fun aFilesTextReadsAsTheConfigInEitherShapeOrAsNothing() {
        val several = CompanionConfig(
            devices = listOf(
                PairedDevice("d1", "Phone", "192.168.0.217", 8790, "t1"),
                PairedDevice("d2", "Tablet", "192.168.0.162", 8790, "t2")
            ),
            activeId = "d2"
        ).toJson()
        assertEquals("Tablet", CompanionConfig.parse(several)?.active?.name)
        assertEquals("http://192.168.0.162:8790", CompanionConfig.parse(several)?.active?.baseUrl)
        val one = """{"host":"192.168.0.217:8790","token":"t"}"""
        assertEquals(CompanionConfig.LEGACY_DEVICE_ID, CompanionConfig.parse(one)?.active?.id)
        assertNull("not JSON, no config", CompanionConfig.parse("{not json at all"))
    }

    @Test
    fun aDamagedFileIsCopiedAsideBeforeAnythingIsWritten() = withHome {
        file().writeText("{not json at all")
        val config = CompanionConfig.load()
        assertTrue(config.recovered)
        assertTrue(config.devices.isEmpty())
        val backup = temporaryFolder.root.listFiles().orEmpty().first { it.name.startsWith(".novelnotifier-companion.json.bak-") }
        assertEquals("{not json at all", backup.readText())
        // The next save writes a good file; the backup stays.
        CompanionConfig.save(config.copy(devices = listOf(PairedDevice("d1", "Phone", "h", 8790, "t"))))
        assertEquals(1, CompanionConfig.load().devices.size)
        assertTrue(backup.exists())
    }

    @Test
    fun anEntryWithoutATokenIsNoPhone() = withHome {
        file().writeText("""{"v":2,"devices":[{"id":"a","host":"h","port":8790,"token":""},{"name":"Tablet","host":"h2","port":8790,"token":"t2"}],"activeId":"a"}""")
        val config = CompanionConfig.load()
        assertEquals(1, config.devices.size)
        assertTrue("an entry without an id gets one", config.devices.single().id.isNotBlank())
        assertEquals("Tablet", config.active?.name)
    }
}
