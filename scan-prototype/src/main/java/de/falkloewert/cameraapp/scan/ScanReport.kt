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
    var emptyDepth = 0
    var firstPointMs = -1L
    var panPoints = 0
    var stepPoints = 0

    fun sample(type: RoomMap.Sample, elapsed: Long, valid: Boolean, added: Int) {
        if (!valid) emptyDepth++
        if (added > 0 && firstPointMs < 0) firstPointMs = elapsed
        when (type) {
            RoomMap.Sample.PAN -> { pans++; panPoints += added }
            RoomMap.Sample.STEP -> { steps++; stepPoints += added }
            else -> Unit
        }
    }

    fun summary(reason: String, elapsed: Long, count: Int, survey: Survey) = listOf(
        "end=$reason durationMs=$elapsed points=$count firstPointMs=$firstPointMs maxOffsetCm=${(survey.furthest * 100).toInt()}",
        "maxSeen=${survey.maxSeen} maxMeasured=${survey.maxMeasured}",
        "tracked=$tracked untracked=$untracked noDepth=$missingDepth repeatedDepth=$repeatedDepth stationary=$stationary",
        "panSamples=$pans stepSamples=$steps invalidSamples=$emptyDepth panPoints=$panPoints stepPoints=$stepPoints",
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
