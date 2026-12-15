<p align="center">
  <a href="https://www.photosforproton.eu"><img src="https://raw.githubusercontent.com/gitakoos/proton-photos/beta/docs/banner.png" alt="Photos for Proton on a phone and a desktop" width="100%" /></a>
</p>

<p align="center">
  <a href="https://github.com/gitakoos/proton-photos/releases/latest"><img src="https://img.shields.io/badge/Download-Android-8B7CFF?style=for-the-badge&logo=android&logoColor=white" alt="Download for Android" /></a>
  <a href="https://github.com/gitakoos/photos-desktop/releases/latest"><img src="https://img.shields.io/badge/Download-Windows%20%C2%B7%20Linux%20%C2%B7%20macOS-8B7CFF?style=for-the-badge" alt="Download for Windows, Linux and macOS" /></a>
</p>

<p align="center">
  <a href="https://github.com/gitakoos/proton-photos">Android app</a> ·
  <a href="https://github.com/gitakoos/photos-desktop">Desktop app</a> ·
  <a href="https://www.photosforproton.eu">www.photosforproton.eu</a>
</p>

<p align="center">
  End-to-end encrypted photo backup and browsing for your Proton Drive Photos library.<br />
  <strong>Unofficial</strong> open-source Android client built mostly on Proton's own Drive SDK by
  <a href="https://akoos.eu">Akoos</a>. Not affiliated with Proton AG.
</p>

<p align="center">
  <a href="https://github.com/gitakoos/proton-photos/releases/latest"><img src="https://img.shields.io/github/v/release/gitakoos/proton-photos?label=release&color=blue" alt="Release" /></a>
  <a href="https://github.com/gitakoos/proton-photos/releases"><img src="https://img.shields.io/github/downloads/gitakoos/proton-photos/total?label=all%20downloads&color=8B7CFF" alt="Downloads" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-green" alt="License" /></a>
  <img src="https://img.shields.io/badge/minSdk-26-orange" alt="Min SDK" />
  <a href="https://www.photosforproton.eu"><img src="https://img.shields.io/badge/website-photosforproton.eu-8B7CFF" alt="Website" /></a>
</p>

<p align="center">
  <a href="https://www.buymeacoffee.com/akoos"><img src="https://img.shields.io/badge/Buy%20me%20a%20coffee-100f0f?logo=buymeacoffee&logoColor=FFDD00" alt="Buy me a coffee" /></a>
</p>

## Features

| Area | What you get |
| --- | --- |
| **End-to-end encrypted** | Photos, videos, albums and names encrypted with ProtonCore + GoOpenPGP. |
| **Backup** | Per-folder or back-up-everything (with a per-folder exclude list), Wi-Fi-only, continuous (uploads start seconds after capture and resume after a reboot), parallel uploads. Optional lighter uploads that compress photos and videos to a quality you pick, leaving the on-device originals untouched. Auto re-pairs your library after a reinstall; optional delete-after-backup that routes removed copies to the system trash so they stay recoverable, plus one-tap or automatic scheduled free-up of already-backed-up copies. An Activity screen shows uploads, downloads and offline saves in progress, the photos still waiting to upload, and a history of finished transfers. Import a Google Photos or Ente export, or any zip or folder of photos, straight into Proton Drive, keeping each photo's original date and place and each Live Photo with its video. Back up photos straight from other apps' share menu, and make photos and videos already on Drive smaller. |
| **Browse & find** | Pinch-zoom timeline that regroups by day, month or year, a year-jump scrubber, a calendar view (a hero photo and editable place per day, type-to-jump search), a photo map of your located shots with offline place names, per-place pages, search (places, dates and phrases like last week, type, date, label and sync filters, accent-insensitive, exact phrases, file names and the text written on a photo, plus opt-in on-device search by describing a photo, with themes such as beaches, food and pets in Collection), a spinning globe and a places browser, and a memories page (On this day, seasons). |
| **Albums & sharing** | An Albums tab with reorderable shortcut tiles and a grid or list you arrange by hand; cloud-native encrypted albums with custom covers, their own sort and grouping and a custom photo order; share by email with viewer or editor roles, manage members and invites, give public links an expiry date, and save albums shared with you into your own library; send several photos as one ZIP, plain or password-locked; mirror device folders to matching Drive albums. When adding photos, see which albums already hold each one and filter the picker to photos not yet in any album. |
| **Organize** | Multi-select by long-press or by dragging across the grid, in the timeline, albums and device folders, with bulk back-up, download, add-to-album, delete, hide and strip; up to five labels per photo, with rename, merge and label filters; a duplicate finder for exact and visually similar photos, on device and in the cloud, with a review step before removing extras; per-folder browsing; a display-only timeline filter; share to any other app. |
| **Edit** | Photo editor (thirteen adjustments, tone curves, per-colour HSL, filters, frames, styled text, redact, rotate, free-form crop, undo and redo, saved as a copy or over the original), a collage maker, and a tool to hide faces; video editor (trim, crop, rotate, combine clips, music overlay, grab a frame, make a GIF, strips location metadata); edit a photo's date, place and description on device, synced and cloud photos; RAW, DNG and JPEG XL previews; open a photo from any app straight into the viewer or editor. |
| **People & on-device AI** | Find the people in your photos and videos, name, hide or correct them, all on the device, and read and copy the text inside a photo. The face and text models run on the device, are downloaded once, and work without a Proton account. |
| **Backup to Proton Drive** | Faces and names, the search index, labels, album order, hidden items and settings are saved encrypted to your own Drive and kept in step with your other phones and the desktop app, so another device shows your people and searches by content without scanning again. |
| **No account needed** | Use the whole app without a Proton account: device photos, albums, folders, the map, search, face recognition and the duplicate finder all work signed out. Sign in any time to add end-to-end encrypted cloud backup and sync, with no data loss. |
| **Privacy & lock** | Hide any photo, or a whole cloud album, and restore it from the Hidden screen: photos only on this device move into a locked area behind biometric or PIN with a blur overlay, while backed-up and cloud-only photos are hidden from your timeline with the Drive copy never moved or deleted. Per-field metadata stripping (GPS, camera, timestamp, software) on upload or in bulk, including formats such as HEIC that can't be edited in place. Mirror-to-local so your on-device copy matches the cloud, in-app cloud trash, and a configurable app lock with timeout. |
| **Hardened** | The library, hidden photos, settings, transfer history and photos opened from Drive kept encrypted on the phone, TLS cert pinning on every Proton call, a strict host allowlist with cleartext blocked, no app state carried in cloud auto-backup or device transfer, and logs stripped from release builds. |
| **Comfort** | Make any cloud photo available offline, pinned at full quality with an offline badge, a Search filter and a storage readout; a full-screen viewer with deep zoom, slideshow, motion-photo playback, double-tap skip, audio track and subtitle choice and frame-by-frame video scrubbing with a filmstrip preview; photo details with the people in a photo and a map of where it was taken; an optional edge-to-edge grid for a denser, gapless timeline; an opt-in screenshot bar to edit, share, upload or link a new screenshot; a background thumbnail warm-up for smooth scrolling, a home-screen widget (including a Cloud Photos mode served from the encrypted cache), an in-app FAQ, an in-app updater, a choice of app icons including disguises, an option to set the app as your default gallery and photo picker, a Set as action for wallpapers and contact photos, Ultra HDR photos shown in HDR, 12 languages, a 12 or 24-hour clock, light, dark and system themes with a pure-black AMOLED option, and 11 colour palettes. |

## Install

Download the latest APK from the [releases page](https://github.com/gitakoos/proton-photos/releases/latest) and tap to install.

### Verify your download

Every release asset shows its SHA-256 on the [releases page](https://github.com/gitakoos/proton-photos/releases). Compare it on a computer with:

```bash
shasum -a 256 photosforproton-arm64-v8a-release.apk
```

The APK signing certificate is always:

`SHA-256: 873eaac45e7027873d7a5161b5c96af29de0556072f6b52413f1b6a999fbfc6c`

Check it on Android with [AppVerifier](https://github.com/soupslurpr/AppVerifier), or on a computer with:

```bash
apksigner verify --print-certs photosforproton-arm64-v8a-release.apk
```

## Architecture

Clean architecture in a single module, with strict one-way layer dependencies:

| Layer | Holds | Depends on |
|---|---|---|
| **Presentation** | Jetpack Compose screens, ViewModels, navigation, theme | Domain |
| **Domain** | Entities, repository interfaces, use cases, pure Kotlin, no Android imports | none |
| **Data** | Drive API client, crypto wrapper, Room database, DataStore, repository implementations, WorkManager workers | Domain |

Hilt binds the Data implementations to the Domain interfaces; every Proton Drive feature lives under `data/repository/drive/` (detailed below).

## Project structure

```
app/src/main/kotlin/eu/akoos/photos/
├── presentation/     UI: Composables + ViewModels
│   ├── auth/         Sign-in
│   ├── onboarding/   First-launch wizard (about, backup mode, folder pick, privacy, metadata mirror, lock, appearance, permissions)
│   ├── gallery/      Photos tab + multi-select
│   ├── albums/       Albums tab + detail + sharing
│   ├── shared/       Shared-with-me albums tab
│   ├── folders/      Per-device-folder detail + multi-select
│   ├── memories/     On this day + seasons memories
│   ├── calendar/     Calendar view + per-day metadata editor
│   ├── metadata/     Date, place and description editor
│   ├── map/          Photo map (osmdroid thumbnail pins, place drawer, city search)
│   ├── places/       Places browser (countries, cities, place search)
│   ├── location/     Per-place detail page
│   ├── people/       People page, naming, merging, hidden people
│   ├── person/       Per-person page + Find more photos
│   ├── viewer/       Full-screen photo / video viewer
│   ├── editor/       Photo + video editor
│   ├── collage/      Collage maker
│   ├── gifmaker/     GIF from a video
│   ├── search/       Search with filename + content filters
│   ├── duplicates/   Duplicate finder (exact + visually similar)
│   ├── importer/     Google Photos, Ente and zip/folder import
│   ├── offline/      Make photos available offline
│   ├── hidden/       Hidden vault (PIN / biometric)
│   ├── picker/       Photo picker for other apps
│   ├── share/        Back up to Drive from other apps' share menu
│   ├── news/         In-app News
│   ├── settings/     Settings, About, Privacy, Permissions, Activity, Language, Theme, Palette, Trash, FAQ
│   ├── lock/         App lock
│   ├── updater/      In-app update orchestration
│   ├── whatsnew/     Post-update highlights
│   ├── common/       Shared composables (ErrorPopup, ConfirmDialog, EmptyState, ThemedSnackbar)
│   ├── util/         Presentation-layer helpers (formatters, focus helpers)
│   └── theme/        Colour tokens + palette factories
├── domain/           Pure domain layer
│   ├── entity/
│   ├── repository/   Interfaces
│   └── usecase/
├── data/             Implementations + IO
│   ├── api/          Retrofit Drive API + DTOs
│   ├── crypto/       DriveCryptoHelper (ProtonCore wrapper)
│   ├── db/           Room DAOs / entities / migrations
│   ├── repository/   incl. LocalExifBackfillScheduler + CloudGpsBackfillScheduler
│   │   │             (geotag + capture-date recovery for on-device
│   │   │             and cloud photos)
│   │   └── drive/    Drive backend split per concern (Upload, Download,
│   │                 Stream, Album, AlbumSharing, AlbumCryptoChain,
│   │                 CloudTrash, ThumbnailDecryptScheduler, …)
│   ├── sdk/          Proton Drive SDK routes
│   ├── localcrypto/  On-device encryption of the library, settings and caches
│   ├── sharedbackup/ Backup to Proton Drive runner + store
│   ├── mlsync/       Face data export, import and merge across devices
│   ├── settingssync/ Settings shared across devices
│   ├── label/        Photo labels + their Drive backup
│   ├── albumorder/   Custom album photo order + its Drive backup
│   ├── face/         Face detection, embedding + grouping
│   ├── semantic/     Search by describing a photo
│   ├── ocr/          Text recognition
│   ├── ml/           Shared ML helpers (video frames, previews, model side-load)
│   ├── image/        Extra decoders (RAW, JPEG XL, Ultra HDR) + thumbnails
│   ├── importer/     Import readers + Drive matching
│   ├── preferences/  DataStore
│   ├── updater/      APK download + install
│   ├── hidden/       Hidden-vault storage
│   ├── offline/      Offline pinned-photo blobs
│   ├── transfer/     Live transfer state + history log
│   ├── upload/       Upload-side photo + video compression, mirror + album-add helpers
│   └── …             autosave, details, gif, notification, share
├── crypto/           Thumbnail decryption in its own process
├── di/               Hilt modules (Core, Network, Database, Repository,
│                     WorkManager, Updater, News, Stub)
├── navigation/       Single NavGraph
├── util/             Cross-cutting helpers (Exif, NetworkObserver, ErrorMessageSanitizer,
│                     OfflineGeocoder for offline reverse-geocoding from a bundled GeoNames dataset)
├── worker/           WorkManager workers
├── service/          Background-sync, face and search indexing, model download and GIF export
│                     services + boot receiver + screenshot quick-action overlay
├── widget/           Home-screen widget (4 modes incl. Cloud Photos from encrypted cache)
└── App.kt + MainHostActivity.kt
```

## Tech stack

- Kotlin · Jetpack Compose · Material 3
- Hilt (DI) · Room (DB) · Coil (images) · OkHttp + Retrofit (network) · Media3/ExoPlayer (video) · [osmdroid](https://github.com/osmdroid/osmdroid) (map tiles)
- Offline place names from the [GeoNames](https://www.geonames.org/) cities15000 dataset (CC BY 4.0), bundled under `app/src/main/assets`
- [ProtonCore Android](https://github.com/ProtonMail/protoncore_android) (GPL-3.0) + [GoOpenPGP](https://github.com/ProtonMail/gopenpgp) for auth, keys, crypto
- Drive API reference: [ProtonDriveApps/android-drive](https://github.com/ProtonDriveApps/android-drive)
- Min SDK 26 (Android 8) · Target SDK 35

## What's reused vs. what's built here

This project **uses the published `me.proton.core:*` libraries as-is** (no forks, no modifications). All Drive feature code is written from scratch against the publicly documented Drive API. Requests carry a client-specific app-version / User-Agent so Proton's servers see this independent client for what it is, rather than impersonating the official app.

**ProtonCore modules consumed** (all `me.proton.core:*` v36.8.1, GPL-3.0, via Maven Central; see `gradle/libs.versions.toml` for the exact list):

- Auth & account: `auth`, `account`, `account-manager`, `user`, `human-verification`
- Crypto & keys: `crypto`, `crypto-android`, `key`
- Network: `network`, `network-data`
- UI plumbing: `presentation`, `presentation-compose`, `account-manager-presentation-compose`, `human-verification-presentation`, `payment-presentation`
- Features & misc: `plan`, `feature-flag`, `data-room`, `util-*`, country/push/challenge/notification helpers, `*-dagger` bind modules for Hilt
- Recovery: `account-recovery`, `user-recovery`

Telemetry / observability modules are pulled in (transitively required by some dagger modules) but **the app does not emit any telemetry events**; there is no analytics call site anywhere in the codebase.

**What this app implements on top** (`app/src/main/kotlin/eu/akoos/photos/data/repository/drive/`):

| File | Responsibility |
|---|---|
| `PhotoUploadService` | Per-file streaming upload pipeline: 4 MB blocks → encrypt + sign → CDN PUT in parallel (bounded). Manifest = sorted block-hash concat + detached signature. Block spill files in `cacheDir`. |
| `PhotoDownloadService` | Cloud → device. Stream + decrypt + apply `DATE_TAKEN` from `captureTime + zone offset`. Optional album subfolder. |
| `PhotoStreamService` | Incremental cloud-state sync (mutation journal). Owns `createOrGetPhotosVolume` lazy bootstrap. |
| `AlbumService` | Album CRUD: create / rename / set-cover, add/remove photos (batched). Mirrors selected device folders into matching Drive albums. |
| `AlbumCryptoChain` | Single source of truth for album-share key selection: album NodeKey decrypt, photo parent-key resolution, and the share-context bundle that downstream code reuses. |
| `AlbumSharingService` | Public link mint, email invite (PKESK encrypt to invitee + sign) with viewer / editor roles, member + invitation management (revoke / remove), leave or stop sharing, shared-with-me (primary + v2 backup endpoints), accept / decline, and server-side "Save to my library" copy. The multi-step share popup (email chips, role picker, optional message) is wired through this service. |
| `PhotosShareService` | Per-user key cache (volumeId, shareId, rootLinkId, rootLinkKeyBytes, rootNodeHashKey) + shared API semaphore. Wiped on sign-out. |
| `PhotosVolumeBootstrap` | First-run Photos volume + share + root-link creation. Handles `ALREADY_EXISTS` race via `getVolumes()` fallback. |
| `CloudTrashService` | Cloud trash listing, restore (`moveTrashLinks`), permanent delete; surfaced as the in-app Trash screen. |
| `ThumbnailDecryptScheduler` | On-demand + background thumbnail decryption: resolves visible cells first (priority-ordered with prefetch), warms the rest of the library in the background, and keeps the decrypted-thumbnail cache within a size budget by evicting the least-recently-used. |
| `RecentUploadsTracker` | Short-TTL (90 s) recently-uploaded-linkIds map; stops stale rows from blocking cloud-delete propagation. |
| `LinkDetailHelpers`, `ThumbnailHelpers`, `PhotoEntityBuilder` | Shared helpers (batch link metadata, JPEG thumbnail ≤512 px, DTO → Room entity mapping). |

Plus the layers around them:

- `data/api/`: Retrofit interface + DTOs for `/drive/photos/*`, `/drive/v2/*`, block uploads, sharing endpoints.
- `data/crypto/DriveCryptoHelper.kt`: thin wrapper over `me.proton.core:crypto*` (no custom crypto primitives; PGP delegated entirely to upstream).
- `data/db/`: Room schema for the local mutation journal (`PhotoListingEntity`, `SyncStateEntity`) with exported schemas + migrations.
- `domain/usecase/`: `UploadPendingUseCase`, `ReconcileSyncStateUseCase`, `DownloadPhotosUseCase`, `FreeUpSpaceUseCase`, `DeletePhotoUseCase`, `GetGalleryItemsUseCase`, `CategorizeItem`.
- `worker/`: `SyncWorker`, `AlbumDownloadWorker`, `FreeUpSpaceWorker`, `CachePruneWorker` (WorkManager + foreground service notifications, battery-aware constraints).
- `presentation/`: Jetpack Compose UI (gallery, viewer, editor, albums, settings, …) and ViewModels.

No private endpoints, no undocumented APIs, no obfuscation (`-dontobfuscate` in `proguard-rules.pro` so the released APK can be byte-compared to a fresh build from this source).

## Contributing

Development happens on the [`beta`](https://github.com/gitakoos/proton-photos/tree/beta) branch. `main` holds the stable releases and `preview` the test builds. Pull requests go against `beta`. See [CONTRIBUTING.md](CONTRIBUTING.md) for how to build, the commit rules and how pull requests are reviewed.

## Disclaimer

Not affiliated with Proton AG. Proton, Proton Drive, and Proton Photos are trademarks of Proton AG. Built against the publicly documented Drive API with no proprietary code from Proton.

## Author

[**Akoos**](https://akoos.eu): creator and maintainer.

## License

[GPL-3.0](LICENSE): matches the upstream `me.proton.core:*` libraries this app links against.
