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

package eu.akoos.photos.data.notification

/**
 * The single allocation ledger for every system notification id the app posts under.
 *
 * A notification id is process-wide: two posters sharing one id overwrite each other, and a cancel
 * from either tears down whatever the other put in the shade. That includes foreground-service
 * notifications, where the collision also decides whether the service keeps running. Declaring the
 * ids next to the code that posts them cannot catch a clash, so every fixed id lives here and each
 * call site reads it from here.
 *
 * Adding an id means adding a public `const val` below. `NotificationIdsTest` reads the constants
 * reflectively and fails on a duplicate or on anything that lands inside [ALBUM_DOWNLOAD_RANGE].
 */
object NotificationIds {

    /** Upload progress on the backup worker's foreground notification. */
    const val SYNC_WORKER = 4243

    /** The keep-alive backup service's permanent foreground notification. */
    const val BACKGROUND_SYNC_SERVICE = 4244

    /**
     * The delete-after-backup consent prompt. Stable across upgrades: it is the only handle on a
     * post an older build left in the shade, and nothing else can dismiss it.
     */
    const val DELETE_CONSENT = 4245

    /** The "a newer version exists" one-shot from the background release check. */
    const val UPDATE_AVAILABLE = 4246

    /** The screenshot overlay service's foreground notification. */
    const val SCREENSHOT_OVERLAY = 4247

    /** The cloud metadata-save worker's foreground notification. */
    const val METADATA_EDIT = 4248

    /** The initial face-indexing foreground service's progress notification. */
    const val FACE_INDEXING = 4249

    /** The Google Takeout import worker's foreground progress notification. */
    const val IMPORT = 4250

    /** The Takeout import's terminal summary. Its own id so WorkManager's teardown of the ongoing
     *  foreground post ([IMPORT]) does not take the summary down with it. */
    const val IMPORT_DONE = 4251

    /** The import staging worker's foreground progress notification (the review-queue prep pass, ahead
     *  of any upload). Its own id so it never collides with the direct-import posts above. */
    const val IMPORT_STAGE = 4252

    /** The GIF export foreground service's ongoing "creating GIF" progress notification, torn down with the
     *  service once the encode/upload finishes. */
    const val GIF_EXPORT = 4253

    /** The GIF export's terminal failure notice. Its own id so the service's stopForeground teardown of the
     *  ongoing progress post ([GIF_EXPORT]) does not take the failure notice down with it. */
    const val GIF_EXPORT_DONE = 4254

    /** The initial semantic-search indexing foreground service's progress notification. */
    const val SEMANTIC_INDEXING = 4255

    /** The common on-device model-download foreground service's progress notification (face, text
     *  recognition and photo search share it, one download at a time). */
    const val MODEL_DOWNLOAD = 4256

    /** The ML sync worker's foreground progress notification, while face and search data is saved to or
     *  restored from Proton Drive. */
    const val ML_SYNC = 4257

    /** The label sync worker's foreground progress notification, while labels are saved to or restored from
     *  Proton Drive. */
    const val LABEL_SYNC = 4258

    /** The notice that hidden photos were moved back to the gallery by a sign-out the user did not
     *  ask for. */
    const val VAULT_RESCUE = 4259

    /** The notice that an edit of a cloud-only photo or video could not be uploaded to Proton Drive. */
    const val EDIT_UPLOAD_FAILED = 4260

    /** The compression of photos already on Drive: its foreground progress. */
    const val CLOUD_COMPRESS = 4261

    /** Its summary once a run ends, apart from the progress post WorkManager takes down. */
    const val CLOUD_COMPRESS_DONE = 4262

    /** The sign-out notice that hidden photos stayed in the app because Drive could not confirm their copies;
     *  its own id, so it stands beside the notice about the photos the sign-out took out. */
    const val VAULT_KEPT_FOR_DRIVE = 4263

    /** The notice that an edited copy was saved but could not be put into the album it was edited from. */
    const val EDIT_ALBUM_ADD_FAILED = 4264

    /** A device file another app changed took its Drive copy's place. */
    const val CHANGED_COPY_REPLACED = 4265

    /** A changed device file went up as a copy beside its Drive photo, which could not be replaced. */
    const val CHANGED_COPY_KEPT = 4266

    /** A changed device file was not uploaded: its Drive photo cannot take another's place. */
    const val CHANGED_COPY_NOT_UPLOADED = 4267

    /**
     * Reserved for album downloads, which take one id per run so two concurrent downloads keep
     * separate entries in the shade instead of overwriting each other. No fixed id may fall in here.
     */
    val ALBUM_DOWNLOAD_RANGE: IntRange =
        ALBUM_DOWNLOAD_FIRST until (ALBUM_DOWNLOAD_FIRST + ALBUM_DOWNLOAD_SPAN)

    /**
     * The id an album-download run posts under, derived from [seed] (the worker's UUID hash) and
     * always inside [ALBUM_DOWNLOAD_RANGE]. `mod` rather than `abs`, because `abs(Int.MIN_VALUE)`
     * stays negative and would land the run outside the reserved block.
     */
    fun albumDownload(seed: Int): Int = ALBUM_DOWNLOAD_FIRST + seed.mod(ALBUM_DOWNLOAD_SPAN)

    private const val ALBUM_DOWNLOAD_FIRST = 5_000
    private const val ALBUM_DOWNLOAD_SPAN = 50_000
}
