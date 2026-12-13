package me.sunzheng.mana.ui.search

import androidx.annotation.StringRes
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchSubTypes
import me.sunzheng.mana.ui.bangumi.DetailBackIcon

private const val MAX_LIVE_SUGGESTIONS = 5

/** Test tags for V1-B search entry components. */
object SearchEntryTestTags {
    const val PILL_BAR = "mana-search-pill-bar"
    const val CLEAR_BUTTON = "mana-search-clear-btn"
    const val SUBMIT_BUTTON = "mana-search-submit-btn"
    const val CLEAR_HISTORY = "mana-search-history-clear-all"
    const val QUICK_CATEGORIES = "mana-search-quick-categories"
    const val LOCAL_SUGGESTIONS = "mana-search-local-suggestions"

    fun deleteHistory(query: String): String = "mana-search-history-delete-$query"
    fun quickCategory(id: String): String = "mana-search-quick-$id"
    fun localSuggestion(bangumiId: String): String = "mana-search-local-suggestion-$bangumiId"
}

/**
 * Quick category presets shown on the search entry screen (V1-B, TC-031).
 */
enum class SearchQuickCategory(
    val id: String,
    @StringRes val labelRes: Int,
    val type: SearchItemType,
    val subType: String? = null,
) {
    ANIME("anime", R.string.search_quick_anime, SearchItemType.ANIME),
    DRAMA_JP("real", R.string.search_quick_drama_jp, SearchItemType.REAL),
    MOVIE("movie", R.string.search_quick_movie, SearchItemType.ANIME, SearchSubTypes.MOVIE),
    GAME("game", R.string.search_quick_game, SearchItemType.GAME),
    MUSIC("music", R.string.search_quick_music, SearchItemType.MUSIC),
    BOOK("book", R.string.search_quick_book, SearchItemType.BOOK),
}

/**
 * Single-row Material 3 pill search input bar (`Surface(CircleShape, surfaceContainerHigh)`).
 * Placed beneath [me.sunzheng.mana.ui.components.ManaBrandTopAppBar] so the top app bar and
 * status bar match the app-wide brand theme while preserving [SearchTestTags.FIELD].
 */
@Composable
fun SearchPillTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onClear: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    applyStatusBarsPadding: Boolean = false,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .then(if (applyStatusBarsPadding) Modifier.statusBarsPadding() else Modifier)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 2.dp,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag(SearchEntryTestTags.PILL_BAR),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = DetailBackIcon,
                            contentDescription = stringResource(R.string.compose_search_back),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .testTag(SearchTestTags.FIELD),
                        decorationBox = { innerTextField ->
                            if (query.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.hint_search),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            innerTextField()
                        },
                    )
                }
                SearchHorizontalExpandVisibility(visible = query.isNotEmpty()) {
                    IconButton(
                        onClick = onClear,
                        modifier = Modifier.testTag(SearchEntryTestTags.CLEAR_BUTTON),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_mini_close_24dp),
                            contentDescription = stringResource(R.string.compose_search_clear),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(
                    onClick = onSearch,
                    modifier = Modifier.testTag(SearchEntryTestTags.SUBMIT_BUTTON),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_menu_search_24dp),
                        contentDescription = stringResource(R.string.search_submit_cd),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

/**
 * Search entry body (V1-B):
 * - When [query] is blank: renders history `FlowRow` + `InputChip` (click/single-delete/clear-all)
 *   and quick category `SuggestionChip`s;
 * - When [query] is non-blank: renders debounced local suggestions (max 5), automatically
 *   falling back to filtered history when local suggestions are empty/unwarmed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchEntrySection(
    query: String,
    history: List<String>,
    localSuggestions: List<SearchBangumiItem>,
    jaFirst: Boolean,
    onHistoryClick: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onQuickCategoryClick: (SearchQuickCategory) -> Unit,
    onLocalSuggestionClick: (SearchBangumiItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trimmedQuery = query.trim()
    val filteredHistory = remember(trimmedQuery, history) {
        if (trimmedQuery.isEmpty()) {
            emptyList()
        } else {
            history.filter { it.contains(trimmedQuery, ignoreCase = true) }
                .take(MAX_LIVE_SUGGESTIONS)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .searchContentSizeAnimation(),
    ) {
        if (trimmedQuery.isEmpty()) {
            SearchExpandVisibility(visible = history.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.compose_search_history_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = onClearHistory,
                            modifier = Modifier.testTag(SearchEntryTestTags.CLEAR_HISTORY),
                        ) {
                            Text(text = stringResource(R.string.search_history_clear_all))
                        }
                    }
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(SearchSuggestionTestTags.LIST),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        history.forEach { entry ->
                            HistoryInputChip(
                                entry = entry,
                                onClick = { onHistoryClick(entry) },
                                onDelete = { onDeleteHistory(entry) },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }

            Text(
                text = stringResource(R.string.search_quick_categories_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(SearchEntryTestTags.QUICK_CATEGORIES),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SearchQuickCategory.entries.forEach { category ->
                    SuggestionChip(
                        onClick = { onQuickCategoryClick(category) },
                        label = { Text(text = stringResource(category.labelRes)) },
                        modifier = Modifier.testTag(SearchEntryTestTags.quickCategory(category.id)),
                    )
                }
            }
        } else {
            val cappedLocal = remember(localSuggestions) {
                localSuggestions.take(MAX_LIVE_SUGGESTIONS)
            }
            if (cappedLocal.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.search_suggestions_local_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(SearchEntryTestTags.LOCAL_SUGGESTIONS),
                ) {
                    cappedLocal.forEachIndexed { idx, item ->
                        val title = item.primaryTitle(jaFirst).ifEmpty {
                            item.nameCn.ifEmpty { item.name }
                        }
                        val meta = listOfNotNull(
                            item.type?.let { searchItemTypeLabel(it) },
                            item.subType?.takeIf { it.isNotBlank() }?.let { searchSubTypeLabel(it) },
                            item.airDate?.takeIf { it.isNotBlank() },
                        ).joinToString(" - ")
                        ListItem(
                            headlineContent = {
                                Text(
                                    text = rememberSearchHighlightedText(title, trimmedQuery),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = if (meta.isNotEmpty()) {
                                {
                                    Text(
                                        text = meta,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            } else {
                                null
                            },
                            leadingContent = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_menu_search_24dp),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            modifier = Modifier
                                .testTag(SearchEntryTestTags.localSuggestion(item.id.toString()))
                                .clickable { onLocalSuggestionClick(item) },
                        )
                        if (idx < cappedLocal.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            } else if (filteredHistory.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.search_suggestions_history_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(SearchSuggestionTestTags.LIST),
                ) {
                    filteredHistory.forEachIndexed { idx, entry ->
                        ListItem(
                            headlineContent = {
                                Text(
                                    text = rememberSearchHighlightedText(entry, trimmedQuery),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingContent = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_menu_history_24dp),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            modifier = Modifier
                                .testTag(SearchSuggestionTestTags.item(entry))
                                .clickable { onHistoryClick(entry) },
                        )
                        if (idx < filteredHistory.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryInputChip(
    entry: String,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val deleteDesc = stringResource(R.string.search_history_delete_cd, entry)
    InputChip(
        selected = false,
        onClick = onClick,
        modifier = Modifier.testTag(SearchSuggestionTestTags.item(entry)),
        leadingIcon = {
            Icon(
                painter = painterResource(R.drawable.ic_menu_history_24dp),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        },
        label = {
            Text(
                text = entry,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingIcon = {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .semantics {
                        role = Role.Button
                        contentDescription = deleteDesc
                    }
                    .clickable(onClick = onDelete)
                    .testTag(SearchEntryTestTags.deleteHistory(entry)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            }
        },
    )
}
