package dev.delivrous.core.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import dev.delivrous.core.data.db.AppEntity
import dev.delivrous.core.data.db.AssetEntity
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.core.data.db.PinEntity
import dev.delivrous.core.data.db.QueueEntity
import dev.delivrous.core.data.db.ReleaseEntity
import dev.delivrous.core.data.db.SourceEntity
import dev.delivrous.core.model.SourceKind
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DatabaseTest {
    private lateinit var db: DelivrousDatabase

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), DelivrousDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private suspend fun forge(): Long =
        db.sources().insert(SourceEntity(kind = SourceKind.GNEIST, baseUrl = "https://git.example.com", name = "Your Gneist forge", addedAt = 1))

    private fun app(sourceId: Long, pkg: String = "org.example.wren", name: String = "Wren") =
        AppEntity(packageName = pkg, sourceId = sourceId, refPath = "wren", name = name, addedAt = 2)

    @Test fun appsAreListedByNameAndPinsGoWithThem() = runTest {
        val src = forge()
        db.apps().upsert(app(src, "org.example.wren", "wren"))
        db.apps().upsert(app(src, "org.example.cella", "Cella"))
        db.pins().replace("org.example.wren", listOf(PinEntity("org.example.wren", "4f".repeat(32), "Larry Dewey", 3)))
        db.apps().observeAll().test {
            assertEquals(listOf("Cella", "wren"), awaitItem().map { it.name })
        }
        db.apps().delete("org.example.wren")
        assertTrue(db.pins().forApp("org.example.wren").isEmpty())
    }

    @Test fun aSourceWithAppsCannotBeDeleted() = runTest {
        val src = forge()
        db.apps().upsert(app(src))
        try {
            db.sources().delete(db.sources().all().single())
            fail("deleting a source in use must fail")
        } catch (_: SQLiteConstraintException) {
        }
    }

    @Test fun replacingAPinDropsTheOldCertificate() = runTest {
        db.apps().upsert(app(forge()))
        db.pins().replace("org.example.wren", listOf(PinEntity("org.example.wren", "4f".repeat(32), null, 1)))
        db.pins().replace("org.example.wren", listOf(PinEntity("org.example.wren", "7c".repeat(32), null, 2)))
        assertEquals(listOf("7c".repeat(32)), db.pins().forApp("org.example.wren").map { it.certSha256 })
    }

    @Test fun releasesKeepTheirAssets() = runTest {
        db.apps().upsert(app(forge()))
        val rel = ReleaseEntity("org.example.wren", "v0.5.0", "0.5.0", 10, isBeta = false)
        db.releases().replace(rel, listOf(AssetEntity("org.example.wren", "v0.5.0", "wren-arm64-v8a.apk", "https://git.example.com/f", 9_800_000, "ab".repeat(32))))
        db.releases().replace(rel, listOf(AssetEntity("org.example.wren", "v0.5.0", "wren-universal.apk", "https://git.example.com/g")))
        assertEquals(listOf("wren-universal.apk"), db.releases().assets("org.example.wren", "v0.5.0").map { it.name })
    }

    @Test fun queueCanBeReordered() = runTest {
        val ids = listOf("a", "b", "c").map { p ->
            db.queue().insert(QueueEntity(packageName = p, tag = "1", position = db.queue().nextPosition(), createdAt = 0))
        }
        db.queue().move(ids[2], 0)
        assertEquals(listOf("c", "a", "b"), db.queue().all().map { it.packageName })
        assertEquals(listOf(0, 1, 2), db.queue().all().map { it.position })
    }
}
