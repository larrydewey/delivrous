package dev.delivrous.engine.install

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Test

class InstallStatusTest {
    @Test
    fun `a refused downgrade is told apart from a broken file`() {
        val message = "INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected: Update version code 100 is older than current 101"
        assertEquals(FailureKind.DOWNGRADE, InstallStatusReceiver.kindOf(PackageInstaller.STATUS_FAILURE_INVALID, message))
        assertEquals(FailureKind.INVALID, InstallStatusReceiver.kindOf(PackageInstaller.STATUS_FAILURE_INVALID, "INSTALL_PARSE_FAILED_NOT_APK"))
        assertEquals(FailureKind.CONFLICT, InstallStatusReceiver.kindOf(PackageInstaller.STATUS_FAILURE_CONFLICT, null))
    }
}
