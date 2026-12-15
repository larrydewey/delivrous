package dev.delivrous.app

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.delivrous.app.data.Backup
import dev.delivrous.auth.TokenVault
import dev.delivrous.core.data.SettingsRepository
import dev.delivrous.core.data.ThemeChoice
import dev.delivrous.core.data.db.AppEntity
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.core.data.db.PinEntity
import dev.delivrous.core.data.db.SourceEntity
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.InstalledPackage
import dev.delivrous.core.model.SourceKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BackupTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var oldPhone: DelivrousDatabase
    private lateinit var newPhone: DelivrousDatabase
    private val token = "ghp_TESTTOKEN0123456789abcdefghijklmnopqrstu"
    private val gneistToken = "gnt_4f2c0b1e9d8a7c6b5a4f3e2d1c0b9a8f00112233445"
    private val keyA = "aa".repeat(32)
    private val keyB = "bb".repeat(32)
    private val repoKey = "43238d512c1e5eb2d6569f4a3afbf5523418b82e0a3ed1552770abb9a9c9ccab"

    private fun db() = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), DelivrousDatabase::class.java)
        .allowMainThreadQueries().build()

    @Before fun open() {
        oldPhone = db()
        newPhone = db()
    }

    @After fun close() {
        oldPhone.close()
        newPhone.close()
    }

    private fun settings(scope: CoroutineScope) =
        SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { tmp.newFolder().resolve("s.preferences_pb") })

    private suspend fun fill(db: DelivrousDatabase) {
        val github = db.sources().insert(SourceEntity(kind = SourceKind.GITHUB, baseUrl = "https://github.com", name = "GitHub", addedAt = 1))
        val gneist = db.sources().insert(SourceEntity(kind = SourceKind.GNEIST, baseUrl = "https://git.example.com", name = "gneist", addedAt = 2))
        val fdroid = db.sources().insert(SourceEntity(kind = SourceKind.FDROID, baseUrl = "https://f-droid.org/repo", name = "F-Droid", repoKey = repoKey, addedAt = 3))
        db.apps().upsert(AppEntity("com.beemdevelopment.aegis", github, "beemdevelopment/Aegis", "Aegis", installedVersionName = "3.4.3", betaBuilds = true, buildChoice = "foss", addedAt = 4))
        db.apps().upsert(AppEntity("dev.example.wren", gneist, "wren", "Wren", installedVersionName = "0.5.0", heldAtVersion = "0.5.0", alerts = false, addedAt = 5))
        db.apps().upsert(AppEntity("de.dennisguse.opentracks", fdroid, "de.dennisguse.opentracks", "OpenTracks", skippedVersion = "4.19.0", autoUpdate = false, trackOnly = true, addedAt = 6))
        db.pins().replace("com.beemdevelopment.aegis", listOf(PinEntity("com.beemdevelopment.aegis", keyA, "Beem Development", 7)))
        db.pins().replace("dev.example.wren", listOf(PinEntity("dev.example.wren", keyB, "Larry Dewey", 8)))
        db.pins().replace("de.dennisguse.opentracks", listOf(PinEntity("de.dennisguse.opentracks", keyA, null, 9)))
    }

    @Test fun `round trip keeps sources, apps, rules, pins and settings, and no token`() = runTest {
        fill(oldPhone)
        val vault = TokenVault(PreferenceDataStoreFactory.create(scope = backgroundScope) { tmp.newFolder().resolve("t.preferences_pb") }, PlainCipher(), backgroundScope)
        vault.put("https://github.com", token)
        vault.put("https://git.example.com", gneistToken)
        val oldSettings = settings(backgroundScope).apply {
            setCheckInterval(6)
            setUnmeteredOnly(false)
            setBetaByDefault(true)
            setTheme(ThemeChoice.DARK)
        }
        val file = Backup(oldPhone, oldSettings, { null }).export()

        assertFalse(file.contains(token))
        assertFalse(file.contains(gneistToken))
        assertFalse(file.contains("token", ignoreCase = true))
        assertTrue(file.contains(repoKey))

        // On the new phone Wren is installed with the same key; the others are not installed yet.
        val wren = InstalledPackage("dev.example.wren", "0.5.0", 50, setOf(CertDigest.parse(keyB)!!))
        val newSettings = settings(backgroundScope)
        val restored = Backup(newPhone, newSettings, { if (it == wren.packageName) wren else null }).restore(file)
        assertEquals(3, restored.sources)
        assertEquals(3, restored.apps)
        assertTrue(restored.signerDiffers.isEmpty())

        assertEquals(
            oldPhone.sources().all().map { Triple(it.kind, it.baseUrl, it.repoKey) },
            newPhone.sources().all().map { Triple(it.kind, it.baseUrl, it.repoKey) },
        )
        val aegis = newPhone.apps().get("com.beemdevelopment.aegis")!!
        assertTrue(aegis.betaBuilds)
        assertEquals("foss", aegis.buildChoice)
        // Not installed here: it waits in the library, and its install must match the restored pin.
        assertNull(aegis.installedVersionName)
        assertEquals(listOf(keyA), newPhone.pins().forApp("com.beemdevelopment.aegis").map { it.certSha256 })
        assertEquals("Beem Development", newPhone.pins().forApp("com.beemdevelopment.aegis").single().commonName)
        val restoredWren = newPhone.apps().get("dev.example.wren")!!
        assertEquals("0.5.0", restoredWren.heldAtVersion)
        assertFalse(restoredWren.alerts)
        assertEquals("0.5.0", restoredWren.installedVersionName)
        val tracks = newPhone.apps().get("de.dennisguse.opentracks")!!
        assertEquals("4.19.0", tracks.skippedVersion)
        assertTrue(tracks.trackOnly)
        assertFalse(tracks.autoUpdate)

        val s = newSettings.settings.first()
        assertEquals(6, s.checkIntervalHours)
        assertFalse(s.unmeteredOnly)
        assertTrue(s.betaByDefault)
        assertEquals(ThemeChoice.DARK, s.theme)
    }

    @Test fun `an installed app signed by another key than the backup's pin is not followed`() = runTest {
        fill(oldPhone)
        val file = Backup(oldPhone, settings(backgroundScope), { null }).export()
        val other = InstalledPackage("com.beemdevelopment.aegis", "3.4.3", 1, setOf(CertDigest.parse(keyB)!!))
        val restored = Backup(newPhone, settings(backgroundScope), { if (it == other.packageName) other else null }).restore(file)
        assertEquals(listOf("Aegis"), restored.signerDiffers)
        assertNull(newPhone.apps().get("com.beemdevelopment.aegis"))
        assertEquals(2, restored.apps)
    }

    @Test fun `restoring twice adds nothing twice`() = runTest {
        fill(oldPhone)
        val file = Backup(oldPhone, settings(backgroundScope), { null }).export()
        val backup = Backup(newPhone, settings(backgroundScope), { null })
        backup.restore(file)
        val again = backup.restore(file)
        assertEquals(0, again.sources)
        assertEquals(0, again.apps)
        assertEquals(3, again.alreadyFollowed)
    }

    @Test(expected = Backup.NotABackup::class)
    fun `refuses a file that is not a backup`() = runTest {
        Backup(newPhone, settings(backgroundScope), { null }).restore("""{"apps":[]}""")
    }
}
