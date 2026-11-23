package de.falkloewert.cameraapp.core.camera.capability

/** A physical lens as reported by Camera2 before classification. */
data class RawLens(val physicalId: String, val focalLengthMm: Float)

/** Lens classification from focal lengths only, taken over from the :spike scanner. */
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
     * Sorts by focal length and rates each lens against the reference. Reference is the middle
     * lens of three or more (typically [UW, Main, Tele]), the second of two, else the only one.
     * ponytail: two-lens devices without a wide lens misread the shorter one as main; revisit if
     * such a device shows up in the field.
     */
    fun classifyAll(lenses: List<RawLens>): List<PhysicalLens> {
        val sorted = lenses.sortedBy { it.focalLengthMm }
        val reference = when (sorted.size) {
            0 -> 1f
            1 -> sorted[0].focalLengthMm
            else -> sorted[1].focalLengthMm
        }
        return sorted.map {
            val ratio = relativeZoom(it.focalLengthMm, reference)
            PhysicalLens(it.physicalId, it.focalLengthMm, ratio, classify(ratio))
        }
    }
}
