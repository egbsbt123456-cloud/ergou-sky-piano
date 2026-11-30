package dev.skypiano.app.touch

internal data class ControlsWindow(val id: Int, val application: Boolean)

/** An active root may supplement an incomplete window list for user-opened controls. */
internal fun acceptsControlsActiveRoot(
    rootId: Int,
    focused: List<ControlsWindow>,
    active: List<ControlsWindow>,
    windowListIsEmpty: Boolean
): Boolean {
    if (rootId < 0 || focused.size > 1) return false
    val knownFocus = focused.firstOrNull()
    if (knownFocus != null) {
        if (!knownFocus.application) return false
        if (knownFocus.id >= 0) return knownFocus.id == rootId
    }
    if (active.size > 1) return false
    val knownActive = active.firstOrNull()
    return when {
        knownActive != null -> knownActive.application && (knownActive.id < 0 || knownActive.id == rootId)
        knownFocus != null -> true
        else -> windowListIsEmpty
    }
}
