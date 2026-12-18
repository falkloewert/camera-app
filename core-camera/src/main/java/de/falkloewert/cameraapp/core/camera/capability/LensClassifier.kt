package de.falkloewert.cameraapp.core.camera.capability

/**
 * A physical lens as reported by Camera2 before classification. [sensorDiagonalMm] (from
 * SENSOR_INFO_PHYSICAL_SIZE) turns the focal length into a field of view: the Pixel 9 Pro's tele has
 * 2.6 times the main focal length but sits on a smaller sensor and zooms 5x.
 */
data class RawLens(val physicalId: String, val focalLengthMm: Float, val sensorDiagonalMm: Float? = null)

/** Uses focal length per sensor diagonal when all lenses report their size, otherwise just focal length. */
object LensClassifier {

    fun relativeZoom(focalLengthMm: Float, referenceFocalMm: Float): Float {
        if (focalLengthMm <= 0f || referenceFocalMm <= 0f) return 1f
        return focalLengthMm / referenceFocalMm
    }

    fun classify(relativeZoom: Float): LensKind = when {
        relativeZoom < 0.75f -> LensKind.ULTRA_WIDE
        relativeZoom <= 1.6f -> LensKind.MAIN
        else -> LensKind.TELE
    }

    /**
     * Sorts by effective magnification and rates each lens against [reference], the logical camera at 1x
     * (the main lens): [PhysicalLens.relativeZoom] is the lens's own magnification. The kind belongs to the
     * sensor: the Pixel 9 Pro reports each sensor twice, full and as 2x in-sensor crop with the same focal
     * length, so the crop of the ultra wide (about 1x) is still an ultra wide. Without a reference it is the
     * middle of the distinct sensor magnifications (typically [UW, Main, Tele]), the second of two, else the
     * only one.
     * ponytail: two-lens devices without a wide lens and without a reference misread the shorter one as
     * main; revisit if such a device shows up in the field.
     */
    fun classifyAll(lenses: List<RawLens>, reference: RawLens? = null): List<PhysicalLens> {
        // Never mix focalLength/sensorDiagonal ratios with raw focal lengths in mm when only some lenses report a sensor size.
        val useSensorSize = lenses.all { (it.sensorDiagonalMm ?: 0f) > 0f } &&
            (reference == null || (reference.sensorDiagonalMm ?: 0f) > 0f)
        fun RawLens.effectiveMag(): Float = if (useSensorSize) focalLengthMm / sensorDiagonalMm!! else focalLengthMm

        val sorted = lenses.sortedBy { it.effectiveMag() }
        // Widest view per focal length = the full sensor.
        val sensorLevel = sorted.groupBy { it.focalLengthMm }.mapValues { (_, same) -> same.minOf { it.effectiveMag() } }
        val levels = sensorLevel.values.sorted()
        val base = reference?.effectiveMag()?.takeIf { it > 0f } ?: when (levels.size) {
            0 -> 1f
            1 -> levels[0]
            else -> levels[1]
        }
        return sorted.map {
            val ratio = relativeZoom(it.effectiveMag(), base)
            val sensorRatio = relativeZoom(sensorLevel.getValue(it.focalLengthMm), base)
            PhysicalLens(it.physicalId, it.focalLengthMm, ratio, classify(sensorRatio))
        }
    }
}
