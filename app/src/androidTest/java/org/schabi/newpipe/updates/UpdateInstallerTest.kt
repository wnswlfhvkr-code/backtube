package org.schabi.newpipe.updates

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.schabi.newpipe.R

@RunWith(AndroidJUnit4::class)
class UpdateInstallerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @Test
    fun rejectsInstalledVersion() {
        assertRejected(File(context.applicationInfo.sourceDir), R.string.update_old_apk)
    }

    @Test
    fun rejectsDifferentPackageEvenWithSameSigner() {
        assertRejected(File(instrumentation.context.applicationInfo.sourceDir), R.string.update_wrong_app)
    }

    @Test
    fun rejectsCorruptArchive() {
        val file = File.createTempFile("broken", ".apk", context.cacheDir)
        try {
            file.writeText("invalid")
            assertRejected(file, R.string.update_bad_file)
        } finally {
            file.delete()
        }
    }

    private fun assertRejected(file: File, message: Int) {
        try {
            UpdateInstaller.verify(context, file)
            fail("Accepted an invalid update")
        } catch (e: RejectedApk) {
            assertEquals(message, e.messageRes)
        }
    }
}
