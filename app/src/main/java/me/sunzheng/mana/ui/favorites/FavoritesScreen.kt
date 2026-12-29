package me.sunzheng.mana.ui.favorites

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.home.main.OnAirRow
import me.sunzheng.mana.home.mybangumi.MyFavoriteViewModel
import me.sunzheng.mana.ui.LocalShellTabInsets
import me.sunzheng.mana.ui.components.ManaStateViews
import me.sunzheng.mana.ui.home.readJaFirst
import me.sunzheng.mana.ui.motion.LocalShellBottomBarController
import me.sunzheng.mana.ui.onair.OnAirItem

/** 收藏页（筛选行 + 列表）的仪器测试锚点。 */
object FavoritesTestTags {
    const val FILTER_ROW = "mana-favorites-filter-row"
    const val LIST = "mana-favorites-list"

    fun filter(index: Int): String = "mana-favorites-filter-$index"

    fun item(bangumiId: String): String = "mana-favorites-item-$bangumiId"
}

/**
 * 收藏页（对位 `MyFavoritesActivity` + `FavriouteFragmentCompat`）。
 *
 * - 筛选六项且保持基线顺序（读 `R.array.favorite_status_values_ontitle`，见 [FavoritesFilterRow]）；
 * - 空态文案沿用 `title_empty_data`，错误态保留重试；
 * - 列表项复用首页的 [OnAirItem]：`key` + `contentType` + `ManaImage` 显式尺寸，1:1 还原旧列表；
 * - **不提供长按取消收藏**（基线不存在该交互）。
 *
 * 顶栏由 [me.sunzheng.mana.ui.MainScaffold] 统一提供，本页不自带 Toolbar。
 */
@Composable
fun FavoritesScreen(
    onBangumiClick: (BangumiEntity) -> Unit,
    viewModel: MyFavoriteViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val labels = stringArrayResource(R.array.favorite_status_values_ontitle).toList()
    val jaFirst = readJaFirst(context)
    val tabInsets = LocalShellTabInsets.current

    // 首次进入（或上次加载失败留下空列表）时加载当前筛选；已有数据不重复请求网络。
    LaunchedEffect(viewModel) {
        if (viewModel.uiState.value.rows.isEmpty()) {
            viewModel.selectFilter(viewModel.uiState.value.filterIndex)
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val bottomBarController = LocalShellBottomBarController.current
    // FIX-3: drop initial emission so returning from a detail page does not break the 320ms freeze.
    LaunchedEffect(listState, bottomBarController) {
        if (bottomBarController == null) return@LaunchedEffect
        snapshotFlow {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        }
            .drop(1)
            .distinctUntilChanged()
            .collect { atTop ->
                if (atTop) {
                    bottomBarController.show()
                }
            }
    }
    val errorMessage = state.errorMessage
    LaunchedEffect(errorMessage) {
        // 已有数据时错误只提示，不清空列表（基线 Toast 表现）。
        if (errorMessage != null && state.rows.isNotEmpty()) {
            snackbarHostState.showSnackbar(errorMessage)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        FavoritesFilterRow(
            labels = labels,
            selectedIndex = state.filterIndex,
            onSelect = { index ->
                bottomBarController?.resetForNewTab()
                viewModel.selectFilter(index)
            },
        )
        // 列表容器必须自己裁剪（MANA-37）。`Modifier.animateItem()` 的离场 item 是被
        // `LazyLayoutItemAnimator` 以 DrawModifier 的形式画在 **滚动裁剪之外** 的
        // （`LazyList` 里 `itemAnimator.modifier` 排在 `scrollableArea` 之前），Compose 只按
        // `minSizeToFitDisappearingItems` 放宽尺寸、把「越界」交给父节点裁 —— 全屏列表时父节点
        // 就是窗口，所以看不出问题。收藏页的列表从筛选行下方开始，缺裁剪时旧列表首项的淡出层
        // 会向上画到列表视口之外，正好落在筛选行矩形里（上方不透明顶栏、下方列表内容各自盖住
        // 其余部分，只漏出这一条带），表现为连点筛选时残留的卡片叠影。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds(),
        ) {
            when {
                state.isLoading && state.rows.isEmpty() -> ManaStateViews.Loading()

                state.errorMessage != null && state.rows.isEmpty() -> ManaStateViews.Error(
                    message = state.errorMessage.orEmpty(),
                    onRetry = viewModel::refresh,
                )

                state.isEmpty -> ManaStateViews.Empty()

                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(FavoritesTestTags.LIST),
                    contentPadding = PaddingValues(
                        top = 4.dp,
                        bottom = 4.dp + tabInsets.shownBottomBarExtraDp(),
                    ),
                ) {
                    items(
                        items = state.rows,
                        key = { row -> row.bangumi.id.toString() },
                        contentType = { "favorite" },
                    ) { row ->
                        OnAirItem(
                            row = OnAirRow(row.bangumi, row.status),
                            jaFirst = jaFirst,
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem()
                                .testTag(FavoritesTestTags.item(row.bangumi.id.toString())),
                            onClick = { onBangumiClick(row.bangumi) },
                        )
                    }
                }
            }
            // Keep Snackbar flush above the bottom bar across top bar and bottom bar animations.
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer {
                        translationY = if (snackbarHostState.currentSnackbarData == null) {
                            0f
                        } else {
                            -(
                                tabInsets.topExpandOverlapPx(this) +
                                    tabInsets.bottomBarOverlapPx(this)
                                ).toFloat()
                        }
                    },
            )
        }
    }
}
