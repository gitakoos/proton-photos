/*
 * Photos for Proton
 * Copyright (C) 2026 Akoos <https://akoos.eu>
 *
 * Source:  https://github.com/gitakoos/proton-photos
 * Website: https://www.photosforproton.eu
 *
 * This file is part of Photos for Proton.
 *
 * Photos for Proton is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 3 as
 * published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package eu.akoos.photos.presentation.person

import eu.akoos.photos.domain.usecase.samePersonName
import android.content.Context
import android.util.Log
import eu.akoos.photos.data.db.dao.FaceCurationTimeDao
import eu.akoos.photos.data.face.FaceCurationLog
import eu.akoos.photos.util.retryOnDbTear
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.launch
import me.proton.core.accountmanager.domain.AccountManager
import eu.akoos.photos.R
import androidx.compose.ui.geometry.Offset
import eu.akoos.photos.data.db.dao.FaceDao
import eu.akoos.photos.data.db.dao.FaceOnPhoto
import eu.akoos.photos.data.db.dao.NotPersonDao
import eu.akoos.photos.data.db.dao.PersonCoverDao
import eu.akoos.photos.data.db.dao.PersonDao
import eu.akoos.photos.data.db.dao.PersonManualPhotoDao
import eu.akoos.photos.data.db.entity.PersonCoverEntity
import eu.akoos.photos.data.db.entity.PersonEntity
import eu.akoos.photos.data.db.entity.PersonManualPhotoEntity
import eu.akoos.photos.data.db.entity.NotPersonEntity
import eu.akoos.photos.data.db.entity.PhotoLocationEntity
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.usecase.AUTO_MERGE_THRESHOLD
import eu.akoos.photos.domain.usecase.AssignFacesToPersonUseCase
import eu.akoos.photos.domain.usecase.FACE_SUGGEST_THRESHOLD
import eu.akoos.photos.domain.usecase.MIN_FACES_TO_SHOW_PERSON
import eu.akoos.photos.domain.usecase.GetGalleryItemsUseCase
import eu.akoos.photos.domain.usecase.ObservePeopleUseCase
import eu.akoos.photos.domain.usecase.PersonCentroids
import eu.akoos.photos.domain.usecase.cosineSimilarity
import eu.akoos.photos.domain.usecase.HiddenPersonToken
import eu.akoos.photos.presentation.common.UndoAction
import eu.akoos.photos.domain.usecase.rankSuggestionCandidates
import eu.akoos.photos.presentation.gallery.PersonUi
import eu.akoos.photos.presentation.gallery.toPersonUi
import eu.akoos.photos.util.FaceDiagnostics
import javax.inject.Inject
import eu.akoos.photos.presentation.people.PeopleVisibility

private const val TAG = "PersonDetailVM"

/** The page title's stream label in the logs and the copied diagnostics. */
private const val IDENTITY_TEAR_TAG = "PersonDetailIdentity"

data class PersonDetailUiState(
    /** The person the page shows, set as soon as it starts loading. */
    val personId: Long? = null,
    /** The person's given name, or null while none is set (the screen shows a fallback then). */
    val personName: String? = null,
    val isLoading: Boolean = true,
    val items: List<GalleryItem> = emptyList(),
    /** Where each photo's tile is centred (by stable id): the middle of this person's clearest face on it, as
     *  fractions of the photo. A photo with no usable box is absent, and its tile is centred. */
    val focus: Map<String, Offset> = emptyMap(),
    /** True for the single "Unsorted" bucket, so the screen labels it, explains it, and offers only
     *  curation (move a real person out, mark the rest not a person) rather than naming the whole pile. */
    val isOther: Boolean = false,
    /** The person's face tile as the people lists draw it, the face the name-or-merge sheet shows; null
     *  until the people list is read, or while the person has no live cover. */
    val tile: PersonUi? = null,
)

/**
 * Backs [PersonDetailScreen]: an album-style, full-screen grid of every photo one clustered person
 * appears in. The person's photo keys come from the face index (excluding faces the user removed) plus
 * any photos manually attached to the person's name, and each key resolves to its [GalleryItem] from
 * the same merged library the gallery / search / calendar open the viewer with, so every cell carries
 * the right synced / cloud state. Observed live, so a manual add or removal shows immediately.
 *
 * Curation stays sticky across a clustering rebuild: a removal rejects the underlying faces (never
 * reclustered back in), and a manual add is stored against the person's NAME, which survives a rebuild.
 */
@HiltViewModel
class PersonDetailViewModel @Inject constructor(
    private val accountManager: AccountManager,
    private val faceDao: FaceDao,
    private val personDao: PersonDao,
    private val personManualPhotoDao: PersonManualPhotoDao,
    private val notPersonDao: NotPersonDao,
    private val personCoverDao: PersonCoverDao,
    private val faceCurationTimeDao: FaceCurationTimeDao,
    private val clusterSummaryDao: eu.akoos.photos.data.db.dao.ClusterSummaryDao,
    private val notThisPerson: eu.akoos.photos.domain.usecase.NotThisPersonUseCase,
    private val getGalleryItems: GetGalleryItemsUseCase,
    private val observePeopleUseCase: ObservePeopleUseCase,
    private val assignPersonName: eu.akoos.photos.domain.usecase.AssignPersonNameUseCase,
    private val faceIndexingScheduler: eu.akoos.photos.data.face.FaceIndexingScheduler,
    private val ignorePeople: eu.akoos.photos.domain.usecase.IgnorePeopleUseCase,
    private val hidePersonUseCase: eu.akoos.photos.domain.usecase.HidePersonUseCase,
    private val undoController: eu.akoos.photos.presentation.common.UndoController,
    private val renamePerson: eu.akoos.photos.domain.usecase.RenamePersonUseCase,
    private val assignFacesToPerson: eu.akoos.photos.domain.usecase.AssignFacesToPersonUseCase,
    private val faceEdits: eu.akoos.photos.data.face.FaceEditCounter,
    private val personCentroids: PersonCentroids,
    private val selectionFactory: eu.akoos.photos.presentation.common.GalleryItemSelectionController.Factory,
    private val peopleVisibility: PeopleVisibility,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PersonDetailUiState())
    val uiState: StateFlow<PersonDetailUiState> = _uiState.asStateFlow()

    /** One-shot user feedback (a string res id) for actions with no visible result of their own, such
     *  as trying to set a cover from a photo that has no detected face. */
    private val _message = MutableStateFlow<Int?>(null)
    val message: StateFlow<Int?> = _message.asStateFlow()
    fun clearMessage() { _message.value = null }

    /** Other people, ranked most-alike first, offered as merge targets when the user picks "Merge". */
    private val _mergeCandidates = MutableStateFlow<List<PersonUi>>(emptyList())
    val mergeCandidates: StateFlow<List<PersonUi>> = _mergeCandidates.asStateFlow()

    /** The most-likely other cluster this named person could be the same as, shown as a top-of-page
     *  prompt to merge, dismiss, or leave. One at a time (the closest): resolving it surfaces the next.
     *  Null when there is nothing above the suggestion bar or the user has dismissed everything. */
    private val _mergeSuggestion = MutableStateFlow<PersonUi?>(null)
    val mergeSuggestion: StateFlow<PersonUi?> = _mergeSuggestion.asStateFlow()

    /** The person's current photo keys, so the add picker can hide photos they already hold. */
    private val _keysForPicker = MutableStateFlow<Set<String>>(emptySet())
    val keysForPicker: StateFlow<Set<String>> = _keysForPicker.asStateFlow()

    private var loadJob: Job? = null
    private var keysJob: Job? = null

    // Multi-select. The photos picked on the page run through the shared selection controller, the one the
    // timeline, search and a place's page use, so share, add to album, add to person and delete behave the
    // same here, with the delete permission handshake in one place.
    val sel = selectionFactory.create(viewModelScope)

    /** Whether a Proton account is signed in: the cloud actions (add to album) need one. Starts false, so a guest
     *  never sees them before the account is known. */
    val isSignedIn: StateFlow<Boolean> = accountManager.getPrimaryUserId()
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val selectedItems: StateFlow<Set<GalleryItem>> get() = sel.selectedItems
    val albums get() = sel.albums
    val shareIntent get() = sel.shareIntent
    val actionFailure get() = sel.actionFailure
    val isDeleting get() = sel.isDeleting
    val pendingDeleteIntent get() = sel.pendingDeleteIntent

    fun setSelection(items: Set<GalleryItem>) = sel.setSelection(items)
    fun clearSelection() = sel.clearSelection()
    fun selectAllPhotos() = sel.selectAll(_uiState.value.items)
    fun shareSelected() = sel.shareSelected()
    fun addSelectedToAlbum(albumLinkId: String, onResult: (joined: Int, queued: Int, already: Int) -> Unit) =
        sel.addSelectedToAlbum(albumLinkId, onResult)
    fun createAlbumThenAddSelected(
        name: String,
        onResult: (joined: Int, queued: Int, already: Int, error: String?) -> Unit,
    ) = sel.createAlbumThenAddSelected(name, onResult)
    fun deleteSelected(freeUpSpace: Boolean, deleteFromCloud: Boolean) =
        sel.deleteSelected(freeUpSpace, deleteFromCloud)
    fun onDeletePermissionGranted() = sel.onDeletePermissionGranted()
    fun clearPendingDeleteIntent() = sel.clearPendingDeleteIntent()

    /**
     * Observe the person's photos: the faces they appear in (minus removed ones) unioned with any
     * manually attached photos, each resolved to a [GalleryItem] newest-first. Keyed on the person id
     * so re-entering a different person reloads cleanly. The person's own row is followed too, so a
     * name given while the page is open (the name-or-merge sheet over it, or a rename) retitles the
     * page and re-reads the photos attached under that name. Coming back to the page while it still
     * follows the same person keeps what it shows instead of reading the library again.
     */
    fun load(personId: Long) {
        if (!reloadsPersonPage(_uiState.value.personId, personId, loadJob?.isActive == true)) return
        loadJob?.cancel()
        _uiState.update { it.copy(personId = personId, isLoading = true) }
        loadJob = viewModelScope.launch {
            try {
                val userId = accountManager.getPrimaryUserId().first()
                val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
                // People not shown (no scan here, nothing came in from the backup): read no face data and
                // show an empty grid.
                val faceOn = peopleVisibility.visible().first()
                if (!faceOn) {
                    _uiState.update { it.copy(isLoading = false, items = emptyList()) }
                    return@launch
                }
                val library = if (userId == null) getGalleryItems.invokeLocalOnly() else getGalleryItems.invoke(userId)
                var wasNamed: Boolean? = null
                observeIdentity(account, personId).collectLatest { identity ->
                    val name = identity.name
                    _uiState.update { it.copy(personName = name, isOther = identity.isOther) }
                    // A group named from the sheet offers its look-alikes at once, as a rename does.
                    if (looksForSuggestionOnNaming(wasNamed, isNamed = name != null)) loadMergeSuggestion(personId)
                    wasNamed = name != null

                    // A person gone while its page is open no longer holds the photos added to its name, so the
                    // grid empties and the page leaves.
                    val manualKeys = if (name == null || identity.gone) flowOf(emptyList())
                        else personManualPhotoDao.photoKeysForName(account, name)

                    combine(
                        faceDao.photoKeysForPerson(account, personId),
                        manualKeys,
                        library,
                        faceDao.observeFaceBoxesForPerson(account, personId),
                    ) { faceKeys, added, items, boxes ->
                        val keys = (faceKeys + added).toSet()
                        val matched = items.filter { it.stableId in keys }
                            .sortedByDescending { it.captureTimeMs }
                        matched to faceFocusByPhoto(boxes)
                    }.distinctUntilChanged()
                        // The match walks the whole library on every change to it: off the main thread.
                        .flowOn(Dispatchers.Default)
                        .collect { (matched, focus) ->
                            _uiState.update { it.copy(isLoading = false, items = matched, focus = focus) }
                        }
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // A transient DB / library read must end the spinner rather than shimmer forever.
                _uiState.update { it.copy(isLoading = false, items = emptyList()) }
            }
        }
    }

    /** The page's title as it changes: the person's name and whether it is the Unsorted bucket. A row
     *  missing from the first read still emits, as an unnamed person, so the grid settles; one that
     *  disappears later (merged away, removed, or an emptied Unsorted bucket) keeps its title and is marked
     *  [PageIdentity.gone] while the page leaves. */
    private fun observeIdentity(account: String, personId: Long): Flow<PageIdentity> =
        personDao.observePersonForUser(account, personId)
            .retryOnDbTear(IDENTITY_TEAR_TAG, maxAttempts = 5, onRetry = { FaceDiagnostics.recordDbTear(IDENTITY_TEAR_TAG, it) })
            .scan<PersonEntity?, PageIdentity?>(null) { held, row -> pageIdentityAfter(held, row) }
            .filterNotNull()
            .distinctUntilChanged()

    /** Observe the person's current photo keys (faces minus removed, plus manual adds), so the add
     *  picker can exclude what the person already holds. */
    fun loadKeys(personId: Long) {
        keysJob?.cancel()
        keysJob = viewModelScope.launch {
            val account = accountManager.getPrimaryUserId().first()?.id ?: PhotoLocationEntity.LOCAL_USER
            val faceOn = peopleVisibility.visible().first()
            if (!faceOn) { _keysForPicker.value = emptySet(); return@launch }
            val name = personDao.personById(personId)?.displayName
            val manual = if (name.isNullOrBlank()) flowOf(emptyList())
                else personManualPhotoDao.photoKeysForName(account, name)
            combine(faceDao.photoKeysForPerson(account, personId), manual) { faceKeys, added ->
                (faceKeys + added).toSet()
            }.collect { _keysForPicker.value = it }
        }
    }

    /** Load the merge picker: every other person, ordered by how closely their mean face matches this
     *  person's, so a likely duplicate sits first. The same read refreshes this person's own face tile,
     *  the face the name-or-merge sheet shows. The mean faces come from [personCentroids], this person's
     *  summed from its own faces; if they cannot be read the picker still lists everyone, unranked, and a
     *  failed people read leaves it empty rather than taking the app down. */
    fun loadMergeCandidates(personId: Long) {
        viewModelScope.launch {
            try {
                val userId = accountManager.getPrimaryUserId().first()
                val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
                val people = observePeopleUseCase(
                    userId,
                    if (userId == null) getGalleryItems.invokeLocalOnly() else getGalleryItems.invoke(userId),
                ).first().mapNotNull { it.toPersonUi() }
                _uiState.update { state -> state.copy(tile = people.firstOrNull { it.personId == personId }) }
                val candidates = people.filter { it.personId != personId && !it.displayName.isNullOrBlank() }
                val compared = candidates.mapTo(HashSet()) { it.personId } + personId
                val centroids = try {
                    withContext(Dispatchers.Default) {
                        personCentroids.load(account, exactFor = personId) { it in compared }
                    }
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "merge candidates unranked: ${e.javaClass.simpleName}")
                    emptyMap()
                }
                val target = centroids[personId]
                _mergeCandidates.value = candidates
                    .sortedByDescending { c ->
                        val a = target ?: return@sortedByDescending -1f
                        val b = centroids[c.personId] ?: return@sortedByDescending -1f
                        cosineSimilarity(a, b)
                    }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "merge candidates failed: ${e.javaClass.simpleName}")
                _mergeCandidates.value = emptyList()
            }
        }
    }

    /**
     * Fold THIS person into the person named [rawName]: an existing person of that name absorbs this
     * one's faces (confirmed under the name so the merge survives a rebuild) and its name-keyed curation
     * re-keys across, then this now-empty person is removed. If no person of that name exists, this
     * person is simply renamed to it. The caller navigates away, since this person may be gone.
     */
    fun mergeWith(personId: Long, rawName: String) {
        val name = rawName.trim()
        if (name.isEmpty() || HiddenPersonToken.isToken(name)) return
        viewModelScope.launch(Dispatchers.IO) {
            val userId = accountManager.getPrimaryUserId().first()
            val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
            val target = foldPersonInto(account, personId, name)
            // The merged name may match faces still sitting in other clusters; re-cluster so they join now.
            faceIndexingScheduler.requestRecluster(userId)
            if (target == personId) {
                _uiState.update { it.copy(personName = name) }
                _message.value = R.string.person_msg_renamed
            } else {
                _message.value = R.string.person_msg_merged
            }
        }
    }

    /**
     * Fold the person [fromPersonId] into the person named [name]: the existing person of that name
     * absorbs its faces (relabelled so the merge survives a rebuild) and its name-keyed curation, then
     * the now-empty source is removed. Returns the surviving person's id. Shared by an explicit merge
     * and by accepting a merge suggestion, so both keep the exact same bookkeeping.
     */
    private suspend fun foldPersonInto(account: String, fromPersonId: Long, name: String, confirm: Boolean = true): Long =
        assignPersonName(account, fromPersonId, name, confirm)

    // Candidate faces the user already accepted or dismissed this session. A re-cluster can re-split
    // just-merged faces into a fresh cluster that clears the threshold again and gets re-offered, so
    // exclude by FACE ID (survives the cluster id changing) rather than by cluster id.
    // Synchronized: written on Dispatchers.IO (accept/dismiss) and read on Dispatchers.Default (the
    // candidate scan). Only atomic add/contains are used, never a bare iteration, so this is enough.
    private val handledCandidateFaceIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Find the best "might also be this person" merge suggestion for [personId] (a named person): the
     * closest OTHER cluster whose mean face clears [FACE_SUGGEST_THRESHOLD], skipping any whose faces the
     * user already marked "not this person". Singletons are eligible, since a lone side-profile shot is
     * exactly what the automatic grouping leaves separate. Shows one at a time, closest first. The mean
     * faces come from [personCentroids], and only the closest candidates' face ids are read, one person at a
     * time, until one has not been turned down. A failed lookup shows no card rather than taking the app down.
     */
    fun loadMergeSuggestion(personId: Long) {
        viewModelScope.launch {
            try {
                findMergeSuggestion(personId)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "merge suggestion failed: ${e.javaClass.simpleName}")
                _mergeSuggestion.value = null
            }
        }
    }

    private suspend fun findMergeSuggestion(personId: Long) {
        // A candidate merged away since it was offered (from its own page, opened off the card) would
        // keep a card up for a group that no longer exists until the lookup below settles; drop it now.
        _mergeSuggestion.value?.let { held ->
            if (dropsHeldSuggestion(personDao.personById(held.personId))) {
                _mergeSuggestion.compareAndSet(held, null)
            }
        }
        val userId = accountManager.getPrimaryUserId().first()
        val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
        val name = personDao.personById(personId)?.displayName
        // A hidden person offers no merge, and is never offered as one.
        val hiddenIds = personDao.hiddenPersonIds(account)
        if (name.isNullOrBlank() || personId in hiddenIds) { _mergeSuggestion.value = null; return }
        // The Unsorted bucket is a mixed pile of junk, so its mean face is meaningless: never offer it
        // as a "might also be this person" merge, which would fold the whole pile into a named person.
        val otherId = personDao.otherPersonId(account)
        var bestSimilarity = -1f
        val bestId = withContext(Dispatchers.Default) {
            val centroids = personCentroids.load(account, exactFor = personId) { it != otherId }
            val target = centroids[personId] ?: return@withContext -1L
            val rejectedFaceIds = notPersonDao.allForUser(account)
                .filter { samePersonName(it.personName, name) }.mapTo(HashSet()) { it.faceId }
            val ranked = rankSuggestionCandidates(
                target, centroids, skip = setOfNotNull(personId, otherId) + hiddenIds, threshold = FACE_SUGGEST_THRESHOLD,
            )
            for (pid in ranked) {
                val pidFaces = faceDao.faceIdsForPerson(account, pid)
                // Never re-offer a cluster the user already said is not this person.
                if (pidFaces.any { it in rejectedFaceIds }) continue
                // Nor one already accepted/dismissed this session, even if a recluster re-split it
                // under a new id: match on the face ids that were handled.
                if (pidFaces.isNotEmpty() && pidFaces.all { it in handledCandidateFaceIds }) continue
                bestSimilarity = centroids[pid]?.let { cosineSimilarity(target, it) } ?: -1f
                return@withContext pid
            }
            -1L
        }
        if (bestId < 0L) { _mergeSuggestion.value = null; return }
        // Auto-merge on: accept the same card the user would tap, rather than surfacing it, when the
        // look-alike sits past the join floor. Fold it in unconfirmed, re-cluster, then look for the next
        // one, so a named person absorbs its whole chain of close look-alikes with no taps. Only an UNNAMED
        // candidate is auto-accepted; a looser match or a rare named-vs-named suggestion still surfaces as
        // a card so the user decides, never silently merging two people they named apart.
        val autoMerge = context.settingsDataStore.data.first()[SettingsKeys.FACE_AUTO_MERGE] == true
        val candidateNamed = !personDao.personById(bestId)?.displayName.isNullOrBlank()
        if (autoMerge && !candidateNamed && autoAcceptsSuggestion(bestSimilarity)) {
            foldPersonInto(account, bestId, name, confirm = false)
            faceIndexingScheduler.requestRecluster(userId)
            loadMergeSuggestion(personId)
            return
        }
        _mergeSuggestion.value = observePeopleUseCase(
            userId,
            if (userId == null) getGalleryItems.invokeLocalOnly() else getGalleryItems.invoke(userId),
        ).first().firstOrNull { it.personId == bestId }?.toPersonUi()
    }

    /** Accept the current merge suggestion: fold [candidateId] into this named person, then look for the
     *  next candidate. This person stays; the candidate is absorbed. */
    fun acceptMergeSuggestion(personId: Long, candidateId: Long) {
        val name = _uiState.value.personName?.trim().orEmpty()
        if (name.isEmpty()) return
        // Drop the card at once so the accept feels instant instead of "nothing happened, then a new
        // card seconds later"; the fold + recluster + next-lookup run in the background and swap in the
        // next candidate when ready.
        _mergeSuggestion.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val userId = accountManager.getPrimaryUserId().first()
            val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
            // Capture the faces BEFORE the fold (after it, candidateId owns none) so a recluster that
            // re-splits them can't re-offer the same faces.
            val faceIds = faceDao.faceIdsForPerson(account, candidateId)
            val folded = runCatching { foldPersonInto(account, candidateId, name) }
                .onFailure { Log.w("PersonDetailVM", "acceptMergeSuggestion fold failed: ${it.message}") }
                .isSuccess
            // Only suppress re-offering these faces once the merge actually landed: a failed fold leaves
            // the pair available again (loadMergeSuggestion below re-derives and re-offers it) instead of
            // silently hiding a merge that never happened.
            if (folded) {
                handledCandidateFaceIds += faceIds
                faceIndexingScheduler.requestRecluster(userId)
            }
            loadMergeSuggestion(personId)
        }
    }

    /** Dismiss the current merge suggestion for good: record the candidate's faces as "not this person"
     *  (name + faceId, so it survives a rebuild and is never offered or pulled in again), then look for
     *  the next candidate. */
    fun dismissMergeSuggestion(personId: Long, candidateId: Long) {
        val name = _uiState.value.personName?.trim().orEmpty()
        if (name.isEmpty()) return
        // Drop the card at once for instant feedback; the persistent "not this person" record and the
        // next-lookup run in the background.
        _mergeSuggestion.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val account = accountManager.getPrimaryUserId().first()?.id ?: PhotoLocationEntity.LOCAL_USER
            val faceIds = faceDao.faceIdsForPerson(account, candidateId)
            faceEdits.edit {
                if (faceIds.isNotEmpty()) notPersonDao.add(faceIds.map { NotPersonEntity(account, name, it) })
                FaceCurationLog.notPerson(faceCurationTimeDao, account, name, faceIds, removed = false, System.currentTimeMillis())
            }
            handledCandidateFaceIds += faceIds
            loadMergeSuggestion(personId)
        }
    }

    /** Leave the current suggestion for now: hide it without recording anything, so it can surface again
     *  the next time the person is opened. */
    fun clearMergeSuggestion() { _mergeSuggestion.value = null }

    /** Rename the person, clearing the name back to null on empty input. Moves any manual memberships
     *  onto the new name so added photos follow the rename, then re-observes under it. */
    fun rename(personId: Long, newName: String, onMergedAway: () -> Unit = {}) {
        val trimmed = newName.trim().ifEmpty { null }
        if (HiddenPersonToken.isToken(trimmed)) return
        viewModelScope.launch(Dispatchers.IO) {
            val userId = accountManager.getPrimaryUserId().first()
            val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
            // Renaming onto a name another person already holds is a merge, not a duplicate: fold this
            // person into that one (same name = same person) so a rebuild cannot silently collapse two
            // same-named rows and lose the smaller. The caller navigates away, since this person is gone.
            if (trimmed != null && personDao.namedPeopleForUser(account)
                    .any { samePersonName(it.displayName, trimmed) && it.id != personId }
            ) {
                foldPersonInto(account, personId, trimmed)
                // The fresh name attracts more of that person's faces than the fold moved; re-cluster now
                // so they join without waiting for a drained pass that may never come.
                faceIndexingScheduler.requestRecluster(userId)
                withContext(Dispatchers.Main) { onMergedAway() }
                return@launch
            }
            // Re-keys the curation and confirms the person's faces under the new name, so a later rebuild
            // that splits the person keeps every face together, or takes the old name off every face so it
            // cannot resurrect, in one transaction.
            renamePerson(account, personId, trimmed)
            // Naming anchors these faces; re-cluster now so the name pulls in its other faces instead of
            // waiting for the next drained pass. Forced, so it runs even while indexing is paused.
            if (trimmed != null) faceIndexingScheduler.requestRecluster(userId)
            _uiState.update { it.copy(personName = trimmed) }
            load(personId)
            // Surface the merge prompt right after naming, so a freshly named cluster offers its
            // look-alikes immediately instead of only after the user leaves and reopens the person.
            if (trimmed != null) loadMergeSuggestion(personId) else clearMergeSuggestion()
        }
    }

    /**
     * Remove the given photos from this person. The person's faces in those photos are rejected, so
     * they drop off now and are never reclustered back in, and any manual membership is detached. The
     * cached cover and count are refreshed so the People list stays honest.
     */
    fun removePhotos(personId: Long, photoKeys: Collection<String>) {
        if (photoKeys.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val account = accountManager.getPrimaryUserId().first()?.id ?: PhotoLocationEntity.LOCAL_USER
            val faceIds = faceDao.faceIdsForPersonInPhotos(account, personId, photoKeys)
            notThisPerson(account, personId, faceIds, photoKeys, shownName = _uiState.value.personName)
            _message.value = R.string.person_msg_removed
        }
    }

    /**
     * Mark the selected Unsorted faces as "not a person": the faces in those photos are rejected, so
     * they leave the bucket now and are skipped by every future clustering pass (the face-level analog
     * of the review screen's whole-cluster dismissal). Guest-safe, the account resolving to the local
     * sentinel with no Proton account. The cached cover + count are refreshed so the People list stays
     * honest; the grid drops the faces on its own, observing the same kept-faces flow removePhotos does.
     */
    fun markSelectedNotPerson(personId: Long, photoKeys: Collection<String>) {
        if (photoKeys.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val account = accountManager.getPrimaryUserId().first()?.id ?: PhotoLocationEntity.LOCAL_USER
            val name = personDao.personById(personId)?.displayName
            faceEdits.edit {
                faceDao.rejectFacesForPersonInPhotos(account, personId, photoKeys)
                refreshPersonCoverAndCount(account, personId, name)
                // Rejected faces changed the cluster; drop the stale summary and recluster so the count and
                // any regrouping stay honest.
                clusterSummaryDao.deleteByPerson(personId)
            }
            faceIndexingScheduler.requestRecluster(accountManager.getPrimaryUserId().first())
            _message.value = R.string.person_msg_not_person
        }
    }

    /** Move the given selected photos' faces from this person onto the person named [rawName] (an existing
     *  one of that name, else a new person), confirming them there so the assignment survives the next
     *  rebuild. Goes through the shared assignment ([AssignFacesToPersonUseCase]): one transaction, a "not
     *  this person" mark for that name lifted, both people refreshed, a regroup requested. Picking an
     *  existing name reassigns; a brand-new name splits the faces into a new person. */
    fun moveSelectedToPerson(fromPersonId: Long, photoKeys: Collection<String>, rawName: String) {
        val name = rawName.trim()
        if (name.isEmpty() || HiddenPersonToken.isToken(name) || photoKeys.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val userId = accountManager.getPrimaryUserId().first()
            val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
            val faceIds = faceDao.faceIdsForPersonInPhotos(account, fromPersonId, photoKeys)
            if (faceIds.isEmpty()) return@launch
            val moved = assignFacesToPerson(userId, faceIds, AssignFacesToPersonUseCase.Target.Named(name))
            if (moved >= 0) _message.value = R.string.person_msg_moved
        }
    }

    private suspend fun refreshPersonCoverAndCount(account: String, personId: Long, name: String?) {
        val manual = if (name.isNullOrBlank()) emptyList()
            else personManualPhotoDao.photoKeysForNameList(account, name)
        val count = personPhotoCount(faceDao.distinctPhotoKeysForPerson(account, personId), manual)
        val cover = resolveCover(account, personId, name)
        personDao.updateCoverAndCount(personId, cover, count)
    }

    /** "This is not a person": reject every face in the cluster so it never groups again, along with the
     *  same thing's look-alikes elsewhere, drop the name-keyed curation, and remove the person, in one
     *  transaction ([IgnorePeopleUseCase]). For dismissing a junk or group-photo cluster. [onDone] runs on
     *  the main thread so the screen can pop back. */
    fun ignorePerson(personId: Long, onDone: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val userId = accountManager.getPrimaryUserId().first()
            val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
            ignorePeople(account, listOf(personId))
            faceIndexingScheduler.requestRecluster(userId)
            withContext(Dispatchers.Main) {
                // The page is leaving, so the confirmation is told from here rather than by the page.
                android.widget.Toast.makeText(context, R.string.person_msg_not_person, android.widget.Toast.LENGTH_SHORT).show()
                onDone()
            }
        }
    }

    /**
     * Hide this person from People and every suggestion ([HidePersonUseCase]); its photos and faces stay. A
     * named person and a never-named group alike. [onDone] runs on the main thread so the page can go back,
     * and the hide is then offered on the shared undo bar, whose Undo shows the person again. A person that
     * could not be hidden is told and the page stays.
     */
    fun hidePerson(personId: Long, onDone: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val account = accountManager.getPrimaryUserId().first()?.id ?: PhotoLocationEntity.LOCAL_USER
            val hidden = try {
                hidePersonUseCase(account, personId)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "hide person failed: ${e.javaClass.simpleName}")
                null
            }
            if (hidden == null) {
                _message.value = R.string.name_or_merge_failed
                return@launch
            }
            withContext(Dispatchers.Main) {
                // Offered after the page has left: the bar drops what was offered before a screen change.
                onDone()
                undoController.offer(UndoAction.PersonVisibility(listOf(personId), nowHidden = true))
            }
        }
    }

    /**
     * Attach photos to this person so they show under it and survive a rescan. Stored against the
     * person's name (the stable key across a rebuild), so the person must be named first.
     */
    fun addPhotos(personId: Long, photoKeys: Collection<String>) {
        if (photoKeys.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val account = accountManager.getPrimaryUserId().first()?.id ?: PhotoLocationEntity.LOCAL_USER
            val name = personDao.personById(personId)?.displayName
            if (name.isNullOrBlank()) return@launch
            faceEdits.edit {
                personManualPhotoDao.add(photoKeys.map { PersonManualPhotoEntity(account, name, it) })
                FaceCurationLog.manualPhotos(faceCurationTimeDao, account, name, photoKeys, removed = false, System.currentTimeMillis())
                // Refresh the cached count so the People tile matches the grid (which observes the manual
                // keys live); otherwise the tile stays stale until the next clustering rebuild.
                val manual = personManualPhotoDao.photoKeysForNameList(account, name)
                val count = personPhotoCount(faceDao.distinctPhotoKeysForPerson(account, personId), manual)
                val cover = resolveCover(account, personId, name)
                personDao.updateCoverAndCount(personId, cover, count)
            }
            _message.value = R.string.person_msg_added
        }
    }

    /**
     * Set the given photo as this person's cover. Applies now, and for a named person is also stored
     * against the name so the choice survives a clustering rebuild (resolved back to that person's face
     * on the photo). A photo with no detected face for this person cannot be a cover, so nothing changes
     * and a short message explains why.
     */
    fun setCover(personId: Long, photoKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val account = accountManager.getPrimaryUserId().first()?.id ?: PhotoLocationEntity.LOCAL_USER
            val faceId = faceDao.topFaceForPersonPhoto(account, personId, photoKey)
            if (faceId == null) {
                _message.value = R.string.person_cover_no_face
                return@launch
            }
            faceEdits.edit {
                personDao.updateCover(personId, faceId)
                val name = personDao.personById(personId)?.displayName
                if (!name.isNullOrBlank()) {
                    personCoverDao.set(PersonCoverEntity(account, name, photoKey))
                    FaceCurationLog.cover(faceCurationTimeDao, account, name, removed = false, System.currentTimeMillis())
                }
            }
        }
    }

    /** The person's cover face: their chosen cover when its photo is still one of their faces, else the
     *  clearest face. Used wherever the cached cover is recomputed after curation. */
    private suspend fun resolveCover(account: String, personId: Long, name: String?): String? {
        val chosen = name?.takeIf { it.isNotBlank() }
            ?.let { personCoverDao.photoKeyForName(account, it) }
            ?.let { key -> faceDao.topFaceForPersonPhoto(account, personId, key) }
        return chosen ?: faceDao.topFaceForPerson(account, personId)
    }
}

/**
 * Whether the page looks for a merge suggestion as its person's name is read again: only when a group
 * that was open unnamed ([wasNamed] false) has just been given a name. The first read ([wasNamed] null)
 * is the page opening, which looks for one on its own.
 */
/**
 * The point each photo's tile is centred on: the middle of the clearest of [faces] on it, as fractions of the
 * photo. A box stored in pixels (an older face, a coordinate past 1) or an empty one gives no point, so that
 * photo's tile keeps its centred crop. Pure so it is unit-tested without Android.
 */
internal fun faceFocusByPhoto(faces: List<FaceOnPhoto>): Map<String, Offset> {
    val best = HashMap<String, FaceOnPhoto>()
    for (face in faces) {
        val usable = face.boxLeft in 0f..1f && face.boxTop in 0f..1f && face.boxRight <= 1f && face.boxBottom <= 1f &&
            face.boxRight > face.boxLeft && face.boxBottom > face.boxTop
        if (!usable) continue
        val held = best[face.photoKey]
        if (held == null || face.score > held.score) best[face.photoKey] = face
    }
    return best.mapValues { (_, f) -> Offset((f.boxLeft + f.boxRight) / 2f, (f.boxTop + f.boxBottom) / 2f) }
}

/**
 * Whether auto-merge accepts the merge suggestion on its own: only when the candidate's mean face sits past
 * the join floor ([similarity] above [AUTO_MERGE_THRESHOLD]), the bar the background auto-merge holds; a
 * looser match is shown as a card for the user to decide.
 */
internal fun autoAcceptsSuggestion(similarity: Float): Boolean = similarity > AUTO_MERGE_THRESHOLD

internal fun looksForSuggestionOnNaming(wasNamed: Boolean?, isNamed: Boolean): Boolean =
    wasNamed == false && isNamed

/**
 * Whether the merge suggestion the page holds is dropped as the page looks again: once its candidate's
 * row ([candidateRow]) is gone, the candidate was merged away, so the card would offer a group that no
 * longer exists.
 */
internal fun dropsHeldSuggestion(candidateRow: PersonEntity?): Boolean = candidateRow == null

/**
 * Whether opening the page for [requested] reads the person again: not while the page still follows that
 * same person ([followedPersonId], with its read running in [following]), as when the page comes back from
 * the viewer. A read that ended, by a failure or with the people surfaces off, is started again.
 */
internal fun reloadsPersonPage(followedPersonId: Long?, requested: Long, following: Boolean): Boolean =
    !(following && followedPersonId == requested)

/** What a person page shows for its person: the visible name, whether it is the Unsorted bucket, and whether
 *  the person is gone while the page is open. */
internal data class PageIdentity(val name: String?, val isOther: Boolean, val gone: Boolean = false)

/** The page identity after [row] is read, [held] being the one shown so far: a row missing from the first
 *  read is an unnamed person, one missing later keeps what was shown, marked gone. */
internal fun pageIdentityAfter(held: PageIdentity?, row: PersonEntity?): PageIdentity = when {
    row != null -> PageIdentity(name = HiddenPersonToken.visibleName(row.displayName), isOther = row.isOther)
    held == null -> PageIdentity(name = null, isOther = false)
    else -> held.copy(gone = true)
}
