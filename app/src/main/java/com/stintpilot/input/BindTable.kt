package com.stintpilot.input

import com.stintpilot.strategy.GameProfileStore
import org.json.JSONObject

enum class OutputAction(val label: String) {
    SHIFT_UP("Shift Up (Xbox)"),
    SHIFT_DOWN("Shift Down (Xbox)"),
    CLUTCH("Clutch (Xbox)")
}

enum class InputBindRole(val label: String) {
    MANUAL_SHIFT_UP("Manual Shift Up"),
    MANUAL_SHIFT_DOWN("Manual Shift Down"),
    MANUAL_CLUTCH("Manual Clutch")
}

enum class HudShortcutAction(val label: String) {
    AUTO_SHIFT_TOGGLE("Auto-shift On/Off"),
    MODE_NEXT("Next Mode"),
    MODE_PREV("Previous Mode"),
    LEVEL_UP("Mode Level +"),
    LEVEL_DOWN("Mode Level -"),
    SHIFT_EARLIER("Shift Earlier"),
    SHIFT_LATER("Shift Later")
}

enum class TriggerSide(val label: String) { LT("LT"), RT("RT") }

/**
 * Physical controller input binding: either a standard Xbox [GamepadButtons] bit
 * or an extra Android [keyCode] (e.g. rear paddles).
 */
data class InputBinding(
    val buttonBit: Int = 0,
    val keyCode: Int = 0,
    val displayName: String = ""
) {
    val isBound: Boolean get() = buttonBit != 0 || keyCode > 0

    fun matches(pressedMask: Int, pressedKeyCode: Int = 0): Boolean {
        if (buttonBit != 0 && (pressedMask and buttonBit) != 0) return true
        if (keyCode > 0 && pressedKeyCode == keyCode) return true
        return false
    }

    fun label(): String = when {
        displayName.isNotBlank() -> displayName
        buttonBit != 0 -> XboxButtonCatalog.labelForBit(buttonBit)
        keyCode > 0 -> "Key #$keyCode"
        else -> "Unbound"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("buttonBit", buttonBit)
        put("keyCode", keyCode)
        put("displayName", displayName)
    }

    companion object {
        val UNBOUND = InputBinding()
        fun fromButton(bit: Int): InputBinding = InputBinding(buttonBit = bit, displayName = XboxButtonCatalog.labelForBit(bit))
        fun fromJson(obj: JSONObject?): InputBinding {
            if (obj == null) return UNBOUND
            return InputBinding(
                buttonBit = obj.optInt("buttonBit", 0),
                keyCode = obj.optInt("keyCode", 0),
                displayName = obj.optString("displayName", "")
            )
        }
    }
}

object XboxButtonCatalog {
    val selectableButtons: List<Pair<Int, String>> = listOf(
        GamepadButtons.BTN_A to "A",
        GamepadButtons.BTN_B to "B",
        GamepadButtons.BTN_X to "X",
        GamepadButtons.BTN_Y to "Y",
        GamepadButtons.BTN_LB to "LB",
        GamepadButtons.BTN_RB to "RB",
        GamepadButtons.BTN_L3 to "L3",
        GamepadButtons.BTN_R3 to "R3",
        GamepadButtons.BTN_VIEW to "View",
        GamepadButtons.BTN_MENU to "Menu",
        GamepadButtons.BTN_DPAD_UP to "D-Up",
        GamepadButtons.BTN_DPAD_DOWN to "D-Down",
        GamepadButtons.BTN_DPAD_LEFT to "D-Left",
        GamepadButtons.BTN_DPAD_RIGHT to "D-Right"
    )

    fun isAllowed(bit: Int): Boolean = bit != 0 && (bit and GamepadButtons.BTN_XBOX) == 0 &&
        selectableButtons.any { it.first == bit }

    fun labelForBit(bit: Int): String =
        selectableButtons.firstOrNull { it.first == bit }?.second ?: "Unbound"
}

data class BindConflict(val message: String)

/**
 * Pure-Kotlin immutable button bind table for Section 11H.
 * Swapped atomically on change; zero allocation on `drift-input`.
 */
data class BindTable(
    val shiftUpOutBit: Int = 0,
    val shiftDownOutBit: Int = 0,
    val clutchOutBit: Int = 0,
    val clutchIsTrigger: Boolean = false,
    val clutchTriggerSide: TriggerSide = TriggerSide.LT,
    val manualShiftUp: InputBinding = InputBinding.UNBOUND,
    val manualShiftDown: InputBinding = InputBinding.UNBOUND,
    val manualClutch: InputBinding = InputBinding.UNBOUND,
    val shortcuts: Map<HudShortcutAction, InputBinding> = emptyMap()
) {
    /** Returns missing output binds required before enabling auto-shift (11C, 11H). */
    fun missingForAutoShift(forzaClutchMode: Boolean): List<String> {
        val missing = ArrayList<String>(3)
        if (shiftUpOutBit == 0) missing += OutputAction.SHIFT_UP.label
        if (forzaClutchMode) {
            if (shiftDownOutBit == 0) missing += OutputAction.SHIFT_DOWN.label
            if (!clutchIsTrigger && clutchOutBit == 0) missing += OutputAction.CLUTCH.label
        }
        return missing
    }

    fun canEnableAutoShift(forzaClutchMode: Boolean): Boolean =
        missingForAutoShift(forzaClutchMode).isEmpty()

    /** Returns conflict warnings (11H). */
    fun findConflicts(): List<BindConflict> {
        val out = ArrayList<BindConflict>()
        val gameBits = buildSet {
            if (shiftUpOutBit != 0) add(shiftUpOutBit)
            if (shiftDownOutBit != 0) add(shiftDownOutBit)
            if (!clutchIsTrigger && clutchOutBit != 0) add(clutchOutBit)
            if (manualShiftUp.buttonBit != 0) add(manualShiftUp.buttonBit)
            if (manualShiftDown.buttonBit != 0) add(manualShiftDown.buttonBit)
            if (manualClutch.buttonBit != 0) add(manualClutch.buttonBit)
        }
        if (shiftUpOutBit != 0 && shiftUpOutBit == shiftDownOutBit) {
            out += BindConflict("Shift Up and Shift Down outputs use the same button (${XboxButtonCatalog.labelForBit(shiftUpOutBit)})")
        }
        if (!clutchIsTrigger && clutchOutBit != 0 && (clutchOutBit == shiftUpOutBit || clutchOutBit == shiftDownOutBit)) {
            out += BindConflict("Clutch output shares a button with Shift (${XboxButtonCatalog.labelForBit(clutchOutBit)})")
        }
        val seenShortcuts = HashMap<String, HudShortcutAction>()
        for ((action, bind) in shortcuts) {
            if (!bind.isBound) continue
            val sig = if (bind.buttonBit != 0) "bit:${bind.buttonBit}" else "key:${bind.keyCode}"
            val prev = seenShortcuts[sig]
            if (prev != null) {
                out += BindConflict("${action.label} and ${prev.label} share ${bind.label()}")
            } else {
                seenShortcuts[sig] = action
            }
            if (bind.buttonBit != 0 && bind.buttonBit in gameBits) {
                out += BindConflict("${action.label} (${bind.label()}) is also bound to a game shift/clutch button")
            }
        }
        return out
    }

    /**
     * Applies shift/clutch output bits onto [baseMask] without heap allocation.
     * When [suppressManualShiftDown] is true (during Forza clutch downshift lead), the driver's
     * physical shift-down button bit is stripped until the clutch lead completes.
     */
    fun applyOutputMask(
        baseMask: Int,
        shiftUpActive: Boolean,
        shiftDownActive: Boolean,
        clutchButtonActive: Boolean,
        suppressManualShiftDown: Boolean = false
    ): Int {
        var mask = baseMask
        if (suppressManualShiftDown && manualShiftDown.buttonBit != 0) {
            mask = mask and manualShiftDown.buttonBit.inv()
        }
        if (shiftUpActive && shiftUpOutBit != 0) {
            mask = mask or shiftUpOutBit
        }
        if (shiftDownActive && shiftDownOutBit != 0) {
            mask = mask or shiftDownOutBit
        }
        if (clutchButtonActive && !clutchIsTrigger && clutchOutBit != 0) {
            mask = mask or clutchOutBit
        }
        return mask and GamepadButtons.BTN_XBOX.inv() // never injects Xbox button
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("shiftUpOutBit", shiftUpOutBit)
        put("shiftDownOutBit", shiftDownOutBit)
        put("clutchOutBit", clutchOutBit)
        put("clutchIsTrigger", clutchIsTrigger)
        put("clutchTriggerSide", clutchTriggerSide.name)
        put("manualShiftUp", manualShiftUp.toJson())
        put("manualShiftDown", manualShiftDown.toJson())
        put("manualClutch", manualClutch.toJson())
        val sc = JSONObject()
        for ((action, bind) in shortcuts) {
            if (bind.isBound) sc.put(action.name, bind.toJson())
        }
        put("shortcuts", sc)
    }

    companion object {
        val EMPTY = BindTable()

        /** Official Forza Motorsport default gamepad layout (B / X / LB). Only applied on explicit user tap. */
        fun forzaDefaults(): BindTable = BindTable(
            shiftUpOutBit = GamepadButtons.BTN_B,
            shiftDownOutBit = GamepadButtons.BTN_X,
            clutchOutBit = GamepadButtons.BTN_LB,
            clutchIsTrigger = false,
            manualShiftUp = InputBinding.fromButton(GamepadButtons.BTN_B),
            manualShiftDown = InputBinding.fromButton(GamepadButtons.BTN_X),
            manualClutch = InputBinding.fromButton(GamepadButtons.BTN_LB)
        )

        fun sanitizeOutputBit(bit: Int): Int =
            if (XboxButtonCatalog.isAllowed(bit)) bit else 0

        fun sanitizeInputBinding(binding: InputBinding): InputBinding {
            if ((binding.buttonBit and GamepadButtons.BTN_XBOX) != 0) return InputBinding.UNBOUND
            return binding
        }

        fun fromJson(obj: JSONObject?): BindTable {
            if (obj == null) return EMPTY
            val scMap = LinkedHashMap<HudShortcutAction, InputBinding>()
            obj.optJSONObject("shortcuts")?.let { sc ->
                for (a in HudShortcutAction.entries) {
                    if (sc.has(a.name)) {
                        val b = sanitizeInputBinding(InputBinding.fromJson(sc.optJSONObject(a.name)))
                        if (b.isBound) scMap[a] = b
                    }
                }
            }
            return BindTable(
                shiftUpOutBit = sanitizeOutputBit(obj.optInt("shiftUpOutBit", 0)),
                shiftDownOutBit = sanitizeOutputBit(obj.optInt("shiftDownOutBit", 0)),
                clutchOutBit = sanitizeOutputBit(obj.optInt("clutchOutBit", 0)),
                clutchIsTrigger = obj.optBoolean("clutchIsTrigger", false),
                clutchTriggerSide = runCatching {
                    TriggerSide.valueOf(obj.optString("clutchTriggerSide", TriggerSide.LT.name))
                }.getOrDefault(TriggerSide.LT),
                manualShiftUp = sanitizeInputBinding(InputBinding.fromJson(obj.optJSONObject("manualShiftUp"))),
                manualShiftDown = sanitizeInputBinding(InputBinding.fromJson(obj.optJSONObject("manualShiftDown"))),
                manualClutch = sanitizeInputBinding(InputBinding.fromJson(obj.optJSONObject("manualClutch"))),
                shortcuts = scMap
            )
        }
    }
}

class BindStore {
    private val byGame = HashMap<Int, BindTable>()

    fun get(gameKind: Int): BindTable = byGame[gameKind] ?: BindTable.EMPTY

    fun set(gameKind: Int, table: BindTable) {
        byGame[gameKind] = table
    }

    fun clear(gameKind: Int) {
        byGame.remove(gameKind)
    }

    fun clearAll() = byGame.clear()

    fun toJson(): JSONObject = JSONObject().apply {
        for ((gk, tbl) in byGame) {
            val key = GameProfileStore.gameKey(gk) ?: continue
            put(key, tbl.toJson())
        }
    }

    fun loadFromJson(obj: JSONObject?, mergeOnly: Boolean = false) {
        if (!mergeOnly) byGame.clear()
        if (obj == null) return
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val gk = GameProfileStore.gameKindFromKey(k) ?: continue
            val tObj = obj.optJSONObject(k) ?: continue
            byGame[gk] = BindTable.fromJson(tObj)
        }
    }
}
