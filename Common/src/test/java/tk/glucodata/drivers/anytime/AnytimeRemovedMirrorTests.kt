package tk.glucodata.drivers.anytime

import android.content.Context
import android.os.HandlerThread
import java.lang.reflect.Proxy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import tk.glucodata.Applic
import tk.glucodata.CalibrationAccess
import tk.glucodata.CalibrationProvider
import tk.glucodata.GlucoseAlarmHandler
import tk.glucodata.HistoryRepositoryAccess
import tk.glucodata.HistoryRepositoryBridge
import tk.glucodata.Natives
import tk.glucodata.Notify
import tk.glucodata.SensorBluetooth
import tk.glucodata.SensorIdentity
import tk.glucodata.SuperGattCallback
import tk.glucodata.drivers.ManagedSensorRuntime

private const val SENSOR_ID = "AABBCCDDEE01"
private const val ADDRESS = "AA:BB:CC:DD:EE:01"
private const val DEVICE_NAME = "Anytime5252037585"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = AnytimeMirrorTestApp::class, shadows = [AnytimeMirrorTestNatives::class])
class AnytimeRemovedMirrorTests {
    private lateinit var manager: AnytimeBleManager
    private val reading = AnytimeAlgorithm.Result(
        glucoseId = 400,
        mmol = 6.1f,
        mgdlTimes10 = 1100,
        ibNa = 5f,
        iwNa = 10f,
        temperatureC = 30f,
        trend = 0,
        errorCode = 0,
        warnCode = 0,
        source = AnytimeAlgorithm.Source.NATIVE,
    )

    @Before
    fun setUp() {
        Applic.app = RuntimeEnvironment.getApplication() as Applic
        AnytimeMirrorTestNatives.removed = true
        AnytimeMirrorTestNatives.acceptWrite = true
        AnytimeMirrorTestNatives.historyValues = emptyList()
        AnytimeMirrorTestNatives.events.clear()
        AnytimeRegistry.addSensor(Applic.app, DEVICE_NAME, ADDRESS, DEVICE_NAME, connectNow = false)
        manager = AnytimeBleManager(SENSOR_ID, 0L)
        SensorBluetooth.gattcallbacks.add(manager)
        Notify.pureglucoseformat = "%.0f"
        SuperGattCallback.glucosealarms = object : GlucoseAlarmHandler {
            override fun handlealarm() = Unit
            override fun setLossAlarm() = Unit
            override fun setagealarm(numsec: Long, showtime: Long) {
                AnytimeMirrorTestNatives.events += "publish"
            }
        }
    }

    @After
    fun tearDown() {
        manager.setPause(true)
        SensorBluetooth.gattcallbacks.remove(manager)
        val thread = AnytimeBleManager::class.java.getDeclaredField("handlerThread").apply { isAccessible = true }
        (thread.get(manager) as HandlerThread).quit()
        SuperGattCallback.glucosealarms = null
        Applic.app = null
    }

    @Test
    fun firstLiveReadingRestoresAnExistingRemovedSlotAfterCredentialImport() {
        val credentials = checkNotNull(
            AnytimeCt5CredentialFile.encode(SENSOR_ID, ADDRESS, DEVICE_NAME, 0x48, intArrayOf(1, 2, 3, 4), "1234")
        )
        // Also cover import over an existing callback that already holds a native pointer.
        manager.dataptr = 42L
        assertEquals(SENSOR_ID, AnytimeRegistry.importCt5Credentials(Applic.app, credentials)?.sensorId)
        AnytimeRegistry.reloadAndReconnect(Applic.app, SENSOR_ID)
        assertNull(SensorIdentity.resolveMainSensor())
        assertTrue(AnytimeMirrorTestNatives.events.isEmpty())

        commitReading()

        assertEquals(listOf("write", "revive", "publish"), AnytimeMirrorTestNatives.events)
        assertEquals(SENSOR_ID, SensorIdentity.resolveMainSensor())
    }

    @Test
    fun firstLiveReadingRestoresAReAddedSlot() {
        assertNull(SensorIdentity.resolveMainSensor())

        commitReading()

        assertEquals(listOf("write", "revive", "publish"), AnytimeMirrorTestNatives.events)
        assertEquals(SENSOR_ID, SensorIdentity.resolveMainSensor())
    }

    @Test
    fun failedNativeWriteLeavesTheReAddedSlotRemoved() {
        AnytimeMirrorTestNatives.acceptWrite = false

        commitReading()

        assertTrue(AnytimeMirrorTestNatives.events.contains("write"))
        assertTrue(AnytimeMirrorTestNatives.removed)
        assertNull(SensorIdentity.resolveMainSensor())
    }

    @Test
    fun healthySlotPublishesBeforeWritingTheNativeMirror() {
        AnytimeMirrorTestNatives.removed = false

        commitReading()

        assertEquals(listOf("publish", "write"), AnytimeMirrorTestNatives.events)
        assertFalse(AnytimeMirrorTestNatives.removed)
    }

    @Test
    fun manualReconnectWaitsForAStoredLiveReadingEvenWithAPointer() {
        manager.dataptr = 42L

        manager.softReconnect()

        assertTrue(AnytimeMirrorTestNatives.events.isEmpty())
        assertNull(SensorIdentity.resolveMainSensor())

        commitReading()

        assertEquals(listOf("write", "revive", "publish"), AnytimeMirrorTestNatives.events)
        assertEquals(SENSOR_ID, SensorIdentity.resolveMainSensor())
    }

    @Test
    fun pauseDuringRoomImportStillMirrorsTheAcceptedHistory() {
        flushHistoryWithRoomStore { manager.setPause(true) }

        assertEquals(listOf("room", "history"), AnytimeMirrorTestNatives.events)
        assertEquals(0L, manager.dataptr)
        assertTrue(AnytimeMirrorTestNatives.removed)
    }

    @Test
    fun removalDuringRoomImportPreventsTheOldCallbackFromTouchingNativeHistory() {
        AnytimeMirrorTestNatives.removed = false

        flushHistoryWithRoomStore { manager.terminateManagedSensor(wipeData = false) }

        assertEquals(listOf("room", "remove"), AnytimeMirrorTestNatives.events)
        assertTrue(AnytimeMirrorTestNatives.removed)
    }

    @Test
    fun aPauseDuringTheFirstCt5RecordStillStoresTheWholePacket() {
        AnytimeRegistry.saveCt5CipherKey(Applic.app, SENSOR_ID, 0x48)
        AnytimeRegistry.saveCt5PendingGap(Applic.app, SENSOR_ID, 400, 403)
        manager.restoreFromPersistence(Applic.app)
        var calibrated = 0
        CalibrationAccess.register(object : CalibrationProvider {
            override fun hasActiveCalibration(isRawMode: Boolean, sensorId: String?) = false

            override fun getCalibratedValue(
                value: Float, timestamp: Long, isRawMode: Boolean, emitDiagnostics: Boolean, sensorId: String?,
            ) = value

            override fun getIntegratedCalibratedSeries(
                values: FloatArray, timestamps: LongArray, isRawMode: Boolean, sensorId: String?,
            ): FloatArray {
                if (++calibrated == 1) manager.softDisconnect()
                return values
            }
        })
        var roomValues = emptyList<Float>()
        var resolvedAtRoomWrite = emptySet<Int>()
        val records = (110..112).fold(ByteArray(0)) { bytes, glucose ->
            bytes + byteArrayOf(
                0, 0, 3, 32, (30 + AnytimeConstants.TEMP_INT_OFFSET).toByte(), 0, 0, glucose.toByte(), 0, 0, 0,
            )
        }
        val payload = AnytimeFrames.ct5Decode(records, 0x48)
        val frame = byteArrayOf(AnytimeConstants.RX_CT5_SERIES, 0x90.toByte(), 1) + payload + byteArrayOf(0)
        frame[frame.lastIndex] = AnytimeFrames.sum(frame, 0, frame.lastIndex - 1)
        try {
            withRoomStore({ values ->
                roomValues = values.toList()
                resolvedAtRoomWrite = AnytimeRegistry.loadCt5ResolvedHistoryIds(Applic.app, SENSOR_ID)
            }) {
                AnytimeBleManager::class.java.getDeclaredMethod("handleCt5Series", ByteArray::class.java)
                    .apply { isAccessible = true }.invoke(manager, frame)
            }
        } finally {
            CalibrationAccess.unregisterForTests()
        }

        assertTrue(manager.pauseRequested())
        assertEquals(listOf(110f, 111f, 112f), roomValues)
        assertTrue(resolvedAtRoomWrite.isEmpty())
        assertEquals(listOf(11f, 11.1f, 11.2f), AnytimeMirrorTestNatives.historyValues)
        assertEquals(setOf(400, 401, 402), AnytimeRegistry.loadCt5ResolvedHistoryIds(Applic.app, SENSOR_ID))
        assertEquals(402, AnytimeRegistry.loadCt5HighestImportedId(Applic.app, SENSOR_ID))
        assertNull(AnytimeRegistry.loadCt5PendingGap(Applic.app, SENSOR_ID))
    }

    @Test
    fun deviceRemovalDuringRoomImportPreventsTheOldCallbackFromMirroring() {
        assertDoesNotMirrorAfterRetirement {
            SensorBluetooth::class.java.getDeclaredMethod("removeDevice", String::class.java)
                .apply { isAccessible = true }.invoke(SensorBluetooth(), SENSOR_ID)
        }
    }

    @Test
    fun cloneRetirementDuringRoomImportPreventsTheOldCallbackFromMirroring() {
        assertDoesNotMirrorAfterRetirement { SensorBluetooth.retireCloneSensor(SENSOR_ID) }
    }

    @Test
    fun discardingADuplicateDuringRoomImportPreventsTheOldCallbackFromMirroring() {
        assertDoesNotMirrorAfterRetirement {
            SuperGattCallback::class.java.getDeclaredMethod("discard").apply { isAccessible = true }.invoke(manager)
        }
    }

    @Test
    fun terminationMarksTheMacNamedSlotRemovedAndRejectsALateReading() {
        AnytimeMirrorTestNatives.removed = false
        manager.terminateManagedSensor(wipeData = false)
        manager.softReconnect()

        commitReading(expected = false)

        assertEquals(listOf("remove"), AnytimeMirrorTestNatives.events)
        assertTrue(AnytimeMirrorTestNatives.removed)
        assertNull(SensorIdentity.resolveMainSensor())
    }

    @Test
    fun aFlooredReadingIsStoredWithoutTheUsersCalibration() {
        CalibrationAccess.register(object : CalibrationProvider {
            override fun hasActiveCalibration(isRawMode: Boolean, sensorId: String?) = true

            override fun getCalibratedValue(
                value: Float, timestamp: Long, isRawMode: Boolean, emitDiagnostics: Boolean, sensorId: String?,
            ) = value

            override fun getIntegratedCalibratedSeries(
                values: FloatArray, timestamps: LongArray, isRawMode: Boolean, sensorId: String?,
            ) = FloatArray(values.size) { values[it] + 40f }
        })
        fun stored(result: AnytimeAlgorithm.Result): Float {
            var room = floatArrayOf()
            commitReading(live = false, result = result)
            withRoomStore({ room = it }) { flushHistory() }
            return room.single()
        }
        try {
            assertEquals(150f, stored(reading), 0.01f)
            val floor = reading.copy(glucoseId = 401, mmol = 2.2f, mgdlTimes10 = 396, atFloor = true)
            assertEquals(39.6f, stored(floor), 0.01f)
        } finally {
            CalibrationAccess.unregisterForTests()
        }
    }

    @Test
    fun removalKeepsCalibrationOwnershipOfTheStoredHistory() {
        val neverUsed = "AABBCCDDEE02"
        manager.restoreFromPersistence(Applic.app)
        commitReading()
        persistState()

        SensorBluetooth.gattcallbacks.remove(manager)
        AnytimeRegistry.removeSensor(Applic.app, SENSOR_ID)

        assertNull(ManagedSensorRuntime.resolveDriver(SENSOR_ID))
        assertTrue(ManagedSensorRuntime.integratesUserCalibration(SENSOR_ID, false))
        assertFalse(ManagedSensorRuntime.integratesUserCalibration(SENSOR_ID, true))
        assertFalse(ManagedSensorRuntime.integratesUserCalibration(neverUsed, false))
    }

    @Test
    fun aReAddedSensorKeepsItsFamilyWhenItAdvertisesAGenericName() {
        val address = "AA:BB:CC:DD:EE:03"
        val id = "AABBCCDDEE03"
        fun add(name: String) = AnytimeRegistry.addSensor(Applic.app, name, address, name, connectNow = false)
        add("SN9900000001")
        AnytimeRegistry.removeSensor(Applic.app, id)
        assertEquals("SN9900000001", AnytimeRegistry.bestDeviceName(Applic.app, address, "Generic", null))

        add("Generic")

        assertEquals("SN9900000001", AnytimeRegistry.loadDeviceName(Applic.app, id))
        assertEquals("", AnytimeRegistry.loadQrContent(Applic.app, id))
        // A name that identifies the sensor still replaces the stored one.
        add("SN9600000002")
        assertEquals("SN9600000002", AnytimeRegistry.loadDeviceName(Applic.app, id))
        // Nothing stored: the generic name is all there is.
        assertEquals("Generic", AnytimeRegistry.bestDeviceName(Applic.app, "AABBCCDDEE04", "Generic"))
    }

    /** A CT3 with its factory code, joined at id 700 of a session. */
    private fun ct3Manager(id: String, address: String, code: String = "B120900000000128070X9"): AnytimeBleManager {
        AnytimeRegistry.addSensor(Applic.app, "SN9900000001", address, "SN9900000001", code, connectNow = false)
        return AnytimeBleManager(id, 0L).also {
            it.restoreFromPersistence(Applic.app)
            setField(it, "glucoseTimelineStartAtMs", System.currentTimeMillis() - 700 * 180_000L)
            setField(it, "sensorStartAtMs", System.currentTimeMillis() - 700 * 180_000L)
        }
    }

    private fun setField(target: AnytimeBleManager, name: String, value: Any) =
        AnytimeBleManager::class.java.getDeclaredField(name).apply { isAccessible = true }.set(target, value)

    private fun quit(target: AnytimeBleManager) {
        target.setPause(true)
        (AnytimeBleManager::class.java.getDeclaredField("handlerThread").apply { isAccessible = true }
            .get(target) as HandlerThread).quit()
    }

    private val ct3Session = (0..700).map { AnytimeRawRecord(0, it, 12f, 12f, 33f, ByteArray(0)) }

    private fun pull(target: AnytimeBleManager, reason: String, records: List<AnytimeRawRecord>, push: Boolean = false) {
        setField(target, "historyBackfillReason", reason)
        AnytimeBleManager::class.java
            .getDeclaredMethod("processRawRecords", List::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(target, records, push)
    }

    @Test
    fun ct3HistoryStillToBeRedoneSurvivesARestart() {
        val id = "AABBCCDDEE08"
        val before = ct3Manager(id, "AA:BB:CC:DD:EE:08")
        val stored = mutableListOf<List<Float>>()
        withRoomStore({ stored += it.toList() }) {
            try {
                pull(before, "post-live-anchor(recent)", ct3Session.filter { it.glucoseId > 676 })
                persistState(before)
            } finally {
                quit(before)
            }
            assertTrue("tail alone: ${stored.single().first()}", stored.single().first() in 140f..170f)

            val after = AnytimeBleManager(id, 0L).also { it.restoreFromPersistence(Applic.app) }
            try {
                pull(after, "post-reset(reconnect)", ct3Session.filter { it.glucoseId <= 676 })
                AnytimeBleManager::class.java.declaredMethods.single { it.name == "finishHistoryBackfill" }
                    .apply { isAccessible = true }.invoke(after, true, false)
            } finally {
                quit(after)
            }
        }

        assertEquals(24, stored.last().size)
        stored.last().forEach { assertEquals(113f, it, 3f) }
        assertTrue(AnytimeRegistry.loadCt3ProvisionalHistory(Applic.app, id).isEmpty())
    }

    private fun finishBackfill(target: AnytimeBleManager, complete: Boolean) =
        AnytimeBleManager::class.java.declaredMethods.single { it.name == "finishHistoryBackfill" }
            .apply { isAccessible = true }.invoke(target, complete, false)

    private fun pendingRepairs(id: String) = AnytimeRegistry.loadCt3ProvisionalHistory(Applic.app, id).size

    @Test
    fun ct3HistoryIsNotRedoneBeforeEveryEarlierRecordIsKnown() {
        val id = "AABBCCDDEE09"
        val ct3 = ct3Manager(id, "AA:BB:CC:DD:EE:09")
        val stored = mutableListOf<List<Float>>()
        try {
            withRoomStore({ stored += it.toList() }) {
                pull(ct3, "post-live-anchor(recent)", ct3Session.filter { it.glucoseId > 676 })
                pull(ct3, "post-live-anchor(older-background)", ct3Session.filter { it.glucoseId < 100 })
                finishBackfill(ct3, complete = false)
                assertEquals("nothing rewritten from 0-99 alone", 2, stored.size)
                assertEquals(24, pendingRepairs(id))

                pull(ct3, "post-reset(reconnect)", ct3Session.filter { it.glucoseId in 100..676 })
                finishBackfill(ct3, complete = true)
            }
        } finally {
            quit(ct3)
        }
        assertEquals(24, stored.last().size)
        stored.last().forEach { assertEquals(113f, it, 3f) }
        assertEquals(0, pendingRepairs(id))
    }

    @Test
    fun aLiveReadingStoredBeforeTheHistoryWasLoadedIsCorrected() {
        val id = "AABBCCDDEE0F"
        val ct3 = ct3Manager(id, "AA:BB:CC:DD:EE:0F")
        val rows = java.util.TreeMap<Long, Float>()
        try {
            withRoomStore({}, onRows = { at, mgdl -> at.forEachIndexed { i, ms -> rows[ms] = mgdl[i] } }) {
                pull(ct3, "", listOf(ct3Session[700]), push = true)
                val (liveAt, first) = rows.entries.single().toPair()
                assertEquals(160f, first, 1f)
                assertEquals(1, pendingRepairs(id))

                pull(ct3, "post-live-anchor(recent)", ct3Session.filter { it.glucoseId in 677..699 })
                pull(ct3, "post-live-anchor(older-background)", ct3Session.filter { it.glucoseId <= 676 })
                finishBackfill(ct3, complete = true)

                assertEquals(113f, rows.getValue(liveAt), 3f)
                assertEquals("replaced, not added", 1, rows.keys.count { kotlin.math.abs(it - liveAt) < 60_000L })
            }
        } finally {
            quit(ct3)
        }
        assertEquals(0, pendingRepairs(id))
    }

    @Test
    fun aRepairThatCouldNotBeStoredIsMadeUpForByTheNextReading() {
        val id = "AABBCCDDEE0C"
        val ct3 = ct3Manager(id, "AA:BB:CC:DD:EE:0C")
        val stored = mutableListOf<List<Float>>()
        var roomWorks = true
        try {
            withRoomStore({ if (roomWorks) stored += it.toList() }, accepts = { roomWorks }) {
                pull(ct3, "post-live-anchor(recent)", ct3Session.filter { it.glucoseId > 676 })
                pull(ct3, "post-live-anchor(older-background)", ct3Session.filter { it.glucoseId <= 676 })
                roomWorks = false
                finishBackfill(ct3, complete = true)
                assertEquals(2, stored.size)
                assertEquals(24, pendingRepairs(id))

                roomWorks = true
                pull(ct3, "", listOf(ct3Session.last().copy(glucoseId = 701)), push = true)
            }
        } finally {
            quit(ct3)
        }
        val redone = stored.last { it.size == 24 }
        redone.forEach { assertEquals(113f, it, 3f) }
        assertEquals(0, pendingRepairs(id))
    }

    @Test
    fun aStockValueSurvivesAChangeOfUnitAndARestart() {
        val id = "AABBCCDDEE10"
        val before = ct3Manager(id, "AA:BB:CC:DD:EE:10")
        val at = System.currentTimeMillis()
        try {
            withRoomStore({}) { pull(before, "post-reset(reconnect)", ct3Session) }
            Applic.unit = 1
            persistState(before)
            quit(before)
            forgetStockReadings()
            quit(AnytimeBleManager(id, 0L).also { it.restoreFromPersistence(Applic.app) })
            assertEquals(113f / 18.0182f, tk.glucodata.IntegratedStockBaseline.stockAt(id, at), 0.05f)
        } finally {
            Applic.unit = 0
        }
    }

    private fun forgetStockReadings() {
        val memory = tk.glucodata.IntegratedStockBaseline::class.java.getDeclaredField("byKey")
            .apply { isAccessible = true }.get(null) as MutableMap<*, *>
        memory.clear()
    }

    @Test
    fun whetherAReadingWasAtTheFloorIsStillKnownAfterARestart() {
        // Both are stored as 31 mg/dL. 3.0 nA is below what can be measured, 3.4 nA is not.
        for ((id, nA, floored) in listOf(Triple("AABBCCDDEE0D", 3f, true), Triple("AABBCCDDEE0E", 3.4f, false))) {
            val before = ct3Manager(id, id.chunked(2).joinToString(":"))
            val at = System.currentTimeMillis()
            withRoomStore({}) {
                pull(before, "post-reset(reconnect)", ct3Session.map { it.copy(iwNa = nA, ibNa = nA) })
            }
            quit(before)
            forgetStockReadings()

            quit(AnytimeBleManager(id, 0L).also { it.restoreFromPersistence(Applic.app) })

            assertEquals("$nA nA", floored, tk.glucodata.IntegratedStockBaseline.isAtFloor(id, at))
            val stock = tk.glucodata.IntegratedStockBaseline.stockAt(id, at)
            if (floored) assertTrue(stock.isNaN()) else assertEquals(31f, stock, 0.1f)
        }
    }

    @Test
    fun ct3HistoryIsStoredFromTheCt3AlgorithmAndRedoneOnceComplete() {
        val ct3 = ct3Manager("AABBCCDDEE05", "AA:BB:CC:DD:EE:05")
        val session = ct3Session
        val stored = mutableListOf<List<Float>>()
        try {
            withRoomStore({ stored += it.toList() }) {
                pull(ct3, "post-live-anchor(recent)", session.filter { it.glucoseId > 676 })
                pull(ct3, "post-live-anchor(older-background)", session.filter { it.glucoseId <= 676 })
                AnytimeBleManager::class.java.getDeclaredMethod("redoProvisionalCt3History")
                    .apply { isAccessible = true }.invoke(ct3)
            }
        } finally {
            quit(ct3)
        }

        // 12 nA at K 1.28 is 113 mg/dL once settled; the simple formula made it 280.
        val (tail, _, redone) = stored
        assertEquals(24, tail.size)
        assertTrue("tail alone: ${tail.first()}", tail.first() in 140f..170f)
        assertEquals(24, redone.size)
        redone.forEach { assertEquals(113f, it, 3f) }
    }

    @Test
    fun aCt3IsRatedByItsFamilyOnlyWhenTheCodeNamesNoLifetime() {
        for ((code, days) in listOf("B120900000000128070X9" to 14L, "B120900000000128074X9" to 14L, "B12090000000012807441" to 16L)) {
            val ct3 = ct3Manager("AABBCCDDEE06", "AA:BB:CC:DD:EE:06", code)
            try {
                assertEquals(code, days * 24 * 60 * 60 * 1000, ct3.getOfficialEndMs() - ct3.getStartTimeMs())
            } finally {
                quit(ct3)
            }
        }
    }

    @Test
    fun aChangedCodeDropsTheStateBuiltWithTheOldOne() {
        val id = "AABBCCDDEE07"
        fun add(code: String) = quit(ct3Manager(id, "AA:BB:CC:DD:EE:07", code))
        add("B120900000000128070X9")
        AnytimeRegistry.saveCt3NativeState(Applic.app, id, AnytimeNativeState().encode())
        add("B120900000000128070X9")
        assertTrue(AnytimeRegistry.loadCt3NativeState(Applic.app, id) != null)

        add("B120900000000135070X9")

        assertNull(AnytimeRegistry.loadCt3NativeState(Applic.app, id))
        assertNull(AnytimeAlgorithm.snapshotNativePortState(id))
    }

    private fun persistState(target: AnytimeBleManager = manager) {
        AnytimeBleManager::class.java.getDeclaredMethod("persistAlgorithmState")
            .apply { isAccessible = true }.invoke(target)
    }

    private fun flushHistory() {
        AnytimeBleManager::class.java.getDeclaredMethod("flushPendingHistoryRoomImports")
            .apply { isAccessible = true }.invoke(manager)
    }

    private fun assertDoesNotMirrorAfterRetirement(retire: () -> Unit) {
        flushHistoryWithRoomStore(retire)
        assertEquals(listOf("room"), AnytimeMirrorTestNatives.events)
        manager.setPause(false)
        assertTrue(manager.pauseRequested())
        manager.softReconnect()
        assertTrue(manager.pauseRequested())
    }

    private fun flushHistoryWithRoomStore(onStore: () -> Unit) {
        commitReading(live = false)
        withRoomStore({ onStore() }) {
            AnytimeBleManager::class.java.getDeclaredMethod("flushPendingHistoryRoomImports")
                .apply { isAccessible = true }.invoke(manager)
        }
    }

    private fun withRoomStore(
        onStore: (FloatArray) -> Unit,
        accepts: () -> Boolean = { true },
        onRows: (LongArray, FloatArray) -> Unit = { _, _ -> },
        block: () -> Unit,
    ) {
        val field = HistoryRepositoryAccess::class.java.getDeclaredField("bridge").apply { isAccessible = true }
        val previousBridge = field.get(HistoryRepositoryAccess)
        val bridge = Proxy.newProxyInstance(
            HistoryRepositoryBridge::class.java.classLoader,
            arrayOf(HistoryRepositoryBridge::class.java),
        ) { _, method, args ->
            check(method.name == "storeHistoryBatchWithSourceBlocking")
            AnytimeMirrorTestNatives.events += "room"
            onStore(args[2] as FloatArray)
            onRows(args[1] as LongArray, args[2] as FloatArray)
            accepts()
        } as HistoryRepositoryBridge
        HistoryRepositoryAccess.register(bridge)
        try {
            block()
        } finally {
            field.set(HistoryRepositoryAccess, previousBridge)
        }
    }

    private fun commitReading(
        expected: Boolean = true,
        live: Boolean = true,
        result: AnytimeAlgorithm.Result = reading,
    ) {
        val method = AnytimeBleManager::class.java.getDeclaredMethod(
            "commitReading",
            AnytimeAlgorithm.Result::class.java,
            Long::class.javaPrimitiveType,
            Context::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        assertEquals(expected, method.invoke(manager, result, System.currentTimeMillis(), Applic.app, live, !live, false))
    }
}

class AnytimeMirrorTestApp : Applic() {
    override fun onCreate() = Unit
}

@Implements(value = Natives::class, callThroughByDefault = false)
class AnytimeMirrorTestNatives {
    companion object {
        val events = mutableListOf<String>()
        var historyValues = emptyList<Float>()
        var removed = false
        var acceptWrite = true

        @JvmStatic @Implementation
        fun __staticInitializer__() = Unit

        @JvmStatic @Implementation
        fun lastsensorname(): String = SENSOR_ID

        @JvmStatic @Implementation
        fun currentsensorname(): String = SENSOR_ID

        @JvmStatic @Implementation
        fun activeSensors(): Array<String> = if (removed) emptyArray() else arrayOf(SENSOR_ID)

        @JvmStatic @Implementation
        fun sensorFinishedById(sensorId: String): Boolean = sensorId == SENSOR_ID && removed

        @JvmStatic @Implementation
        fun sensorRemovedByFullName(sensorId: String): Boolean = sensorId == SENSOR_ID && removed

        @JvmStatic @Implementation
        fun setSensorRemovedByFullName(sensorId: String, removed: Boolean) {
            assertEquals(SENSOR_ID, sensorId)
            this.removed = removed
            events += if (removed) "remove" else "revive"
        }

        @JvmStatic @Implementation
        fun unfinishSensor(dataptr: Long) {
            removed = false
            events += "unfinish"
        }

        @JvmStatic @Implementation
        fun addGlucoseStreamWithRawTemp(time: Long, glucose: Float, raw: Float, temp: Float, sensorId: String): Boolean {
            assertEquals(SENSOR_ID, sensorId)
            events += "write"
            return acceptWrite
        }

        @JvmStatic @Implementation
        fun addGlucoseStreamBatchWithRawTemp(
            timestamps: LongArray, glucoses: FloatArray, raws: FloatArray, temps: FloatArray, sensorId: String,
        ): Int {
            assertEquals(SENSOR_ID, sensorId)
            events += "history"
            historyValues = glucoses.toList()
            return timestamps.size
        }

        @JvmStatic @Implementation
        fun getdataptr(sensorId: String): Long = 42L
    }
}
