package me.sunzheng.mana.download.config

import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import dagger.hilt.android.qualifiers.ApplicationContext
import me.sunzheng.mana.utils.PreferenceManager
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 下载并发数与自定义保存路径配置(架构设计文档 section 3.3.2).
 *
 * - 并发数默认 [DEFAULT_CONCURRENCY] = 2, 硬边界 `1..5`([MIN_CONCURRENCY] / [MAX_CONCURRENCY]).
 * - 管理页与设置页共用 `global` SharedPreferences 的同一组键, 任意一侧修改都会通过
 *   [OnSharedPreferenceChangeListener] 实时刷新 UI.
 * - 路径变更监听仅服务于 UI 刷新, 引擎活跃任务暂停由调度器在 `mutex` 锁内同步完成,
 *   严禁在路径变更监听中异步驱动引擎暂停.
 * - 另提供 `host` 读取(下载 URL 补全需要), 避免调度器反向依赖 UI 层的 `@Named("host")`.
 */
@Singleton
class DownloadPreferences @Inject constructor(@ApplicationContext context: Context) {

    companion object {
        const val DEFAULT_CONCURRENCY = 2
        const val MIN_CONCURRENCY = 1
        const val MAX_CONCURRENCY = 5

        /** 纯函数形式的钳制逻辑, 便于 JVM 单测(不依赖 Android Context). */
        @JvmStatic
        fun clampConcurrency(value: Int): Int = value.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)

        private const val KEY_CONCURRENCY = PreferenceManager.Global.INT_KEY_DOWNLOAD_CONCURRENCY
        private const val KEY_STORAGE_MODE = PreferenceManager.Global.STR_KEY_DOWNLOAD_STORAGE_MODE
        private const val KEY_CUSTOM_URI = PreferenceManager.Global.STR_KEY_DOWNLOAD_CUSTOM_URI
        private const val KEY_CUSTOM_LABEL = PreferenceManager.Global.STR_KEY_DOWNLOAD_CUSTOM_LABEL
    }

    private val appContext = context.applicationContext

    private val preferences: SharedPreferences by lazy {
        appContext.getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE
        )
    }

    private val _maxConcurrency = MutableLiveData(getMaxConcurrency())

    /** 并发数变更的响应式广播(管理页 / 设置页实时同步). */
    val maxConcurrency: LiveData<Int>
        get() = _maxConcurrency

    private val _pathConfig = MutableLiveData(getPathConfig())

    /** 下载路径配置的响应式广播(仅用于设置页与下载管理页 UI 刷新). */
    val pathConfig: LiveData<DownloadPathConfig>
        get() = _pathConfig

    /** 调度器的并发数变更回调(不依赖主线程, 单例生命周期内有效). */
    private val concurrencyListeners = CopyOnWriteArrayList<() -> Unit>()

    /** 路径变更回调(仅服务于跨入口 UI 刷新, 不得用于驱动引擎异步暂停). */
    private val pathListeners = CopyOnWriteArrayList<() -> Unit>()

    private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            KEY_CONCURRENCY -> {
                val value = getMaxConcurrency()
                if (_maxConcurrency.value != value) {
                    _maxConcurrency.postValue(value)
                }
                concurrencyListeners.forEach { listener -> listener() }
            }
            KEY_STORAGE_MODE,
            KEY_CUSTOM_URI,
            KEY_CUSTOM_LABEL -> {
                val config = getPathConfig()
                if (_pathConfig.value != config) {
                    _pathConfig.postValue(config)
                }
                pathListeners.forEach { listener -> listener() }
            }
        }
    }

    init {
        preferences.registerOnSharedPreferenceChangeListener(changeListener)
    }

    fun getMaxConcurrency(): Int =
        clampConcurrency(
            preferences.getInt(KEY_CONCURRENCY, DEFAULT_CONCURRENCY)
        )

    fun setMaxConcurrency(value: Int) {
        preferences.edit()
            .putInt(KEY_CONCURRENCY, clampConcurrency(value))
            .apply()
    }

    fun getPathConfig(): DownloadPathConfig {
        val mode = StorageMode.fromWireValue(
            preferences.getString(KEY_STORAGE_MODE, StorageMode.DEFAULT.wireValue)
        )
        if (mode == StorageMode.DEFAULT) {
            return DownloadPathConfig()
        }
        val uri = preferences.getString(KEY_CUSTOM_URI, "")?.takeIf { it.isNotBlank() }
        val label = preferences.getString(KEY_CUSTOM_LABEL, "")?.takeIf { it.isNotBlank() }
        return DownloadPathConfig(
            mode = mode,
            customTreeUri = uri,
            customLabel = label
        )
    }

    fun setCustomSafPath(treeUri: String, label: String) {
        preferences.edit()
            .putString(KEY_STORAGE_MODE, StorageMode.CUSTOM_SAF.wireValue)
            .putString(KEY_CUSTOM_URI, treeUri)
            .putString(KEY_CUSTOM_LABEL, label)
            .apply()
        _pathConfig.postValue(getPathConfig())
    }

    fun resetToDefaultPath() {
        preferences.edit()
            .putString(KEY_STORAGE_MODE, StorageMode.DEFAULT.wireValue)
            .putString(KEY_CUSTOM_URI, "")
            .putString(KEY_CUSTOM_LABEL, "")
            .apply()
        _pathConfig.postValue(getPathConfig())
    }

    /** 当前配置的 host(可能为空串, 下载前由 [DownloadUrlResolver] 做合法性校验). */
    fun getHost(): String =
        preferences.getString(PreferenceManager.Global.STR_KEY_HOST, "") ?: ""

    fun addOnConcurrencyChangedListener(listener: () -> Unit) {
        concurrencyListeners.add(listener)
    }

    fun removeOnConcurrencyChangedListener(listener: () -> Unit) {
        concurrencyListeners.remove(listener)
    }

    /** 注册路径变更回调(仅服务于 UI 摘要刷新, 引擎暂停由调度器在锁内同步执行). */
    fun addOnPathChangedListener(listener: () -> Unit) {
        pathListeners.add(listener)
    }

    fun removeOnPathChangedListener(listener: () -> Unit) {
        pathListeners.remove(listener)
    }
}
