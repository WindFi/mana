package me.sunzheng.mana.ui.onair

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.home.main.OnAirRow
import me.sunzheng.mana.ui.components.ManaImage
import me.sunzheng.mana.ui.motion.CoverAnchorRole
import me.sunzheng.mana.ui.motion.bangumiCoverAnchor
import me.sunzheng.mana.utils.HostUtil
import me.sunzheng.mana.utils.PreferenceManager

private val CoverCornerShape = RoundedCornerShape(8.dp)
internal const val SUMMARY_PREVIEW_MAX_CHARS = 140

/**
 * 首页列表项（对位 `item_onairfragment.xml`）：封面 + 标题 + 副标题 + 放送日，外加收藏态角标。
 *
 * 1:1 语义：
 * - 标题随「日文优先」偏好切换（有日文用日文，否则回退中文）；
 * - 封面走 [ManaImage] 并显式给目标尺寸（96×128dp），空 URL 不加载破图；
 * - 放送日格式沿用 `formatter_day_airdate` + `weeks` 资源数组。
 *
 * 共享元素：封面用 [sharedBangumiCover]，key 由 `ManaRoutes.sharedElementCoverKey(id)` 统一生成，
 * 首页 / 收藏 / 搜索三条入口与详情页头图共用同一个 key（架构 10.2）。
 */
@Composable
fun OnAirItem(
    row: OnAirRow,
    jaFirst: Boolean,
    modifier: Modifier = Modifier,
    host: String? = null,
    weeks: List<String>? = null,
    onClick: () -> Unit,
) {
    val bangumi = row.bangumi
    val resolvedHost = if (host != null) {
        host
    } else {
        val context = LocalContext.current
        remember(context) { readConfiguredHost(context) }
    }
    val coverUrl = remember(resolvedHost, bangumi.image, bangumi.coverImage?.url) {
        (bangumi.image ?: bangumi.coverImage?.url)
            ?.takeIf { it.isNotBlank() }
            ?.let { HostUtil.makeUp(resolvedHost, it) }
    }
    val coverPlaceholderColor = remember(bangumi.coverImage?.dominantColor, bangumi.cover_color) {
        bangumi.coverImage?.dominantColor ?: bangumi.cover_color
    }
    val title = displayTitle(bangumi, jaFirst)
    val summary = remember(bangumi.summary) { formatSummaryPreview(bangumi.summary) }
    val airDate = if (weeks != null) {
        remember(weeks, bangumi.airDate, bangumi.airWeekday) {
            formatAirDate(bangumi.airDate, bangumi.airWeekday, weeks)
        }
    } else {
        val context = LocalContext.current
        remember(context, bangumi.airDate, bangumi.airWeekday) {
            airDateText(context, bangumi.airDate, bangumi.airWeekday)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(CardDefaults.shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Box {
            ManaImage(
                url = coverUrl,
                // Adjacent title Text already provides the semantic label for this card.
                contentDescription = null,
                width = 96.dp,
                height = 128.dp,
                placeholderColor = coverPlaceholderColor,
                modifier = Modifier
                    .sharedBangumiCover(bangumi.id.toString())
                    .clip(CoverCornerShape),
            )
            favoriteStatusLabel(row.favoriteStatus)?.let { labelRes ->
                Box(
                    modifier = Modifier
                        .padding(4.dp)
                        .background(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = MaterialTheme.shapes.extraSmall,
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .height(128.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (summary.isNotEmpty()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = airDate,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Normalizes whitespace/newlines and caps long summaries before text layout so StaticLayout avoids
 * shaping hundreds of off-screen characters for a 2-line Ellipsis preview.
 */
internal fun formatSummaryPreview(
    summary: String?,
    maxChars: Int = SUMMARY_PREVIEW_MAX_CHARS,
): String {
    val raw = summary?.trim().orEmpty()
    if (raw.isEmpty() || maxChars <= 0) return ""
    val sb = StringBuilder(minOf(raw.length, maxChars + 1))
    var pendingWhitespace = false
    var truncated = false
    var i = 0
    while (i < raw.length) {
        val ch = raw[i]
        if (ch.isWhitespace()) {
            if (sb.isNotEmpty()) pendingWhitespace = true
        } else {
            if (pendingWhitespace) {
                if (sb.length >= maxChars) {
                    truncated = true
                    break
                }
                sb.append(' ')
                pendingWhitespace = false
            }
            if (sb.length >= maxChars) {
                truncated = true
                break
            }
            sb.append(ch)
        }
        i += 1
    }
    if (truncated) {
        if (sb.isNotEmpty() && sb[sb.length - 1].isHighSurrogate()) {
            sb.deleteCharAt(sb.length - 1)
        }
        sb.append('\u2026')
    }
    return sb.toString()
}

/**
 * 标题选择：与基线 `LanguageSwitchUtils.switchLanguageToJa` 同源，并补上「优先日文、缺失回退中文」
 * （设计稿口径，见 `TC-032`）。
 */
internal fun displayTitle(bangumi: BangumiEntity, jaFirst: Boolean): String {
    val ja = bangumi.name?.trim().orEmpty()
    val cn = bangumi.nameCn?.trim().orEmpty()
    val picked = if (jaFirst) {
        if (ja.isNotEmpty()) ja else cn
    } else {
        if (cn.isNotEmpty()) cn else ja
    }
    return picked
}

internal fun readConfiguredHost(context: Context): String =
    context.getSharedPreferences(PreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)
        .getString(PreferenceManager.Global.STR_KEY_HOST, "")
        .orEmpty()

/** Lightweight air-date formatter matching non-translatable `formatter_day_airdate` ("%1$s - %2$s"). */
internal fun formatAirDate(
    date: String?,
    weekday: Long,
    weeks: List<String>,
): String {
    val day = if (weeks.isEmpty()) "" else weeks.getOrNull((weekday % weeks.size).toInt()).orEmpty()
    return "${date.orEmpty()} - $day"
}

/** 放送日：`formatter_day_airdate` + `weeks` 数组（基线 `ArrarysResourceUtils.dayInWeek` 同语义）。 */
internal fun airDateText(
    context: Context,
    date: String?,
    weekday: Long,
    weeks: Array<String>? = null,
): String {
    val days = weeks ?: context.resources.getStringArray(R.array.weeks)
    val day = if (days.isEmpty()) "" else days.getOrNull((weekday % days.size).toInt()).orEmpty()
    return context.getString(R.string.formatter_day_airdate, date.orEmpty(), day)
}

/** 收藏状态 => 角标文案；`0` = 未收藏（不显示角标）。 */
@StringRes
internal fun favoriteStatusLabel(status: Int): Int? = when (status) {
    1 -> R.string.title_wish_status
    2 -> R.string.title_watched_status
    3 -> R.string.title_watching_status
    4 -> R.string.title_pause_status
    5 -> R.string.title_abanoned_status
    else -> null
}

/**
 * Attaches a zero-Lookahead cover anchor node for overlay flight transitions.
 *
 * When rendered outside `ManaNavHost` (isolated tests or previews without a controller/route),
 * this returns the original `Modifier` untouched.
 */
@Composable
internal fun Modifier.sharedBangumiCover(
    bangumiId: String,
    role: CoverAnchorRole = CoverAnchorRole.SOURCE,
): Modifier = bangumiCoverAnchor(
    bangumiId = bangumiId,
    role = role,
)
