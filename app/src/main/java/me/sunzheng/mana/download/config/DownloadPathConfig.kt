package me.sunzheng.mana.download.config

/**
 * 下载保存路径模式(架构设计文档 section 3.3.2).
 */
enum class StorageMode(val wireValue: String) {
    DEFAULT("default"),
    CUSTOM_SAF("custom_saf");

    companion object {
        @JvmStatic
        fun fromWireValue(value: String?): StorageMode =
            if (value == CUSTOM_SAF.wireValue) CUSTOM_SAF else DEFAULT
    }
}

/**
 * 当前生效的下载路径配置快照(纯 Kotlin, 零 Android 依赖).
 */
data class DownloadPathConfig(
    val mode: StorageMode = StorageMode.DEFAULT,
    val customTreeUri: String? = null,
    val customLabel: String? = null
) {
    val isCustomSaf: Boolean
        get() = mode == StorageMode.CUSTOM_SAF

    /** 当前生效的自定义 SAF treeUri; DEFAULT 模式或 URI 空白时返回 null. */
    val activeStorageRootUri: String?
        get() = customTreeUri?.takeIf { mode == StorageMode.CUSTOM_SAF && it.isNotBlank() }
}
