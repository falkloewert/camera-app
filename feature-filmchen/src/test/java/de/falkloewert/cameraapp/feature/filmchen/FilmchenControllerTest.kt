package de.falkloewert.cameraapp.feature.filmchen

import de.falkloewert.cameraapp.feature.filmchen.editor.VideoSource
import de.falkloewert.cameraapp.feature.filmchen.editor.VideoDraft
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import de.falkloewert.cameraapp.core.camera.BindingStatus
import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CameraUiState
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.FakeCameraEngine
import de.falkloewert.cameraapp.core.media.filmchen.ExportRecord
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenBackup
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenStore
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenTarget
import de.falkloewert.cameraapp.core.media.filmchen.ScannedClip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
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
        var failScan = false
        /** Clips the system refuses to move in or out of the trash (not ours any more), counted as not done. */
        val refused = mutableSetOf<String>()
        /** What "In Galerie speichern" copied: clip, photo. */
        val copies = mutableListOf<Pair<String, Boolean>>()
        val uncopyable = mutableSetOf<String>()
        /** Sizes by clip URI; a trashed clip is not listed, as in the media store. */
        val bytes = mutableMapOf<String, Long>()
        /** Clips of an earlier install: only moved when asked with the system's question (ask = true, the user says yes). */
        val foreign = mutableSetOf<String>()
        /** The ask flag of each call, and a look at the world each time before the move (clips, to trash?). */
        val asks = mutableListOf<Boolean>()
        var onTrash: ((List<String>, Boolean) -> Unit)? = null
        /** Export files that are gone from the gallery. */
        val missing = mutableSetOf<String>()
        override suspend fun sizes(uris: List<String>) = uris.filter { it in bytes && it !in trashed }.associateWith { bytes.getValue(it) }
        override suspend fun existing(uris: List<String>) = uris.filter { it !in missing }
        /** Without the read permission the media store hides the clips of an earlier install. */
        var canReadAll = true
        var canAsk = true
        val hidden = mutableSetOf<String>()
        override fun canSeeEarlierInstalls() = canReadAll
        override fun canAskConsent() = canAsk
        override suspend fun scan() = onDisk.filter { it.uri !in trashed }

        /** Like the media store's: trashed clips stay in their folder, only the normal scan hides them. */
        override suspend fun clipsInFilmchen(): Set<String> {
            check(!failScan) { "media store gone" }
            return onDisk.filter { it.uri !in hidden }.mapTo(HashSet()) { it.uri }
        }

        override suspend fun copyToAlbum(uri: String, photo: Boolean): Boolean {
            if (uri in uncopyable) return false
            copies += uri to photo
            return true
        }

        /** The clips of each call. */
        val calls = mutableListOf<List<String>>()

        override suspend fun setTrashed(uris: List<String>, trashed: Boolean, ask: Boolean): List<String> {
            calls += uris
            asks += ask
            onTrash?.invoke(uris, trashed)
            check(!failTrash) { "media store gone" }
            trashOnlyFirst?.let { n ->
                if (trashed) this.trashed += uris.take(n) else this.trashed -= uris.take(n).toSet()
                trashOnlyFirst = null
                error("media store gone midway")
            }
            // Clips of an earlier install: moved only if the user may be asked.
            val done = uris - refused - (if (ask) emptySet() else foreign)
            if (trashed) this.trashed += done else this.trashed -= done.toSet()
            return done
        }
    }

    private val media = FakeMedia()
    private val engine = FakeCameraEngine(
        FakeCameraEngine.DEFAULT_CAPABILITIES.copy(supportsDual = true),
        initialState = CameraUiState(binding = BindingStatus.BOUND, mode = CaptureMode.VIDEO, boundVideoPhoto = true),
    )

    /** What [FilmchenController]'s adoptNewFolders answers: false while an old backup waits. */
    private var adoptNewFolders = true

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
            adoptNewFolders = { adoptNewFolders },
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

    /** #356: on goes back to the last one; only once that is finished or gone it starts a new one. */
    @Test
    fun turningOnTakesTheLastOneAgainUnlessItIsFinishedOrDeleted() = runTest {
        val filmchen = controller()
        filmchen.turnOn()
        runCurrent()
        assertTrue(filmchen.state.value.target.enabled)
        assertNull(filmchen.state.value.target.folder)
        record()
        val first = filmchen.state.value.all.single()

        filmchen.turnOff()
        runCurrent()
        assertEquals(first.folder, filmchen.state.value.last?.folder)
        filmchen.turnOn()
        runCurrent()
        assertEquals(first.folder, filmchen.state.value.active?.folder)

        // Finished while chosen: already on, it stays; off and on again starts a new one.
        filmchen.recordExport(first.folder, cuts = false, ExportRecord(now, first.exportKey(), emptyList()))
        filmchen.turnOn()
        runCurrent()
        assertEquals(first.folder, filmchen.state.value.active?.folder)
        filmchen.turnOff()
        filmchen.turnOn()
        runCurrent()
        assertNull(filmchen.state.value.last)
        assertNull(filmchen.state.value.target.folder)

        record()
        val second = filmchen.state.value.target.folder!!
        assertFalse(second == first.folder)
        filmchen.turnOff()
        filmchen.delete(second)
        filmchen.turnOn()
        runCurrent()
        assertTrue(filmchen.state.value.target.enabled)
        assertNull(filmchen.state.value.target.folder)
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
    fun aPhotoWhileFilmingDoesNotTakeInTheUnfinishedVideoAndStandsBehindIt() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        engine.dispatch(CameraAction.StartRecording)
        runCurrent()
        // The file of the running recording is in the folder and already has a length.
        val start = now
        media.onDisk += ScannedClip("running", "2026-12-07", start, 700, takenMs = start)
        now += 1000
        engine.dispatch(CameraAction.CapturePhoto)
        val photo = (engine.state.value.lastResult as CameraResult.Saved).uri
        runCurrent()
        assertTrue(engine.state.value.isRecording)
        assertEquals(listOf(first, photo), filmchen.state.value.all.single().clips.map { it.uri })

        media.onDisk.removeAll { it.uri == "running" }
        engine.dispatch(CameraAction.StopRecording)
        val video = (engine.state.value.lastResult as CameraResult.Saved).uri
        media.onDisk += ScannedClip(video, "2026-12-07", start, 9000, takenMs = start)
        runCurrent()
        val clips = filmchen.state.value.all.single().clips
        assertEquals(listOf(first, video, photo), clips.map { it.uri })
        assertEquals(9000L, clips[1].lengthMs)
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
    fun aRenameWhileTheEditorIsOpenIsNoConflictAndStays() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        val editorState = filmchen.state.value.all.single()
        // Renamed from the editor's title (#124): the editor's own state still has the old name.
        filmchen.rename(editorState.folder, "Urlaub")
        runCurrent()

        var conflicts = 0
        val muted = FilmchenEdit.setMuted(editorState, "p1", true)
        filmchen.replace(editorState, muted) { conflicts++ }
        runCurrent()
        assertEquals(0, conflicts)
        assertEquals("Urlaub", filmchen.state.value.all.single().customName)
        assertEquals("Urlaub", FilmchenStore(dir.root).loadAll().single().customName)
        // Undo builds on the editor's state without the name: the name still stays.
        filmchen.replace(muted, editorState) { conflicts++ }
        runCurrent()
        assertEquals(0, conflicts)
        assertEquals("Urlaub", filmchen.state.value.all.single().customName)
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

    @Test
    fun aClipTheUserDoesNotAllowToTrashFailsTheDeleteAndPutsTheOthersBack() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val own = record()
        val earlier = record()
        // A clip of an earlier install, the user said no to the system's question.
        media.refused += earlier
        val failed = Failed()

        filmchen.delete("2026-12-07", failed.callback)
        runCurrent()

        assertEquals(1, failed.count)
        assertTrue(media.trashed.isEmpty())
        assertEquals(listOf(own, earlier), filmchen.state.value.open.single().clips.map { it.uri })
        // The undo puts back only what moved: no second question about the refused clip.
        assertEquals(listOf(listOf(own, earlier), listOf(own)), media.calls)
    }

    @Test
    fun aBackupOfAnEarlierInstallBringsBackCutsAndTargetAndKeepsWhatWasRecordedMeanwhile() = runTest {
        // Before the reinstall: a Filmchen with a cut and the target on it.
        val old = Filmchen(
            folder = "2026-12-06",
            createdAt = now - 86_400_000,
            clips = listOf(FilmchenClip("content://media/1", now - 86_400_000, 4000, id = "p1", startMs = 500, endMs = 3000)),
            updatedAt = now - 1000,
        )
        val clash = Filmchen(folder = "2026-12-07", createdAt = now, customName = "Alt", updatedAt = now - 1000)
        val backup = FilmchenBackup(savedAt = now, filmchen = listOf(old, clash), target = FilmchenTarget(enabled = true, folder = "2026-12-06"))
        media.onDisk += ScannedClip("content://media/1", "2026-12-06", now - 86_400_000, 4000)
        // After it: the old folder is visible (permission given), the backup still waits.
        adoptNewFolders = false
        val filmchen = controller()
        assertTrue(filmchen.state.value.all.isEmpty())
        // Recorded since the reinstall into the folder of the backup's "2026-12-07".
        filmchen.chooseNew()
        runCurrent()
        val meanwhile = record()
        var saved: Boolean? = null

        filmchen.importBackup(backup) { saved = it }
        runCurrent()

        assertEquals(true, saved)
        val all = filmchen.state.value.all.associateBy { it.folder }
        assertEquals(500L to 3000L, all.getValue("2026-12-06").clips.single().let { it.startMs to it.endMs })
        assertEquals("Alt", all.getValue("2026-12-07").customName)
        assertEquals(listOf(meanwhile), all.getValue("2026-12-07").clips.map { it.uri })
        // The app's own target (it recorded meanwhile) stays.
        assertEquals("2026-12-07", filmchen.state.value.target.folder)
        // Saved to disk: a restart has it too.
        assertEquals(setOf("2026-12-06", "2026-12-07"), FilmchenStore(dir.root).loadAll().map { it.folder }.toSet())
    }

    @Test
    fun anEditSaveThatFailsMakesTheEditorReloadTheStateOnDisk() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        record()
        val shown = filmchen.state.value.all.single()
        dir.root.setWritable(false)
        var reloaded: Filmchen? = null
        var conflicts = 0

        try {
            filmchen.replace(shown, FilmchenEdit.remove(shown, "p1")) { conflicts++; reloaded = it }
            runCurrent()
        } finally {
            dir.root.setWritable(true)
        }

        // Else the editor keeps showing a cut that is not on disk.
        assertEquals(1, conflicts)
        assertTrue(reloaded!!.sameContent(shown))
        assertTrue(filmchen.state.value.all.single().sameContent(shown))
    }

    @Test
    fun restoringWithoutTheReadPermissionFailsWhenClipsAreHiddenAndLeavesThemInTheTrash() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val clip = record()
        filmchen.delete("2026-12-07")
        runCurrent()
        // After a reinstall without the permission the media store shows nothing of the old clips.
        media.canReadAll = false
        media.hidden += clip
        val failed = Failed()

        filmchen.restore("2026-12-07", failed.callback)
        runCurrent()

        assertEquals(1, failed.count)
        assertEquals(listOf("2026-12-07"), filmchen.state.value.trash.map { it.folder })
        assertEquals(setOf(clip), media.trashed)
    }

    @Test
    fun aBackupWhoseTargetCannotBeSavedIsNotTakenOverAndSaysSo() = runTest {
        val old = Filmchen(folder = "2026-12-06", createdAt = now, updatedAt = now)
        val filmchen = controller()
        val blocker = File(dir.root, "target.json").apply { delete(); mkdirs(); File(this, "lock").writeText("x") }
        var saved: Boolean? = null

        filmchen.importBackup(FilmchenBackup(savedAt = now, filmchen = listOf(old), target = FilmchenTarget(enabled = true, folder = "2026-12-06"))) { saved = it }
        runCurrent()

        // The caller deletes the old backup on true: only a taken-over backup may say that.
        assertEquals(false, saved)
        assertTrue(filmchen.state.value.all.isEmpty())
        assertTrue(FilmchenStore(dir.root).loadAll().isEmpty())
        blocker.deleteRecursively()
    }

    @Test
    fun aBackupIsReportedTakenOnlyWhenItsFilmchenAreInTheState() = runTest {
        val old = Filmchen(folder = "2026-12-06", createdAt = now, updatedAt = now)
        val filmchen = controller()
        var seen: List<String>? = null

        filmchen.importBackup(FilmchenBackup(savedAt = now, filmchen = listOf(old))) { seen = filmchen.state.value.all.map { it.folder } }
        runCurrent()

        assertEquals(listOf("2026-12-06"), seen)
    }

    @Test
    fun theTargetOfABackupComesBackWhenTheAppHasNoneOfItsOwn() = runTest {
        val old = Filmchen(folder = "2026-12-06", createdAt = now, updatedAt = now)
        val filmchen = controller()

        filmchen.importBackup(FilmchenBackup(savedAt = now, filmchen = listOf(old), target = FilmchenTarget(enabled = true, folder = "2026-12-06"))) {}
        runCurrent()

        assertEquals(FilmchenTarget(enabled = true, folder = "2026-12-06"), filmchen.state.value.target)
        assertEquals("Filmchen/2026-12-06", engine.state.value.captureFolder)
    }

    @Test
    fun whileABackupWaitsTheStartMakesNoFilmchenFromAFolderAlone() = runTest {
        media.onDisk += ScannedClip("content://media/1", "2026-12-06", now, 4000)
        adoptNewFolders = false
        val filmchen = controller()

        assertTrue(filmchen.state.value.scanned)
        assertTrue(filmchen.state.value.all.isEmpty())

        // Turned down: the folder becomes a Filmchen as before.
        adoptNewFolders = true
        filmchen.rescan()
        runCurrent()
        assertEquals("2026-12-06", filmchen.state.value.all.single().folder)
    }

    /** A Filmchen of two own clips and one gallery video (#118), not exported yet. */
    private class Mixed(val controller: FilmchenController, val own: String, val second: String, val gallery: String)

    private fun TestScope.mixed(): Mixed {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val own = record()
        val second = record()
        val shown = filmchen.state.value.all.single()
        val gallery = FilmchenClip("content://media/picker/0/x/7", addedAt = now, durationMs = 3000, imported = true)
        filmchen.replace(shown, FilmchenEdit.add(shown, listOf(gallery))) {}
        runCurrent()
        media.bytes += mapOf(own to 700_000_000L, second to 600_000_000L, gallery.uri to 9_000_000_000L)
        return Mixed(filmchen, own, second, gallery.uri)
    }

    /** The export is recorded; [content] other than the Filmchen's own key = made from other content. */
    private fun TestScope.export(m: Mixed, deleteClips: Boolean, content: String? = null) {
        val current = m.controller.state.value.all.single()
        val record = ExportRecord(now, content ?: current.exportKey(), listOf("content://media/film1"))
        m.controller.recordExport(current.folder, cuts = false, record, deleteClips)
        runCurrent()
    }

    @Test
    fun anExportWithTheTickTrashesOnlyTheOwnClipsAndNeverTheGalleryVideo() = runTest {
        val m = mixed()

        export(m, deleteClips = true)

        assertEquals(setOf(m.own, m.second), media.trashed)
        // The gallery video was never even asked for.
        assertEquals(listOf(listOf(m.own, m.second)), media.calls)
        val f = m.controller.state.value.all.single()
        assertEquals(now, f.clipsTrashedAt)
        assertTrue(f.finished)
        assertEquals(listOf(f.folder), m.controller.state.value.finished.map { it.folder })
        // The pieces stay in the manifest: restoring brings the film back as it was.
        assertEquals(3, f.clips.size)
        assertEquals(setOf(m.own, m.second, m.gallery), f.allUris)
    }

    @Test
    fun theManifestSaysClipsDeletedBeforeTheClipsMove() = runTest {
        val m = mixed()
        val onDiskWhenMoving = mutableListOf<Long?>()
        media.onTrash = { _, trashed -> if (trashed) onDiskWhenMoving += FilmchenStore(dir.root).loadAll().single().clipsTrashedAt }

        export(m, deleteClips = true)

        // A process that dies right after leaves "Clips gelöscht" with the clips still there, never clips in the trash of an open Filmchen.
        assertEquals(listOf<Long?>(now), onDiskWhenMoving)
        assertEquals(now, FilmchenStore(dir.root).loadAll().single().clipsTrashedAt)
    }

    @Test
    fun aMoveThatFailsTakesTheManifestBackToWhatItWas() = runTest {
        val m = mixed()
        media.failTrash = true

        export(m, deleteClips = true)

        assertNull(FilmchenStore(dir.root).loadAll().single().clipsTrashedAt)
        assertTrue(FilmchenStore(dir.root).loadAll().single().finished)
    }

    @Test
    fun aFilmchenThatDiedAfterTheManifestStillRestoresItsClips() = runTest {
        val m = mixed()
        export(m, deleteClips = false)
        // The state after a death between the two steps: manifest locked, clips not in the trash.
        val locked = FilmchenStore(dir.root).loadAll().single().copy(clipsTrashedAt = now)
        FilmchenStore(dir.root).save(locked)
        val reloaded = controller()
        assertTrue(reloaded.state.value.all.single().clipsTrashed)

        reloaded.restoreClips("2026-12-07")
        runCurrent()

        assertNull(reloaded.state.value.all.single().clipsTrashedAt)
        assertTrue(media.trashed.isEmpty())
    }

    @Test
    fun aMissedTickIsToldToTheListAndTheMenuCanDoIt() = runTest {
        val m = mixed()
        media.failTrash = true

        export(m, deleteClips = true)

        assertEquals(setOf("2026-12-07"), m.controller.state.value.clipsNotTrashed)
        assertTrue(media.trashed.isEmpty())

        media.failTrash = false
        m.controller.trashClips("2026-12-07")
        runCurrent()

        assertTrue(m.controller.state.value.clipsNotTrashed.isEmpty())
        assertEquals(setOf(m.own, m.second), media.trashed)
    }

    @Test
    fun anExportWithoutTheTickTellsTheListNothing() = runTest {
        val m = mixed()
        media.failTrash = true

        export(m, deleteClips = false)

        assertTrue(m.controller.state.value.clipsNotTrashed.isEmpty())
    }

    @Test
    fun theTickAsksInForegroundForEarlierInstallClipsAndDeletesThem() = runTest {
        val m = mixed()
        // One clip of an earlier install: moving it needs the system's question, which foreground exports may ask.
        media.foreign += m.second
        media.canAsk = true

        export(m, deleteClips = true)

        assertTrue(true in media.asks)
        assertEquals(setOf(m.own, m.second), media.trashed)
        assertEquals(now, m.controller.state.value.all.single().clipsTrashedAt)
        assertTrue(m.controller.state.value.clipsNotTrashed.isEmpty())
    }

    @Test
    fun theTickNeverAsksTheSystemFromTheBackgroundAndLeavesEarlierInstallClipsToTheMenu() = runTest {
        val m = mixed()
        // One clip of an earlier install while the app is in the background: no system question, leave to Done sheet/menu.
        media.foreign += m.second
        media.canAsk = false

        export(m, deleteClips = true)

        assertTrue(media.asks.isNotEmpty() && media.asks.all { !it })
        assertTrue(media.trashed.isEmpty())
        assertNull(m.controller.state.value.all.single().clipsTrashedAt)
        assertEquals(setOf("2026-12-07"), m.controller.state.value.clipsNotTrashed)

        // The menu may ask (the test's user says yes): now both go.
        media.canAsk = true
        m.controller.trashClips("2026-12-07")
        runCurrent()

        assertTrue(true in media.asks)
        assertEquals(setOf(m.own, m.second), media.trashed)
        assertTrue(m.controller.state.value.clipsNotTrashed.isEmpty())
    }

    @Test
    fun aClipThatJoinsAFilmchenWithTrashedClipsLiftsTheLock() = runTest {
        val m = mixed()
        export(m, deleteClips = true)
        assertTrue(m.controller.state.value.all.single().clipsTrashed)

        // A late recording that still goes to that folder (a night photo that began before the export).
        m.controller.choose("2026-12-07")
        runCurrent()
        val late = record()

        val f = m.controller.state.value.all.single()
        assertNull(f.clipsTrashedAt)
        assertTrue(late in f.allUris)
        assertFalse(f.finished)
        // The old clips stay in the trash, nothing is moved by this.
        assertEquals(setOf(m.own, m.second), media.trashed)
    }

    @Test
    fun anExportWithoutTheTickDeletesNothing() = runTest {
        val m = mixed()

        export(m, deleteClips = false)

        assertTrue(media.trashed.isEmpty())
        assertTrue(media.calls.isEmpty())
        val f = m.controller.state.value.all.single()
        assertNull(f.clipsTrashedAt)
        assertTrue(f.finished)
    }

    @Test
    fun anExportMadeFromOtherContentThanTheFilmchenHasNowDeletesNothing() = runTest {
        val m = mixed()

        // Edited while the export ran: the film does not show what the clips hold now.
        export(m, deleteClips = true, content = "made-from-older-content")

        assertTrue(media.trashed.isEmpty())
        assertNull(m.controller.state.value.all.single().clipsTrashedAt)
        assertEquals("made-from-older-content", m.controller.state.value.all.single().film?.content)
    }

    @Test
    fun anExportThatLeftTheGalleryBeforeItWasRecordedDeletesNothing() = runTest {
        val m = mixed()
        // E.g. the record could only be saved at the next start, and the film is deleted by then.
        media.missing += "content://media/film1"

        export(m, deleteClips = true)

        assertTrue(media.trashed.isEmpty())
        val filmchen = m.controller.state.value.all.single()
        assertNull(filmchen.clipsTrashedAt)
        assertEquals(setOf(filmchen.folder), m.controller.state.value.clipsNotTrashed)
    }

    @Test
    fun aFullDiskAtStartKeepsTheCutsInsteadOfRebuildingThemFromTheFolders() = runTest {
        val m = mixed()
        val before = m.controller.state.value.all.single()
        assertTrue(dir.root.setWritable(false))
        try {
            // Root may write anyway, then there is nothing to show.
            assumeFalse(dir.root.canWrite())

            val restarted = controller()

            assertEquals(before.clips, restarted.state.value.all.single().clips)
        } finally {
            dir.root.setWritable(true)
        }
    }

    @Test
    fun aFilmchenInTheTrashLosesNoClipsToAnExportThatEndsLate() = runTest {
        val m = mixed()
        m.controller.delete("2026-12-07")
        runCurrent()
        media.calls.clear()

        export(m, deleteClips = true)

        // Its clips are in the trash from the deleting, the late export touches nothing.
        assertTrue(media.calls.isEmpty())
        assertNull(m.controller.state.value.trash.single().clipsTrashedAt)
    }

    @Test
    fun aFailingMediaStoreAfterTheExportKeepsTheRecordAndTheClips() = runTest {
        val m = mixed()
        media.failTrash = true

        export(m, deleteClips = true)

        assertTrue(media.trashed.isEmpty())
        val f = m.controller.state.value.all.single()
        assertNull(f.clipsTrashedAt)
        assertTrue(f.finished)
    }

    @Test
    fun theMenuDeletesTheClipsOfAFinishedFilmchenAndKeepsTheFilm() = runTest {
        val m = mixed()
        export(m, deleteClips = false)
        val failed = mutableListOf<Boolean>()

        m.controller.trashClips("2026-12-07") { failed += it }
        runCurrent()

        assertTrue(failed.isEmpty())
        assertEquals(setOf(m.own, m.second), media.trashed)
        assertEquals(now, m.controller.state.value.all.single().clipsTrashedAt)
        assertEquals(listOf("content://media/film1"), m.controller.state.value.all.single().film?.uris)
    }

    @Test
    fun theMenuLeavesAnOpenFilmchenAlone() = runTest {
        val m = mixed()
        val failed = mutableListOf<Boolean>()

        m.controller.trashClips("2026-12-07") { failed += it }
        runCurrent()

        assertEquals(listOf(true), failed)
        assertTrue(media.calls.isEmpty())
        assertNull(m.controller.state.value.all.single().clipsTrashedAt)
    }

    @Test
    fun theMenuLeavesTheClipsWhenTheFilmIsGoneFromTheGallery() = runTest {
        val m = mixed()
        export(m, deleteClips = false)
        media.missing += "content://media/film1"
        val failed = mutableListOf<Boolean>()

        m.controller.trashClips("2026-12-07") { failed += it }
        runCurrent()

        assertEquals(listOf(true), failed)
        assertTrue(media.trashed.isEmpty())
        assertNull(m.controller.state.value.all.single().clipsTrashedAt)
    }

    @Test
    fun aClipThatLeftTheFolderIsNotTrashedWithTheOthers() = runTest {
        val m = mixed()
        // Moved to the album by an older version: still listed as own, no longer in the Filmchen's folder.
        media.onDisk.removeAll { it.uri == m.second }
        export(m, deleteClips = true)

        assertEquals(setOf(m.own), media.trashed)
        assertFalse(m.second in media.trashed)
    }

    @Test
    fun aFilmchenOfGalleryClipsOnlyHasNothingToTrash() = runTest {
        val gallery = FilmchenClip("content://media/picker/0/x/7", addedAt = now, durationMs = 3000, imported = true)
        val base = Filmchen(folder = "2026-12-07", createdAt = now, clips = listOf(gallery), updatedAt = now)
        FilmchenStore(dir.root).save(base.copy(film = ExportRecord(now, base.exportKey(), listOf("content://media/film1"))))
        val filmchen = controller()
        assertTrue(filmchen.state.value.all.single().finished)

        filmchen.trashClips("2026-12-07")
        runCurrent()

        assertTrue(media.calls.isEmpty())
        assertNull(filmchen.state.value.all.single().clipsTrashedAt)
    }

    @Test
    fun theRestoreBringsTheClipsBackAndTheFilmchenIsEditableAgain() = runTest {
        val m = mixed()
        export(m, deleteClips = true)

        m.controller.restoreClips("2026-12-07")
        runCurrent()

        assertTrue(media.trashed.isEmpty())
        val f = m.controller.state.value.all.single()
        assertNull(f.clipsTrashedAt)
        assertTrue(f.finished)
    }

    @Test
    fun afterThirtyDaysTheClipsAreNotRestoredAnyMore() = runTest {
        val m = mixed()
        export(m, deleteClips = true)
        now += TimeUnit.DAYS.toMillis(31)
        val failed = Failed()

        m.controller.restoreClips("2026-12-07", failed.callback)
        runCurrent()

        assertEquals(1, failed.count)
        assertEquals(setOf(m.own, m.second), media.trashed)
        assertTrue(m.controller.state.value.all.single().clipsTrashed)
    }

    @Test
    fun aClipTheUserDoesNotAllowToRestoreKeepsTheFilmchenLocked() = runTest {
        val m = mixed()
        export(m, deleteClips = true)
        media.refused += m.second
        val failed = Failed()

        m.controller.restoreClips("2026-12-07", failed.callback)
        runCurrent()

        assertEquals(1, failed.count)
        assertTrue(m.controller.state.value.all.single().clipsTrashed)
    }

    @Test
    fun deletingAndRestoringTheFilmchenLeavesTheTrashedClipsInTheTrash() = runTest {
        val m = mixed()
        export(m, deleteClips = true)
        media.calls.clear()

        m.controller.delete("2026-12-07")
        runCurrent()
        m.controller.restore("2026-12-07")
        runCurrent()

        // Restoring the Filmchen is not restoring its clips: they only come back through "Clips wiederherstellen".
        assertEquals(setOf(m.own, m.second), media.trashed)
        assertTrue(media.calls.all { it.isEmpty() })
        val f = m.controller.state.value.all.single()
        assertTrue(f.clipsTrashed)
        assertNull(f.deletedAt)
    }

    @Test
    fun aFilmchenWithTrashedClipsIsNoTargetAndNoChoice() = runTest {
        val m = mixed()
        assertEquals("2026-12-07", m.controller.state.value.target.folder)

        export(m, deleteClips = true)

        assertNull(m.controller.state.value.target.folder)
        assertTrue(m.controller.state.value.choices.isEmpty())
    }

    @Test
    fun theSizeCountsOnlyOwnClipsOnceAndNothingOfADeletedOrEmptiedFilmchen() = runTest {
        val m = mixed()
        assertEquals(mapOf("2026-12-07" to 1_300_000_000L), m.controller.sizes().byFolder)

        export(m, deleteClips = true)
        // Trashed clips are no longer listed by the media store, the Filmchen shows 0.
        assertEquals(mapOf("2026-12-07" to 0L), m.controller.sizes().byFolder)
    }

    @Test
    fun theSizeIsEmptyWhenTheMediaStoreDoesNotAnswer() = runTest {
        val failing = object : FilmchenMedia by media {
            override suspend fun sizes(uris: List<String>): Map<String, Long> = error("media store gone")
        }
        val filmchen = FilmchenController(engine, FilmchenStore(dir.root), failing, backgroundScope, io = StandardTestDispatcher(testScheduler), now = { now }, zone = ZoneOffset.UTC)
        filmchen.start()
        runCurrent()

        assertTrue(filmchen.sizes().byFolder.isEmpty())
    }

    @Test
    fun ownBytesNeverCountGalleryMediaNorTheTrash() {
        val own = FilmchenClip("a", addedAt = 0)
        val shared = own.copy(id = "p2", startMs = 100)
        val gallery = FilmchenClip("g", addedAt = 0, imported = true)
        val f = Filmchen(folder = "2026-12-07", createdAt = 0, clips = listOf(own, shared, gallery), updatedAt = 0)
        val sizes = mapOf("a" to 10L, "g" to 1000L)

        assertEquals(10L, f.ownBytes(sizes))
        assertEquals(0L, f.copy(deletedAt = 5).ownBytes(sizes))
        assertEquals(0L, f.copy(clipsTrashedAt = 5).ownBytes(sizes))
    }

    @Test
    fun anOldManifestWithoutTheFieldHasItsClips() {
        val f = Filmchen(folder = "2026-12-07", createdAt = 0, updatedAt = 0)
        assertFalse(f.clipsTrashed)
    }

    @Test
    fun sizesReadLikeTheSystemsStoragePage() {
        val en = java.util.Locale.US
        assertEquals("0 GB", FilmchenLabels.size(0, en))
        assertEquals("1 MB", FilmchenLabels.size(1000, en))
        assertEquals("340 MB", FilmchenLabels.size(340_400_000, en))
        assertEquals("1.2 GB", FilmchenLabels.size(1_240_000_000, en))
        assertEquals("1,2 GB", FilmchenLabels.size(1_240_000_000, java.util.Locale.GERMANY))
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
        // Non-empty directory at the manifest path lets saveTarget succeed and makes saving the manifest fail.
        val blocker = File(dir.root, "2026-12-07.json").apply { delete(); mkdirs(); File(this, "lock").writeText("x") }
        val failed = Failed()

        filmchen.delete("2026-12-07", failed.callback)
        runCurrent()

        // Otherwise the system would empty the trash for a Filmchen that still counts as open.
        assertEquals(1, failed.count)
        assertTrue(media.trashed.isEmpty())
        assertEquals(listOf("2026-12-07"), filmchen.state.value.open.map { it.folder })
        blocker.deleteRecursively()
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
        val blocker = File(dir.root, "2026-12-07.json").apply { delete(); mkdirs(); File(this, "lock").writeText("x") }
        val failed = Failed()

        filmchen.restore("2026-12-07", failed.callback)
        runCurrent()

        assertEquals(1, failed.count)
        assertEquals(setOf(clip), media.trashed)
        assertEquals(listOf("2026-12-07"), filmchen.state.value.trash.map { it.folder })
        blocker.deleteRecursively()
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
        // Moved to the album by an older version whose manifest save failed: still listed as own, not in the folder.
        media.onDisk.removeAll { it.uri == first }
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

    @Test
    fun aClipThatLeftTheFolderSurvivesDeletingTheFilmchen() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val second = record()
        media.onDisk.removeAll { it.uri == first }
        assertEquals(listOf(first, second), filmchen.state.value.all.single().ownRecordings)

        filmchen.delete("2026-12-07")
        runCurrent()

        assertEquals(setOf(second), media.trashed)
        assertFalse(filmchen.state.value.trash.isEmpty())
    }

    @Test
    fun aClipAnOlderVersionMovedToTheGalleryStaysGalleryMedia() = runTest {
        // "In Galerie" (#105) marked the moved clip imported; such manifests stay as they are.
        val moved = "content://media/external/video/media/1"
        val own = "content://media/external/video/media/2"
        FilmchenStore(dir.root).save(
            Filmchen(
                folder = "2026-12-07",
                createdAt = now,
                clips = listOf(FilmchenClip(moved, now, 2000, imported = true), FilmchenClip(own, now, 2000)),
                updatedAt = now,
            ),
        )
        media.onDisk += ScannedClip(own, "2026-12-07", now, 2000)
        val filmchen = controller()
        assertEquals(listOf(moved, own), filmchen.state.value.all.single().clips.map { it.uri })
        val copied = Saved()

        filmchen.saveToGallery("2026-12-07", onDone = copied.callback)
        filmchen.delete("2026-12-07")
        runCurrent()

        assertEquals(listOf(own), media.copies.map { it.first })
        assertEquals(setOf(own), media.trashed)
        filmchen.restore("2026-12-07")
        runCurrent()
        assertTrue(media.trashed.isEmpty())
        assertTrue(filmchen.state.value.all.single().clips.first().imported)
    }

    /** A Filmchen of two clips and its duplicate (#293). */
    private class Twins(val controller: FilmchenController, val clips: List<String>) {
        val original = "2026-12-07"
        val duplicate = "2026-12-07 (2)"
        fun of(folder: String) = controller.state.value.all.first { it.folder == folder }
    }

    private fun TestScope.twins(): Twins {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val clips = listOf(record(), record())
        var made: String? = null
        now += 60_000
        filmchen.duplicate("2026-12-07", "Mein Film Kopie") { made = it }
        runCurrent()
        assertEquals("Mein Film Kopie", made)
        return Twins(filmchen, clips)
    }

    @Test
    fun aDuplicateHasTheSamePiecesNoExportsAndItsOwnEdits() = runTest {
        val t = twins()
        t.controller.recordExport(t.original, cuts = false, ExportRecord(now, t.of(t.original).exportKey(), listOf("film")))
        t.controller.duplicate(t.original, "Mein Film Kopie")
        runCurrent()
        val third = t.of("2026-12-07 (3)")
        assertEquals("Mein Film Kopie (2)", third.customName)
        assertEquals(t.of(t.original).clips, third.clips)
        assertNull(third.film)
        assertTrue(t.of(t.original).finished)
        assertFalse(third.finished)

        val copy = t.of(t.duplicate)
        t.controller.replace(copy, copy.copy(clips = copy.clips.take(1))) { error("conflict") }
        runCurrent()
        assertEquals(1, t.of(t.duplicate).clips.size)
        assertEquals(2, t.of(t.original).clips.size)
        // The target stays where it was, and a restart keeps all three as they are.
        assertEquals(t.original, t.controller.state.value.target.folder)
        assertEquals(t.controller.state.value.all.toSet(), controller().state.value.all.toSet())
    }

    @Test
    fun sharedClipsGoToTheTrashOnlyWithTheLastFilmchenThatUsesThem() = runTest {
        val t = twins()
        t.controller.delete(t.original)
        runCurrent()
        assertTrue(media.trashed.isEmpty())
        t.controller.delete(t.duplicate)
        runCurrent()
        assertEquals(t.clips.toSet(), media.trashed)

        t.controller.restore(t.original)
        runCurrent()
        assertTrue(media.trashed.isEmpty())
        assertEquals(listOf(t.original), t.controller.state.value.open.map { it.folder })
    }

    @Test
    fun aDuplicateComesBackWithItsClipsAfterTheOriginalHasExpired() = runTest {
        val t = twins()
        t.controller.delete(t.original)
        runCurrent()
        now += TimeUnit.DAYS.toMillis(20)
        t.controller.delete(t.duplicate)
        runCurrent()
        now += TimeUnit.DAYS.toMillis(11)
        val later = controller()
        assertEquals(listOf(t.duplicate), later.state.value.all.map { it.folder })
        later.restore(t.duplicate)
        runCurrent()
        assertTrue(media.trashed.isEmpty())
        // The clips still lie in the folder of the original: that makes no new Filmchen of them.
        assertEquals(listOf(t.duplicate), controller().state.value.all.map { it.folder })
    }

    @Test
    fun aFailedRestoreNeverTrashesClipsTheDuplicateUses() = runTest {
        val t = twins()
        t.controller.delete(t.original)
        runCurrent()
        media.refused += t.clips[1]
        var failed = false
        t.controller.restore(t.original) { failed = true }
        runCurrent()
        assertTrue(failed)
        assertTrue(media.trashed.isEmpty())

        media.refused.clear()
        media.trashOnlyFirst = 1
        t.controller.restore(t.original)
        runCurrent()
        assertTrue(media.trashed.isEmpty())
    }

    @Test
    fun deletingTheClipsOfAFinishedFilmchenLeavesTheSharedOnes() = runTest {
        val t = twins()
        val own = record() // the target is still the original
        assertTrue(t.controller.state.value.all.canFreeClips(t.of(t.original)))
        assertFalse(t.controller.state.value.all.canFreeClips(t.of(t.duplicate)))
        t.controller.recordExport(t.original, cuts = false, ExportRecord(now, t.of(t.original).exportKey(), listOf("film")), deleteClips = true)
        runCurrent()
        assertEquals(setOf(own), media.trashed)
        assertTrue(t.of(t.original).clipsTrashed)

        t.controller.recordExport(t.duplicate, cuts = false, ExportRecord(now, t.of(t.duplicate).exportKey(), listOf("film2")), deleteClips = true)
        runCurrent()
        // The original is locked and needs none any more: the duplicate takes the rest along.
        assertEquals((t.clips + own).toSet(), media.trashed)
    }

    @Test
    fun aClipBackUnderANewUriIsTakenOverByEveryFilmchenThatUsesIt() = runTest {
        val t = twins()
        t.controller.delete(t.original)
        runCurrent()
        media.onDisk.removeAll { it.uri == t.clips[0] }
        media.onDisk += ScannedClip("back", t.original, now, 2000, takenMs = t.of(t.duplicate).clips[0].addedAt)
        val moved = mutableMapOf<String, String>()
        backgroundScope.launch { moved += t.controller.relinkMissing(t.of(t.duplicate), listOf(t.clips[0])) }
        runCurrent()
        assertEquals(mapOf(t.clips[0] to "back"), moved)
        assertEquals("back", t.of(t.original).clips[0].uri)

        // The app died before the editor saved its own: the start catches up.
        val later = controller()
        assertEquals(listOf("back", "back"), later.state.value.all.map { it.clips[0].uri })
        assertEquals(2, later.state.value.all.size)
    }

    @Test
    fun sharedClipsCountOnceInTheTotalAndTheirThumbnailOpensTheOriginal() = runTest {
        val t = twins()
        t.clips.forEach { media.bytes[it] = 100L }
        var sizes = FilmchenSizes()
        backgroundScope.launch { sizes = t.controller.sizes() }
        runCurrent()
        assertEquals(mapOf(t.original to 200L, t.duplicate to 200L), sizes.byFolder)
        assertEquals(200L, sizes.total)
        now += 1000
        val copy = t.of(t.duplicate)
        t.controller.replace(copy, copy.copy(format = "1:1")) { error("conflict") }
        runCurrent()
        assertEquals(t.original, t.controller.filmchenOf(t.clips[0])?.folder)
    }

    @Test
    fun theNameOfADuplicateSaysCopyOnce() {
        assertEquals("Urlaub Kopie", FilmchenLabels.copyName("Urlaub", "Kopie"))
        assertEquals("Urlaub Kopie", FilmchenLabels.copyName("Urlaub Kopie", "Kopie"))
        assertEquals("Urlaub Kopie", FilmchenLabels.copyName("Urlaub Kopie (2)", "Kopie"))
    }

    /** What [FilmchenController.saveToGallery] reported: saved of total, null = not yet. */
    private class Saved {
        var result: Pair<Int, Int>? = null
        val callback: (Int, Int) -> Unit = { saved, of -> result = saved to of }
    }

    @Test
    fun savingToTheGalleryCopiesEachOwnClipOfTheFilmOnceAndLeavesTheFilmchenAsItIs() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val shelved = record()
        engine.dispatch(CameraAction.SelectMode(CaptureMode.PHOTO))
        runCurrent()
        engine.dispatch(CameraAction.CapturePhoto)
        val photo = (engine.state.value.lastResult as CameraResult.Saved).uri
        media.onDisk += ScannedClip(photo, "2026-12-07", now, 0, photo = true)
        runCurrent()
        // Split (two pieces, one clip), a gallery clip (already there), a piece in the shelf (not in the film).
        val gallery = FilmchenClip("content://media/picker/0/x/7", addedAt = now, durationMs = 3000, imported = true)
        var shown = filmchen.state.value.all.single()
        val edited = FilmchenEdit.add(FilmchenEdit.split(shown, "p1", 1000)!!, listOf(gallery))
        filmchen.replace(shown, FilmchenEdit.remove(edited, edited.clips.first { it.uri == shelved }.id)) {}
        filmchen.rename("2026-12-07", "Urlaub")
        runCurrent()
        shown = filmchen.state.value.all.single()
        val copied = Saved()

        filmchen.saveToGallery("2026-12-07", onDone = copied.callback)
        runCurrent()

        assertEquals(listOf(first to false, photo to true), media.copies)
        assertEquals(2 to 2, copied.result)
        assertEquals(shown, filmchen.state.value.all.single())
        // The copies are not the Filmchen's: deleting it trashes only its own clips.
        filmchen.delete("2026-12-07")
        runCurrent()
        assertEquals(setOf(first, shelved, photo), media.trashed)
    }

    @Test
    fun savingOnePieceCopiesOnlyItsClipAndGalleryMediaNothing() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        record()
        val second = record()
        val shown = filmchen.state.value.all.single()
        val gallery = FilmchenClip("content://media/picker/0/x/7", addedAt = now, durationMs = 3000, imported = true)
        filmchen.replace(shown, FilmchenEdit.add(shown, listOf(gallery))) {}
        runCurrent()
        val one = Saved()
        val picked = Saved()
        val unknown = Saved()

        filmchen.saveToGallery("2026-12-07", second, one.callback)
        filmchen.saveToGallery("2026-12-07", gallery.uri, picked.callback)
        filmchen.saveToGallery("2026-12-08", second, unknown.callback)
        runCurrent()

        assertEquals(listOf(second to false), media.copies)
        assertEquals(1 to 1, one.result)
        assertEquals(0 to 0, picked.result)
        assertEquals(0 to 0, unknown.result)
    }

    @Test
    fun aClipThatCannotBeCopiedIsCountedAndTheOthersStillAre() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val second = record()
        media.uncopyable += first
        val copied = Saved()

        filmchen.saveToGallery("2026-12-07", onDone = copied.callback)
        runCurrent()

        assertEquals(listOf(second), media.copies.map { it.first })
        assertEquals(1 to 2, copied.result)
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
        assertEquals("0:07.50", FilmchenLabels.precise(7_504))
        assertEquals("0:00.00", FilmchenLabels.precise(-3))
        val day = TimeUnit.DAYS.toMillis(1)
        assertEquals(30, FilmchenLabels.daysLeft(0, 0))
        assertEquals(30, FilmchenLabels.daysLeft(0, 1))
        assertEquals(1, FilmchenLabels.daysLeft(0, 29 * day + 1))
        assertEquals(0, FilmchenLabels.daysLeft(0, 30 * day))
        assertEquals(java.time.LocalDate.of(1970, 1, 31), FilmchenLabels.trashEndsOn(0, java.time.ZoneOffset.UTC))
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
    fun restoringClipsFailsWhenEarlierInstallClipsAreHiddenWithoutReadPermission() = runTest {
        val m = mixed()
        export(m, deleteClips = true)
        // One of the two own clips is hidden without full read permission (e.g. partial access / after reinstall).
        media.canReadAll = false
        media.hidden += m.second
        val failed = Failed()

        m.controller.restoreClips("2026-12-07", failed.callback)
        runCurrent()

        assertEquals(1, failed.count)
        assertEquals(setOf(m.own, m.second), media.trashed)
        assertTrue(m.controller.state.value.all.single().clipsTrashed)
    }

    @Test
    fun aNewFilmchenChosenBeforeMidnightKeepsTheDayOfItsFolder() {
        val firstClipAfterMidnight = LocalDate.of(2026, 12, 8).atTime(0, 5).toInstant(ZoneOffset.UTC).toEpochMilli()
        val filmchen = Filmchen(folder = "2026-12-07", createdAt = firstClipAfterMidnight, updatedAt = firstClipAfterMidnight)
        assertEquals("Dec 7", FilmchenLabels.name(filmchen, { "Dec ${it.dayOfMonth}" }, ZoneOffset.UTC))
    }

    @Test
    fun restoringMultipleExternallyDeletedClipsRestoresAvailableOnesWithoutRollingBackWhenOneIsGone() = runTest {
        val filmchen = controller()
        filmchen.chooseNew()
        runCurrent()
        val first = record()
        val second = record()
        val gone = record()
        // Externally deleted in gallery; "gone" was also emptied from the trash.
        media.trashed += setOf(first, second, gone)
        media.refused += gone

        var result: MissingRestoreResult? = null
        filmchen.restoreMissingClips(listOf(first, second, first, gone)) { result = it }
        runCurrent()

        assertEquals(MissingRestoreResult(restored = listOf(first, second), failed = listOf(gone)), result)
        assertFalse(first in media.trashed)
        assertFalse(second in media.trashed)
        assertTrue(gone in media.trashed)
        // Deduplicated before calling MediaStore.
        assertEquals(listOf(listOf(first, second, gone)), media.calls)
    }

    @Test
    fun restoringClipsOfATrashedFilmchenFailsWithoutReadPermissionAndCallsOnRestoredWhenUnlocked() = runTest {
        val m = mixed()
        export(m, deleteClips = true)
        media.canReadAll = false
        media.hidden += m.second
        val failed = Failed()
        var unlocked: Filmchen? = null

        m.controller.restoreClips("2026-12-07", onFailed = failed.callback, onRestored = { unlocked = it })
        runCurrent()

        assertEquals(1, failed.count)
        assertNull(unlocked)
        assertTrue(m.controller.state.value.all.single().clipsTrashed)

        media.canReadAll = true
        media.hidden.clear()
        m.controller.restoreClips("2026-12-07", onFailed = failed.callback, onRestored = { unlocked = it })
        runCurrent()

        assertEquals(1, failed.count)
        assertNull(unlocked?.clipsTrashedAt)
        assertFalse(m.controller.state.value.all.single().clipsTrashed)
        assertTrue(media.trashed.isEmpty())
    }

    // One gallery video (#389).

    private val galleryVideo = "content://media/external/video/media/42"

    private fun draft() = VideoDraft.of(VideoSource(galleryVideo, "FK_VID_20261201_090000.mp4", takenMs = 1), 4_000).original

    @Test
    fun addToProjectStartsANewOneWithTheDraftsCutAndKeepsTheVideoOutOfItsFolder() = runTest {
        val filmchen = controller()
        val edited = FilmchenEdit.setFormat(FilmchenEdit.trim(draft(), "p1", 500, 3_000), FilmFormat.SQUARE)
        var into: String? = null

        filmchen.addToProject(null, edited) { into = it }
        runCurrent()

        val made = filmchen.state.value.all.single()
        assertEquals(made.folder, into)
        assertEquals("2026-12-07", made.folder)
        assertEquals(FilmFormat.SQUARE.key, made.format)
        assertEquals(500L to 3_000L, made.clips.single().startMs to made.clips.single().endMs)
        assertTrue(made.clips.single().imported)
        assertTrue(made.ownRecordings.isEmpty())
        assertEquals(listOf("2026-12-07"), FilmchenStore(dir.root).loadAll().map { it.folder })
    }

    @Test
    fun addToProjectAppendsToAnExistingOneAndSaysWhenThatIsGone() = runTest {
        val filmchen = controller()
        filmchen.addToProject(null, draft()) {}
        runCurrent()
        val folder = filmchen.state.value.all.single().folder
        var into: String? = "unset"

        filmchen.addToProject(folder, draft()) { into = it }
        runCurrent()

        assertEquals(folder, into)
        val pieces = filmchen.state.value.all.single().clips
        assertEquals(2, pieces.size)
        assertEquals(2, pieces.map { it.id }.distinct().size)

        filmchen.addToProject("2025-01-01", draft()) { into = it }
        runCurrent()
        assertNull(into)
        assertEquals(1, filmchen.state.value.all.size)
    }

    @Test
    fun aProjectJustMadeFromAVideoGoesWithoutATraceUnlessThereIsMoreInIt() = runTest {
        val filmchen = controller()
        val cut = FilmchenEdit.trim(draft(), "p1", 500, 3_000)
        var folder = ""
        var kept = false
        filmchen.addToProject(null, cut) { folder = it!! }
        runCurrent()

        filmchen.undoProject(folder, cut) { kept = true }
        runCurrent()
        assertFalse(kept)
        assertTrue(filmchen.state.value.all.isEmpty())
        assertTrue(FilmchenStore(dir.root).loadAll().isEmpty())
        assertTrue("the video stays", media.trashed.isEmpty())

        filmchen.addToProject(null, cut) { folder = it!! }
        runCurrent()
        val made = filmchen.state.value.all.single()
        // An edit still on its way to the store counts too.
        filmchen.replace(made, FilmchenEdit.setMuted(made, "p1", true)) {}
        filmchen.undoProject(folder, cut) { kept = true }
        runCurrent()
        assertTrue(kept)
        assertTrue(filmchen.state.value.all.single().clips.single().muted)

        filmchen.addToProject(null, cut) { folder = it!! }
        runCurrent()
        filmchen.rename(folder, "Trip")
        kept = false
        filmchen.undoProject(folder, cut) { kept = true }
        runCurrent()
        assertTrue("it has a name", kept)
        assertEquals(2, filmchen.state.value.all.size)
    }

    @Test
    fun aDraftIsNeverSavedByTheStore() = runTest {
        val filmchen = controller()
        var conflict = false

        filmchen.replace(draft(), FilmchenEdit.setMuted(draft(), "p1", true)) { conflict = true }
        runCurrent()

        assertTrue(conflict)
        assertTrue(filmchen.state.value.all.isEmpty())
        assertTrue(FilmchenStore(dir.root).loadAll().isEmpty())
    }

    @Test
    fun aVideoIsNeededByAnyProjectThatHasItAlsoRemovedDeletedOrAsItsFilm() = runTest {
        val filmchen = controller()
        assertFalse(filmchen.needs(galleryVideo))
        var folder = ""
        filmchen.addToProject(null, draft()) { folder = it!! }
        runCurrent()
        assertTrue("in the film", filmchen.needs(galleryVideo))

        val project = filmchen.state.value.all.single()
        filmchen.replace(project, FilmchenEdit.remove(project, "p1")) {}
        runCurrent()
        assertTrue("removed", filmchen.needs(galleryVideo))

        val film = "content://media/external/video/media/77"
        filmchen.recordExport(folder, cuts = false, ExportRecord(now, "key", listOf(film)))
        runCurrent()
        assertTrue("as its film", filmchen.needs(film))

        filmchen.delete(folder)
        runCurrent()
        assertTrue("deleted project", filmchen.needs(galleryVideo))
        assertFalse(filmchen.needs("content://media/external/video/media/43"))
    }
}
