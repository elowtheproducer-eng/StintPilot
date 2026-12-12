package com.stintpilot.strategy

import com.stintpilot.assist.CarCategory
import com.stintpilot.telemetry.GameKind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileBackupTest {

    @Test
    fun roundTripExportAndImportGivesIdenticalState() {
        val src = GameProfileStore()
        src.assistLimits.set(
            GameKind.F1,
            CarCategory.FORMULA,
            src.assistLimits.get(GameKind.F1, CarCategory.FORMULA).copy(brakeMaxPressure = 0.85f)
        )
        src.setOverride("f1", cliffWear = 0.62f, deadWear = 0.88f, curvePrior = 0.12f, fuelReserve = 0.04f)
        src.learner.recordLap(
            "f1",
            StrategyMode.PUSH,
            LapSummary(2, 80f, 5000f, 3.0f, 0.05f, fuelClean = true, tireClean = true, counted = true)
        )
        val ctrl = JSONObject().put("activePresetId", "f1").put("autoSwitchProfiles", true)

        val json = ProfileBackup.exportJson(src, controllerSettings = ctrl, appVersion = "1.8", createdAt = "2026-12-11T00:00:00Z")
        val parsed = ProfileBackup.parseAndPreview(json)
        assertTrue(parsed is ParseBackupResult.Ok)
        val preview = (parsed as ParseBackupResult.Ok).preview
        assertEquals(ProfileBackup.SCHEMA_VERSION, preview.schema)
        assertTrue(preview.sections.contains(ProfileBackup.SEC_ASSIST_LIMITS))
        assertTrue(preview.sections.contains(ProfileBackup.SEC_CONTROLLER_SETTINGS))

        val dst = GameProfileStore()
        var restoredCtrl: JSONObject? = null
        ProfileBackup.applyRestore(preview, dst, RestoreSelection(), onControllerSettings = { c, _ -> restoredCtrl = c })

        assertEquals(0.85f, dst.assistLimits.get(GameKind.F1, CarCategory.FORMULA).brakeMaxPressure, 1e-5f)
        assertEquals(0.62f, dst.effectiveProfile(GameKind.F1).tireCliffWear, 1e-5f)
        assertEquals(1, dst.learner.fuelSampleCount("f1", StrategyMode.PUSH))
        assertEquals("f1", restoredCtrl?.optString("activePresetId"))
    }

    @Test
    fun oldStoreWithBrakeCeilingsImportsCleanlyAndIsIgnored() {
        val legacyJson = """
            {
              "overrides": {
                "forza_motorsport": {"tireCliffWear": 0.60, "tireDeadWear": 0.85, "tireCurvePrior": 0.10, "fuelReserve": 0.05}
              },
              "brakeCeilings": {
                "forza_motorsport": {"GT": 0.72}
              }
            }
        """.trimIndent()
        val store = GameProfileStore()
        store.loadFromJsonString(legacyJson)
        assertEquals(0.60f, store.effectiveProfile(GameKind.FORZA_MOTORSPORT).tireCliffWear, 1e-5f)
        assertEquals(1.0f, store.assistLimits.get(GameKind.FORZA_MOTORSPORT, CarCategory.GT).brakeMaxPressure, 1e-5f)
    }

    @Test
    fun newerSchemaIsRefusedWithClearMessage() {
        val newer = """{"format":"stintpilot-backup","schema":99,"sections":{}}"""
        val res = ProfileBackup.parseAndPreview(newer)
        assertTrue(res is ParseBackupResult.Error)
        assertTrue((res as ParseBackupResult.Error).message.contains("newer"))
    }

    @Test
    fun mergePreservesOtherGamesAndIsolatesPerGame() {
        val target = GameProfileStore()
        target.assistLimits.set(
            GameKind.FORZA_MOTORSPORT,
            CarCategory.GT,
            target.assistLimits.get(GameKind.FORZA_MOTORSPORT, CarCategory.GT).copy(brakeMaxPressure = 0.77f)
        )
        target.setOverride("forza_motorsport", 0.55f, 0.85f, 0.10f, 0.03f)

        val f1Only = GameProfileStore()
        f1Only.assistLimits.set(
            GameKind.F1,
            CarCategory.FORMULA,
            f1Only.assistLimits.get(GameKind.F1, CarCategory.FORMULA).copy(brakeMaxPressure = 0.88f)
        )
        val json = ProfileBackup.exportJson(f1Only)
        val preview = (ProfileBackup.parseAndPreview(json) as ParseBackupResult.Ok).preview

        ProfileBackup.applyRestore(
            preview,
            target,
            RestoreSelection(
                assistLimits = RestoreMode.MERGE,
                profileOverrides = RestoreMode.MERGE,
                strategyLearning = RestoreMode.MERGE,
                controllerSettings = null
            )
        )
        assertEquals(0.88f, target.assistLimits.get(GameKind.F1, CarCategory.FORMULA).brakeMaxPressure, 1e-5f)
        assertEquals(0.77f, target.assistLimits.get(GameKind.FORZA_MOTORSPORT, CarCategory.GT).brakeMaxPressure, 1e-5f)
        assertTrue(target.hasOverride("forza_motorsport"))
    }

    @Test
    fun resetOneGameLeavesOthersUnchanged() {
        val store = GameProfileStore()
        store.assistLimits.set(
            GameKind.F1,
            CarCategory.FORMULA,
            store.assistLimits.get(GameKind.F1, CarCategory.FORMULA).copy(brakeMaxPressure = 0.81f)
        )
        store.setOverride("f1", 0.60f, 0.85f, 0.10f, 0.04f)
        store.assistLimits.set(
            GameKind.DIRT,
            CarCategory.RALLY,
            store.assistLimits.get(GameKind.DIRT, CarCategory.RALLY).copy(brakeMaxPressure = 0.69f)
        )

        store.resetGameAll(GameKind.F1)

        assertEquals(1.0f, store.assistLimits.get(GameKind.F1, CarCategory.FORMULA).brakeMaxPressure, 1e-5f)
        assertFalse(store.hasOverride("f1"))
        assertEquals(0.69f, store.assistLimits.get(GameKind.DIRT, CarCategory.RALLY).brakeMaxPressure, 1e-5f)
    }

    @Test
    fun schemaV1BackupMigratesCleanlyToV2AndPreservesUnknownKeys() {
        val v1Json = """
            {
              "format": "stintpilot-backup",
              "schema": 1,
              "appVersion": "1.7",
              "futureRootFlag": "keep_me",
              "sections": {
                "assistLimits": {},
                "profileOverrides": {},
                "strategyLearning": {},
                "futureSection": {"hello": 42}
              }
            }
        """.trimIndent()
        val res = ProfileBackup.parseAndPreview(v1Json)
        assertTrue(res is ParseBackupResult.Ok)
        val preview = (res as ParseBackupResult.Ok).preview
        assertEquals(1, preview.schema)
        val store = GameProfileStore()
        ProfileBackup.applyRestore(preview, store, RestoreSelection())
        assertTrue(preview.root.has("futureRootFlag"))
    }
}
