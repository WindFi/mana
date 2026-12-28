package me.sunzheng.mana.ui.onair

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.home.main.MainViewModel
import me.sunzheng.mana.ui.LocalShellTabInsets
import me.sunzheng.mana.ui.components.ManaStateViews
import me.sunzheng.mana.ui.motion.LocalShellBottomBarController

/** 首页列表的测试锚点。 */
object OnAirTestTags {
    fun list(type: Int): String = "mana-onair-list-$type"

    fun item(bangumiId: String): String = "mana-onair-item-$bangumiId"
}

/**
 * 首页单个 type 的放送列表（对位 `OnAirFragment` + `fragment_item_list`）。
 *
 * - 下拉刷新：`PullToRefreshBox`，刷新期间再次下拉会被 ViewModel 忽略（不叠加请求）；
 * - 刷新失败时只提示，不清空已有列表（基线 Toast 的表现）；
 * - 分页加载：触底时展示下一页（`visibleCount` 递增），数据来自同一个已加载列表，因此
 *   不会重复条目、也不会重复请求同一页；末页后不再增长；
 * - 收藏态角标：每次回到前台从本地库同步一次（从详情页返回即可见）；
 * - 空 / 错误 / 加载三态沿用 `ManaStateViews`，空态文案与基线一致。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun OnAirScreen(
    type: Int,
    jaFirst: Boolean,
    viewModel: MainViewModel,
    onBangumiClick: (BangumiEntity) -> Unit,
) {
    val stateFlow = remember(viewModel, type) { viewModel.onAirState(type) }
    val state by stateFlow.collectAsStateWithLifecycle()
    val cacheWindow = remember { LazyLayoutCacheWindow(ahead = 360.dp, behind = 480.dp) }
    val listState = rememberLazyListState(cacheWindow = cacheWindow)
    val bottomBarController = LocalShellBottomBarController.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val host = remember(context) { readConfiguredHost(context) }
    val weeks = remember(resources) { resources.getStringArray(R.array.weeks).toList() }
    val visibleRows = remember(state.rows, state.visibleCount) { state.visibleRows }
    val tabInsets = LocalShellTabInsets.current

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

    // 首次进入（或空列表）时加载；已有数据不重复请求。
    LaunchedEffect(type) {
        if (state.rows.isEmpty() && !state.isLoading && !state.isRefreshing) {
            viewModel.refresh(type)
        }
    }

    // 从详情页 / 我的页返回时只同步收藏角标，不发起网络请求。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshFavorites(type)
    }

    // 已有数据时刷新失败：只提示，不清空列表。
    val snackbarHostState = remember { SnackbarHostState() }
    val errorMessage = state.errorMessage
    LaunchedEffect(errorMessage) {
        if (errorMessage != null && state.rows.isNotEmpty()) {
            snackbarHostState.showSnackbar(errorMessage)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        PullToRefreshBox(
            isRefreshing = state.isRefreshing && state.rows.isNotEmpty(),
            onRefresh = {
                bottomBarController?.show()
                viewModel.refresh(type)
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            when {
                state.isLoading -> ManaStateViews.Loading()

                state.errorMessage != null && state.rows.isEmpty() -> {
                    // 用可滚动的容器承载错误态，保证下拉刷新手势可用。
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        item {
                            Box(modifier = Modifier.fillParentMaxSize()) {
                                ManaStateViews.Error(
                                    message = state.errorMessage.orEmpty(),
                                    onRetry = { viewModel.refresh(type) },
                                )
                            }
                        }
                    }
                }

                state.isEmpty -> {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        item {
                            Box(modifier = Modifier.fillParentMaxSize()) {
                                ManaStateViews.Empty()
                            }
                        }
                    }
                }

                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(OnAirTestTags.list(type)),
                    contentPadding = PaddingValues(
                        top = 4.dp,
                        bottom = 4.dp + tabInsets.shownBottomBarExtraDp(),
                    ),
                ) {
                    items(
                        items = visibleRows,
                        key = { row -> row.bangumi.id.toString() },
                        contentType = { "onair" },
                    ) { row ->
                        val onItemClick = remember(onBangumiClick, row.bangumi) {
                            { onBangumiClick(row.bangumi) }
                        }
                        OnAirItem(
                            row = row,
                            jaFirst = jaFirst,
                            host = host,
                            weeks = weeks,
                            modifier = Modifier
                                .testTag(OnAirTestTags.item(row.bangumi.id.toString())),
                            onClick = onItemClick,
                        )
                    }
                    item(key = "page-footer-$type") {
                        // 该条目只会在滚动到接近底部时被组合，天然就是「触底加载下一页」；
                        // 每页只触发一次（key 随 visibleCount 变化），快速滚动不会重复追加同一页。
                        if (state.hasMore) {
                            LaunchedEffect(state.visibleCount) {
                                viewModel.loadNextPage(type)
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }
        }
        // TC-030：显式使用 inverse 配色，保证提示文字与底色对比清晰、可读。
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
                            tabInsets.topExpandOverlapPx(this) + tabInsets.bottomBarOverlapPx(this)
                            ).toFloat()
                    }
                },
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                actionColor = MaterialTheme.colorScheme.inversePrimary,
                dismissActionContentColor = MaterialTheme.colorScheme.inverseOnSurface,
            )
        }
    }
}
