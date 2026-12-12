package com.stintpilot.strategy

import com.stintpilot.assist.CarCategory
import com.stintpilot.telemetry.ForzaPacket
import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Section10StrategyTest {

    @Test
    fun tunablesRegistryClampsDefaultsUndoFavouritesMax8AndHasNoPlaceholders() {
        val store = TunablesStore()
        assertTrue(TunablesRegistry.all.size >= 40)
        assertTrue(TunablesRegistry.all.none { it.sourceNote.contains("placeholder", ignoreCase = true) })
        assertNotNull(TunablesRegistry.get("safety.wheelspin_enabled"))
        assertNotNull(TunablesRegistry.get("safety.wheelspin_slip_threshold"))
        assertNotNull(TunablesRegistry.get("safety.wheelspin_confirm_ms"))

        // Clamping
        val ch = store.setValue("autoshift.rpm_offset", 99999, "screen", 100L)
        assertNotNull(ch)
        assertEquals(1500, store.snapshot.getInt("autoshift.rpm_offset", 0))

        // Undo
        val undone = store.undoLast(200L)
        assertNotNull(undone)
        assertEquals(0, store.snapshot.getInt("autoshift.rpm_offset", -1))

        // Favourites capped at 8
        val keys = TunablesRegistry.all.take(10).map { it.key }
        for (i in 0 until 10) {
            val added = store.toggleFavourite(keys[i])
            if (i < 8) assertTrue(added) else assertFalse(added)
        }
        assertEquals(8, store.getFavourites().size)
    }

    @Test
    fun tuningJsonCodecRoundTripsValidatesPerKeyAndTracksUnknownKeys() {
        val store = TunablesStore()
        store.setValue("fuel.lift_max_m", 160f, "screen", 100L)
        val encoded = TuningJsonCodec.encodeTuningJson(store, 100L)

        val parsed = TuningJsonCodec.parseAndValidate(encoded, store)
        assertTrue(parsed.isSuccess)
        val res = parsed.getOrThrow()
        assertTrue(res.rejected.isEmpty())
        assertTrue(res.unknownKeys.isEmpty())

        val withUnknownAndInvalid = """
            {
              "values": {
                "unknown.future_key": 123,
                "fuel.lift_max_m": 180.0,
                "autoshift.rpm_offset": "not_a_number"
              }
            }
        """.trimIndent()
        val parsedMixed = TuningJsonCodec.parseAndValidate(withUnknownAndInvalid, store).getOrThrow()
        assertTrue(parsedMixed.unknownKeys.contains("unknown.future_key"))
        assertEquals(1, parsedMixed.rejected.size)
        assertEquals("autoshift.rpm_offset", parsedMixed.rejected[0].key)

        val changes = TuningJsonCodec.applyParsed(parsedMixed, store, 200L)
        assertEquals(1, changes.size)
        assertEquals(180f, store.snapshot.getFloat("fuel.lift_max_m", 0f), 1e-4f)
    }

    @Test
    fun profileBackupV1MigratesToV2AndPreservesUnknownKeys() {
        val v1Json = """
            {
              "schema": 1,
              "futureTopLevelFlag": "keep_me",
              "store": { "overrides": {}, "learned": {}, "assistLimits": {} },
              "controller": { "customVendorField": 42 }
            }
        """.trimIndent()
        val store = GameProfileStore()
        val tunables = TunablesStore()
        val previewRes = ProfileBackup.parseAndPreview(v1Json, tunables)
        assertTrue(previewRes is ParseBackupResult.Ok)
        val preview = (previewRes as ParseBackupResult.Ok).preview
        assertEquals(1, preview.schema)

        val migrated = JSONObject(
            ProfileBackup.exportJson(
                store = store,
                controllerSettings = preview.root.optJSONObject("controller"),
                tunablesStore = tunables,
                bindStore = null,
                modeLevels = null,
                setupManager = null,
                trackNames = null,
                appVersion = "1.0",
                createdAt = "2026-01-01T00:00:00Z"
            )
        )
        assertEquals(ProfileBackup.SCHEMA_VERSION, migrated.getInt("schema"))
        assertEquals(42, migrated.getJSONObject("controller").getInt("customVendorField"))
    }

    @Test
    fun f1CatalogAndEventDecoderResolveTracksCompoundsAndEvents() {
        assertEquals("Silverstone", F1TrackCatalog.nameFor(7))
        assertEquals("Soft", F1CompoundCatalog.visualName(16, 0))
        assertFalse(F1CompoundCatalog.categoryFor(16, 16, 0).isWet)
        assertTrue(F1CompoundCatalog.categoryFor(7, 7, 0).isWet)

        val collPkt = ByteArray(45)
        collPkt[29] = 'C'.code.toByte(); collPkt[30] = 'O'.code.toByte()
        collPkt[31] = 'L'.code.toByte(); collPkt[32] = 'L'.code.toByte()
        collPkt[33] = 0; collPkt[34] = 4
        val ev = F1EventDecoder.decode(collPkt, collPkt.size)
        assertTrue(ev is F1GameEvent.Collision)
        assertEquals("coll=0,4", ev?.summary)
    }

    @Test
    fun f125AppendixAParserFixturesAndWingDamageCopyClear() {
        val t = ForzaTelemetry()

        fun hdr(pkt: ByteArray, pktId: Int, sessionTime: Float, playerIdx: Int = 0) {
            val b = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN)
            b.putShort(0, 2025.toShort())
            pkt[6] = pktId.toByte()
            b.putLong(7, 123456L)
            b.putFloat(15, sessionTime)
            pkt[27] = playerIdx.toByte()
        }

        // 1. Session (753 B)
        val sess = ByteArray(753).also { hdr(it, 1, 95.5f) }
        ByteBuffer.wrap(sess).order(ByteOrder.LITTLE_ENDIAN).apply {
            sess[29] = 1 // light cloud
            sess[30] = 32
            sess[31] = 24
            sess[32] = 52
            putShort(33, 5891.toShort())
            sess[35] = 10 // race
            sess[36] = 7  // Silverstone
            sess[153] = 0
            sess[154] = 0 // single-player
        }
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(sess, sess.size, t))
        assertEquals(7, t.trackOrdinal)
        assertEquals(52, t.totalLaps)
        assertEquals(5891, t.trackLengthM)
        assertEquals(95.5f, t.sessionTimeS, 1e-3f)

        // 2. Car Status (1239 B)
        val status = ByteArray(1239).also { hdr(it, 7, 96.0f) }
        ByteBuffer.wrap(status).order(ByteOrder.LITTLE_ENDIAN).apply {
            val base = 29
            putFloat(base + 5, 45f)
            putFloat(base + 9, 100f)
            putShort(base + 17, 13500.toShort())
            status[base + 25] = 18 // actual
            status[base + 26] = 17 // visual
            status[base + 27] = 4
        }
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(status, status.size, t))
        assertEquals(13500f, t.rpmMax, 1e-2f)
        assertEquals(18, t.tyreCompound)
        assertEquals(17, t.visualTyreCompound)

        // 3. Car Telemetry (1352 B)
        val telem = ByteArray(1352).also { hdr(it, 6, 96.1f) }
        ByteBuffer.wrap(telem).order(ByteOrder.LITTLE_ENDIAN).apply {
            val base = 29
            putShort(base, 288.toShort())
            putFloat(base + 2, 1.0f)
            telem[base + 15] = 7
            putShort(base + 16, 11800.toShort())
            telem[base + 32] = 94 // tempFL
            telem[base + 33] = 96 // tempFR
        }
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(telem, telem.size, t))
        assertEquals(7, t.gear)
        assertEquals(11800f, t.rpm, 1e-2f)
        assertEquals(94f, t.tempFL, 1e-2f)

        // 4. Lap Data (1285 B)
        val lap = ByteArray(1285).also { hdr(it, 2, 96.2f) }
        ByteBuffer.wrap(lap).order(ByteOrder.LITTLE_ENDIAN).apply {
            val base = 29
            putFloat(base + 20, 1234f)
            lap[base + 32] = 3
            lap[base + 33] = 5
            lap[base + 37] = 1 // lapInvalid
        }
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(lap, lap.size, t))
        assertEquals(5, t.lapNumber)
        assertEquals(1, t.lapInvalid)
        assertEquals(1234f, t.lapDistanceM, 1e-2f)

        // 5. Car Damage (1041 B) including wing damage (+28, +29, +30)
        val dmg = ByteArray(1041).also { hdr(it, 10, 96.3f) }
        ByteBuffer.wrap(dmg).order(ByteOrder.LITTLE_ENDIAN).apply {
            val base = 29
            putFloat(base + 0, 10f)
            putFloat(base + 4, 11f)
            putFloat(base + 8, 12f)
            putFloat(base + 12, 13f)
            dmg[base + 28] = 15 // FL wing
            dmg[base + 29] = 8  // FR wing
            dmg[base + 30] = 22 // rear wing
            dmg[base + 36] = 4  // gearbox
            dmg[base + 37] = 6  // engine
        }
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(dmg, dmg.size, t))
        assertEquals(15, t.wingDamageFLPct)
        assertEquals(8, t.wingDamageFRPct)
        assertEquals(22, t.rearWingDamagePct)
        assertEquals(4, t.gearboxDamagePct)
        assertEquals(6, t.engineDamagePct)

        // 6. Tyre Sets (231 B)
        val sets = ByteArray(231).also { hdr(it, 12, 96.4f) }
        sets[29] = 0
        sets[30 + 2 * 10 + 5] = 24
        sets[230] = 2
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(sets, sets.size, t))
        assertEquals(2, t.fittedTyreSetIdx)
        assertEquals(24, t.fittedTyreSetLifeSpan)

        // copyFrom() and clear()
        val copy = ForzaTelemetry()
        copy.copyFrom(t)
        assertEquals(15, copy.wingDamageFLPct)
        assertEquals(22, copy.rearWingDamagePct)
        assertEquals(96.4f, copy.sessionTimeS, 1e-3f)
        copy.clear()
        assertEquals(0, copy.wingDamageFLPct)
        assertEquals(0, copy.rearWingDamagePct)
        assertEquals(0f, copy.sessionTimeS, 1e-4f)
    }

    @Test
    fun tyreSetModelWetNeverReusesDryPriorsAndDetectsLiveCliff() {
        val model = TyreSetModel()
        val profile = GameProfiles.F1
        val drySnap = model.snapshot(GameKind.F1, 16, 16, 0, "", profile, null)
        assertFalse(drySnap.isWet)
        assertTrue(drySnap.priorWearPerLapPct.isFinite())

        // Wet never reuses dry priors
        val wetSnap = model.snapshot(GameKind.F1, 7, 7, 0, "", profile, null)
        assertTrue(wetSnap.isWet)
        assertTrue(wetSnap.priorWearPerLapPct.isNaN())

        // Fuel-corrected cliff detection: 3 clean laps then 2 slow laps
        model.resetForNewSet()
        model.recordCleanLap(3.0f, 80.0f, 50f, 0.03f, 0.10f, 8)
        model.recordCleanLap(3.1f, 80.1f, 45f, 0.03f, 0.11f, 8)
        model.recordCleanLap(3.2f, 80.2f, 40f, 0.03f, 0.12f, 8)
        assertFalse(model.liveCliffDetected)
        model.recordCleanLap(4.0f, 82.0f, 35f, 0.03f, 0.20f, 8)
        model.recordCleanLap(4.5f, 82.6f, 30f, 0.03f, 0.24f, 8)
        assertTrue(model.liveCliffDetected)
    }

    @Test
    fun targetModeControllerStepsAndRespectsFreeze() {
        val ctrl = TargetModeController()
        // Window of 2 laps above required burn steps level up by +1
        ctrl.onCleanLap(2, 4.0f, 3.0f, 2, ModeLevel.BASE, ModeLevel.MINUS, ModeLevel.PLUS, false, 3.2f, 4.0f)
        val stepped = ctrl.onCleanLap(3, 4.0f, 3.0f, 2, ModeLevel.BASE, ModeLevel.MINUS, ModeLevel.PLUS, false, 3.2f, 4.0f)
        assertEquals(ModeLevel.PLUS, stepped)

        // Frozen stays at current level
        val frozen = ctrl.onCleanLap(4, 4.5f, 3.0f, 2, ModeLevel.BASE, ModeLevel.MINUS, ModeLevel.PLUS, true, 3.2f, 4.0f)
        assertEquals(ModeLevel.BASE, frozen)
    }

    @Test
    fun modeMultiplierLearnerSkipsLap1ReturnsNanWhenUnmeasuredAndWindows() {
        val learner = ModeMultiplierLearner().apply {
            minPushSamples = 2
            windowSize = 4
        }
        assertTrue(learner.fuelMultOrNaN("f1", StrategyMode.FUEL_SAVE, ModeLevel.BASE).isNaN())

        fun lapSum(lap: Int, fuel: Float, wear: Float) = LapSummary(
            lap = lap,
            lapTimeS = 90f,
            distanceM = 5891f,
            fuelUsedPct = fuel,
            wearEndWorstPct = lap * wear,
            fuelClean = true,
            tireClean = true,
            counted = true,
            wearDeltaPct = wear
        )

        // Lap 1 is skipped for push baseline and mode learning
        assertFalse(learner.recordLap("f1", StrategyMode.PUSH, lapSum(1, 3.0f, 4.0f), ModeLevel.BASE))
        assertFalse(learner.isFuelMeasured("f1", StrategyMode.PUSH, ModeLevel.BASE))

        assertTrue(learner.recordLap("f1", StrategyMode.PUSH, lapSum(2, 4.0f, 4.0f), ModeLevel.BASE))
        assertTrue(learner.recordLap("f1", StrategyMode.PUSH, lapSum(3, 4.0f, 4.0f), ModeLevel.BASE))
        assertTrue(learner.recordLap("f1", StrategyMode.FUEL_SAVE, lapSum(4, 3.2f, 3.8f), ModeLevel.BASE))
        val mult = learner.fuelMultOrNaN("f1", StrategyMode.FUEL_SAVE, ModeLevel.BASE)
        assertEquals(0.80f, mult, 0.05f)
    }

    @Test
    fun markerStoreLookbackUndoDamageAndConditionSchedule() {
        val ms = MarkerStore()
        val m = ms.addMarker(MarkerKind.TYRES_FELL_OFF, 1000L, 120f, lookbackS = 10, lapNumber = 4, lapDistanceM = 500f)
        assertEquals(110f, m.effectiveSessionTimeS, 1e-4f)
        assertTrue(ms.isLapExcluded(4))

        val undone = ms.undoLast()
        assertEquals(m.id, undone?.id)
        assertFalse(ms.isLapExcluded(4))

        // Auto-detect invalid lap and wing damage jump
        val t = ForzaTelemetry().apply {
            lapInvalid = 1
            sessionTimeS = 140f
            wingDamageFLPct = 20
        }
        val auto1 = ms.onTelemetry(t, 2000L, displayLap = 5)
        assertNotNull(auto1)
        assertTrue(ms.isLapExcluded(5))

        val sched = ConditionSchedule()
        sched.enabled = true
        sched.generate(totalLaps = 20, seed = 42L)
        assertTrue(sched.entries().isNotEmpty())
        assertNotNull(sched.conditionForLap(2))
    }

    @Test
    fun hundredTwentyLapSyntheticRaceStaysBoundedAndFast() {
        val tracker = StintTracker()
        val t = ForzaTelemetry().apply {
            game = GameKind.F1
            raceOn = 1
            totalLaps = 120
            trackOrdinal = 7
            tyreCompound = 16
            visualTyreCompound = 16
            trackLengthM = 5891
        }
        val t0 = System.nanoTime()
        for (lap in 1..120) {
            t.lapNumber = lap - 1
            t.curLapS = 10f
            t.fuel = (1.0f - (lap - 1) * 0.007f).coerceAtLeast(0.05f)
            t.wearFL = ((lap - 1) * 0.006f).coerceAtMost(0.9f)
            t.wearFR = t.wearFL; t.wearRL = t.wearFL; t.wearRR = t.wearFL
            tracker.update(t)
        }
        tracker.finishFinalLapIfPending()
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("120-lap synthetic race took too long: ${elapsedMs}ms", elapsedMs < 2000L)
        assertTrue(tracker.validTireLaps <= StintTracker.MAX_LAPS)
    }
}
