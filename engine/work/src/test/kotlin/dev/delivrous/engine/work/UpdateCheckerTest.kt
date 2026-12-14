package dev.delivrous.engine.work

import dev.delivrous.core.data.db.AppEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    private val app = AppEntity(
        packageName = "org.example.wren", sourceId = 1, refPath = "wren", name = "Wren",
        installedVersionName = "0.4.0", latestVersionName = "v0.5.0", addedAt = 0,
    )

    @Test fun newerReleaseIsAnUpdate() = assertTrue(UpdateChecker.hasUpdate(app))

    @Test fun sameVersionWithOrWithoutVIsNot() = assertFalse(UpdateChecker.hasUpdate(app.copy(installedVersionName = "0.5.0")))

    @Test fun skippedReleaseIsNot() = assertFalse(UpdateChecker.hasUpdate(app.copy(skippedVersion = "v0.5.0")))

    @Test fun heldAppIsNot() = assertFalse(UpdateChecker.hasUpdate(app.copy(heldAtVersion = "0.4.0")))

    @Test fun notInstalledIsNot() = assertFalse(UpdateChecker.hasUpdate(app.copy(installedVersionName = null)))
}
