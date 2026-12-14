package dev.delivrous.app

import dev.delivrous.app.ui.library.AppStatus
import dev.delivrous.app.ui.library.FakeLibraryRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FakeLibraryRepositoryTest {
    @Test fun anUpdateWalksTheStepsAndEndsUpToDate() = runTest {
        val repo = FakeLibraryRepository(backgroundScope, now = 0, stepDelayMs = 10)
        repo.update("org.example.wren")
        assertTrue(repo.apps.value.first { it.packageName == "org.example.wren" }.status is AppStatus.Updating)
        // Background work does not count as busy for advanceUntilIdle, so move the clock instead.
        advanceTimeBy(10_000)
        val wren = repo.apps.value.first { it.packageName == "org.example.wren" }
        assertEquals(AppStatus.UpToDate, wren.status)
        assertEquals("0.5.0", wren.installedVersion)
    }
}
