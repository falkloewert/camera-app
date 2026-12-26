package de.falkloewert.cameraapp.core.media.filmchen

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmchenMediaRowsTest {
    private val prefix = "Movies/Falks Kamera/Filmchen/"

    private fun video(durationMs: Long?, probe: () -> Long = { error("must not probe") }) =
        clipOfRow(prefix, "${prefix}2026-12-07/", "content://v/1", 1_700_000_000, durationMs, photo = false, probe = probe)

    @Test fun aVideoKeepsItsDurationFromTheMediaStore() {
        assertEquals(5_000L, video(5_000)?.durationMs)
    }

    @Test fun aVideoWithoutADurationIsProbed() {
        assertEquals(7_000L, video(null) { 7_000 }?.durationMs)
        assertEquals(7_000L, video(0) { 7_000 }?.durationMs)
    }

    @Test fun aPhotoHasNoDuration() {
        val photo = clipOfRow("Pictures/A/Filmchen/", "Pictures/A/Filmchen/x/", "content://p/1", 1, null, photo = true) { error("must not probe") }
        assertEquals(0L, photo?.durationMs)
        assertTrue(photo!!.photo)
    }

    @Test fun onlyDirectSubfoldersOfTheFilmchenRootCount() {
        assertEquals("2026-12-07", video(1)?.folder)
        assertEquals("2026-12-07", folderOfPath(prefix, "${prefix}2026-12-07"))
        assertNull(folderOfPath(prefix, "${prefix}a/b/"))
        assertNull(folderOfPath(prefix, prefix))
        assertNull(folderOfPath(prefix, "Movies/FalksXKamera/Filmchen/a/"))
        assertNull(folderOfPath(prefix, null))
    }

    /** Else deleting a Filmchen leaves its clips behind once the album has another name, and restoring leaves them in the trash. */
    @Test fun aFilmchenFolderCountsInAnyAlbum() {
        assertTrue(inFilmchenFolder("Movies/Falks Kamera/Filmchen/2026-12-07/"))
        assertTrue(inFilmchenFolder("Pictures/Falks Kamera Dev/Filmchen/2026-12-07 (2)"))
        assertFalse(inFilmchenFolder("Movies/Falks Kamera/"))
        assertFalse(inFilmchenFolder("Movies/Falks Kamera/Filmchen/"))
        assertFalse(inFilmchenFolder("Movies/Falks Kamera/Filmchen/a/b/"))
        assertFalse(inFilmchenFolder("Movies/Falks Kamera/Schnitt-Apps/Filmchen/"))
        assertFalse(inFilmchenFolder(null))
    }

    @Test fun externalMediaStoreAllowlistRejectsPickerAndDocumentUris() {
        assertTrue(isExternalMediaStoreUri("content://media/external/video/media/42"))
        assertTrue(isExternalMediaStoreUri("content://media/external_primary/images/media/7"))
        assertEquals(
            "content://media/external/video/media" to 42L,
            parseExternalMediaCollection("content://media/external/video/media/42?foo=1"),
        )
        assertFalse(isExternalMediaStoreUri("content://media/picker/0/x/7"))
        assertFalse(isExternalMediaStoreUri("content://media/picker_get_content/0/com.android.providers.media.photopicker/media/12"))
        assertFalse(isExternalMediaStoreUri("content://com.android.providers.media.documents/document/video%3A42"))
        assertFalse(isExternalMediaStoreUri("content://media/internal/images/media/4"))
        assertFalse(isExternalMediaStoreUri("content://media/external/video/media"))
    }

    @Test
    fun aClipPickedFromTheGalleryIsTheSameMediumAsItsRow() {
        val row = "content://media/external/images/media/12"
        assertTrue(isSameMedium(row, row))
        assertTrue(isSameMedium("content://media/picker/0/com.android.providers.media.photopicker/media/12", row))
        assertTrue(isSameMedium("content://media/picker_get_content/0/com.android.providers.media.photopicker/media/12", row))
        assertFalse(isSameMedium("content://media/picker/0/com.android.providers.media.photopicker/media/112", row))
        assertFalse("from the cloud, an id of its own", isSameMedium("content://media/picker/0/com.example.cloud/media/12", row))
        assertFalse(isSameMedium("content://media/external/images/media/13", row))
    }

    @Test fun classifyMissingDistinguishesAllFiveCauses() {
        val trashed = "content://media/external/video/media/1"
        val unreadable = "content://media/external/video/media/2"
        val absent = "content://media/external/images/media/3"
        val picker = "content://media/picker_get_content/0/x/4"
        val queried = mapOf(trashed to true, unreadable to false)

        val withPerm = classifyMissing(listOf(trashed, unreadable, absent, picker), queried, canSeeEarlierInstalls = true)
        assertEquals(MissingClipCause.IN_TRASH, withPerm[trashed])
        assertEquals(MissingClipCause.UNREADABLE, withPerm[unreadable])
        assertEquals(MissingClipCause.PERMANENTLY_GONE, withPerm[absent])
        assertEquals(MissingClipCause.PICKER_IMPORT, withPerm[picker])

        // Without read permission, an absent MediaStore row is never marked permanently gone.
        val withoutPerm = classifyMissing(listOf(trashed, unreadable, absent, picker), queried, canSeeEarlierInstalls = false)
        assertEquals(MissingClipCause.IN_TRASH, withoutPerm[trashed])
        assertEquals(MissingClipCause.UNREADABLE, withoutPerm[unreadable])
        assertEquals(MissingClipCause.NEEDS_PERMISSION, withoutPerm[absent])
        assertEquals(MissingClipCause.PICKER_IMPORT, withoutPerm[picker])
    }

    @Test fun multiClipRestoreHandlesAlreadyActiveAndGoneAndDuplicateAndUpdateZero() = runBlocking {
        val active = "content://media/external/video/media/1"
        val ownTrashed = "content://media/external/video/media/2"
        val foreignTrashed = "content://media/external/images/media/3"
        val zeroUpdateTrashed = "content://media/external/video/media/4"
        val gone = "content://media/external/video/media/5"
        val picker = "content://media/picker/0/x/6"

        val updated = mutableListOf<String>()
        val consentBatches = mutableListOf<List<String>>()
        val result = executeTrashTransition(
            uris = listOf(active, ownTrashed, ownTrashed, foreignTrashed, zeroUpdateTrashed, gone, picker),
            trashed = false,
            ask = true,
            queriedTrashed = mapOf(
                active to false,
                ownTrashed to true,
                foreignTrashed to true,
                zeroUpdateTrashed to true,
            ),
            canSeeEarlierInstalls = true,
            directUpdate = { uri ->
                updated += uri
                when (uri) {
                    ownTrashed -> DirectTrashUpdate.DONE
                    foreignTrashed -> DirectTrashUpdate.NEEDS_CONSENT
                    zeroUpdateTrashed -> DirectTrashUpdate.ZERO
                    else -> DirectTrashUpdate.UNSUPPORTED
                }
            },
            batchConsent = { batch ->
                consentBatches += batch
                batch
            },
        )

        // Already-active clip is never passed to update or consent; duplicates are collapsed; gone & picker never poison consent.
        assertEquals(listOf(ownTrashed, foreignTrashed, zeroUpdateTrashed), updated)
        assertEquals(listOf(listOf(foreignTrashed, zeroUpdateTrashed)), consentBatches)
        assertEquals(listOf(active, ownTrashed, foreignTrashed, zeroUpdateTrashed), result)
    }

    @Test fun cancelledConsentReturnsOnlyDirectlyRestoredClips() = runBlocking {
        val ownTrashed = "content://media/external/video/media/1"
        val foreignTrashed = "content://media/external/video/media/2"

        val result = executeTrashTransition(
            uris = listOf(ownTrashed, foreignTrashed),
            trashed = false,
            ask = true,
            queriedTrashed = mapOf(ownTrashed to true, foreignTrashed to true),
            canSeeEarlierInstalls = true,
            directUpdate = { if (it == ownTrashed) DirectTrashUpdate.DONE else DirectTrashUpdate.NEEDS_CONSENT },
            batchConsent = { emptyList() },
        )

        assertEquals(listOf(ownTrashed), result)
    }
}
