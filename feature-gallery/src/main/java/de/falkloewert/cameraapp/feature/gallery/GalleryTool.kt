package de.falkloewert.cameraapp.feature.gallery

/** Viewer controls outside the camera mode matrix. */
enum class GalleryTool(val label: String, val place: String, val visible: String) {
    PREVIOUS_FRAME("Voriges Bild", "Links neben dem Zeitschieber", "Videos im Betrachter"),
    NEXT_FRAME("Nächstes Bild", "Rechts neben dem Zeitschieber", "Videos im Betrachter"),
    SLO_RANGE("Zeitlupen-Bereich", "Über der Zeitleiste", "Eigene Zeitlupe außerhalb von Projekten und Papierkorb"),
    SLO_SHARE_ORIGINAL("Original teilen", "⋮", "Bei eigener Zeitlupe mit eingestelltem Bereich"),
}
