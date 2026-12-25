package me.sunzheng.mana.appfunction.domain

import java.util.UUID

/**
 * Outcome of launching a foreground host Activity from an AppFunction call.
 *
 * 从 AppFunction 前台拉起宿主 Activity 的确认结果。
 */
sealed interface ActivityLaunchResult {
    data object Launched : ActivityLaunchResult
    data class Blocked(val reason: String) : ActivityLaunchResult
}

/**
 * Abstraction for launching Mana's foreground detail and player Activities.
 *
 * 前台拉起番剧详情页与播放页的抽象契约，便于领域层保持纯 JVM 可测。
 */
interface AppFunctionNavigator {
    suspend fun openBangumiDetail(bangumiId: UUID): ActivityLaunchResult

    suspend fun playEpisode(
        bangumiId: UUID,
        episodeId: UUID,
        position: Int,
    ): ActivityLaunchResult
}
