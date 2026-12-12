package me.sunzheng.mana.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchSortOrder
import me.sunzheng.mana.home.search.domain.SearchSubTypes

/** Test tags for V2-B filter bar and ModalBottomSheet. */
object SearchFilterTestTags {
    const val BAR = "mana-search-filter-bar"
    const val SORT_CHIP = "mana-search-filter-sort"
    const val MORE_CHIP = "mana-search-filter-more"
    const val MORE_BADGE = "mana-search-filter-more-badge"
    const val SHEET = "mana-search-filter-sheet"
    const val EPS_INPUT = "mana-search-filter-eps-input"
    const val RESET_BUTTON = "mana-search-filter-reset"
    const val APPLY_BUTTON = "mana-search-filter-apply"

    fun typeChip(type: SearchItemType?): String =
        "mana-search-filter-type-${type?.apiQueryValue ?: "all"}"

    fun subTypeChip(subType: String?): String =
        "mana-search-filter-subtype-${subType ?: "any"}"

    fun epsPresetChip(eps: Int?): String =
        "mana-search-filter-eps-${eps ?: "any"}"
}

private val EPS_PRESETS = listOf(1, 12, 24, 26, 52)

internal fun availableSubTypesFor(type: SearchItemType?): List<String> = when (type) {
    SearchItemType.ANIME -> listOf(
        SearchSubTypes.TV,
        SearchSubTypes.WEB,
        SearchSubTypes.OVA,
        SearchSubTypes.MOVIE,
        SearchSubTypes.OTHER,
    )
    SearchItemType.REAL -> listOf(
        SearchSubTypes.DRAMA_JP,
        SearchSubTypes.DRAMA_EN,
        SearchSubTypes.DRAMA_CN,
        SearchSubTypes.MOVIE,
        SearchSubTypes.OTHER,
    )
    SearchItemType.BOOK -> listOf(
        SearchSubTypes.NOVEL,
        SearchSubTypes.MANGA,
        SearchSubTypes.OTHER,
    )
    SearchItemType.MUSIC, SearchItemType.GAME -> listOf(
        SearchSubTypes.OTHER,
    )
    null -> listOf(
        SearchSubTypes.TV,
        SearchSubTypes.WEB,
        SearchSubTypes.OVA,
        SearchSubTypes.MOVIE,
        SearchSubTypes.DRAMA_JP,
        SearchSubTypes.DRAMA_EN,
        SearchSubTypes.DRAMA_CN,
        SearchSubTypes.NOVEL,
        SearchSubTypes.MANGA,
        SearchSubTypes.OTHER,
    )
}

/**
 * Horizontal M3 `FilterChip` bar (matching `FavoritesFilterRow` opaque background behavior)
 * paired with a `ModalBottomSheet` for `subType` and exact `eps` filtering (V2-B).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchFilterBar(
    selectedType: SearchItemType?,
    selectedSubType: String?,
    selectedEps: Int?,
    sortOrder: SearchSortOrder,
    onSelectType: (SearchItemType?) -> Unit,
    onToggleSortOrder: () -> Unit,
    onApplyAdvancedFilters: (subType: String?, eps: Int?) -> Unit,
    onResetAdvancedFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSheet by rememberSaveable { mutableStateOf(false) }
    val activeAdvancedCount =
        (if (!selectedSubType.isNullOrBlank()) 1 else 0) +
            (if (selectedEps != null && selectedEps >= 1) 1 else 0)
    val moreFilterCd = if (activeAdvancedCount > 0) {
        stringResource(R.string.search_filter_more_cd, activeAdvancedCount)
    } else {
        stringResource(R.string.search_filter_more)
    }

    // Opaque background on the outer Row prevents scrolling list text from bleeding through.
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag(SearchFilterTestTags.BAR),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = selectedType == null,
            onClick = { onSelectType(null) },
            label = { Text(text = stringResource(R.string.search_type_all)) },
            modifier = Modifier.testTag(SearchFilterTestTags.typeChip(null)),
        )
        SearchItemType.entries.forEach { itemType ->
            FilterChip(
                selected = selectedType == itemType,
                onClick = {
                    onSelectType(if (selectedType == itemType) null else itemType)
                },
                label = { Text(text = searchItemTypeLabel(itemType)) },
                modifier = Modifier.testTag(SearchFilterTestTags.typeChip(itemType)),
            )
        }
        FilterChip(
            selected = sortOrder == SearchSortOrder.ASC,
            onClick = onToggleSortOrder,
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.SwapVert,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            label = {
                Text(
                    text = stringResource(
                        if (sortOrder == SearchSortOrder.DESC) {
                            R.string.search_sort_newest
                        } else {
                            R.string.search_sort_oldest
                        },
                    ),
                )
            },
            modifier = Modifier.testTag(SearchFilterTestTags.SORT_CHIP),
        )
        FilterChip(
            selected = activeAdvancedCount > 0,
            onClick = { showSheet = true },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Tune,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            label = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(text = stringResource(R.string.search_filter_more))
                    SearchHorizontalExpandVisibility(visible = activeAdvancedCount > 0) {
                        Badge(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.testTag(SearchFilterTestTags.MORE_BADGE),
                        ) {
                            Text(text = activeAdvancedCount.toString())
                        }
                    }
                }
            },
            modifier = Modifier
                .semantics { contentDescription = moreFilterCd }
                .testTag(SearchFilterTestTags.MORE_CHIP),
        )
    }

    if (showSheet) {
        SearchAdvancedFilterSheet(
            selectedType = selectedType,
            initialSubType = selectedSubType,
            initialEps = selectedEps,
            onDismiss = { showSheet = false },
            onReset = {
                showSheet = false
                onResetAdvancedFilters()
            },
            onApply = { subType, eps ->
                showSheet = false
                onApplyAdvancedFilters(subType, eps)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SearchAdvancedFilterSheet(
    selectedType: SearchItemType?,
    initialSubType: String?,
    initialEps: Int?,
    onDismiss: () -> Unit,
    onReset: () -> Unit,
    onApply: (subType: String?, eps: Int?) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draftSubType by rememberSaveable(initialSubType) { mutableStateOf(initialSubType) }
    var draftEpsText by rememberSaveable(initialEps) {
        mutableStateOf(initialEps?.takeIf { it >= 1 }?.toString().orEmpty())
    }
    val parsedDraftEps = draftEpsText.trim().toIntOrNull()?.takeIf { it >= 1 }
    val subTypes = availableSubTypesFor(selectedType)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.testTag(SearchFilterTestTags.SHEET),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = stringResource(R.string.search_filter_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.search_filter_subtype_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = draftSubType == null,
                    onClick = { draftSubType = null },
                    label = { Text(text = stringResource(R.string.search_filter_any)) },
                    modifier = Modifier.testTag(SearchFilterTestTags.subTypeChip(null)),
                )
                subTypes.forEach { sub ->
                    FilterChip(
                        selected = draftSubType.equals(sub, ignoreCase = true),
                        onClick = {
                            draftSubType = if (draftSubType.equals(sub, ignoreCase = true)) {
                                null
                            } else {
                                sub
                            }
                        },
                        label = { Text(text = searchSubTypeLabel(sub)) },
                        modifier = Modifier.testTag(SearchFilterTestTags.subTypeChip(sub)),
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.search_filter_eps_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = parsedDraftEps == null,
                    onClick = { draftEpsText = "" },
                    label = { Text(text = stringResource(R.string.search_filter_any)) },
                    modifier = Modifier.testTag(SearchFilterTestTags.epsPresetChip(null)),
                )
                EPS_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = parsedDraftEps == preset,
                        onClick = {
                            draftEpsText = if (parsedDraftEps == preset) "" else preset.toString()
                        },
                        label = { Text(text = stringResource(R.string.search_eps_format, preset)) },
                        modifier = Modifier.testTag(SearchFilterTestTags.epsPresetChip(preset)),
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = draftEpsText,
                onValueChange = { raw ->
                    draftEpsText = raw.filter { it.isDigit() }.take(4)
                },
                singleLine = true,
                placeholder = { Text(text = stringResource(R.string.search_filter_eps_hint)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(SearchFilterTestTags.EPS_INPUT),
            )

            Spacer(modifier = Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        draftSubType = null
                        draftEpsText = ""
                        onReset()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag(SearchFilterTestTags.RESET_BUTTON),
                ) {
                    Text(text = stringResource(R.string.search_filter_reset))
                }
                Button(
                    onClick = { onApply(draftSubType, parsedDraftEps) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag(SearchFilterTestTags.APPLY_BUTTON),
                ) {
                    Text(text = stringResource(R.string.search_filter_apply))
                }
            }
        }
    }
}
