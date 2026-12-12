package me.sunzheng.mana.ui.search

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchRankedItem
import me.sunzheng.mana.home.search.domain.SearchSubTypes
import me.sunzheng.mana.ui.components.ManaImage
import me.sunzheng.mana.ui.components.ManaStateTestTags
import me.sunzheng.mana.ui.components.ManaStateViews
import me.sunzheng.mana.ui.onair.sharedBangumiCover
import me.sunzheng.mana.utils.HostUtil
import me.sunzheng.mana.utils.PreferenceManager
import java.util.Locale

/** Test tags for V2-B result cards, section headers, banners, and footers. */
object SearchResultTestTags {
    const val SUMMARY_MATCH_BADGE = "mana-search-summary-badge"
    const val SUMMARY_SECTION_HEADER = "mana-search-summary-section-header"
    const val BANNER_LEGACY = "mana-search-banner-legacy"
    const val BANNER_OFFLINE = "mana-search-banner-offline"
    const val STATS_ROW = "mana-search-stats-row"
    const val LOAD_MORE_ERROR = "mana-search-load-more-error"
    const val CLEAR_FILTERS_RETRY = "mana-search-clear-filters-retry"

    fun card(bangumiId: String): String = "mana-search-card-$bangumiId"
}

/**
 * Formats air date safely when [airWeekday] is nullable (`null` never renders as Sunday).
 */
internal fun formatSearchAirDate(
    airDate: String?,
    airWeekday: Int?,
    weekNames: Array<String>,
    formatPair: (String, String) -> String,
): String {
    val date = airDate?.trim().orEmpty()
    val day = airWeekday
        ?.takeIf { it in weekNames.indices }
        ?.let { weekNames[it].trim() }
        ?.takeIf { it.isNotEmpty() }
    return when {
        date.isNotEmpty() && day != null -> formatPair(date, day)
        date.isNotEmpty() -> date
        day != null -> day
        else -> ""
    }
}

@Composable
internal fun searchItemTypeLabel(type: SearchItemType): String = when (type) {
    SearchItemType.ANIME -> stringResource(R.string.search_type_anime)
    SearchItemType.REAL -> stringResource(R.string.search_type_real)
    SearchItemType.BOOK -> stringResource(R.string.search_type_book)
    SearchItemType.MUSIC -> stringResource(R.string.search_type_music)
    SearchItemType.GAME -> stringResource(R.string.search_type_game)
}

@Composable
internal fun searchSubTypeLabel(subType: String): String = when (subType) {
    SearchSubTypes.TV -> stringResource(R.string.search_subtype_tv)
    SearchSubTypes.WEB -> stringResource(R.string.search_subtype_web)
    SearchSubTypes.OVA -> stringResource(R.string.search_subtype_ova)
    SearchSubTypes.MOVIE -> stringResource(R.string.search_subtype_movie)
    SearchSubTypes.DRAMA_JP -> stringResource(R.string.search_subtype_drama_jp)
    SearchSubTypes.DRAMA_EN -> stringResource(R.string.search_subtype_drama_en)
    SearchSubTypes.DRAMA_CN -> stringResource(R.string.search_subtype_drama_cn)
    SearchSubTypes.NOVEL -> stringResource(R.string.search_subtype_novel)
    SearchSubTypes.MANGA -> stringResource(R.string.search_subtype_manga)
    SearchSubTypes.OTHER -> stringResource(R.string.search_subtype_other)
    else -> subType
}

/**
 * Search result card (V2-B):
 * - Cover: explicit 96x128dp [ManaImage] + [sharedBangumiCover] (`bangumi-cover-{id}`);
 * - Keyword highlighting via `AnnotatedString` with `MaterialTheme.colorScheme`;
 * - Displays `Summary match` micro-badge and centered 40-60 char snippet only when
 *   `matchInfo.isSummaryOnly` is `true`;
 * - Safe nullable `airWeekday` formatting.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchResultCard(
    rankedItem: SearchRankedItem,
    query: String,
    jaFirst: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val item = rankedItem.item
    val matchInfo = rankedItem.matchInfo
    val host = remember(context) {
        context.getSharedPreferences(PreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)
            .getString(PreferenceManager.Global.STR_KEY_HOST, "")
    }
    val coverUrl = remember(host, item.coverUrl) {
        item.coverUrl?.takeIf { it.isNotBlank() }?.let { HostUtil.makeUp(host, it) }
    }
    val title = remember(item, jaFirst) {
        item.primaryTitle(jaFirst).ifEmpty { item.nameCn.ifEmpty { item.name } }
    }
    val weekNames = stringArrayResource(R.array.weeks)
    val airDatePattern = stringResource(R.string.formatter_day_airdate)
    val airDateText = remember(item.airDate, item.airWeekday, weekNames, airDatePattern) {
        formatSearchAirDate(
            airDate = item.airDate,
            airWeekday = item.airWeekday,
            weekNames = weekNames,
            formatPair = { date, day -> String.format(Locale.getDefault(), airDatePattern, date, day) },
        )
    }

    Card(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag(SearchResultTestTags.card(item.id.toString())),
    ) {
        Row(modifier = Modifier.padding(12.dp)) {
            Box(
                modifier = Modifier
                    .sharedBangumiCover(item.id.toString())
                    .clip(RoundedCornerShape(8.dp)),
            ) {
                ManaImage(
                    url = coverUrl,
                    contentDescription = title,
                    width = 96.dp,
                    height = 128.dp,
                    placeholderColor = item.coverColor,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 128.dp),
            ) {
                Text(
                    text = rememberSearchHighlightedText(title, query),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                val hasMeta = item.type != null ||
                    !item.subType.isNullOrBlank() ||
                    item.eps != null ||
                    matchInfo.isSummaryOnly
                if (hasMeta) {
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        item.type?.let { itemType ->
                            MetaTagSurface(
                                text = searchItemTypeLabel(itemType),
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        item.subType?.takeIf { it.isNotBlank() }?.let { sub ->
                            MetaTagSurface(
                                text = searchSubTypeLabel(sub),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        item.eps?.takeIf { it > 0 }?.let { epsCount ->
                            MetaTagSurface(
                                text = stringResource(R.string.search_eps_format, epsCount),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (matchInfo.isSummaryOnly) {
                            MetaTagSurface(
                                text = stringResource(R.string.search_badge_summary_match),
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.testTag(SearchResultTestTags.SUMMARY_MATCH_BADGE),
                            )
                        }
                    }
                }

                if (matchInfo.isSummaryOnly) {
                    val snippet = remember(item.summary, matchInfo.summarySnippet, query) {
                        matchInfo.summarySnippet?.let { recenterSnippet(it, query) }
                            ?: extractCenteredSnippet(item.summary, query)
                    }
                    if (snippet != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = rememberSearchHighlightedSnippet(snippet, query),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else if (item.summary.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = rememberSearchHighlightedText(item.summary, query),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (airDateText.isNotEmpty()) {
                    Spacer(modifier = Modifier.weight(1f, fill = true))
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = airDateText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun MetaTagSurface(
    text: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraSmall,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Lightweight section header separating main results from local summary-only supplements.
 */
@Composable
fun SearchSummarySectionHeader(
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(SearchResultTestTags.SUMMARY_SECTION_HEADER),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
        Text(
            text = stringResource(R.string.search_section_summary_matches),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

/**
 * Lightweight result statistics row displayed above search results.
 */
@Composable
fun SearchResultStatsRow(
    totalRemote: Int,
    displayedCount: Int,
    isOfflineFallback: Boolean,
    modifier: Modifier = Modifier,
) {
    val label = if (isOfflineFallback || totalRemote <= 0) {
        stringResource(R.string.search_stats_loaded_only, displayedCount)
    } else {
        stringResource(R.string.search_stats_total, maxOf(totalRemote, displayedCount))
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag(SearchResultTestTags.STATS_ROW),
    )
}

/**
 * Non-blocking status banners for C1-b legacy API fallback and offline local fallback.
 */
@Composable
fun SearchStatusBanner(
    usedLegacyFallback: Boolean,
    isOfflineFallback: Boolean,
    onRetry: () -> Unit,
    onDismissLegacyBanner: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .searchContentSizeAnimation(),
    ) {
        SearchExpandVisibility(visible = isOfflineFallback) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag(SearchResultTestTags.BANNER_OFFLINE),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.search_banner_offline_fallback),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRetry) {
                        Text(text = stringResource(R.string.mana_state_retry))
                    }
                }
            }
        }

        SearchExpandVisibility(visible = usedLegacyFallback && !isOfflineFallback) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag(SearchResultTestTags.BANNER_LEGACY),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.search_banner_legacy_fallback),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 4.dp),
                    )
                    if (onDismissLegacyBanner != null) {
                        IconButton(
                            onClick = onDismissLegacyBanner,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.search_banner_dismiss_cd),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Empty state wrapping [ManaStateViews.Empty] and offering a "Clear filters & retry" action
 * when filters are active (TC-035).
 */
@Composable
fun SearchEmptyState(
    hasActiveFilters: Boolean,
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!hasActiveFilters) {
        ManaStateViews.Empty(modifier = modifier)
        return
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(ManaStateTestTags.EMPTY)
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.title_empty_data),
            style = MaterialTheme.typography.bodyLargeEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(
            onClick = onClearFilters,
            modifier = Modifier.testTag(SearchResultTestTags.CLEAR_FILTERS_RETRY),
        ) {
            Text(text = stringResource(R.string.search_clear_filters_retry))
        }
    }
}

/**
 * Pagination footer supporting loading indicator, retry-on-failure, and end-of-list state (TC-028).
 */
@Composable
fun SearchPagingFooter(
    isLoadingMore: Boolean,
    loadMoreError: String?,
    endReached: Boolean,
    hasResults: Boolean,
    onRetryLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            isLoadingMore -> CircularProgressIndicator(
                modifier = Modifier
                    .testTag(SearchTestTags.LOADING_MORE)
                    .padding(4.dp),
            )

            !loadMoreError.isNullOrBlank() -> Button(
                onClick = onRetryLoadMore,
                modifier = Modifier.testTag(SearchResultTestTags.LOAD_MORE_ERROR),
            ) {
                Text(text = stringResource(R.string.search_load_more_error))
            }

            endReached && hasResults -> Text(
                text = stringResource(R.string.compose_search_end),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(SearchTestTags.END),
            )
        }
    }
}
