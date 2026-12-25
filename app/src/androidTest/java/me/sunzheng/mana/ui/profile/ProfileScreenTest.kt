package me.sunzheng.mana.ui.profile

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.ui.favorites.FavoritesFilterRow
import me.sunzheng.mana.ui.favorites.FavoritesTestTags
import me.sunzheng.mana.ui.theme.ManaTheme
import me.sunzheng.mana.ui.theme.ThemeModeModule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T3 仪器测试（`connectedDebugAndroidTest`）：
 *
 * 1. 收藏六项筛选的**文案与顺序**必须与基线 `favorite_status_values_ontitle` 一致
 *    （「看过」在「在看」之前）；
 * 2. 深浅模式项数随 API 分化：API 24–28 两项、API 29+ 三项（含「跟随系统」），
 *    且主题项在设置页横向以选择按钮呈现、点选即生效，不弹 dialog，不硬编码第三项（TC-004）。
 */
@RunWith(AndroidJUnit4::class)
class ProfileScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context
        get() = composeRule.activity

    // ---------------------------------------------------------------- 收藏筛选

    @Test
    fun favoritesFilterShowsSixItemsInBaselineOrder() {
        val labels = context.resources
            .getStringArray(R.array.favorite_status_values_ontitle)
            .toList()

        assertEquals(6, labels.size)
        // 顺序硬约束：全部、想看、看过、在看、搁置、抛弃（「看过」在「在看」之前）。
        assertEquals(context.getString(R.string.title_all), labels[0])
        assertEquals(context.getString(R.string.title_wish_status), labels[1])
        assertEquals(context.getString(R.string.title_watched_status), labels[2])
        assertEquals(context.getString(R.string.title_watching_status), labels[3])
        assertEquals(context.getString(R.string.title_pause_status), labels[4])
        assertEquals(context.getString(R.string.title_abanoned_status), labels[5])

        var selectedIndex by mutableIntStateOf(0)
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                FavoritesFilterRow(
                    labels = labels,
                    selectedIndex = selectedIndex,
                    onSelect = { selectedIndex = it },
                )
            }
        }

        // 六项都在组合树里，文案与资源数组逐项一致（横向排列，末项需要滚动才可见）。
        labels.forEachIndexed { index, label ->
            composeRule.onNodeWithTag(FavoritesTestTags.filter(index))
                .assertExists()
                .assert(hasText(label))
        }
        composeRule.onNodeWithTag(FavoritesTestTags.filter(0)).assertIsSelected()

        // 末项（抛弃）可滚动到并可见，证明六项完整渲染。
        composeRule.onNodeWithTag(FavoritesTestTags.filter(5))
            .performScrollTo()
            .assertIsDisplayed()

        // 「在看」（索引 3）可被选中，且「看过」（索引 2）不再是选中态。
        composeRule.onNodeWithTag(FavoritesTestTags.filter(3))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FavoritesTestTags.filter(3)).assertIsSelected()
        composeRule.onNodeWithTag(FavoritesTestTags.filter(2)).assertIsNotSelected()
    }

    // ---------------------------------------------------------------- 主题项数

    @Test
    fun themeOptionsCountMatchesPlatform() {
        val controller = ThemeModeModule.provideThemeModeController(context)
        val expectedCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) 3 else 2

        assertEquals(expectedCount, controller.options.size)
        assertEquals(
            if (expectedCount == 3) {
                listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SYSTEM)
            } else {
                listOf(ThemeMode.LIGHT, ThemeMode.DARK)
            },
            controller.options.map { it.mode },
        )
    }

    @Test
    fun themeSectionRendersExactlyTheProvidedOptions() {
        val controller = ThemeModeModule.provideThemeModeController(context)
        var selectedMode by mutableStateOf(ThemeMode.LIGHT)
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                ProfileContent(
                    state = ProfileUiState(
                        themeOptions = controller.options,
                        themeMode = selectedMode,
                    ),
                    onThemeModeChange = { selectedMode = it },
                )
            }
        }

        // 主题项横向以选择按钮呈现：每项都可见、可点，且没有 dialog 遮罩。
        controller.options.forEachIndexed { index, option ->
            composeRule.onNodeWithTag(ProfileTestTags.themeOption(index))
                .performScrollTo()
                .assertExists()
                .assert(hasText(context.getString(option.labelRes)))
        }
        composeRule.onNodeWithTag(ProfileTestTags.themeOption(controller.options.size))
            .assertDoesNotExist()

        // 点选第二项即生效，不经过对话框。
        composeRule.onNodeWithTag(ProfileTestTags.themeOption(1))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(controller.options[1].mode, selectedMode)
    }

    // ---------------------------------------------------------------- 并发滑块触觉反馈

    @Test
    fun concurrencySliderTriggersSegmentTickHapticOnStepChange() {
        val haptics = mutableListOf<HapticFeedbackType>()
        val recorder = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                haptics += hapticFeedbackType
            }
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides recorder) {
                ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                    ProfileContent(
                        state = ProfileUiState(downloadConcurrency = 2),
                    )
                }
            }
        }

        val sliderNode = composeRule.onNodeWithTag(ProfileTestTags.DOWNLOAD_CONCURRENCY_SLIDER)
        sliderNode.performScrollTo()
        sliderNode.performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
            setProgress(3f)
        }
        composeRule.waitForIdle()
        assertEquals(listOf(HapticFeedbackType.SegmentTick), haptics)

        // Same discrete step (3.2f -> rounds to 3) must not fire another tick.
        sliderNode.performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
            setProgress(3.2f)
        }
        composeRule.waitForIdle()
        assertEquals(1, haptics.size)

        // Crossing to step 5 fires another SegmentTick.
        sliderNode.performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
            setProgress(5f)
        }
        composeRule.waitForIdle()
        assertEquals(
            listOf(HapticFeedbackType.SegmentTick, HapticFeedbackType.SegmentTick),
            haptics,
        )
    }
}
