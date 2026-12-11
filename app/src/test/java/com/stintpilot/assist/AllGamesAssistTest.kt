package com.stintpilot.assist

import com.stintpilot.settings.DriftSettings
import com.stintpilot.strategy.GameProfiles
import com.stintpilot.strategy.StrategyMode
import com.stintpilot.telemetry.ForzaPacket
import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AllGamesAssistTest {
    private fun f1Motion2023(vx: Float = 0f, vz: Float = 40f): ByteArray {
        val b = ByteBuffer.allocate(1349).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0, 2023.toShort())
        b.put(6, 0.toByte()) // packetId = Motion
        b.putFloat(15, 10.5f)
        b.put(27, 0.toByte()) // playerIdx = 0
        val base = 29
        b.putFloat(base + 12, vx)
        b.putFloat(base + 16, 0f)
        b.putFloat(base + 20, vz)
        b.putShort(base + 28, 32767.toShort()) // forward z = 1
        b.putShort(base + 30, 32767.toShort()) // right x = 1
        return b.array()
    }

    private fun f1CarTelemetry2023(kmh: Int = 144, brake: Float = 1f): ByteArray {
        val b = ByteBuffer.allocate(1352).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0, 2023.toShort())
        b.put(6, 6.toByte()) // packetId = CarTelemetry
        b.putFloat(15, 10.6f)
        b.put(27, 0.toByte())
        val base = 29
        b.putShort(base, kmh.toShort())
        b.putFloat(base + 10, brake)
        return b.array()
    }

    private fun f1MotionEx2023(wheelSpeeds: Float, ratioFL: Float): ByteArray {
        val b = ByteBuffer.allocate(217).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0, 2023.toShort())
        b.put(6, 13.toByte()) // packetId = MotionEx
        b.putFloat(15, 10.7f)
        b.put(27, 0.toByte())
        val trailer = 29
        b.putFloat(trailer + 48, wheelSpeeds)
        b.putFloat(trailer + 52, wheelSpeeds)
        b.putFloat(trailer + 56, wheelSpeeds)
        b.putFloat(trailer + 60, wheelSpeeds)
        b.putFloat(trailer + 64, -0.05f)
        b.putFloat(trailer + 68, -0.05f)
        b.putFloat(trailer + 72, ratioFL)
        b.putFloat(trailer + 76, -0.05f)
        return b.array()
    }

    private fun dirtPacket(speed: Float = 35f, flWheelSpeed: Float = 20f): ByteArray {
        val b = ByteBuffer.allocate(264).order(ByteOrder.LITTLE_ENDIAN)
        b.putFloat(0, 12.5f)  // totalTime > 0
        b.putFloat(28, speed)
        b.putFloat(40, speed) // world vz
        b.putFloat(44, 1f)    // xr
        b.putFloat(64, 1f)    // zd
        b.putFloat(100, speed)
        b.putFloat(104, speed)
        b.putFloat(108, flWheelSpeed)
        b.putFloat(112, speed)
        b.putFloat(124, 1.0f) // brake
        return b.array()
    }

    @Test
    fun f1SubPacketsMergeAndPreventBrakeLockOnPush() {
        val t = ForzaTelemetry()
        val m = f1Motion2023(vx = 0f, vz = 40f)
        val c = f1CarTelemetry2023(kmh = 144, brake = 1f)
        val ex = f1MotionEx2023(wheelSpeeds = 20f, ratioFL = -0.35f)

        assertEquals(ForzaPacket.OK, ForzaPacket.parse(m, m.size, t))
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(c, c.size, t))
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(ex, ex.size, t))
        assertEquals(GameKind.F1, t.game)
        assertEquals(40f, t.speed, 0.5f)
        assertEquals(-0.35f, t.ratioFL, 1e-4f)

        val eng = PedalEngine()
        val push = PedalShaping(StrategyMode.PUSH.brakePeakMult, StrategyMode.PUSH.throttleRampPerSec, StrategyMode.PUSH.throttlePeakMult)
        for (i in 1..20) {
            t.seq = i.toLong()
            t.timestampMs = 1000 + i * 8
            eng.tick(1.0f, 0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true, shaping = push)
        }
        assertTrue(eng.brakeTrimmed)
        assertTrue(eng.brakeOut < 0.85f)
    }

    @Test
    fun dirtPacketComputesSlipRatioAndPreventsBrakeLockOnPush() {
        val t = ForzaTelemetry()
        val d = dirtPacket(speed = 35f, flWheelSpeed = 15f)
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(d, d.size, t))
        assertEquals(GameKind.DIRT, t.game)
        assertTrue("Expected negative slip ratio on locking wheel, got ${t.ratioFL}", t.ratioFL < -0.4f)
        assertEquals("dirt", GameProfiles.forKind(t.game).id)

        val eng = PedalEngine()
        val push = PedalShaping(StrategyMode.PUSH.brakePeakMult, StrategyMode.PUSH.throttleRampPerSec, StrategyMode.PUSH.throttlePeakMult)
        for (i in 1..20) {
            t.seq = i.toLong()
            t.timestampMs = 1000 + i * 8
            eng.tick(1.0f, 0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true, shaping = push)
        }
        assertTrue(eng.brakeTrimmed)
        assertTrue(eng.brakeOut < 0.85f)
    }

    @Test
    fun allModesShapePedalsAcrossAllGames() {
        val games = listOf(GameKind.FORZA_MOTORSPORT, GameKind.FORZA_HORIZON, GameKind.F1, GameKind.DIRT)
        for (g in games) {
            for (mode in StrategyMode.values()) {
                val eng = PedalEngine()
                val t = ForzaTelemetry().apply {
                    raceOn = 1; game = g; speed = 30f; vz = 30f; ratioFL = -0.35f; seq = 1L
                    wheelSpeedFL = 20f; wheelSpeedFR = 30f; wheelSpeedRL = 30f; wheelSpeedRR = 30f
                }
                val shaping = PedalShaping(mode.brakePeakMult, mode.throttleRampPerSec, mode.throttlePeakMult)
                for (i in 1..20) {
                    t.seq = i.toLong()
                    t.timestampMs = 1000 + i * 8
                    eng.tick(1.0f, 0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true, shaping = shaping)
                }
                assertTrue("Mode ${mode.name} in game $g should prevent brake lock", eng.brakeTrimmed && eng.brakeOut < 0.85f)
            }
        }
    }

    @Test
    fun f1NormalSlipDoesNotOverTrimAndScalesWithSliders() {
        val t = ForzaTelemetry().apply {
            raceOn = 1
            game = GameKind.F1
            speed = 55f
            vz = 55f
            ratioFL = -0.15f
            ratioRL = 0.16f
            wheelSpeedFL = 48f; wheelSpeedFR = 55f; wheelSpeedRL = 62f; wheelSpeedRR = 55f
            seq = 1L
        }
        val eng = PedalEngine()
        eng.tick(1.0f, 1.0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true)
        assertEquals(1.0f, eng.brakeOut, 1e-4f)
        assertEquals(1.0f, eng.throttleOut, 1e-4f)

        // With brakeScale = 0, even heavy lockup doesn't trigger ABS brake reduction
        t.ratioFL = -0.40f
        for (i in 2..15) {
            t.seq = i.toLong()
            eng.tick(1.0f, 0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true, brakeScale = 0f)
        }
        assertEquals(1.0f, eng.brakeOut, 1e-4f)
    }

    @Test
    fun autoSelectAndCopySaveDeleteProfilesWorkPerGame() {
        DriftSettings.autoSwitchProfiles = true
        DriftSettings.selectPreset("forza_horizon")
        val f1 = DriftSettings.autoSelectForGame(GameKind.F1)
        assertTrue(f1 != null && f1.gameKind == GameKind.F1)
        assertEquals("f1", DriftSettings.activePresetId)

        val copy = DriftSettings.copyActivePreset("F1 Qualifying", GameKind.F1)
        assertEquals("F1 Qualifying", copy.name)
        assertEquals(GameKind.F1, copy.gameKind)

        DriftSettings.updateActivePreset("F1 Race", GameKind.F1)
        assertEquals("F1 Race", DriftSettings.activePreset().name)

        assertTrue(DriftSettings.deletePreset(copy.id))
    }

    @Test
    fun triggerCalibrationJsonRoundTripsAndScalesToFull() {
        val a = AssistTuning(
            throttleInputMax = 0.82f,
            brakeInputMax = 0.85f,
            throttleOutputMax = 0.88f,
            brakeOutputMax = 0.90f
        )
        val restored = AssistTuning.fromJson(a.toJson())
        assertEquals(0.82f, restored.throttleInputMax, 1e-4f)
        assertEquals(0.85f, restored.brakeInputMax, 1e-4f)
        assertEquals(0.88f, restored.throttleOutputMax, 1e-4f)
        assertEquals(0.90f, restored.brakeOutputMax, 1e-4f)

        val calIn = (0.82f / restored.throttleInputMax).coerceIn(0f, 1f)
        assertEquals(1.0f, calIn, 1e-4f)
        val calOut = (0.88f / restored.throttleOutputMax).coerceIn(0f, 1f)
        assertEquals(1.0f, calOut, 1e-4f)
    }

    @Test
    fun carCategoryOverridesAndPersistsPerProfile() {
        assertEquals(CarCategory.FORMULA, CarCategory.resolve(CarCategory.AUTO, GameKind.F1))
        assertEquals(CarCategory.GT, CarCategory.resolve(CarCategory.AUTO, GameKind.FORZA_MOTORSPORT))
        assertEquals(CarCategory.ROAD, CarCategory.resolve(CarCategory.AUTO, GameKind.FORZA_HORIZON))
        assertEquals(CarCategory.RALLY, CarCategory.resolve(CarCategory.AUTO, GameKind.DIRT))
        assertEquals(CarCategory.FORMULA, CarCategory.resolve(CarCategory.FORMULA, GameKind.FORZA_MOTORSPORT))

        val a = AssistTuning(carCategory = CarCategory.PROTOTYPE)
        val restored = AssistTuning.fromJson(a.toJson())
        assertEquals(CarCategory.PROTOTYPE, restored.carCategory)

        DriftSettings.selectPreset("forza_motorsport")
        DriftSettings.updateActiveTuning { it.copy(assist = it.assist.copy(carCategory = CarCategory.FORMULA)) }
        assertEquals(CarCategory.FORMULA, DriftSettings.activePreset().tuning.assist.carCategory)

        DriftSettings.selectPreset("forza_horizon")
        assertEquals(CarCategory.AUTO, DriftSettings.activePreset().tuning.assist.carCategory)

        DriftSettings.selectPreset("forza_motorsport")
        assertEquals(CarCategory.FORMULA, DriftSettings.activePreset().tuning.assist.carCategory)
    }

    @Test
    fun categoryLogicDifferentiatesRallyVsRoadAndFormulaAero() {
        val rallyEng = PedalEngine()
        val roadEng = PedalEngine()
        val t = ForzaTelemetry().apply {
            raceOn = 1; game = GameKind.FORZA_HORIZON; speed = 25f; vz = 25f; ratioRL = 0.20f; seq = 1L
        }
        for (i in 1..15) {
            t.seq = i.toLong()
            rallyEng.tick(0f, 1.0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true, category = CarCategory.RALLY)
            roadEng.tick(0f, 1.0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true, category = CarCategory.ROAD)
        }
        assertEquals(1.0f, rallyEng.throttleOut, 1e-4f)
        assertTrue(roadEng.throttleTrimmed && roadEng.throttleOut < 0.95f)

        val f1Low = PedalEngine()
        val f1High = PedalEngine()
        val tLow = ForzaTelemetry().apply {
            raceOn = 1; game = GameKind.F1; speed = 18f; vz = 18f; ratioRL = 0.25f; seq = 1L
        }
        val tHigh = ForzaTelemetry().apply {
            raceOn = 1; game = GameKind.F1; speed = 75f; vz = 75f; ratioRL = 0.19f; seq = 1L
        }
        for (i in 1..15) {
            tLow.seq = i.toLong(); tHigh.seq = i.toLong()
            tLow.timestampMs = 1000 + i * 8; tHigh.timestampMs = 1000 + i * 8
            f1Low.tick(0f, 1.0f, 0f, 0.008f, tLow, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA)
            f1High.tick(0f, 1.0f, 0f, 0.008f, tHigh, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA)
        }
        assertTrue(f1Low.throttleTrimmed && f1Low.throttleOut < 1.0f)
        assertEquals(1.0f, f1High.throttleOut, 1e-4f)
    }

    @Test
    fun steeringAssistDefaultsOffAndRoundTrips() {
        val def = AssistTuning()
        assertFalse(def.steeringAssistEnabled)
        val on = AssistTuning(steeringAssistEnabled = true)
        assertTrue(AssistTuning.fromJson(on.toJson()).steeringAssistEnabled)
    }
}
