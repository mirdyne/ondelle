package fr.mirdyne.ondelle.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test fun newerVersionDetected() {
        assertTrue(VersionCompare.isNewer("v0.2.0", "0.1.0"))
        assertTrue(VersionCompare.isNewer("1.0.0", "0.9.9"))
        assertFalse(VersionCompare.isNewer("0.1.0", "0.1.0"))
        assertFalse(VersionCompare.isNewer("0.1.0", "0.2.0"))
    }

    @Test fun statusAvailableWithNotes() {
        val release = ReleaseInfo("0.2.0", "Nouvelle fonction gestes", "https://example.invalid/r")
        val status = UpdateLogic.statusFor("0.1.0", release)
        assertTrue(status is UpdateStatus.Available)
        assertEquals("Nouvelle fonction gestes", (status as UpdateStatus.Available).release.notes)
        assertEquals(UpdateStatus.UpToDate, UpdateLogic.statusFor("0.2.0", release))
        assertEquals(UpdateStatus.UpToDate, UpdateLogic.statusFor("0.1.0", null))
    }

    @Test fun notifyOncePerVersion() {
        val release = ReleaseInfo("0.2.0", "notes", "https://example.invalid/r")
        assertTrue(UpdateLogic.shouldNotify(release, null))
        assertTrue(UpdateLogic.shouldNotify(release, "0.1.0"))
        assertFalse(UpdateLogic.shouldNotify(release, "0.2.0"))
    }

    @Test fun parseGitHubRelease() {
        val json = """{"tag_name":"v0.2.0","html_url":"https://github.com/mirdyne/ondelle/releases/tag/v0.2.0","body":"Nouveautés\n- gestes"}"""
        val release = GitHubReleaseParser.parse(json)
        assertEquals("0.2.0", release?.versionName)
        assertEquals("Nouveautés\n- gestes", release?.notes)
        assertNull(GitHubReleaseParser.parse("{}"))
    }
}
