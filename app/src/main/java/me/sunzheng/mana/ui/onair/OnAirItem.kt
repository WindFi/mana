package me.sunzheng.mana.ui.onair

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import me.sunzheng.mana.utils.HostUtil
import me.sunzheng.mana.utils.PreferenceManager

/**
 * 首页列表项（对位 `item_onairfragment.xml`）：封面 + 标题 + 副标题 + 放送日，外加收藏态角标。
 *
 * 1:1 语义：
 * - 标题随「日文优先」偏好切换（有日文用日文，否则回退中文）；
 * - 封面走 [ManaImage] 并显式给目标尺寸（96×128dp），空 URL 不加载破图；
 * - 放送日格式沿用 `formatter_day_airdate` + `weeks` 资源数组。
 *
 * 共享元素占位：T4 会把 `ManaRoutes.sharedElementCoverKey(id)` 通过
 * `Modifier.sharedElement(...)` 注入本组件的外层 `modifier`，本单不启用动效。
 */
@Composable
fun OnAirItem(
    row: OnAirRow,
    jaFirst: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val bangumi = row.bangumi
    val host = remember(context) {
        context.getSharedPreferences(PreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)
            .getString(PreferenceManager.Global.STR_KEY_HOST, "")
    }
    val coverUrl = remember(host, bangumi.image, bangumi.coverImage?.url) {
        (bangumi.image ?: bangumi.coverImage?.url)
            ?.takeIf { it.isNotBlank() }
            ?.let { HostUtil.makeUp(host, it) }
    }
    val title = displayTitle(bangumi, jaFirst)
    val airDate = remember(context, bangumi.airDate, bangumi.airWeekday) {
        airDateText(context, bangumi.airDate, bangumi.airWeekday)
    }

    Card(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(modifier = Modifier.padding(12.dp)) {
            Box {
                Box(modifier = Modifier.clip(RoundedCornerShape(8.dp))) {
                    ManaImage(
                        url = coverUrl,
                        contentDescription = title,
                        width = 96.dp,
                        height = 128.dp,
                    )
                }
                favoriteStatusLabel(row.favoriteStatus)?.let { labelRes ->
                    Surface(
                        modifier = Modifier.padding(4.dp),
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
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
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                val summary = bangumi.summary
                if (!summary.isNullOrBlank()) {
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

/** 放送日：`formatter_day_airdate` + `weeks` 数组（基线 `ArrarysResourceUtils.dayInWeek` 同语义）。 */
internal fun airDateText(context: Context, date: String?, weekday: Long): String {
    val days = context.resources.getStringArray(R.array.weeks)
    val day = days.getOrNull((weekday % days.size).toInt()).orEmpty()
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
