package de.falkloewert.cameraapp.feature.gallery

/** Viewer controls outside the camera mode matrix. */
enum class GalleryTool(val label: String, val place: String, val visible: String) {
    SLO_RANGE("Zeitlupen-Bereich", "Über der Zeitleiste", "Eigene Zeitlupe außerhalb von Projekten und Papierkorb"),
    SLO_COPY("Kopie speichern", "⋮", "Bei eigener Zeitlupe mit Bereichsgriffen"),
    SLO_SHARE_ORIGINAL("Original teilen", "⋮", "Bei eigener Zeitlupe mit eingestelltem Bereich"),
}
