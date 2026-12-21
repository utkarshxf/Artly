package com.orion.templete.di

import android.content.Context
import android.util.Log
import androidx.room.Room
import com.orion.templete.data.local.AppDatabase
import com.flashcall.me.data.local.dao.UserDao
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.storage.FirebaseStorage
import com.orion.templete.data.call.CallManagerImpl
import com.orion.templete.data.chat.ChatSessionImpl
import com.orion.templete.data.chat.stickers.StickerRepositoryImpl
import com.orion.templete.data.network.ApiService
import com.orion.templete.data.network.ColdStartRetryInterceptor
import com.orion.templete.data.network.ApiService.Companion.baseurl
import com.orion.templete.data.repository.uploadRepositoryImplementation
import com.orion.templete.data.repository.ArtistRepositoryImplementation
import com.orion.templete.data.repository.ArtworkRepositoryImplementation
import com.orion.templete.data.repository.LoginRepositoryImplementation
import com.orion.templete.data.repository.UserRepositoryImplementation
import com.orion.templete.data.repository.chat.ChatRepositoryImpl
import com.orion.templete.domain.call.CallManager
import com.orion.templete.domain.repository.chat.StickerRepository
import com.orion.templete.domain.repository.uploadRepository
import com.orion.templete.domain.repository.ArtistRepository
import com.orion.templete.domain.repository.ArtworkRepository
import com.orion.templete.domain.repository.LoginRepository
import com.orion.templete.domain.repository.UserRepository
import com.orion.templete.domain.repository.chat.ChatRepository
import com.orion.templete.domain.repository.chat.ChatSession
import com.orion.templete.util.SecureStorage
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object  AppModule {
    @Provides
    fun provideContext(@ApplicationContext context: Context): Context {
        return context
    }
    @Provides
    @Singleton
    fun provideOkHttpClient(context: Context): OkHttpClient {
        return OkHttpClient.Builder()
            // The backend runs on Azure's free plan, which sleeps when idle; the first request can take ~1 min to wake it
            .readTimeout(90, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val token = SecureStorage(context).getToken()
                Log.d("AppModule", "Token: $token")
                val originalRequest = chain.request()
                val newRequestBuilder = originalRequest.newBuilder()
                // Add the Authorization header only if the token is not null
                token?.let {
                    newRequestBuilder.header("Authorization", "Bearer $it")
                    Log.d("AppModule", "Token: $it")
                }
                val newRequest = newRequestBuilder.build()
                chain.proceed(newRequest)
            }
            // One retry for the cold start after idle, so the first open of the day does not land on the error screen
            .addInterceptor(ColdStartRetryInterceptor())
            .build()
    }

    @Provides
    @Singleton
    fun providesFirebaseAuth(): FirebaseAuth {
        return FirebaseAuth.getInstance()
    }

    @Provides
    @Singleton
    fun providesFirestore(): FirebaseFirestore {
        return FirebaseFirestore.getInstance()
    }

    @Provides
    @Singleton
    fun provideApiService(okHttpClient: OkHttpClient): ApiService {
        return Retrofit.Builder()
            .client(okHttpClient)
            .baseUrl(baseurl)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
    }
    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context
    ): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            AppDatabase.DATABASE_NAME
        )
            .fallbackToDestructiveMigration() // Remove this in production
            .build()
    }
    @Provides
    @Singleton
    fun provideFavouriteDao(database: AppDatabase) = database.favouriteDao()
    @Provides
    fun provideArtWorkRepository(apiService: ApiService, secureStorage: SecureStorage): ArtworkRepository {
        return ArtworkRepositoryImplementation(apiService = apiService, secureStorage = secureStorage)
    }
    @Provides
    fun provideAIRepository(
        apiService: ApiService,
        @ApplicationContext context: Context
    ): uploadRepository {
        return uploadRepositoryImplementation(
            apiService = apiService,
            context = context
        )
    }
    @Provides
    fun provideUserRepository(
        apiService: ApiService,
        firebaseAuth: FirebaseAuth,
        @ApplicationContext context: Context
    ): LoginRepository {
        return LoginRepositoryImplementation(
            apiService = apiService,
            db = firebaseAuth,
            context = context
        )
    }
    @Provides
    fun artistRepository(
        apiService: ApiService,
        context: Context
    ): ArtistRepository {
        return ArtistRepositoryImplementation(
            apiService = apiService,
            context = context
        )
    }
    @Provides
    fun userRepository(
        apiService: ApiService,
        userDao: UserDao,
        context: Context,
        secureStorage: SecureStorage
    ): UserRepository {
        return UserRepositoryImplementation(apiService ,userDao ,context, secureStorage)
    }

    // ---- Chat (Instagram-style DMs): Firestore + Storage + FCM, session with a backend-minted custom token
    @Provides
    @Singleton
    fun provideFirebaseStorage(): FirebaseStorage {
        return FirebaseStorage.getInstance()
    }

    @Provides
    @Singleton
    fun provideFirebaseMessaging(): FirebaseMessaging {
        return FirebaseMessaging.getInstance()
    }

    @Provides
    @Singleton
    fun provideChatSession(impl: ChatSessionImpl): ChatSession {
        return impl
    }

    @Provides
    @Singleton
    fun provideChatRepository(impl: ChatRepositoryImpl): ChatRepository {
        return impl
    }

    // ---- Stickers: the user's own collection, sent in chats
    @Provides
    @Singleton
    fun provideStickerRepository(impl: StickerRepositoryImpl): StickerRepository {
        return impl
    }

    // ---- Calls (1:1 audio / video in chat, Agora): one manager for the process; the call screen, the foreground
    // service and the notification buttons all talk to it
    @Provides
    @Singleton
    fun provideCallManager(impl: CallManagerImpl): CallManager {
        return impl
    }

    @Provides
    @Singleton
    fun provideUserDao(database: AppDatabase): UserDao {
        return database.userDao()
    }
}
