package me.sunzheng.mana.ui.favorites

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * 收藏页筛选分段（对位 `activity_my_faviours.xml` 顶栏 `AppCompatSpinner`）。
 *
 * **顺序与取值是硬约束**：必须原样渲染 `R.array.favorite_status_values_ontitle` 的六项 ——
 * 全部、想看、**看过**、**在看**、搁置、抛弃（「看过」在「在看」之前），因此本组件只接受
 * 已按资源数组取好的 [labels]，不做任何排序、去重或硬编码。
 *
 * 索引即收藏状态值（0 = 全部，1 = 想看，2 = 看过，3 = 在看，4 = 搁置，5 = 抛弃），与旧
 * `MyFavoritesActivity` 把 spinner position 直接透传 `filter(status)` 的语义一致。
 *
 * **本行自带不透明底**（MANA-37）：未选中 `FilterChip` 的容器色是 `Color.Transparent`，
 * 行内除 chip 文字 / 描边外没有任何不透明绘制，因此本行是「顶栏与列表之间唯一会让下层内容
 * 透出来」的一条带。底色画在 `horizontalScroll` **外层**，才能覆盖整个视口宽度而不是只覆盖
 * 可滚动内容；取值与 `TabPage` 的页面底色一致，视觉上无变化。
 * 越界绘制的来源见 `FavoritesScreen` 列表容器上的 `clipToBounds()`。
 */
@Composable
fun FavoritesFilterRow(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(MaterialTheme.colorScheme.background)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp)
            .testTag(FavoritesTestTags.FILTER_ROW),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEachIndexed { index, label ->
            FilterChip(
                modifier = Modifier.testTag(FavoritesTestTags.filter(index)),
                selected = index == selectedIndex,
                onClick = { onSelect(index) },
                label = { Text(text = label) },
            )
        }
    }
}
