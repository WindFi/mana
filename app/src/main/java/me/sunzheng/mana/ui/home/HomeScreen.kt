package me.sunzheng.mana.ui.home

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.preference.PreferenceManager
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.home.main.MainViewModel
import me.sunzheng.mana.ui.motion.LocalShellBottomBarController
import me.sunzheng.mana.ui.onair.OnAirScreen

/** 首页仪器 / UI 测试锚点。 */
object HomeTestTags {
    const val TABS = "mana-home-tabs"

    fun tab(type: Int): String = "mana-home-tab-$type"
}

/**
 * 首页一个 Tab：**栏目与基线完全一致（B1）**。
 *
 * 位置 0 = `title_anim_catalog_tablayout`（新番）+ `queryAir(type = 2)`；
 * 位置 1 = `title_dram_catalog_tablayout`（日剧）+ `queryAir(type = 6)`。
 * 禁止改名、改序、改 type（架构 11 节 / 用户锁定项）。
 */
internal data class HomeTab(
    @StringRes val titleRes: Int,
    val type: Int,
)

internal val HOME_TABS = listOf(
    HomeTab(R.string.title_anim_catalog_tablayout, 2),
    HomeTab(R.string.title_dram_catalog_tablayout, 6),
)

/**
 * 首页：两个 Tab（新番 / 日剧）+ 可滑动分页（1:1 对位 `MainFragment` + `ViewPager2` + `TabLayout`）。
 *
 * 「日文优先」偏好（SP 键 `ja_first`）在每次回到前台时重读，满足「无需杀进程即可生效」；
 * 两个 Tab 各自持有独立的列表与滚动位置。
 */
@Composable
fun HomeScreen(
    onBangumiClick: (BangumiEntity) -> Unit,
    viewModel: MainViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    // 页面状态在切栏后保持（TC-021）：偏好值用 saveable 保存，返回前台再重读。
    var jaFirst by rememberSaveable { mutableStateOf(readJaFirst(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        jaFirst = readJaFirst(context)
    }
    val pagerState = rememberPagerState(pageCount = { HOME_TABS.size })
    val scope = rememberCoroutineScope()
    val bottomBarController = LocalShellBottomBarController.current
    // FIX-3: drop initial emission so returning from a detail page does not break the 320ms freeze.
    LaunchedEffect(pagerState, bottomBarController) {
        if (bottomBarController == null) return@LaunchedEffect
        snapshotFlow { pagerState.currentPage }
            .drop(1)
            .distinctUntilChanged()
            .collect {
                bottomBarController.show()
            }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        PrimaryTabRow(
            selectedTabIndex = pagerState.currentPage,
            modifier = Modifier.testTag(HomeTestTags.TABS),
        ) {
            HOME_TABS.forEachIndexed { index, tab ->
                Tab(
                    modifier = Modifier.testTag(HomeTestTags.tab(tab.type)),
                    selected = pagerState.currentPage == index,
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(index) }
                    },
                    text = { Text(text = stringResource(tab.titleRes)) },
                )
            }
        }
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) { page ->
            val tab = HOME_TABS[page]
            OnAirScreen(
                type = tab.type,
                jaFirst = jaFirst,
                viewModel = viewModel,
                onBangumiClick = onBangumiClick,
            )
        }
    }
}

/** 与基线 `LanguageSwitchUtils` 同源：读默认 SP 的 `ja_first`（键由资源值给出）。 */
internal fun readJaFirst(context: Context): Boolean =
    PreferenceManager.getDefaultSharedPreferences(context)
        .getBoolean(context.getString(R.string.pref_key_ja_first_bool), false)
