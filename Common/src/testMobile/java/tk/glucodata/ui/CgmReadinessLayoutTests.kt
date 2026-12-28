package tk.glucodata.ui

import android.Manifest.permission
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowSettings
import tk.glucodata.Applic
import tk.glucodata.R
import tk.glucodata.drivers.libre3.Libre3ReviewApplication
import tk.glucodata.drivers.libre3.Libre3ReviewNatives

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [33],
    application = Libre3ReviewApplication::class,
    shadows = [Libre3ReviewNatives::class],
    qualifiers = "en-w448dp-h900dp-xhdpi",
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CgmReadinessLayoutTests {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun onlyNotificationPermissionMissing() {
        Applic.app = app as Applic
        Libre3ReviewNatives.reset()
        shadowOf(app).grantPermissions(permission.BLUETOOTH_SCAN, permission.BLUETOOTH_CONNECT)
        shadowOf(app).denyPermissions(permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(BluetoothManager::class.java)!!.adapter).setEnabled(true)
        shadowOf(app.getSystemService(PowerManager::class.java)!!).setIgnoringBatteryOptimizations(app.packageName, true)
        shadowOf(app.getSystemService(NotificationManager::class.java)!!).setNotificationPolicyAccessGranted(true)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ShadowSettings.setCanDrawOverlays(true)
    }

    @Test
    fun dashboardExplainsTheMissingPermissionAndKeepsReviewAndDismissSeparate() {
        var reviews = 0
        show(ThemeMode.DARK) { DashboardCgmReadinessBanner { reviews++ } }
        text(R.string.cgm_readiness_notifications_off).assertIsDisplayed()
        text(R.string.cgm_readiness_notification_permission_detail).assertIsDisplayed()
        text(R.string.cgm_readiness_status_critical).assertDoesNotExist()
        val allow = text(R.string.cgm_readiness_allow_action).assertHasClickAction()
        val review = text(R.string.cgm_readiness_review_action)
        assertEquals(allow.getBoundsInRoot().top, review.getBoundsInRoot().top)
        capture("dashboard-dark")
        review.performClick()
        compose.runOnIdle { assertEquals(1, reviews) }
        compose.onNode(hasContentDescription(app.getString(R.string.cgm_readiness_dismiss_action)) and hasClickAction())
            .performClick()
        review.assertDoesNotExist()
    }

    @Test
    fun criticalBannerTintsTheCardAndMakesAllowMoreProminentThanReview() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        show(ThemeMode.DARK, width = 448) { DashboardCgmReadinessBanner {} }
        val allow = text(R.string.cgm_readiness_allow_action).fetchSemanticsNode().boundsInRoot
        val review = compose.onNodeWithText(app.getString(R.string.cgm_readiness_review_count, 2))
            .assertHasClickAction().fetchSemanticsNode().boundsInRoot
        assertTrue(review.width < allow.width)
        val pixels = compose.onNodeWithTag("readiness").captureToImage().toPixelMap()
        // Sample the gap above the actions and the leading end of the recovery button.
        val card = pixels[pixels.width / 2, (allow.top - allow.height / 8).toInt()]
        val fill = pixels[(allow.left + allow.width / 8).toInt(), allow.center.y.toInt()]
        assertTrue(card.red > card.green && card.red > card.blue)
        assertTrue(fill.red > fill.green && fill.red > fill.blue)
        capture("dashboard-multiple-dark")
    }

    @Test
    fun multipleIssuesKeepTheQuickFixAndStackActionsAtLargeScaleInRtl() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        show(ThemeMode.LIGHT, width = 300, scale = 2f, rtl = true) { CgmReadinessSetupBanner {} }
        val layouts = mutableListOf<TextLayoutResult>()
        text(R.string.cgm_readiness_notifications_off).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.single().getLineEnd(0) >= "Notifications".length)
        val allow = text(R.string.cgm_readiness_allow_action)
        val review = compose.onNodeWithText(app.getString(R.string.cgm_readiness_review_count, 2))
        for (button in listOf(allow, review)) {
            button.assertIsDisplayed().assertHasClickAction()
            assertEquals(button.getUnclippedBoundsInRoot(), button.getBoundsInRoot())
        }
        assertTrue(review.getBoundsInRoot().top >= allow.getBoundsInRoot().bottom + 8.dp)
        capture("setup-light-rtl")
    }

    @Test
    fun blockedAppNotificationsOfferSettingsInsteadOfAnotherPermissionRequest() {
        shadowOf(app).grantPermissions(permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(NotificationManager::class.java)!!).setNotificationsEnabled(false)
        show(ThemeMode.LIGHT) { SensorsCgmReadinessBanner {} }
        text(R.string.cgm_readiness_notifications_off).assertIsDisplayed()
        text(R.string.cgm_readiness_open_notifications_action).assertIsDisplayed().assertHasClickAction()
        text(R.string.cgm_readiness_allow_action).assertDoesNotExist()
        capture("sensors-light")
    }

    @Test
    fun bluetoothOffComesBeforeReadyChecksAndOffersItsOwnFix() {
        shadowOf(app).grantPermissions(permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(BluetoothManager::class.java)!!.adapter).setEnabled(false)
        show(ThemeMode.DARK, inset = 0) { CgmReadinessScreen(rememberNavController()) }
        val bluetooth = text(R.string.cgm_readiness_bluetooth_off).assertIsDisplayed()
        action(R.string.cgm_readiness_enable_bluetooth_action).assertHasClickAction()
        assertTrue(bluetooth.getBoundsInRoot().bottom < readyCheck(R.string.cgm_readiness_nearby_title).getBoundsInRoot().top)
        capture("review-dark")
    }

    @Test
    fun systemCheckGroupsProblemsFirstAndRefreshMovesResolvedChecksToReady() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        show(ThemeMode.LIGHT, inset = 0) { CgmReadinessScreen(rememberNavController()) }
        val critical = text(R.string.cgm_readiness_status_critical)
        text(R.string.cgm_readiness_status_ready).assertDoesNotExist()
        val ready = readyCheck(R.string.cgm_readiness_nearby_title)
        assertTrue(critical.getBoundsInRoot().bottom < ready.getBoundsInRoot().top)
        text(R.string.cgm_readiness_allow_action).assertIsDisplayed()
        action(R.string.cgm_readiness_open_alarm_action).assertIsDisplayed()
        capture("review-light")
        shadowOf(app).grantPermissions(permission.POST_NOTIFICATIONS)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        compose.onNode(hasContentDescription(app.getString(R.string.refresh)) and hasClickAction()).performClick()
        critical.assertDoesNotExist()
        readyCheck(R.string.cgm_readiness_notifications_title).assertIsDisplayed()
        text(R.string.cgm_readiness_notifications_off).assertDoesNotExist()
        readyCheck(R.string.cgm_readiness_exact_alarm_title).assertIsDisplayed()
        text(R.string.cgm_readiness_allow_action).assertDoesNotExist()
        capture("ready-light")
    }

    private fun restrictBackgroundWork() {
        shadowOf(app.getSystemService(PowerManager::class.java)!!)
            .setIgnoringBatteryOptimizations(app.packageName, false)
        shadowOf(app.getSystemService(ConnectivityManager::class.java)!!)
            .setRestrictBackgroundStatus(ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
    }

    @Test
    fun reviewWithBatteryAndDataRestrictions() {
        restrictBackgroundWork()
        show(ThemeMode.DARK, width = 448, inset = 0) { CgmReadinessScreen(rememberNavController()) }
        val title = text(R.string.cgm_readiness_notifications_off).assertIsDisplayed().getBoundsInRoot()
        text(R.string.cgm_readiness_battery_restricted).assertIsDisplayed()
        text(R.string.cgm_readiness_data_saver_title).assertIsDisplayed()
        val allow = action(R.string.cgm_readiness_allow_action).assertIsDisplayed().getBoundsInRoot()
        assertTrue(allow.left > title.right && allow.top < title.bottom)
        for (id in listOf(R.string.cgm_readiness_open_battery_action, R.string.cgm_readiness_open_data_saver_action)) {
            assertEquals(allow.right, action(id).assertIsDisplayed().getBoundsInRoot().right)
        }
        capture("mixed-dark")
    }

    @Test
    fun narrowReviewKeepsEveryActionReachableWithLargeText() {
        restrictBackgroundWork()
        show(ThemeMode.LIGHT, width = 320, scale = 1.5f, rtl = true, inset = 0) {
            CgmReadinessScreen(rememberNavController())
        }
        capture("mixed-rtl")
        val detail = text(R.string.cgm_readiness_notification_permission_detail).getBoundsInRoot()
        assertTrue(action(R.string.cgm_readiness_allow_action).getBoundsInRoot().top >= detail.bottom)
        for (id in listOf(
            R.string.cgm_readiness_allow_action,
            R.string.cgm_readiness_open_battery_action,
            R.string.cgm_readiness_open_data_saver_action,
        )) {
            val button = action(id).performScrollTo().assertHasClickAction().assertIsDisplayed()
            assertEquals(button.getUnclippedBoundsInRoot(), button.getBoundsInRoot())
        }
        text(R.string.cgm_readiness_manufacturer_detail).performScrollTo().assertIsDisplayed()
    }

    private fun readyCheck(id: Int) = compose.onNode(
        hasText(app.getString(id)) and hasStateDescription(app.getString(R.string.cgm_readiness_status_ready))
    )

    private fun action(id: Int) = compose.onNode(hasContentDescription(app.getString(id)) and hasClickAction())

    private fun text(id: Int) = compose.onNodeWithText(app.getString(id))

    private fun show(
        theme: ThemeMode,
        width: Int = 412,
        scale: Float = 1f,
        rtl: Boolean = false,
        inset: Int = 16,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            JugglucoTheme(theme) {
                CompositionLocalProvider(
                    LocalDensity provides Density(2f, scale),
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    Box(Modifier.width(width.dp).background(MaterialTheme.colorScheme.surface)
                        .testTag("readiness").padding(inset.dp)) { content() }
                }
            }
        }
    }

    private fun capture(name: String) {
        val target = File("build/outputs/layout-regressions/readiness-$name.png")
        target.parentFile?.mkdirs()
        target.outputStream().use {
            compose.onNodeWithTag("readiness").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
