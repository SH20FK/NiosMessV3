package ru.nios.mess.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import ru.nios.mess.core.crypto.AndroidKeyStoreVault
import ru.nios.mess.core.data.AppearanceStore
import ru.nios.mess.core.data.CredentialHelper
import ru.nios.mess.core.data.MessengerRepository
import ru.nios.mess.core.data.NiosDatabase
import ru.nios.mess.core.network.NiosIdAuthClient
import ru.nios.mess.core.network.NiosWsClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideVault(@ApplicationContext context: Context): AndroidKeyStoreVault =
        AndroidKeyStoreVault(context)

    @Provides
    @Singleton
    fun provideAuthClient(httpClient: OkHttpClient): NiosIdAuthClient =
        NiosIdAuthClient(httpClient = httpClient)

    @Provides
    @Singleton
    fun provideWsClient(
        httpClient: OkHttpClient,
        authClient: NiosIdAuthClient,
        vault: AndroidKeyStoreVault,
    ): NiosWsClient = NiosWsClient(
        httpClient = httpClient,
        authClient = authClient,
        vault = vault,
    )

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): NiosDatabase =
        Room.databaseBuilder(context, NiosDatabase::class.java, "niosmess_v3.db")
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    @Singleton
    fun provideAppearanceStore(@ApplicationContext context: Context): AppearanceStore =
        AppearanceStore(context)

    @Provides
    @Singleton
    fun provideCredentialHelper(@ApplicationContext context: Context): CredentialHelper =
        CredentialHelper(context)

    @Provides
    @Singleton
    fun provideMessengerRepository(
        wsClient: NiosWsClient,
        database: NiosDatabase,
        vault: AndroidKeyStoreVault,
    ): MessengerRepository = MessengerRepository(
        wsClient = wsClient,
        database = database,
        vault = vault,
    )
}
