package com.patronhubdevs.intelligenthdr.camera.capture

/** The manual Camera2 options currently wanted. A null field means "leave it to the camera's automatic mode". */
data class ManualOptionState(val exposure: Pair<Long, Int>?, val focusDiopters: Float?, val awbMode: Int?) {
    val isAutomatic: Boolean get() = exposure == null && focusDiopters == null && awbMode == null
}

sealed interface OptionAction {
    /** Nothing to send to the camera. */
    data object None : OptionAction
    /** Remove previously applied options (return to automatic). */
    data object Clear : OptionAction
    data class Set(val state: ManualOptionState) : OptionAction
}

/**
 * Decides what to send to the camera for a manual state. The important rule: with an all-automatic state and nothing previously
 * applied, send NOTHING. Sending a needless clear on bind made the app wait on a camera future that could not complete yet
 * (observed on a real device) and left the shutter disabled.
 */
object ManualOptionPlanner {
    fun decide(state: ManualOptionState, appliedBefore: Boolean): OptionAction = when {
        !state.isAutomatic -> OptionAction.Set(state)
        appliedBefore -> OptionAction.Clear
        else -> OptionAction.None
    }

    /** A bracket frame's exposure temporarily overrides the user's manual exposure. */
    fun effectiveExposure(user: Pair<Long, Int>?, bracket: Pair<Long, Int>?): Pair<Long, Int>? = bracket ?: user
}
