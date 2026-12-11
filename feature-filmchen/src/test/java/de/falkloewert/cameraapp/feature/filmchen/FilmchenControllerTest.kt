package de.falkloewert.cameraapp.feature.filmchen

import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.media.filmchen.ExportRecord
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenStore
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenTarget
import de.falkloewert.cameraapp.core.media.filmchen.ScannedClip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class FilmchenControllerTest {

    @get:Rule
    val dir = TemporaryFolder()

    /** 2026-12-07 10:00 UTC. */
    private var now = LocalDate.of(2026, 12, 7).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private class FakeMedia : FilmchenMedia {
        val onDisk = mutableListOf<ScannedClip>()
        val trashed = mutableSetOf<String>()
        var failTrash = false
        /** Trashes this many clips of a call, then throws (the media store going away midway). */
        var trashOnlyFirst: Int? = null
        var failMove = false
        var failScan = false
        /** Clips the system refuses to move in or out of the trash (not ours any more), counted as not done. */
        val refused = mutableSetOf<String>()
        val movedOut = mutableListOf<String>()
        override suspend fun scan() = onDisk.filter { it.uri !in trashed }

        /** Like the media store's: trashed clips stay in their folder, only the normal scan hides them. */
        override suspend fun clipsIn(folder: String): Set<String> {
            check(!failScan) { "media store gone" }
            return onDisk.filter { it.folder == folder }.mapTo(HashSet()) { it.uri }
        }

        override suspend fun moveToAlbum(uri: String, photo: Boolean): Boolean {
            if (failMove) return false
            // Leaves the Filmchen folder: the scan does not see it there any more.
            movedOut += uri
            onDisk.removeAll { it.uri == uri }
            return true
        }

        override suspend fun setTrashed(uris: List<String>, trashed: Boolean): Int {
            check(!failTrash) { "media store gone" }
            trashOnlyFirst?.let { n ->
                if (trashed) this.trashed += uris.take(n) else this.trashed -= uris.take(n).toSet()
                trashOnlyFirst = null
                error("media store gone midway")
            }
            val done = uris - refused
            if (trashed) this.trashed += done else this.trashed -= done.toSet()
            return done.size
        }
    }

    private val media = FakeMedia()
    private val engine = FakeCameraEngine(
        FakeCameraEngine.DEFAULT_CAPABILITIES.copy(supportsDual = true),
        initialState = CameraUiState(binding = BindingStatus.BOUND, mode = CaptureMode.VIDEO),
    )

    /** Runs on backgroundScope, which runCurrent advances (advanceUntilIdle ignores background work). */
    private fun TestScope.controller(scope: CoroutineScope = backgroundScope) =
        FilmchenController(
            engine,
            FilmchenStore(dir.root),
            media,
            scope,
            io = StandardTestDispatcher(testScheduler),
            now = { now },
            zone = ZoneOffset.UTC,
        ).also {
            it.start()
            runCurrent()
        }

    /** One clip like the real engine: saved into the folder it read at the start. */
    private fun TestScope.record(): String {
        engine.dispatch(CameraAction.StartRecording)
        runCurrent()
        val folder = engine.state.value.captureFolder
        engine.dispatch(CameraAction.StopRecording)
        val uri = (engine.state.value.lastResult as CameraResult.Saved).uri
        if (folder != null) media.onDisk += ScannedClip(uri, folder.substringAfterLast('/'), now, 2000)
        runCurrent()
        return uri
    }

    @Test
    fun aNewFilmchenStartsWithItsFirstClipAndKeepsTheNextOnes() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        assertEquals("Filmchen/2026-12-07", engine.state.value.captureFolder)
        assertTrue(filmchen.state.value.all.isEmpty())

        val first = record()
        val second = record()

        val all = filmchen.state.value.all
        assertEquals(1, all.size)
        assertEquals(listOf(first, second), all.single().clips.map { it.uri })
        assertEquals("2026-12-07", filmchen.state.value.target.folder)
        assertEquals(4000L, all.single().totalDurationMs)
        assertEquals(all.single(), filmchen.filmchenOf(second))
    }

    @Test
    fun offSavesVideosNormallyAndKeepsThePreviousChoice() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        filmchen.turnOff()
        runCurrent()
        assertNull(engine.state.value.captureFolder)

        val normal = record()

        assertEquals(1, filmchen.state.value.all.single().clips.size)
        assertNull(filmchen.filmchenOf(normal))
        assertEquals("2026-12-07", filmchen.state.value.target.folder)
        assertFalse(filmchen.state.value.target.enabled)
    }

    @Test
    fun theTargetSurvivesARestart() = runTest {
        controller().chooseNew()
        runCurrent()
        record()

        engine.dispatch(CameraAction.SetCaptureFolder(null))
        val restarted = controller()

        assertEquals("Filmchen/2026-12-07", engine.state.value.captureFolder)
        assertEquals(1, restarted.state.value.active?.clips?.size)
    }

    @Test
    fun aSecondNewFilmchenOnTheSameDayGetsItsOwnFolder() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        filmchen.chooseNew()
        runCurrent()

        assertEquals("Filmchen/2026-12-07 (2)", engine.state.value.captureFolder)
        record()
        assertEquals(listOf(1, 2), filmchen.state.value.all.map { it.dayIndex }.sorted())
    }

    @Test
    fun clipsOfARecordingTheAppDidNotAddArePickedUpAtStart() = runTest {
        media.onDisk += ScannedClip("content://media/7", "2026-12-06", now - 1000, 1500)
        media.onDisk += ScannedClip("content://media/5", "2026-12-06", now - 5000, 1500)

        val filmchen = controller()

        val found = filmchen.state.value.all.single()
        assertEquals("2026-12-06", found.folder)
        assertEquals(listOf("content://media/5", "content://media/7"), found.clips.map { it.uri })
    }

    @Test
    fun deletingTrashesTheClipsAndRestoringBringsThemBack() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val clip = record()

        filmchen.delete("2026-12-07")
        runCurrent()

        assertTrue(clip in media.trashed)
        assertEquals(listOf("2026-12-07"), filmchen.state.value.trash.map { it.folder })
        assertTrue(filmchen.state.value.open.isEmpty())
        // The next clip starts a new Filmchen instead of filling the deleted one.
        assertNull(filmchen.state.value.target.folder)
        assertNull(filmchen.filmchenOf(clip))

        filmchen.restore("2026-12-07")
        runCurrent()

        assertFalse(clip in media.trashed)
        assertEquals(listOf("2026-12-07"), filmchen.state.value.open.map { it.folder })
    }

    @Test
    fun restoringBesideOneOfTheSameNameAddsANumber() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        filmchen.rename("2026-12-07", "Test")
        filmchen.delete("2026-12-07")
        runCurrent()
        filmchen.chooseNew()
        runCurrent()
        record()
        filmchen.rename("2026-12-07 (2)", "test")
        runCurrent()

        filmchen.restore("2026-12-07")
        runCurrent()

        // The gallery ignores case, so "test" takes "Test" too.
        assertEquals(setOf("Test (2)", "test"), filmchen.state.value.open.map { it.customName }.toSet())
    }

    @Test
    fun renamingToANameAnotherHasAddsANumber() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        filmchen.chooseNew()
        runCurrent()
        record()
        filmchen.rename("2026-12-07", "Urlaub")
        filmchen.rename("2026-12-07 (2)", "urlaub")
        runCurrent()
        assertEquals("urlaub (2)", filmchen.state.value.all.first { it.folder == "2026-12-07 (2)" }.customName)

        // Its own name again stays as it is.
        filmchen.rename("2026-12-07", "Urlaub")
        runCurrent()
        assertEquals("Urlaub", filmchen.state.value.all.first { it.folder == "2026-12-07" }.customName)
    }

    @Test
    fun theTrashEmptiesAfterThirtyDays() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        filmchen.delete("2026-12-07")
        runCurrent()

        now += TimeUnit.DAYS.toMillis(31)
        val later = controller()

        assertTrue(later.state.value.all.isEmpty())
    }

    @Test
    fun renamingNamesItAndABlankNameGoesBackToTheDate() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()

        val before = filmchen.state.value.all.single().updatedAt
        now += 60_000
        filmchen.rename("2026-12-07", "  Urlaub ")
        runCurrent()
        assertEquals("Urlaub", filmchen.state.value.all.single().customName)
        // Renaming does not move it up in the lists.
        assertEquals(before, filmchen.state.value.all.single().updatedAt)

        filmchen.rename("2026-12-07", " ")
        runCurrent()
        assertNull(filmchen.state.value.all.single().customName)
        assertEquals("Dec 7", FilmchenLabels.name(filmchen.state.value.all.single(), { "Dec ${it.dayOfMonth}" }, ZoneOffset.UTC))
    }

    @Test
    fun slowMotionAndTimeLapseGoIntoTheFilmchenLikeVideos() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()

        val clips = listOf(CaptureMode.SLOW_MOTION, CaptureMode.TIME_LAPSE).map { mode ->
            engine.dispatch(CameraAction.SelectMode(mode))
            runCurrent()
            engine.dispatch(CameraAction.StartRecording)
            runCurrent()
            assertEquals("2026-12-07", filmchen.state.value.recordingInto)
            engine.dispatch(CameraAction.StopRecording)
            val uri = (engine.state.value.lastResult as CameraResult.Saved).uri
            runCurrent()
            uri
        }

        assertEquals(clips, filmchen.state.value.all.single().clips.map { it.uri })
    }

    @Test
    fun photosAndDualPhotosGoIntoTheFilmchenAndStandThreeSeconds() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val clip = record()
        engine.dispatch(CameraAction.SelectMode(CaptureMode.PHOTO))
        runCurrent()
        assertEquals("Filmchen/2026-12-07", engine.state.value.captureFolder)

        // The scan has not seen the photos yet (the media store lags): they still join as photos.
        val photos = listOf(false, true).map { dual ->
            engine.dispatch(CameraAction.SetDual(dual))
            runCurrent()
            assertEquals(dual, engine.state.value.dual)
            engine.dispatch(CameraAction.CapturePhoto)
            val saved = engine.state.value.lastResult as CameraResult.Saved
            assertEquals("Filmchen/2026-12-07", saved.subfolder)
            runCurrent()
            saved.uri
        }

        val pieces = filmchen.state.value.all.single().clips
        assertEquals(listOf(clip) + photos, pieces.map { it.uri })
        assertEquals(listOf(false, true, true), pieces.map { it.photo })
        assertEquals(listOf(2000L, 3000L, 3000L), pieces.map { it.lengthMs })
        assertEquals(pieces.map { it.uri }, filmchen.state.value.all.single().ownRecordings)
    }

    @Test
    fun aPhotoWhileOffStaysOutOfTheFilmchen() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        filmchen.turnOff()
        engine.dispatch(CameraAction.SelectMode(CaptureMode.PHOTO))
        runCurrent()

        engine.dispatch(CameraAction.CapturePhoto)
        val saved = engine.state.value.lastResult as CameraResult.Saved
        runCurrent()

        assertNull(saved.subfolder)
        assertNull(filmchen.filmchenOf(saved.uri))
        assertEquals(1, filmchen.state.value.all.single().clips.size)
    }

    @Test
    fun aNewFilmchenWhoseFirstClipTheAppDidNotAddStaysTheTarget() = runTest {
        FilmchenStore(dir.root).saveTarget(FilmchenTarget(enabled = true))
        media.onDisk += ScannedClip("content://media/9", "2026-12-07", now - 1000, 1500)

        val filmchen = controller()

        assertEquals("2026-12-07", filmchen.state.value.target.folder)
        assertEquals("Filmchen/2026-12-07", engine.state.value.captureFolder)
    }

    @Test
    fun aCorruptManifestIsKeptAsideWhileTheClipsComeBackAsAFilmchen() {
        runTest {
            val store = FilmchenStore(dir.root)
            File(dir.root, "2026-12-06.json").writeText("{ broken")
            media.onDisk += ScannedClip("content://media/3", "2026-12-06", now - 1000, 1500)

            val filmchen = controller()

            assertEquals(listOf("content://media/3"), filmchen.state.value.all.single().clips.map { it.uri })
            assertEquals(listOf("2026-12-06"), store.loadAll().map { it.folder })
            assertEquals(1, dir.root.list().orEmpty().count { it.startsWith("2026-12-06.json.") && it.endsWith(".broken") })
        }
    }

    @Test
    fun aFailingChangeKeepsTheStateInsteadOfCrashing() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        media.failTrash = true

        filmchen.delete("2026-12-07")
        runCurrent()

        assertEquals(listOf("2026-12-07"), filmchen.state.value.open.map { it.folder })
        filmchen.rename("2026-12-07", "Noch da")
        runCurrent()
        assertEquals("Noch da", filmchen.state.value.all.single().customName)
    }

    @Test
    fun aClipTheSystemKeepsInTheTrashFailsTheRestoreAndLeavesTheFilmchenInTheTrash() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val second = record()
        filmchen.delete("2026-12-07")
        runCurrent()
        media.refused += second
        val failed = Failed()

        filmchen.restore("2026-12-07", failed.callback)
        runCurrent()

        // Restored as open, the refused clip would be emptied from the trash unnoticed.
        assertEquals(1, failed.count)
        assertEquals(setOf(first, second), media.trashed)
        assertTrue(filmchen.state.value.open.isEmpty())
    }

    @Test
    fun aFailedDeleteKeepsTheTargetOnDiskToo() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        media.failTrash = true

        filmchen.delete("2026-12-07")
        runCurrent()

        // Else the next start records into a new Filmchen while the screen still shows this one as the target.
        assertEquals("2026-12-07", filmchen.state.value.target.folder)
        assertEquals("2026-12-07", FilmchenStore(dir.root).loadTarget().folder)
    }

    @Test
    fun theEditorSavesOnlyOverTheStateItStartedFrom() = runTest {
        val filmchen = controller()
        assertTrue(filmchen.state.value.scanned)
        filmchen.chooseNew()
        runCurrent()
        record()
        record()
        val shown = filmchen.state.value.all.single()
        assertEquals(listOf("p1", "p2"), shown.clips.map { it.id })

        val cut = FilmchenEdit.split(shown, "p1", 1000)!!
        var conflicts = 0
        filmchen.replace(shown, cut) { conflicts++ }
        // A second save builds on the first one, queued in order.
        val muted = FilmchenEdit.setMuted(cut, "p3", true)
        filmchen.replace(cut, muted) { conflicts++ }
        runCurrent()
        assertEquals(0, conflicts)
        assertTrue(filmchen.state.value.all.single().sameContent(muted))
        assertTrue(FilmchenStore(dir.root).loadAll().single().sameContent(muted))

        // A change from outside (here a new clip) makes the editor's old state stale: nothing is overwritten.
        record()
        var reloaded: Filmchen? = null
        filmchen.replace(muted, FilmchenEdit.remove(muted, "p1")) { conflicts++; reloaded = it }
        runCurrent()
        assertEquals(1, conflicts)
        assertEquals(4, reloaded!!.clips.size)
        assertEquals(4, filmchen.state.value.all.single().clips.size)
    }

    @Test
    fun anExportIsRecordedAndTheEditorKeepsSavingOverIt() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        record()
        // The editor opened before the export: its state has no export.
        val editorState = filmchen.state.value.all.single()
        val film = ExportRecord(now, editorState.exportKey(), listOf("content://media/film1"))
        filmchen.recordExport("2026-12-07", cuts = false, film)
        runCurrent()
        assertEquals(listOf("2026-12-07"), filmchen.state.value.finished.map { it.folder })
        assertTrue(filmchen.state.value.open.isEmpty())

        var conflicts = 0
        val muted = FilmchenEdit.setMuted(editorState, "p1", true)
        filmchen.replace(editorState, muted) { conflicts++ }
        runCurrent()
        assertEquals(0, conflicts)
        val saved = filmchen.state.value.all.single()
        assertEquals(film, saved.film)
        assertEquals(film, FilmchenStore(dir.root).loadAll().single().film)
        // Changed since the export: open again, until the change is undone.
        assertEquals(listOf("2026-12-07"), filmchen.state.value.open.map { it.folder })
        filmchen.replace(muted, editorState) { conflicts++ }
        runCurrent()
        assertEquals(0, conflicts)
        assertTrue(filmchen.state.value.all.single().finished)

        // The clips for editing apps keep the film's record.
        val cuts = ExportRecord(now + 1, editorState.exportKey(), listOf("content://media/c1"))
        filmchen.recordExport("2026-12-07", cuts = true, cuts)
        runCurrent()
        assertEquals(film to cuts, filmchen.state.value.all.single().let { it.film to it.cuts })
    }

    @Test
    fun aFinishedTargetStaysChoosableInTheChipSheetAndRenamingKeepsItFinished() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        val f = filmchen.state.value.all.single()
        filmchen.recordExport(f.folder, cuts = false, ExportRecord(now, f.exportKey(), emptyList()))
        filmchen.rename(f.folder, "Urlaub")
        runCurrent()
        assertTrue(filmchen.state.value.all.single().finished)
        assertTrue(filmchen.state.value.open.isEmpty())
        assertEquals(listOf(f.folder), filmchen.state.value.choices.map { it.folder })
        filmchen.turnOff()
        runCurrent()
        assertTrue(filmchen.state.value.choices.isEmpty())

        // Filming into it again makes it open.
        filmchen.choose(f.folder)
        runCurrent()
        record()
        assertEquals(listOf(f.folder), filmchen.state.value.open.map { it.folder })
    }

    @Test
    fun deletingLeavesImportedGalleryVideosAlone() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val own = record()
        val shown = filmchen.state.value.all.single()
        val gallery = FilmchenClip("content://media/picker/0/x/7", addedAt = now, durationMs = 3000, imported = true)
        filmchen.replace(shown, FilmchenEdit.add(shown, listOf(gallery))) {}
        runCurrent()

        filmchen.delete("2026-12-07")
        runCurrent()

        assertEquals(setOf(own), media.trashed)
        assertEquals(filmchen.state.value.trash.single().folder, "2026-12-07")
    }

    /** What [FilmchenController.delete] or [FilmchenController.restore] reported as failed. */
    private class Failed {
        var count = 0
        val callback: () -> Unit = { count++ }
    }

    @Test
    fun aFailingScanWhileDeletingTellsTheUserAndLeavesTheFilmchenAlone() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val clip = record()
        media.failScan = true
        val failed = Failed()

        filmchen.delete("2026-12-07", failed.callback)
        runCurrent()

        assertEquals(1, failed.count)
        assertTrue(media.trashed.isEmpty())
        assertEquals(listOf("2026-12-07"), filmchen.state.value.open.map { it.folder })
        assertEquals(listOf(clip), filmchen.state.value.open.single().ownRecordings)
        // Nothing was changed, so trying again once the media store is back works.
        media.failScan = false
        filmchen.delete("2026-12-07", failed.callback)
        runCurrent()
        assertEquals(1, failed.count)
        assertEquals(setOf(clip), media.trashed)
    }

    @Test
    fun aFailingMediaStoreWhileRestoringTellsTheUser() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        filmchen.delete("2026-12-07")
        runCurrent()
        media.failScan = true
        val failed = Failed()

        filmchen.restore("2026-12-07", failed.callback)
        runCurrent()

        assertEquals(1, failed.count)
        assertEquals(listOf("2026-12-07"), filmchen.state.value.trash.map { it.folder })
    }

    @Test
    fun restoringBringsBackAllOwnClipsOfANormallyDeletedFilmchen() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val video = record()
        val removedVideo = record()
        val third = record()
        engine.dispatch(CameraAction.SelectMode(CaptureMode.PHOTO))
        runCurrent()
        engine.dispatch(CameraAction.CapturePhoto)
        val photo = (engine.state.value.lastResult as CameraResult.Saved).uri
        media.onDisk += ScannedClip(photo, "2026-12-07", now, 0, photo = true)
        runCurrent()
        val gallery = FilmchenClip("content://media/picker/0/x/7", addedAt = now, durationMs = 3000, imported = true)
        var shown = filmchen.state.value.all.single()
        filmchen.replace(shown, FilmchenEdit.add(shown, listOf(gallery))) {}
        runCurrent()
        // A piece taken out of the film (shelf "Entfernt") still is an own recording.
        shown = filmchen.state.value.all.single()
        filmchen.replace(shown, FilmchenEdit.remove(shown, shown.clips.first { it.uri == removedVideo }.id)) {}
        runCurrent()
        assertEquals(listOf(removedVideo), filmchen.state.value.all.single().removed.map { it.piece.uri })
        filmchen.delete("2026-12-07")
        runCurrent()
        assertEquals(setOf(video, removedVideo, third, photo), media.trashed)

        filmchen.restore("2026-12-07")
        runCurrent()

        assertTrue(media.trashed.isEmpty())
        assertEquals(listOf("2026-12-07"), filmchen.state.value.open.map { it.folder })
    }

    @Test
    fun aManifestThatCannotBeSavedWhileDeletingPutsTheClipsBackOutOfTheTrash() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val clip = record()
        val blocker = File(dir.root, "2026-12-07.json.tmp").also { it.mkdir() }
        val failed = Failed()

        filmchen.delete("2026-12-07", failed.callback)
        runCurrent()

        // Otherwise the system would empty the trash for a Filmchen that still counts as open.
        assertEquals(1, failed.count)
        assertTrue(media.trashed.isEmpty())
        assertEquals(listOf("2026-12-07"), filmchen.state.value.open.map { it.folder })
        blocker.delete()
        filmchen.delete("2026-12-07", failed.callback)
        runCurrent()
        assertEquals(1, failed.count)
        assertEquals(setOf(clip), media.trashed)
    }

    @Test
    fun aMediaStoreFailingMidwayWhileDeletingPutsTheFirstClipsBackOutOfTheTrash() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        record()
        media.trashOnlyFirst = 1
        val failed = Failed()

        filmchen.delete("2026-12-07", failed.callback)
        runCurrent()

        assertEquals(1, failed.count)
        assertTrue(media.trashed.isEmpty())
        assertEquals(listOf("2026-12-07"), filmchen.state.value.open.map { it.folder })
    }

    @Test
    fun aManifestThatCannotBeSavedWhileRestoringPutsTheClipsBackIntoTheTrash() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val clip = record()
        filmchen.delete("2026-12-07")
        runCurrent()
        val blocker = File(dir.root, "2026-12-07.json.tmp").also { it.mkdir() }
        val failed = Failed()

        filmchen.restore("2026-12-07", failed.callback)
        runCurrent()

        assertEquals(1, failed.count)
        assertEquals(setOf(clip), media.trashed)
        assertEquals(listOf("2026-12-07"), filmchen.state.value.trash.map { it.folder })
        blocker.delete()
        filmchen.restore("2026-12-07", failed.callback)
        runCurrent()
        assertEquals(1, failed.count)
        assertTrue(media.trashed.isEmpty())
    }

    @Test
    fun restoringLeavesAClipAloneThatLeftTheFolderAndWasTrashedInTheGallery() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val second = record()
        // The move reaches the album, the manifest save fails: still listed as own, in the album.
        val blocker = File(dir.root, "2026-12-07.json.tmp").also { it.mkdir() }
        filmchen.moveToGallery("2026-12-07", first, Moved().callback)
        runCurrent()
        blocker.delete()
        // The user deletes it in the gallery, then the Filmchen goes to the trash and comes back.
        media.trashed += first
        filmchen.delete("2026-12-07")
        runCurrent()
        assertEquals(setOf(first, second), media.trashed)

        filmchen.restore("2026-12-07")
        runCurrent()

        assertEquals(setOf(first), media.trashed)
        assertEquals(listOf("2026-12-07"), filmchen.state.value.open.map { it.folder })
    }

    /** What [FilmchenController.moveToGallery] reported, null = nothing happened; [done] says whether it called back. */
    private class Moved {
        var done = false
        var outcome: GalleryMove? = null
        val result: Filmchen? get() = (outcome as? GalleryMove.Done)?.filmchen
        val callback: (GalleryMove) -> Unit = { done = true; outcome = it }
    }

    @Test
    fun movingToTheGalleryKeepsThePieceInTheFilmAndTurnsItIntoGalleryMedia() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val second = record()
        val moved = Moved()

        filmchen.moveToGallery("2026-12-07", first, moved.callback)
        runCurrent()

        assertEquals(listOf(first), media.movedOut)
        val f = filmchen.state.value.all.single()
        assertEquals(listOf(first, second), f.clips.map { it.uri })
        assertEquals(listOf(true, false), f.clips.map { it.imported })
        assertEquals(listOf(second), f.ownRecordings)
        assertEquals(f, moved.result)
        assertEquals(now, f.updatedAt)
        // On disk too: a restart reads it the same.
        assertEquals(listOf(true, false), controller().state.value.all.single().clips.map { it.imported })
    }

    @Test
    fun deletingAndRestoringTheFilmchenLeavesAMovedClipInTheGallery() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val second = record()
        filmchen.moveToGallery("2026-12-07", first, Moved().callback)
        runCurrent()

        filmchen.delete("2026-12-07")
        runCurrent()
        assertEquals(setOf(second), media.trashed)

        filmchen.restore("2026-12-07")
        runCurrent()
        assertTrue(media.trashed.isEmpty())
        assertEquals(listOf(true, false), filmchen.state.value.all.single().clips.map { it.imported })
    }

    @Test
    fun theStartsReconcileNeitherLosesNorDoublesAMovedClip() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        record()
        filmchen.moveToGallery("2026-12-07", first, Moved().callback)
        runCurrent()

        val later = controller()
        val third = later.run { engine.dispatch(CameraAction.SetCaptureFolder("Filmchen/2026-12-07")); record() }

        val f = later.state.value.all.single()
        assertEquals(3, f.clips.size)
        assertEquals(1, f.clips.count { it.uri == first })
        assertTrue(f.clips.first { it.uri == first }.imported)
        assertEquals(third, f.clips.last().uri)
    }

    @Test
    fun movingMarksTheRemovedAndSplitPiecesOfTheClipToo() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val shown = filmchen.state.value.all.single()
        val split = FilmchenEdit.split(shown, "p1", 1000)!!
        filmchen.replace(shown, FilmchenEdit.remove(split, "p2")) {}
        runCurrent()

        filmchen.moveToGallery("2026-12-07", first, Moved().callback)
        runCurrent()

        val f = filmchen.state.value.all.single()
        assertTrue(f.clips.single().imported)
        assertTrue(f.removed.single().piece.imported)
        assertTrue(f.ownRecordings.isEmpty())
    }

    @Test
    fun aRefusedMoveChangesNothing() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val before = filmchen.state.value.all.single()
        val moved = Moved()
        media.failMove = true

        filmchen.moveToGallery("2026-12-07", first, moved.callback)
        runCurrent()

        assertTrue(moved.done)
        assertEquals(GalleryMove.Failed, moved.outcome)
        assertEquals(before, filmchen.state.value.all.single())
        assertEquals(listOf(first), before.ownRecordings)
    }

    @Test
    fun aMovedClipWhoseManifestWasNotSavedSurvivesDeletingTheFilmchen() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val second = record()
        // A directory where the store writes its temp file: the save fails after the file has moved.
        val blocker = File(dir.root, "2026-12-07.json.tmp").also { it.mkdir() }
        val failed = Moved()

        filmchen.moveToGallery("2026-12-07", first, failed.callback)
        runCurrent()

        assertEquals(listOf(first), media.movedOut)
        assertTrue(failed.done)
        assertEquals(GalleryMove.NotSaved, failed.outcome)
        // Still listed as an own recording, but it is in the album now: deleting must not trash it.
        assertEquals(listOf(first, second), filmchen.state.value.all.single().ownRecordings)
        blocker.delete()
        filmchen.delete("2026-12-07")
        runCurrent()

        assertEquals(setOf(second), media.trashed)
        assertFalse(filmchen.state.value.trash.isEmpty())
    }

    @Test
    fun movingAgainAfterAFailedSaveSavesTheManifest() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val blocker = File(dir.root, "2026-12-07.json.tmp").also { it.mkdir() }
        filmchen.moveToGallery("2026-12-07", first, Moved().callback)
        runCurrent()
        blocker.delete()
        val again = Moved()

        filmchen.moveToGallery("2026-12-07", first, again.callback)
        runCurrent()

        assertTrue(filmchen.state.value.all.single().clips.single().imported)
        assertEquals(again.result, filmchen.state.value.all.single())
    }

    @Test
    fun galleryMediaAndAlreadyMovedClipsAreNotMovedAgain() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val own = record()
        val shown = filmchen.state.value.all.single()
        val gallery = FilmchenClip("content://media/picker/0/x/7", addedAt = now, durationMs = 3000, imported = true)
        filmchen.replace(shown, FilmchenEdit.add(shown, listOf(gallery))) {}
        runCurrent()
        val picked = Moved()
        val unknown = Moved()
        val again = Moved()

        filmchen.moveToGallery("2026-12-07", gallery.uri, picked.callback)
        filmchen.moveToGallery("2026-12-07", "content://media/external/video/media/999", unknown.callback)
        filmchen.moveToGallery("2026-12-07", own, Moved().callback)
        filmchen.moveToGallery("2026-12-07", own, again.callback)
        runCurrent()

        assertEquals(listOf(own), media.movedOut) // once
        assertNull(picked.result)
        assertNull(unknown.result)
        assertNull(again.result)
        assertTrue(picked.done && unknown.done && again.done)
    }

    @Test
    fun anEditorSaveAfterTheMoveStartsFromTheMovedState() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val before = filmchen.state.value.all.single()
        val moved = Moved()
        filmchen.moveToGallery("2026-12-07", first, moved.callback)
        runCurrent()
        var conflict: Filmchen? = null
        var conflicted = false

        // The editor still on the old state: refused, it reloads from the moved one (the flag is content).
        filmchen.replace(before, FilmchenEdit.setMuted(before, "p1", true)) { conflicted = true; conflict = it }
        runCurrent()
        assertTrue(conflicted)
        assertEquals(moved.result, conflict)
        // From the moved state the save goes through and the flag stays.
        val next = FilmchenEdit.setMuted(moved.result!!, "p1", true)
        filmchen.replace(moved.result!!, next) {}
        runCurrent()
        assertTrue(filmchen.state.value.all.single().clips.single().let { it.muted && it.imported })
    }

    @Test
    fun aClipRemovedFromTheFilmIsNotAddedAgainAtTheNextStart() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        record()
        val shown = filmchen.state.value.all.single()
        filmchen.replace(shown, FilmchenEdit.remove(shown, "p1")) {}
        runCurrent()

        val later = controller()

        val f = later.state.value.all.single()
        assertEquals(listOf("p2"), f.clips.map { it.id })
        assertEquals(listOf("p1"), f.removed.map { it.piece.id })
        assertTrue(later.filmchenOf(f.removed.single().piece.uri) != null)
    }

    @Test
    fun labels() {
        assertEquals("0:05", FilmchenLabels.duration(5_400))
        assertEquals("12:03", FilmchenLabels.duration(723_000))
        assertEquals("1:00:00", FilmchenLabels.duration(3_600_000))
        assertEquals("0:07,50", FilmchenLabels.precise(7_504))
        assertEquals("0:00,00", FilmchenLabels.precise(-3))
        val day = TimeUnit.DAYS.toMillis(1)
        assertEquals(30, FilmchenLabels.daysLeft(0, 0))
        assertEquals(30, FilmchenLabels.daysLeft(0, 1))
        assertEquals(1, FilmchenLabels.daysLeft(0, 29 * day + 1))
        assertEquals(0, FilmchenLabels.daysLeft(0, 30 * day))
        assertEquals("Dec 7 (2)", FilmchenLabels.pendingName("2026-12-07 (2)") { "Dec ${it.dayOfMonth}" })
        assertNull(FilmchenLabels.pendingName("Urlaub") { "x" })
    }

    @Test
    fun aLongPasteIsCutWithoutTouchingTheOldName() {
        val old = TextFieldValue("Urlaub", TextRange(0))
        val pasted = TextFieldValue("x".repeat(70) + "Urlaub", TextRange(70))
        val limited = limitName(old, pasted, 60)
        assertEquals("x".repeat(54) + "Urlaub", limited.text)
        assertEquals(TextRange(54), limited.selection)

        // A longer name from an own folder keeps its length and loses nothing when one character is typed.
        val long = "a".repeat(80)
        val typed = TextFieldValue(long.substring(0, 40) + "b" + long.substring(40), TextRange(41))
        assertEquals(long, limitName(TextFieldValue(long, TextRange(40)), typed, 60).text)

        // Never half an emoji.
        val emoji = TextFieldValue("a".repeat(59) + "\uD83C\uDFAC", TextRange(61))
        assertEquals("a".repeat(59), limitName(TextFieldValue("a".repeat(59), TextRange(59)), emoji, 60).text)
    }

    @Test
    fun aNewFilmchenChosenBeforeMidnightKeepsTheDayOfItsFolder() {
        val firstClipAfterMidnight = LocalDate.of(2026, 12, 8).atTime(0, 5).toInstant(ZoneOffset.UTC).toEpochMilli()
        val filmchen = Filmchen(folder = "2026-12-07", createdAt = firstClipAfterMidnight, updatedAt = firstClipAfterMidnight)
        assertEquals("Dec 7", FilmchenLabels.name(filmchen, { "Dec ${it.dayOfMonth}" }, ZoneOffset.UTC))
    }
}
