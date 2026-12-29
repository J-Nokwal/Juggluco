package tk.glucodata

import android.Manifest.permission.BLUETOOTH_SCAN
import android.app.Application
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NearbyPermissionTests {
    @Test
    fun deniedScanUsesPhonePromptAndRechecksAccessBeforeHandlingDismissal() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        val app = shadowOf(RuntimeEnvironment.getApplication())
        app.grantPermissions(*BluetoothScanPermissions.foreground())
        app.denyPermissions(BLUETOOTH_SCAN)
        for (blocked in listOf(false, true)) {
            shadowOf(activity.packageManager).setShouldShowRequestPermissionRationale(BLUETOOTH_SCAN, !blocked)
            activity.onRequestPermissionsResult(
                MainActivity.LOCATION_PERMISSION_REQUEST_CODE,
                arrayOf(BLUETOOTH_SCAN),
                intArrayOf(PackageManager.PERMISSION_DENIED),
            )
            assertEquals(
                if (blocked) MainActivity.NearbyPrompt.BLOCKED else MainActivity.NearbyPrompt.DENIED,
                activity.nearbyPrompt.value,
            )
        }
        app.grantPermissions(BLUETOOTH_SCAN)
        activity.finishNearbyPrompt(MainActivity.NearbyPrompt.BLOCKED, true)
        assertNull(activity.nearbyPrompt.value)
        assertNull(app.nextStartedActivity)
    }
}
