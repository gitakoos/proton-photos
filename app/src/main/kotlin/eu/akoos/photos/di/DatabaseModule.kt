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

import android.content.Context
import androidx.room.Room
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import eu.akoos.photos.data.db.dao.FaceCurationTimeDao
import eu.akoos.photos.data.db.dao.LocalExifCheckDao
import eu.akoos.photos.data.db.dao.AlbumOrderDao
import eu.akoos.photos.data.db.dao.PendingCloudCompressDao
import me.proton.core.eventmanager.domain.EventListener
import me.proton.core.account.data.db.AccountDatabase
import me.proton.core.auth.data.db.AuthDatabase
import me.proton.core.challenge.data.db.ChallengeDatabase
import me.proton.core.featureflag.data.db.FeatureFlagDatabase
import me.proton.core.humanverification.data.db.HumanVerificationDatabase
import me.proton.core.key.data.db.KeySaltDatabase
import me.proton.core.key.data.db.PublicAddressDatabase
import me.proton.core.eventmanager.data.db.EventMetadataDatabase
import me.proton.core.notification.data.local.db.NotificationDatabase
import me.proton.core.observability.data.db.ObservabilityDatabase
import me.proton.core.telemetry.data.db.TelemetryDatabase
import me.proton.core.user.data.db.AddressDatabase
import me.proton.core.user.data.db.UserDatabase
import me.proton.core.usersettings.data.db.OrganizationDatabase
import me.proton.core.usersettings.data.db.UserSettingsDatabase
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.db.Migrations
import eu.akoos.photos.data.db.encryption.EncryptedOpenHelperFactory
import eu.akoos.photos.data.db.dao.AlbumPhotoMembershipDao
import eu.akoos.photos.data.db.dao.CloudAlbumDao
import eu.akoos.photos.data.db.dao.ClusterSummaryDao
import eu.akoos.photos.data.db.dao.DayMetaDao
import eu.akoos.photos.data.db.dao.FaceDao
import eu.akoos.photos.data.db.dao.FaceScanDao
import eu.akoos.photos.data.db.dao.ImageEmbeddingDao
import eu.akoos.photos.data.db.dao.PhotoTextDao
import eu.akoos.photos.data.db.dao.ImportAlbumMemberDao
import eu.akoos.photos.data.db.dao.ImportHistoryDao
import eu.akoos.photos.data.db.dao.ImportStagedDao
import eu.akoos.photos.data.db.dao.ImportUploadedDao
import eu.akoos.photos.data.db.dao.ListingSweepSnapshotDao
import eu.akoos.photos.data.db.dao.LocalTagDao
import eu.akoos.photos.data.db.dao.PerceptualHashDao
import eu.akoos.photos.data.db.dao.NotPersonDao
import eu.akoos.photos.data.db.dao.PersonDao
import eu.akoos.photos.data.db.dao.PersonCoverDao
import eu.akoos.photos.data.db.dao.PendingMetadataEditDao
import eu.akoos.photos.data.db.dao.PersonManualPhotoDao
import eu.akoos.photos.data.db.dao.PersonHiddenDao
import eu.akoos.photos.data.db.dao.PersonNameDao
import eu.akoos.photos.data.db.dao.PhotoLabelDao
import eu.akoos.photos.data.db.dao.DriveCopyAppliedDao
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.dao.PhotoLocationDao
import eu.akoos.photos.data.db.dao.SyncStateDao
import eu.akoos.photos.data.db.dao.UploadAlbumTargetDao
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class DatabaseModule {

    @Multibinds
    abstract fun bindEventListeners(): Set<@JvmSuppressWildcards EventListener<*, *>>

    @Binds
    abstract fun bindAccountDatabase(db: AppDatabase): AccountDatabase

    @Binds
    abstract fun bindUserDatabase(db: AppDatabase): UserDatabase

    @Binds
    abstract fun bindAddressDatabase(db: AppDatabase): AddressDatabase

    @Binds
    abstract fun bindKeySaltDatabase(db: AppDatabase): KeySaltDatabase

    @Binds
    abstract fun bindPublicAddressDatabase(db: AppDatabase): PublicAddressDatabase

    @Binds
    abstract fun bindHumanVerificationDatabase(db: AppDatabase): HumanVerificationDatabase

    @Binds
    abstract fun bindFeatureFlagDatabase(db: AppDatabase): FeatureFlagDatabase

    @Binds
    abstract fun bindAuthDatabase(db: AppDatabase): AuthDatabase

    @Binds
    abstract fun bindChallengeDatabase(db: AppDatabase): ChallengeDatabase

    @Binds
    abstract fun bindNotificationDatabase(db: AppDatabase): NotificationDatabase

    @Binds
    abstract fun bindUserSettingsDatabase(db: AppDatabase): UserSettingsDatabase

    @Binds
    abstract fun bindOrganizationDatabase(db: AppDatabase): OrganizationDatabase

    @Binds
    abstract fun bindEventMetadataDatabase(db: AppDatabase): EventMetadataDatabase

    @Binds
    abstract fun bindObservabilityDatabase(db: AppDatabase): ObservabilityDatabase

    @Binds
    abstract fun bindTelemetryDatabase(db: AppDatabase): TelemetryDatabase

    @Binds
    abstract fun bindLabelWriteGate(gate: eu.akoos.photos.data.label.WorkLabelWriteGate): eu.akoos.photos.data.label.LabelWriteGate

    companion object {

        @Provides
        @Singleton
        fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "proton_photos.db")
                .openHelperFactory(EncryptedOpenHelperFactory(context))
                .addMigrations(*Migrations.ALL)
                .build()

        // @Singleton on each DAO so we don't allocate a fresh wrapper per injection;
        // the underlying [AppDatabase] is @Singleton and DAOs are stateless wrappers,
        // so caching one instance per app lifetime is correct and cheaper.
        @Provides
        @Singleton
        fun provideSyncStateDao(db: AppDatabase): SyncStateDao = db.syncStateDao()

        @Provides
        @Singleton
        fun providePhotoListingDao(db: AppDatabase): PhotoListingDao = db.photoListingDao()

        @Provides
        @Singleton
        fun provideDayMetaDao(db: AppDatabase): DayMetaDao = db.dayMetaDao()

        @Provides
        @Singleton
        fun provideCloudAlbumDao(db: AppDatabase): CloudAlbumDao = db.cloudAlbumDao()

        @Provides
        @Singleton
        fun provideAlbumPhotoMembershipDao(db: AppDatabase): AlbumPhotoMembershipDao =
            db.albumPhotoMembershipDao()

        @Provides
        @Singleton
        fun provideLocalTagDao(db: AppDatabase): LocalTagDao = db.localTagDao()

        @Provides
        @Singleton
        fun providePhotoLocationDao(db: AppDatabase): PhotoLocationDao = db.photoLocationDao()

        @Provides
        @Singleton
        fun providePerceptualHashDao(db: AppDatabase): PerceptualHashDao = db.perceptualHashDao()

        @Provides
        @Singleton
        fun provideUploadAlbumTargetDao(db: AppDatabase): UploadAlbumTargetDao =
            db.uploadAlbumTargetDao()

        @Provides
        @Singleton
        fun providePendingMetadataEditDao(db: AppDatabase): PendingMetadataEditDao =
            db.pendingMetadataEditDao()

        @Provides
        @Singleton
        fun providePendingCloudCompressDao(db: AppDatabase): PendingCloudCompressDao =
            db.pendingCloudCompressDao()

        @Provides
        @Singleton
        fun provideImportStagedDao(db: AppDatabase): ImportStagedDao =
            db.importStagedDao()

        @Provides
        @Singleton
        fun provideImportHistoryDao(db: AppDatabase): ImportHistoryDao =
            db.importHistoryDao()

        @Provides
        @Singleton
        fun provideImportUploadedDao(db: AppDatabase): ImportUploadedDao =
            db.importUploadedDao()

        @Provides
        @Singleton
        fun provideImportAlbumMemberDao(db: AppDatabase): ImportAlbumMemberDao =
            db.importAlbumMemberDao()

        @Provides
        @Singleton
        fun provideListingSweepSnapshotDao(db: AppDatabase): ListingSweepSnapshotDao =
            db.listingSweepSnapshotDao()

        @Provides
        @Singleton
        fun provideFaceDao(db: AppDatabase): FaceDao = db.faceDao()

        @Provides
        @Singleton
        fun providePersonDao(db: AppDatabase): PersonDao = db.personDao()

        @Provides
        @Singleton
        fun provideFaceScanDao(db: AppDatabase): FaceScanDao = db.faceScanDao()

        @Provides
        @Singleton
        fun providePersonManualPhotoDao(db: AppDatabase): PersonManualPhotoDao = db.personManualPhotoDao()

        @Provides
        @Singleton
        fun provideNotPersonDao(db: AppDatabase): NotPersonDao = db.notPersonDao()

        @Provides
        @Singleton
        fun providePersonCoverDao(db: AppDatabase): PersonCoverDao = db.personCoverDao()

        @Provides
        @Singleton
        fun providePersonNameDao(db: AppDatabase): PersonNameDao = db.personNameDao()

        @Provides
        @Singleton
        fun providePersonHiddenDao(db: AppDatabase): PersonHiddenDao = db.personHiddenDao()

        @Provides
        @Singleton
        fun provideFaceCurationTimeDao(db: AppDatabase): FaceCurationTimeDao = db.faceCurationTimeDao()

        @Provides
        @Singleton
        fun provideLocalExifCheckDao(db: AppDatabase): LocalExifCheckDao = db.localExifCheckDao()

        @Provides
        @Singleton
        fun provideAlbumOrderDao(db: AppDatabase): AlbumOrderDao = db.albumOrderDao()

        @Provides
        @Singleton
        fun provideClusterSummaryDao(db: AppDatabase): ClusterSummaryDao = db.clusterSummaryDao()

        @Provides
        @Singleton
        fun provideImageEmbeddingDao(db: AppDatabase): ImageEmbeddingDao = db.imageEmbeddingDao()

        @Provides
        @Singleton
        fun providePhotoTextDao(db: AppDatabase): PhotoTextDao = db.photoTextDao()

        @Provides
        @Singleton
        fun providePhotoLabelDao(db: AppDatabase): PhotoLabelDao = db.photoLabelDao()

        @Provides
        @Singleton
        fun provideDriveCopyAppliedDao(db: AppDatabase): DriveCopyAppliedDao = db.driveCopyAppliedDao()
    }
}
