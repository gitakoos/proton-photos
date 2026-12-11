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

package eu.akoos.photos.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import eu.akoos.photos.data.offline.ReplaceFollowSource
import eu.akoos.photos.data.preferences.FreeUpUncheckedStoreImpl
import eu.akoos.photos.data.preferences.ShortCloudCopyStoreImpl
import eu.akoos.photos.data.repository.XAttrClaimedSizeReader
import eu.akoos.photos.data.repository.DrivePhotoRepositoryImpl
import eu.akoos.photos.data.repository.DriveReplaceFollowSource
import eu.akoos.photos.data.repository.LocalMediaRepositoryImpl
import eu.akoos.photos.data.repository.SyncStateRepositoryImpl
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.FreeUpUncheckedStore
import eu.akoos.photos.domain.repository.DriveCopyClaimedSize
import eu.akoos.photos.domain.repository.ShortCloudCopyStore
import eu.akoos.photos.domain.repository.LocalMediaRepository
import eu.akoos.photos.domain.repository.SyncStateRepository
import eu.akoos.photos.domain.usecase.CloudPhotoExifRewriter
import eu.akoos.photos.domain.usecase.CloudPhotoExifRewriterImpl
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindLocalMediaRepository(impl: LocalMediaRepositoryImpl): LocalMediaRepository

    @Binds
    @Singleton
    abstract fun bindDrivePhotoRepository(impl: DrivePhotoRepositoryImpl): DrivePhotoRepository

    @Binds
    @Singleton
    abstract fun bindSyncStateRepository(impl: SyncStateRepositoryImpl): SyncStateRepository

    @Binds
    @Singleton
    abstract fun bindCloudPhotoExifRewriter(impl: CloudPhotoExifRewriterImpl): CloudPhotoExifRewriter

    @Binds
    @Singleton
    abstract fun bindFreeUpUncheckedStore(impl: FreeUpUncheckedStoreImpl): FreeUpUncheckedStore

    @Binds
    @Singleton
    abstract fun bindShortCloudCopyStore(impl: ShortCloudCopyStoreImpl): ShortCloudCopyStore

    @Binds
    @Singleton
    abstract fun bindChangedCopyReplaceStore(
        impl: eu.akoos.photos.data.preferences.ChangedCopyReplaceStoreImpl,
    ): eu.akoos.photos.domain.repository.ChangedCopyReplaceStore

    @Binds
    @Singleton
    abstract fun bindDriveCopyClaimedSize(impl: XAttrClaimedSizeReader): DriveCopyClaimedSize

    @Binds
    @Singleton
    abstract fun bindReplaceFollowSource(impl: DriveReplaceFollowSource): ReplaceFollowSource
}
