package app.kf.presentation

import androidx.test.platform.app.InstrumentationRegistry
import app.kf.data.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.*

/** The standalone instrumented APK has a separate Android UID and Keystore. */
class HistoricalRecordsDeviceTest {
    @Test fun roundSixReadOldProfilesAcrossStoreReopens() = runBlocking<Unit> {
        val phase = InstrumentationRegistry.getArguments().getString("kfProfilePhase")
        if (phase != null) return@runBlocking checkPhase(phase)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "app.kf.mobile.shared.test")
        val files = AndroidFiles(context)
        val fixtures = listOf(old223, other223, old241, old256, old261)
        val created = mutableListOf<String>()
        try {
            for (wire in fixtures) {
                val slot = files.accountSlot(kotlin.random.Random.nextLong(1_000_000L, Long.MAX_VALUE))
                assertNull(files.readRecords(slot))
                files.writeRecords(slot, wire.encodeToByteArray())
                created.add(slot)
                assertContentEquals(wire.encodeToByteArray(), AndroidFiles(context).readRecords(slot))
            }
            val expected = fixtures.map { Json.decodeFromString<AccountData>(it).migrateDrafts().recoverInterrupted() }
            repeat(3) {
                for ((index, slot) in created.withIndex()) {
                    val records = AccountRecords(AndroidFiles(context), slot)
                    val data = records.update { it.recoverInterrupted() }
                    assertEquals(expected[index], data)
                    assertEquals(expected[index], AccountRecords(AndroidFiles(context), slot).read())
                }
            }
            assertContentEquals(other223.encodeToByteArray(), files.readRecords(created[1]))
        } finally {
            created.forEach { files.deleteAccount(it) }
        }
    }

    // A local isolated host can also stop the process between these steps.
    private suspend fun checkPhase(phase: String) {
        require(phase in listOf("seed", "first", "cold", "again", "clean"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "app.kf.mobile.shared.test")
        val inputs = when (InstrumentationRegistry.getArguments().getString("kfProfileGroup")) {
            "u6" -> listOf(old223, other223, old256)
            "241" -> listOf(old241, old261)
            else -> error("Unknown synthetic profile group")
        }
        val created = context.getSharedPreferences("syntheticProfiles", android.content.Context.MODE_PRIVATE)
        for ((index, wire) in inputs.withIndex()) {
            val files = AndroidFiles(context)
            val key = "slot-$index"
            val expected = Json.decodeFromString<AccountData>(wire)
            if (phase == "seed") {
                check(!created.contains(key))
                val slot = files.accountSlot(kotlin.random.Random.nextLong(1_000_000L, Long.MAX_VALUE))
                assertNull(files.readRecords(slot))
                files.writeRecords(slot, wire.encodeToByteArray())
                assertContentEquals(wire.encodeToByteArray(), files.readRecords(slot))
                check(created.edit().putString(key, slot).commit())
            } else {
                val slot = assertNotNull(created.getString(key, null))
                val records = AccountRecords(files, slot)
                assertNotNull(files.readRecords(slot))
                if (phase == "first") assertContentEquals(wire.encodeToByteArray(), files.readRecords(slot))
                val data = records.update { it.recoverInterrupted() }
                assertEquals(expected.migrateDrafts().recoverInterrupted(), data)
                if (phase == "clean") {
                    files.deleteAccount(slot)
                    check(created.edit().remove(key).commit())
                }
            }
        }
    }
}
