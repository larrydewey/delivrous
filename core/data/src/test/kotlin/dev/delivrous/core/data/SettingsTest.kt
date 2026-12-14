package dev.delivrous.core.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun defaultsMatchTheSpec() = runTest {
        val repo = SettingsRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) { tmp.newFile("s.preferences_pb") })
        val s = repo.settings.first()
        assertEquals(2, s.checkIntervalHours)
        assertEquals(true, s.unmeteredOnly)
        assertEquals(false, s.betaByDefault)
        assertEquals(ThemeChoice.SYSTEM, s.theme)
    }

    @Test fun tipsStayDismissed() = runTest {
        val repo = SettingsRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) { tmp.newFile("t.preferences_pb") })
        repo.dismissTip(Tip.LIBRARY_ADD)
        repo.setCheckInterval(99)
        val s = repo.settings.first()
        assertEquals(setOf(Tip.LIBRARY_ADD), s.dismissedTips)
        assertEquals(24, s.checkIntervalHours)
    }
}
