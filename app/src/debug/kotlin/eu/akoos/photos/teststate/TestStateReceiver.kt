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

package eu.akoos.photos.teststate

import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import android.util.Log
import androidx.sqlite.db.SimpleSQLiteQuery
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import eu.akoos.photos.data.api.DriveApiService
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.db.dao.AlbumPhotoMembershipDao
import eu.akoos.photos.data.db.dao.CloudAlbumDao
import eu.akoos.photos.data.db.dao.PhotoLabelDao
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.dao.PhotoLocationDao
import eu.akoos.photos.data.db.dao.SyncStateDao
import eu.akoos.photos.data.db.entity.PhotoListingEntity
import eu.akoos.photos.data.db.entity.PhotoLocationEntity
import eu.akoos.photos.data.label.PhotoLabelRepository
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.repository.LocalExifBackfillScheduler
import eu.akoos.photos.data.repository.drive.PhotosShareService
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.LocalMediaRepository
import eu.akoos.photos.domain.usecase.ForceUploadLocalUrisUseCase
import eu.akoos.photos.domain.usecase.ReconcileSyncStateUseCase
import eu.akoos.photos.util.CaptureDateOverride
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import me.proton.core.accountmanager.domain.AccountManager
import me.proton.core.domain.entity.UserId
import me.proton.core.network.data.ApiProvider
import org.json.JSONArray
import org.json.JSONObject

/**
 * DEBUG ONLY (debug source set, never in a release). Reads and sets up the state of the scripted
 * live test's own photos (names starting with [TEST_PREFIX]) without driving the screens.
 *
 * READ logs one JSON line per photo whose name starts with `prefix`: the device file and the Drive
 * link, how they pair, favourite, albums, labels, the capture time the app holds, a cached place.
 *   adb shell am broadcast -a eu.akoos.photos.DEBUG_TEST_STATE_READ -p <applicationId> --es req <id> --es prefix <prefix>
 *     [--ez refresh true]       the gallery's sync pass first (device rescan, Drive change feed, reconcile)
 *     [--ez exif true]          the gallery's device EXIF pass first (the capture-date check of device photos)
 *     [--es trash <id,id>]      whether these links are in the Drive trash (read from the server)
 *     [--es albums <name,name>] these albums' photos as the server lists them
 *
 * SETUP changes the test photos through the app's own code, so Drive holds the result for real.
 *   adb shell am broadcast -a eu.akoos.photos.DEBUG_TEST_STATE_SETUP -p <applicationId> --es req <id>
 *     [--es backup <uri,uri>]          the viewer's Back up for these device files
 *     [--es photos <linkId,linkId>]    the photos the next three apply to
 *     [--es albums <name,name>]        made when missing, the photos added
 *     [--ez favourite true]
 *     [--es labels <label,label>]
 *     [--es delete_albums <name,name>] the albums removed, their photos kept
 *
 * Output: `adb logcat -s TestState`, lines `<req> <kind> <json>` closed by `<req> end ...`. The ordered
 * broadcast's result data carries the whole answer when it is ready within [REPLY_MS].
 */
class TestStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val req = intent.getStringExtra("req")?.takeIf { REQ_RX.matches(it) } ?: "noreq"
        val appContext = context.applicationContext
        val work: suspend () -> JSONObject = when (intent.action) {
            ACTION_READ -> { { TestStateReader(appContext, req).read(intent) } }
            ACTION_SETUP -> { { TestStateSetup(appContext, req).setup(intent) } }
            else -> return
        }
        val pending = goAsync()
        val answer = CompletableDeferred<String>()
        // The work outlasts the broadcast timeout when it reaches Drive, so it runs on its own thread
        // and the broadcast is answered with whatever is ready by then.
        Thread {
            val out = try {
                runBlocking { work() }.put("ok", true)
            } catch (t: Throwable) {
                Log.e(TAG, "$req failed: ${t.message}", t)
                JSONObject().put("ok", false).put("error", t.message ?: t.javaClass.simpleName)
            }
            Log.i(TAG, "$req end ok=${out.optBoolean("ok")} ${out.optString("error")}".trimEnd())
            answer.complete(out.toString())
        }.start()
        Thread {
            val out = runBlocking { withTimeoutOrNull(REPLY_MS) { answer.await() } }
            pending.setResult(if (out != null) 1 else 0, out ?: "pending $req", null)
            pending.finish()
        }.start()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TestStateDeps {
    fun accountManager(): AccountManager
    fun database(): AppDatabase
    fun photoListingDao(): PhotoListingDao
    fun syncStateDao(): SyncStateDao
    fun membershipDao(): AlbumPhotoMembershipDao
    fun cloudAlbumDao(): CloudAlbumDao
    fun photoLabelDao(): PhotoLabelDao
    fun photoLocationDao(): PhotoLocationDao
    fun labelRepository(): PhotoLabelRepository
    fun driveRepository(): DrivePhotoRepository
    fun localMediaRepository(): LocalMediaRepository
    fun localExifBackfill(): LocalExifBackfillScheduler
    fun forceUpload(): ForceUploadLocalUrisUseCase
    fun reconcile(): ReconcileSyncStateUseCase
    fun shareService(): PhotosShareService
    fun apiProvider(): ApiProvider
}

private const val TAG = "TestState"
private const val ACTION_READ = "eu.akoos.photos.DEBUG_TEST_STATE_READ"
private const val ACTION_SETUP = "eu.akoos.photos.DEBUG_TEST_STATE_SETUP"
private const val TEST_PREFIX = "pfpt_"
private const val REPLY_MS = 8_000L
private val REQ_RX = Regex("[A-Za-z0-9_-]{1,40}")

private fun Intent.list(key: String): List<String> =
    getStringExtra(key).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }

private fun requireTestName(name: String, what: String) =
    require(name.startsWith(TEST_PREFIX)) { "$what '$name' is not a test name ($TEST_PREFIX...)" }

private class TestStateReader(private val context: Context, private val req: String) {
    private val deps = EntryPointAccessors.fromApplication(context, TestStateDeps::class.java)

    suspend fun read(intent: Intent): JSONObject {
        val prefix = intent.getStringExtra("prefix").orEmpty()
        requireTestName(prefix, "prefix")
        val userId = deps.accountManager().getPrimaryUserId().first()
        if (intent.getBooleanExtra("refresh", false)) refresh(userId)
        // Without the health gate, as the map runs it: a warm test phone would otherwise hold the walk.
        if (intent.getBooleanExtra("exif", false)) deps.localExifBackfill().backfillAll(userId, respectHealthGate = false)
        val out = JSONObject()
        val photos = JSONArray()
        for (photo in photosNamed(prefix, userId)) {
            Log.i(TAG, "$req photo $photo")
            photos.put(photo)
        }
        out.put("photos", photos)
        val trashIds = intent.list("trash")
        if (trashIds.isNotEmpty() && userId != null) {
            val inTrash = driveTrashLinkIds(userId)
            val trash = JSONObject()
            for (id in trashIds) trash.put(id, id in inTrash)
            Log.i(TAG, "$req trash $trash")
            out.put("trash", trash)
        }
        val albumNames = intent.list("albums")
        if (albumNames.isNotEmpty() && userId != null) {
            val albums = JSONArray()
            for (name in albumNames) {
                requireTestName(name, "album")
                val album = serverAlbum(userId, name)
                Log.i(TAG, "$req album $album")
                albums.put(album)
            }
            out.put("albums", albums)
        }
        if (intent.getBooleanExtra("syncCounts", false)) {
            val counts = syncCounts()
            Log.i(TAG, "$req syncCounts $counts")
            out.put("syncCounts", counts)
        }
        val settings = settings()
        Log.i(TAG, "$req settings $settings")
        out.put("settings", settings)
        return out
    }

    /** sync_state rows grouped by status, queue state and source, with how many keep a cloud link, a backup stamp or a hash. */
    private fun syncCounts(): JSONArray {
        val groups = JSONArray()
        deps.database().query(
            SimpleSQLiteQuery(
                "SELECT status, queued, queueSource, COUNT(*), SUM(cloudFileId IS NOT NULL), " +
                    "SUM(backedUpAtMs IS NOT NULL), SUM(localHash != ''), MIN(lastSyncAttemptMs), MAX(lastSyncAttemptMs) " +
                    "FROM sync_state GROUP BY status, queued, queueSource ORDER BY status, queued, queueSource",
            ),
        ).use { c ->
            while (c.moveToNext()) {
                groups.put(
                    JSONObject()
                        .put("status", c.getString(0))
                        .put("queued", c.getInt(1))
                        .put("source", c.getString(2) ?: JSONObject.NULL)
                        .put("rows", c.getLong(3))
                        .put("cloudLink", c.getLong(4))
                        .put("backedUp", c.getLong(5))
                        .put("hash", c.getLong(6))
                        .put("firstAttemptMs", c.getLong(7))
                        .put("lastAttemptMs", c.getLong(8)),
                )
            }
        }
        return groups
    }

    /** What a pull on the timeline runs before the grid is read again, without starting an upload. */
    private suspend fun refresh(userId: UserId?) {
        deps.localMediaRepository().notifyMediaChanged()
        if (userId == null) return
        runCatching { deps.driveRepository().refreshCloudPhotosIncremental(userId) }
            .onFailure { Log.w(TAG, "$req refresh: change feed failed: ${it.message}") }
        deps.reconcile().invoke(userId).collect {}
    }

    private suspend fun photosNamed(prefix: String, userId: UserId?): List<JSONObject> {
        val userKey = deps.labelRepository().currentUserKey()
        val prefs = context.settingsDataStore.data.first()
        val favoriteIds = prefs[SettingsKeys.FAVORITE_IDS].orEmpty()
        val dateOverrides = CaptureDateOverride.parse(prefs[SettingsKeys.DOWNLOAD_DATE_OVERRIDES])
        val listed = userId?.let { listingRowsNamed(it, prefix) }.orEmpty().associateBy { it.linkId }
        val albumNames = deps.cloudAlbumDao().getOwned().associate { it.linkId to it.name }
        val paired = HashSet<String>()
        val out = ArrayList<JSONObject>()
        for (file in deviceFilesNamed(prefix)) {
            val sync = deps.syncStateDao().getByUri(file.uri)
            val cloudId = sync?.cloudFileId
            val row = cloudId?.let { listed[it] ?: deps.photoListingDao().getByLinkId(it) }
            if (row != null) paired += row.linkId
            val item = deps.localMediaRepository().queryByUri(file.uri)
            val json = JSONObject()
                .put("name", file.name)
                .put("kind", if (row != null) "synced" else "local")
                .put("uri", file.uri)
                .put("path", file.path)
                .put("mediaStoreDateTaken", file.dateTaken)
                .put("mediaStoreDateAdded", file.dateAdded)
                .put("localCaptureMs", item?.dateTaken ?: JSONObject.NULL)
                .put("localCaptureExplicit", item?.dateTakenIsExplicit ?: JSONObject.NULL)
                .put("dateOverrideMs", dateOverrides[file.uri]?.captureMs ?: JSONObject.NULL)
                .put("sync", sync?.status?.name ?: JSONObject.NULL)
                .put("syncCloudId", cloudId ?: JSONObject.NULL)
            if (row != null) putCloud(json, row, userKey, albumNames, listOf(row.linkId, file.uri))
            else json.put("favourite", file.uri in favoriteIds)
                .put("labels", JSONArray(labelsOf(userKey, listOf(file.uri))))
                .put("place", placeOf(userKey, file.uri))
            out += json
        }
        for (row in listed.values) {
            if (row.linkId in paired) continue
            val sync = deps.syncStateDao().getByCloudId(row.linkId)
            val json = JSONObject()
                .put("name", row.displayName)
                .put("kind", "cloud")
                .put("uri", sync?.localUri ?: JSONObject.NULL)
                .put("sync", sync?.status?.name ?: JSONObject.NULL)
            putCloud(json, row, userKey, albumNames, listOf(row.linkId))
            out += json
        }
        return out
    }

    private suspend fun putCloud(
        json: JSONObject,
        row: PhotoListingEntity,
        userKey: String,
        albumNames: Map<String, String>,
        labelKeys: List<String>,
    ) {
        val tags = row.toDomain().tags
        val albumIds = deps.membershipDao().observeAlbumIdsForPhotos(setOf(row.linkId)).first().map { it.albumLinkId }
        json.put("linkId", row.linkId)
            .put("captureMs", row.captureTime * 1000L)
            .put("favourite", 0 in tags)
            .put("albums", JSONArray(albumIds.map { albumNames[it] ?: it }.sorted()))
            .put("labels", JSONArray(labelsOf(userKey, labelKeys)))
            .put("place", labelKeys.any { placeOf(userKey, it) })
            .put("mime", row.mimeType)
            .put("size", row.sizeBytes)
    }

    private suspend fun labelsOf(userKey: String, keys: List<String>): List<String> =
        deps.photoLabelDao().labelsForKeys(userKey, keys).map { it.label }.distinct().sorted()

    private suspend fun placeOf(userKey: String, id: String): Boolean =
        deps.photoLocationDao().getById(userKey, id) != null ||
            deps.photoLocationDao().getById(PhotoLocationEntity.LOCAL_USER, id) != null

    private suspend fun listingRowsNamed(userId: UserId, prefix: String): List<PhotoListingEntity> {
        val ids = ArrayList<String>()
        deps.database().query(
            SimpleSQLiteQuery(
                "SELECT linkId, displayName FROM photo_listing WHERE userId = ? AND displayName LIKE ?",
                arrayOf<Any>(userId.id, "$prefix%"),
            ),
        ).use { c -> while (c.moveToNext()) if (c.getString(1).startsWith(prefix)) ids += c.getString(0) }
        return if (ids.isEmpty()) emptyList() else deps.photoListingDao().getByLinkIds(ids)
    }

    private class DeviceFile(val uri: String, val name: String, val path: String?, val dateTaken: Long, val dateAdded: Long)

    private fun deviceFilesNamed(prefix: String): List<DeviceFile> {
        val files = ArrayList<DeviceFile>()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
        )
        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            projection,
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf("$prefix%"),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (!name.startsWith(prefix)) continue
                val collection = when (c.getInt(2)) {
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else -> continue
                }
                files += DeviceFile(
                    uri = ContentUris.withAppendedId(collection, c.getLong(0)).toString(),
                    name = name,
                    path = c.getString(3),
                    dateTaken = c.getLong(4),
                    dateAdded = c.getLong(5),
                )
            }
        }
        return files
    }

    /** The link ids in the Drive trash, as its listing pages name them (no per-link hydration). */
    private suspend fun driveTrashLinkIds(userId: UserId): Set<String> {
        val volumeId = deps.shareService().getVolumeId(userId)
        val manager = deps.apiProvider().get<DriveApiService>(userId)
        val ids = HashSet<String>()
        var page = 0
        while (true) {
            val groups = deps.shareService().networkSemaphore.withPermit {
                manager.invoke { getVolumeTrash(volumeId, page) }.valueOrThrow.trash
            }
            if (groups.isEmpty()) break
            groups.forEach { ids += it.linkIds }
            page++
        }
        return ids
    }

    private suspend fun serverAlbum(userId: UserId, name: String): JSONObject {
        val album = deps.cloudAlbumDao().getOwned().filter { it.name == name }
        val json = JSONObject().put("name", name).put("count", album.size)
        val one = album.singleOrNull() ?: return json
        val children = deps.driveRepository().loadAlbumChildren(userId, one.linkId)
        return json.put("linkId", one.linkId).put("photos", JSONArray(children.map { it.linkId }))
    }

    private suspend fun settings(): JSONObject {
        val prefs = context.settingsDataStore.data.first()
        return JSONObject()
            .put("renameToCaptureDate", prefs[SettingsKeys.RENAME_TO_CAPTURE_DATE] ?: false)
            .put("stripOnUpload", prefs[SettingsKeys.STRIP_ON_UPLOAD] ?: false)
            .put("wifiOnly", prefs[SettingsKeys.SYNC_WIFI_ONLY] != false)
    }
}

private class TestStateSetup(private val context: Context, private val req: String) {
    private val deps = EntryPointAccessors.fromApplication(context, TestStateDeps::class.java)
    private var failed = 0

    suspend fun setup(intent: Intent): JSONObject {
        val userId = deps.accountManager().getPrimaryUserId().first() ?: error("signed out")
        val backup = intent.list("backup")
        if (backup.isNotEmpty()) step("backup ${backup.size}") {
            for (uri in backup) requireTestName(deps.localMediaRepository().queryByUri(uri)?.displayName.orEmpty(), "file")
            deps.forceUpload().forceUpload(userId, backup)
        }
        val photos = intent.list("photos").map { id ->
            val row = deps.photoListingDao().getByLinkId(id) ?: error("no listing row for $id")
            requireTestName(row.displayName, "photo")
            row
        }
        for (name in intent.list("albums")) {
            requireTestName(name, "album")
            val albumId = step("album $name") { albumNamed(userId, name) } ?: continue
            for (row in photos) step("add ${row.displayName} to $name") {
                val r = deps.driveRepository().addPhotosToAlbum(userId, albumId, listOf(row.linkId))
                check(row.linkId in r.succeededLinkIds) { "not added (failed ${r.failedLinkIds})" }
            }
        }
        if (intent.getBooleanExtra("favourite", false)) for (row in photos) step("favourite ${row.displayName}") {
            check(deps.driveRepository().setCloudFavorite(userId, row.toDomain(), favorite = true)) { "the write was refused" }
        }
        val labels = intent.list("labels")
        if (labels.isNotEmpty() && photos.isNotEmpty()) step("labels $labels") {
            labels.forEach { requireTestName(it, "label") }
            deps.labelRepository().addLabels(photos.map { it.linkId }, labels)
        }
        for (name in intent.list("delete_albums")) {
            requireTestName(name, "album")
            step("delete album $name") {
                val ids = deps.cloudAlbumDao().getOwned().filter { it.name == name }.map { it.linkId }
                for (id in ids) deps.driveRepository().deleteAlbum(userId, id, deletePhotosToo = false)
                ids.size
            }
        }
        return JSONObject().put("failed", failed).also { check(failed == 0) { "$failed step(s) failed" } }
    }

    /** The own album named [name], made when there is none. */
    private suspend fun albumNamed(userId: UserId, name: String): String {
        deps.cloudAlbumDao().getOwned().firstOrNull { it.name == name }?.let { return it.linkId }
        return deps.driveRepository().createDriveAlbum(userId, name).linkId
    }

    private suspend fun <T> step(what: String, block: suspend () -> T): T? =
        try {
            block().also { Log.i(TAG, "$req step done: $what${if (it is Int) " ($it)" else ""}") }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failed++
            Log.w(TAG, "$req step failed: $what: ${e.message}")
            null
        }
}
