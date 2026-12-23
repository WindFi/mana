package me.sunzheng.mana.appfunction.di

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import me.sunzheng.mana.appfunction.data.AppFunctionBangumiRepository
import me.sunzheng.mana.appfunction.data.AppFunctionLocalDataSource
import me.sunzheng.mana.appfunction.data.DefaultAppFunctionBangumiRepository
import me.sunzheng.mana.appfunction.data.ManaAppFunctionApiProvider
import me.sunzheng.mana.appfunction.data.RetrofitManaAppFunctionApiProvider
import me.sunzheng.mana.appfunction.data.RoomAppFunctionLocalDataSource
import me.sunzheng.mana.appfunction.domain.AppFunctionNavigator
import me.sunzheng.mana.appfunction.domain.AppFunctionSessionGate
import me.sunzheng.mana.appfunction.domain.DefaultAppFunctionSessionGate
import me.sunzheng.mana.appfunction.domain.ManaAppFunctionHandler
import me.sunzheng.mana.appfunction.launch.AndroidAppFunctionNavigator
import javax.inject.Qualifier
import javax.inject.Singleton

/** IO dispatcher qualifier dedicated to the AppFunction module. / AppFunction 模块专用 IO 调度器限定符。 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppFunctionIoDispatcher

/** Main dispatcher qualifier dedicated to launching Activities from AppFunction. / AppFunction 前台拉起专用主线程调度器限定符。 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppFunctionMainDispatcher

/**
 * Hilt entry point used by KSP-generated `ManaAppFunctionService` to retrieve [ManaAppFunctionHandler].
 *
 * 供 KSP 生成的 `ManaAppFunctionService` 从 `SingletonComponent` 获取 [ManaAppFunctionHandler] 的 Hilt 入口。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ManaAppFunctionEntryPoint {
    fun handler(): ManaAppFunctionHandler
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AppFunctionModule {

    @Binds
    @Singleton
    abstract fun bindSessionGate(
        impl: DefaultAppFunctionSessionGate,
    ): AppFunctionSessionGate

    @Binds
    @Singleton
    abstract fun bindApiProvider(
        impl: RetrofitManaAppFunctionApiProvider,
    ): ManaAppFunctionApiProvider

    @Binds
    @Singleton
    abstract fun bindLocalDataSource(
        impl: RoomAppFunctionLocalDataSource,
    ): AppFunctionLocalDataSource

    @Binds
    @Singleton
    abstract fun bindBangumiRepository(
        impl: DefaultAppFunctionBangumiRepository,
    ): AppFunctionBangumiRepository

    @Binds
    @Singleton
    abstract fun bindNavigator(
        impl: AndroidAppFunctionNavigator,
    ): AppFunctionNavigator

    companion object {
        @Provides
        @Singleton
        @AppFunctionIoDispatcher
        fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

        @Provides
        @Singleton
        @AppFunctionMainDispatcher
        fun provideMainDispatcher(): CoroutineDispatcher = Dispatchers.Main.immediate
    }
}
