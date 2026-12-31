package de.falkloewert.cameraapp.scan

import java.io.File

/** Aggregate counters only. No path, camera poses, images or point coordinates. */
internal class ScanReport {
    var tracked = 0
    var untracked = 0
    var missingDepth = 0
    var repeatedDepth = 0
    var stationary = 0
    var pans = 0
    var steps = 0
    var firstPointMs = -1L
    var firstPhotoMs = -1L
    var surfaceLitMs = -1L

    fun sample(type: CoverageMap.Sample) {
        when (type) {
            CoverageMap.Sample.PAN -> pans++
            CoverageMap.Sample.STEP -> steps++
            else -> Unit
        }
    }

    fun points(count: Int, elapsed: Long) {
        if (count > 0 && firstPointMs < 0) firstPointMs = elapsed
    }

    fun summary(reason: String, elapsed: Long, count: Int, survey: Survey) = listOf(
        "end=$reason durationMs=$elapsed points=$count firstPointMs=$firstPointMs maxOffsetCm=${(survey.furthest * 100).toInt()}",
        "maxSeen=${survey.maxSeen} maxMeasured=${survey.maxMeasured}",
        "tracked=$tracked untracked=$untracked noDepth=$missingDepth repeatedDepth=$repeatedDepth stationary=$stationary",
        "panSamples=$pans stepSamples=$steps firstPhotoMs=$firstPhotoMs surfaceLitMs=$surfaceLitMs",
    ).joinToString("\n", postfix = "\n")

    companion object {
        @Synchronized fun save(root: File, report: String) {
            val dir = File(root, "scan-reports")
            dir.mkdirs()
            File(dir, "${System.currentTimeMillis()}.txt").writeText(report)
            dir.listFiles()?.sortedByDescending { it.name }?.drop(20)?.forEach { it.delete() }
        }
    }
}
