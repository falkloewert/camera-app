package de.falkloewert.cameraapp.feature.filmchen

import android.util.Log
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenBackup
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenBackupFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.io.File

/** What the Filmchen list offers about the backup of an earlier install. */
enum class BackupCard {
    /** Nothing (also while it is still checked whether there is an old backup). */
    NONE,

    /** A backup from before the app's files were new (reinstall, cleared data): take it over or not. */
    OFFER,

    /** Taken over: the old clips need the permission to read photos and videos, which the card asks for when missing. */
    TAKEN,
}

/**
 * Keeps the Filmchen-Sicherung ([FilmchenBackup] in [file]) in line with the manifests, target and settings, and
 * offers to take over the one of an earlier install. Whether that was checked, offered and taken lives as marks in
 * [marksDir] (the app's files, so a reinstall or cleared data checks again). The first start with new files looks once
 * whether an old backup may lie there ([FilmchenBackupFile.earlierMayExist]); until the user decides, no backup is
 * written (it would overwrite the old one after cleared data, or show as a second file in the picker) and the
 * controller makes no Filmchen from folders alone ([adoptNewFolders]).
 */
class FilmchenBackupKeeper(
    private val file: FilmchenBackupFile,
    private val marksDir: File,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val checkedMark = File(marksDir, "backup-checked")
    private val offerMark = File(marksDir, "backup-offer")
    private val takenMark = File(marksDir, "backup-taken")

    private val checked = MutableStateFlow(checkedMark.exists())
    private val _card = MutableStateFlow(
        when {
            offerMark.exists() -> BackupCard.OFFER
            takenMark.exists() -> BackupCard.TAKEN
            else -> BackupCard.NONE
        },
    )
    val card: StateFlow<BackupCard> = _card.asStateFlow()

    private lateinit var scope: CoroutineScope
    private lateinit var controller: FilmchenController
    private lateinit var applySettings: (Map<String, String>) -> Unit

    /** For [FilmchenController]: false until the check is done and while an old backup waits. */
    fun adoptNewFolders(): Boolean = checked.value && _card.value != BackupCard.OFFER

    /**
     * Checks once per install, then writes the backup whenever [controller]'s Filmchen or [settings] change (bundled
     * by [DEBOUNCE_MS]). [applySettings] takes the settings of a backup taken over.
     */
    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope, controller: FilmchenController, settings: Flow<Map<String, String>>, applySettings: (Map<String, String>) -> Unit) {
        this.scope = scope
        this.controller = controller
        this.applySettings = applySettings
        if (!checked.value) {
            scope.launch {
                val offer = runCatching { file.earlierMayExist() }.getOrDefault(false)
                runCatching {
                    marksDir.mkdirs()
                    if (offer) offerMark.createNewFile()
                    checkedMark.createNewFile()
                }
                _card.value = if (offer) BackupCard.OFFER else _card.value
                checked.value = true
                // The start's reconcile left folders without a manifest alone while this was open.
                if (!offer) controller.rescan()
            }
        }
        scope.launch {
            combine(controller.state.filter { it.loaded && it.scanned }, settings, checked, _card) { filmchen, s, isChecked, card ->
                if (isChecked && card != BackupCard.OFFER) FilmchenBackup(savedAt = 0, filmchen = filmchen.all, target = filmchen.target, settings = s) else null
            }
                .distinctUntilChanged()
                .debounce(DEBOUNCE_MS)
                .collectLatest { backup ->
                    if (backup == null) return@collectLatest
                    try {
                        file.write(backup.copy(savedAt = now()).encode())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Only the kind: messages can name paths. The next change tries again.
                        Log.w(TAG, "Filmchen backup not written: ${e.javaClass.simpleName}")
                    }
                }
        }
    }

    /**
     * Takes over the backup the user picked at [uri]; the old file goes once its content is saved here. Runs on the
     * scope of [start] (the ViewModel's), so leaving the list does not stop it halfway; [onResult] gets how it ended.
     */
    fun takeOver(uri: String, onResult: (TakeOver) -> Unit) {
        scope.launch { onResult(takeOverNow(uri)) }
    }

    private suspend fun takeOverNow(uri: String): TakeOver {
        val backup = file.read(uri)?.let(FilmchenBackup::decode) ?: return TakeOver.NOT_A_BACKUP
        val saved = CompletableDeferred<Boolean>()
        controller.importBackup(backup) { saved.complete(it) }
        if (!saved.await()) return TakeOver.FAILED
        if (backup.settings.isNotEmpty()) applySettings(backup.settings)
        // Marks first: a death before the delete leaves a stray old file, the other way round no backup would be written
        // ever again. Without the marks the old file stays too, it is then the only backup. The card switches last, as it
        // lets the new backup be written, which must not race the delete.
        val marked = runCatching {
            takenMark.createNewFile()
            offerMark.delete()
        }.isSuccess && !offerMark.exists()
        if (!marked) Log.w(TAG, "Takeover marks not written, old Filmchen backup kept")
        else if (!file.delete(uri)) Log.w(TAG, "Old Filmchen backup not deleted")
        _card.value = BackupCard.TAKEN
        return TakeOver.DONE
    }

    /** The user does not want the old Filmchen; the old file stays where it is. */
    fun decline() {
        runCatching { offerMark.delete() }
        _card.value = BackupCard.NONE
        controller.rescan()
    }

    /** The clips of the earlier install can be read now: their folders count again. */
    fun mediaAccessGranted() = controller.rescan()

    enum class TakeOver { DONE, NOT_A_BACKUP, FAILED }

    private companion object {
        const val TAG = "Filmchen"
        const val DEBOUNCE_MS = 1000L
    }
}
