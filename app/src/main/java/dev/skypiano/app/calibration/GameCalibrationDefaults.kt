package dev.skypiano.app.calibration

/** Initial editing geometry for landscape, projected independently on both screen axes. */
internal object GameCalibrationDefaults {
    // A generic starting area. Users align the grid with their own instrument before saving.
    private val areaFractions = ActiveArea(0.20f, 0.15f, 0.80f, 0.80f)

    fun editorDraft(
        stored: CalibrationProfile?,
        id: String,
        width: Int,
        height: Int,
        density: Int,
        orientation: ScreenOrientation,
        nowMs: Long
    ): CalibrationProfile {
        if (stored != null && stored.id == id &&
            CalibrationMapper.matchesScreen(stored, width, height, orientation)
        ) return stored

        return reset(CalibrationMapper.createDefaultProfile(
            id, "光遇乐器校准", width, height, density, orientation, nowMs
        ))
    }

    fun reset(profile: CalibrationProfile): CalibrationProfile {
        if (profile.orientation != ScreenOrientation.LANDSCAPE) return CalibrationMapper.resetAll(profile)

        val width = profile.screenWidthPx
        val height = profile.screenHeightPx
        return profile.copy(
            activeArea = ActiveArea(
                areaFractions.left * width,
                areaFractions.top * height,
                areaFractions.right * width,
                areaFractions.bottom * height
            ),
            basePoints = CalibrationMapper.generateGrid(),
            keyOffsets = List(KEY_COUNT) { NormalizedPoint(0f, 0f) }
        )
    }
}
