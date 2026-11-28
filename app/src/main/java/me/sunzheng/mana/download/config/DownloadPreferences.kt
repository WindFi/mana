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
 * 下载并发数配置(架构设计文档 section 4.3).
 *
 * - 默认 [DEFAULT_CONCURRENCY] = 2, 硬边界 `1..5`([MIN_CONCURRENCY] / [MAX_CONCURRENCY]).
 * - 管理页与设置页共用 `global` SharedPreferences 的同一个键, 任意一侧修改都会通过
 *   [OnSharedPreferenceChangeListener] 广播到所有实例(含调度器).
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

    /** 调度器的非 UI 回调(不依赖主线程, 单例生命周期内有效). */
    private val concurrencyListeners = CopyOnWriteArrayList<() -> Unit>()

    private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_CONCURRENCY) {
            val value = getMaxConcurrency()
            if (_maxConcurrency.value != value) {
                _maxConcurrency.postValue(value)
            }
            concurrencyListeners.forEach { listener -> listener() }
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

    /** 当前配置的 host(可能为空串, 下载前由 [DownloadUrlResolver] 做合法性校验). */
    fun getHost(): String =
        preferences.getString(PreferenceManager.Global.STR_KEY_HOST, "") ?: ""

    fun addOnConcurrencyChangedListener(listener: () -> Unit) {
        concurrencyListeners.add(listener)
    }

    fun removeOnConcurrencyChangedListener(listener: () -> Unit) {
        concurrencyListeners.remove(listener)
    }
}
