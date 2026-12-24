package com.cardforge.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import com.cardforge.ui.theme.*

// ===========================================================================
// 効果の編集で共通に使う小さな部品
// ===========================================================================

/** 欄の上の小さな見出し（チップの並びなど、部品が自分でラベルを持たない欄に付ける）。 */
@Composable
internal fun FieldCaption(text: String, modifier: Modifier = Modifier) {
    EvenText(text, style = MaterialTheme.typography.labelMedium, color = OnSurfaceVariant, modifier = modifier)
}

/**
 * [FieldCaption] と、その欄の中身のひとまとまり。見出しを中身のすぐ上（4dp）に置く
 * （欄どうしと同じ間をあけると、見出しが上の欄のものか下の欄のものか、分からなくなる）。
 */
@Composable
internal fun CaptionedField(text: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        FieldCaption(text)
        content()
    }
}

/** 欄のそばの短い説明。 */
@Composable
internal fun HelpLine(text: String, modifier: Modifier = Modifier) {
    EvenText(text, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant, modifier = modifier)
}

/** [GroupTitle] と、その下に続く欄（「対象」と、誰の・どこの…）。どのダイアログでも、見出しと欄の間を同じにする。 */
@Composable
internal fun TitledGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
        GroupTitle(title)
        content()
    }
}

/** 編集ダイアログの中の、ひとまとまりの見出し（「対象」「数」など）。 */
@Composable
internal fun GroupTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = GoldBright,
        modifier = modifier.semantics { heading() }
    )
}

/**
 * いくつかの中から1つ選ぶ欄。選択肢が4つまでで短ければチップを並べ（1回のタップで選べて、ほかの選択肢も見える）、
 * 6つまでならメニュー、それより多ければ下から出る一覧にする。
 */
@Composable
internal fun <T> ChoiceField(
    label: String,
    items: List<T>,
    selected: T?,
    itemLabel: (T) -> String,
    modifier: Modifier = Modifier,
    placeholder: String = "未選択",
    onSelect: (T) -> Unit
) {
    val short = items.size <= 4 && items.all { itemLabel(it).length <= 8 }
    when {
        short -> ChoiceChipRow(items, selected, itemLabel, modifier, label = label, onSelect = onSelect)
        items.size <= 6 -> Dropdown(label, items, selected, itemLabel, modifier, placeholder, onSelect)
        else -> SheetSelect(label, items, selected, itemLabel, modifier, placeholder, onSelect = onSelect)
    }
}

/**
 * 選択肢の多い「選ぶ」欄。押すと下から一覧が出る。[groups] を渡すと、一覧をまとまりごとの見出しで区切る
 * （30種類ある「どうする」のように、1列に並べると探しにくいもの）。
 * [initiallyOpen] を true にすると、一覧を開いた状態で始める（新しく足すとき、最初に種類を選ばせる）。
 */
@Composable
internal fun <T> SheetSelect(
    label: String,
    items: List<T>,
    selected: T?,
    itemLabel: (T) -> String,
    modifier: Modifier = Modifier,
    placeholder: String = "未選択",
    groups: List<Pair<String, List<T>>>? = null,
    initiallyOpen: Boolean = false,
    onSelect: (T) -> Unit
) {
    var open by remember { mutableStateOf(initiallyOpen) }
    SelectField(label, selected?.let(itemLabel), modifier, placeholder, expanded = open) { open = true }
    if (!open) return
    if (groups == null) {
        PickerSheet(label, items, selected, itemLabel, onDismiss = { open = false }, onSelect = onSelect)
    } else {
        AppSheet(
            onDismiss = { open = false },
            title = label,
            contentPadding = PaddingValues(bottom = Space.sm),
            contentSpacing = 0.dp
        ) { close ->
            val tick = rememberTick()
            groups.forEach { (name, members) ->
                if (members.isEmpty()) return@forEach
                Text(
                    name,
                    style = MaterialTheme.typography.labelMedium,
                    color = GoldBright,
                    modifier = Modifier
                        .padding(start = Space.lg, end = Space.lg, top = Space.md, bottom = Space.xs)
                        .semantics { heading() }
                )
                members.forEach { item ->
                    AppMenuItem(itemLabel(item), selected = item == selected) {
                        if (item != selected) tick()
                        onSelect(item)
                        close()
                    }
                }
            }
        }
    }
}

/**
 * 開け閉めできる「詳しい指定」。あまり使わない欄を畳んでおく。
 * [summary] には、畳んだままでも中身が分かる短い言い方（「誘発即時・場合分け2つ」「場所・発動後 など」）を書く。
 * 題の下に出し（題の横に並べると、狭い画面で途中が切れる）、開いている間は出さない（中身がそのまま見えるので）。
 * [mark] を渡すと、中に確かめの問題があることを見出しの右の印で知らせる。
 * 矢印は、畳める箱（SectionCard）と同じく右の端に置く。
 */
@Composable
internal fun Fold(
    title: String,
    open: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    mark: CheckLevel? = null,
    /** 高さの変化を自分でなめらかにするか。畳める箱（SectionCard）の中では、箱がするので要らない。 */
    animated: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier
            .fillMaxWidth()
            .then(
                // 大きさの動きは枠で切り抜くので、左右に出す押した跡まで切れないよう、その分だけ枠を広げておく。
                if (animated) Modifier
                    .pressMargin()
                    .animateContentSize(tween(Motion.Base, easing = Motion.Enter))
                    .padding(horizontal = PressMargin)
                else Modifier
            )
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .pressMargin()
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button, onClickLabel = if (open) "閉じる" else "開く", onClick = onToggle)
                .semantics { stateDescription = if (open) "開いています" else "閉じています" }
                .defaultMinSize(minHeight = Dimens.touchMin)
                // 右は、上の箱の見出しの矢印と縦にそろえる。
                .padding(start = PressMargin, end = Space.xs, top = Space.xs, bottom = Space.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge, color = AccentBright)
                if (summary != null && !open) {
                    EvenText(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant,
                        maxLines = 2
                    )
                }
            }
            if (mark != null) {
                Spacer(Modifier.width(Space.sm))
                IssueMark(mark, count = null)
            }
            Spacer(Modifier.width(Space.xs))
            val turn by animateFloatAsState(if (open) 180f else 0f, tween(Motion.Base), label = "fold")
            Icon(
                Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = AccentBright,
                modifier = Modifier.graphicsLayer { rotationZ = turn }
            )
        }
        if (open) {
            Column(
                Modifier.padding(top = Space.sm),
                verticalArrangement = Arrangement.spacedBy(Space.md),
                content = content
            )
        }
    }
}

/**
 * 入れ子になった指定（「数えるカード」など）を、外側の欄と見分けるための箱。左に紫の帯と題が付く。
 * 同じ「誰の」「どこの」が1つの画面に2回出るとき、どちらの話かが分かるようにする。
 */
@Composable
internal fun NestedBox(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(Surface1)
            .drawBehind { drawRect(Accent, size = Size(3.dp.toPx(), size.height)) }
            .padding(start = Space.md + 3.dp, end = Space.md, top = Space.md, bottom = Space.md),
        verticalArrangement = Arrangement.spacedBy(Space.md)
    ) {
        EvenText(title, style = MaterialTheme.typography.labelLarge, color = AccentBright)
        content()
    }
}

/** 編集ダイアログの上に固定する、いま組み立てている文。 */
@Composable
internal fun SentencePreview(text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
        Text("カードに出る文", style = MaterialTheme.typography.labelSmall, color = OnSurfaceMuted)
        EvenText(text, style = MaterialTheme.typography.bodyLarge, color = OnSurface)
    }
}

/** 小さなダイアログの中で、いま組み立てている文を見せる箱。 */
@Composable
internal fun SentenceBox(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = OnSurface,
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(Surface1)
            .padding(Space.md)
    )
}

/** 確かめの問題があることを知らせる小さな印。[count] を渡すと件数も出す。重さは色と形（印）の両方で伝える。 */
@Composable
internal fun IssueMark(level: CheckLevel, count: Int?, modifier: Modifier = Modifier, compact: Boolean = false) {
    val (fill, on) = when (level) {
        CheckLevel.Blocking -> Danger to OnDanger
        CheckLevel.NeverWorks -> Gold to OnGold
        CheckLevel.Note -> Surface3 to OnSurface
    }
    val symbol = when (level) {
        CheckLevel.Blocking -> "！"
        CheckLevel.NeverWorks -> "×"
        CheckLevel.Note -> "i"
    }
    val spoken = spokenLevel(level) + (count?.let { " ${it}件" } ?: "")
    // 小さい形（アイコンの角に重ねる）は、文字の大きさの設定に付いて行かせない（ボタンからはみ出すので）。
    val size = if (compact) 16.dp else 20.dp
    val style = MaterialTheme.typography.labelSmall.tabular().let {
        if (compact) it.copy(fontSize = with(LocalDensity.current) { 10.dp.toSp() }, lineHeight = with(LocalDensity.current) { 12.dp.toSp() })
        else it
    }
    Box(
        modifier
            .defaultMinSize(minWidth = size, minHeight = size)
            .clip(Pill)
            .background(fill)
            // 印だけのときは、どの重さでも丸にする（全角の「！」は幅があり、余白を足すと1つだけ横長になる）。
            .padding(horizontal = if (count == null || count <= 1) 0.dp else if (compact) 3.dp else 5.dp)
            .semantics(mergeDescendants = true) { stateDescription = spoken },
        contentAlignment = Alignment.Center
    ) {
        Text(
            if (count != null && count > 1) "$symbol$count" else symbol,
            style = style,
            color = on,
            maxLines = 1
        )
    }
}

/** 確かめで見つかったことを、欄のそばに並べる（文は確かめる側のもの）。 */
@Composable
internal fun IssueNotes(issues: List<CardIssue>, modifier: Modifier = Modifier) {
    if (issues.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        issues.forEach { CheckNote(it.checkLevel, it.message) }
    }
}

// ===========================================================================
// フィルタ（目的語の修飾）
// ===========================================================================

fun filterChipLabel(filter: CardFilter, master: MasterData): String = when (filter) {
    is KindFilter -> filter.kind.label
    is AttributeFilter -> master.attributeName(filter.attributeId) + "属性"
    is RaceFilter -> master.raceName(filter.raceId)
    is CategoryFilter -> "「${master.categoryName(filter.categoryId)}」"
    is LevelFilter -> "レベル${filter.value}${filter.cmp.label}"
    is AtkFilter -> "攻撃力${filter.value}${filter.cmp.label}"
    is DefFilter -> "守備力${filter.value}${filter.cmp.label}"
    is PositionFilter -> filter.position.label
    is NameFilter -> "名前に「${filter.text}」"
    is SummonedByThisFilter ->
        if (filter.enabled) "このカードの効果で特殊召喚された" else "それ以外"

    is AnyFilter ->
        if (filter.filters.isEmpty()) "（未設定）"
        else filter.filters.joinToString("／") { filterChipLabel(it, master) }

    is NotFilter -> filterChipLabel(filter.filter, master) + "を除く"
    is AffectedNameFilter ->
        if (filter.exclude) "直前に扱ったカードと同名を除く" else "直前に扱ったカードと同名"

    is HasEffectFilter -> if (filter.hasEffect) "効果を持つ" else "効果を持たない"
}

/**
 * 絞り込み（「闇属性の」「レベル4以下の」…）の並び。チップを押すと直せて、✕ で外せる。最後に追加のチップ。
 * 追加も直すのも [FilterDialog]。直して何も変えなければ、並びはそのまま（[onChange] を呼ばない）。
 */
@Composable
internal fun FilterChips(
    filters: List<CardFilter>,
    master: MasterData,
    modifier: Modifier = Modifier,
    addLabel: String = "絞り込みを追加",
    color: Color = Accent,
    onChange: (List<CardFilter>) -> Unit
) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Int?>(null) }
    FlowRowSimple(modifier) {
        filters.forEachIndexed { index, filter ->
            InputChip(
                filterChipLabel(filter, master),
                color = color,
                onClick = { editing = index }
            ) { onChange(filters.toMutableList().also { it.removeAt(index) }) }
        }
        ActionChip(addLabel) { adding = true }
    }
    if (adding) {
        FilterDialog(
            master = master,
            onDismiss = { adding = false },
            onConfirm = {
                onChange(filters + it)
                adding = false
            }
        )
    }
    editing?.let { index ->
        val current = filters.getOrNull(index)
        if (current == null) {
            editing = null
        } else {
            FilterDialog(
                master = master,
                initial = current,
                onDismiss = { editing = null },
                onConfirm = { changed ->
                    if (changed != current) onChange(filters.toMutableList().also { it[index] = changed })
                    editing = null
                }
            )
        }
    }
}

private enum class FilterType(val label: String) {
    KIND("カードの種類"),
    ATTRIBUTE("属性"),
    RACE("種族"),
    CATEGORY("カテゴリ"),
    LEVEL("レベル"),
    ATK("攻撃力"),
    DEF("守備力"),
    POSITION("表示形式"),
    NAME("カード名"),
    SUMMONED_BY_THIS("このカードの効果で特殊召喚された"),
    HAS_EFFECT("効果を持つ"),
    NO_EFFECT("効果を持たない"),
    ANY_OF("いずれかに当てはまる（または）"),
    NOT("〜を除く（当てはまらないカード）"),
    AFFECTED_NAME("直前に扱ったカードと同名"),
    NOT_AFFECTED_NAME("直前に扱ったカードと同名を除く")
}

private fun filterTypeOf(filter: CardFilter): FilterType = when (filter) {
    is KindFilter -> FilterType.KIND
    is AttributeFilter -> FilterType.ATTRIBUTE
    is RaceFilter -> FilterType.RACE
    is CategoryFilter -> FilterType.CATEGORY
    is LevelFilter -> FilterType.LEVEL
    is AtkFilter -> FilterType.ATK
    is DefFilter -> FilterType.DEF
    is PositionFilter -> FilterType.POSITION
    is NameFilter -> FilterType.NAME
    is SummonedByThisFilter -> FilterType.SUMMONED_BY_THIS
    is HasEffectFilter -> if (filter.hasEffect) FilterType.HAS_EFFECT else FilterType.NO_EFFECT
    is AnyFilter -> FilterType.ANY_OF
    is NotFilter -> FilterType.NOT
    is AffectedNameFilter -> if (filter.exclude) FilterType.NOT_AFFECTED_NAME else FilterType.AFFECTED_NAME
}

/**
 * 絞り込みを1つ作る・直す小さなダイアログ。[initial] を渡すと、その絞り込みを開いて直す。
 *
 * 開いて何も変えずに「決定」したときは、[initial] をそのまま返す（ダイアログに出ない値や、書き方の違いを
 * 黙って書き換えない。効果の編集ダイアログと同じ決まり）。入力が足りない間は「決定」を押せない。
 */
@Composable
fun FilterDialog(
    master: MasterData,
    initial: CardFilter? = null,
    onDismiss: () -> Unit,
    onConfirm: (CardFilter) -> Unit
) {
    var type by remember { mutableStateOf(initial?.let(::filterTypeOf) ?: FilterType.KIND) }
    var kind by remember { mutableStateOf((initial as? KindFilter)?.kind ?: CardKind.MONSTER) }
    var attributeId by remember {
        mutableStateOf((initial as? AttributeFilter)?.attributeId ?: master.attributes.firstOrNull()?.id)
    }
    var raceId by remember { mutableStateOf((initial as? RaceFilter)?.raceId ?: master.races.firstOrNull()?.id) }
    var categoryId by remember {
        mutableStateOf((initial as? CategoryFilter)?.categoryId ?: master.categories.firstOrNull()?.id)
    }
    var cmp by remember {
        mutableStateOf(
            when (initial) {
                is LevelFilter -> initial.cmp
                is AtkFilter -> initial.cmp
                is DefFilter -> initial.cmp
                else -> Cmp.LE
            }
        )
    }
    var value by remember {
        mutableIntStateOf(
            when (initial) {
                is LevelFilter -> initial.value
                is AtkFilter -> initial.value
                is DefFilter -> initial.value
                else -> 4
            }
        )
    }
    var position by remember { mutableStateOf((initial as? PositionFilter)?.position ?: Position.ATTACK) }
    var name by remember { mutableStateOf((initial as? NameFilter)?.text ?: "") }
    var anyOf by remember { mutableStateOf((initial as? AnyFilter)?.filters ?: emptyList()) }
    var excluded by remember { mutableStateOf((initial as? NotFilter)?.filter) }
    var pickingExcluded by remember { mutableStateOf(false) }

    fun build(): CardFilter? = when (type) {
        FilterType.KIND -> KindFilter(kind)
        FilterType.ATTRIBUTE -> attributeId?.let { AttributeFilter(it) }
        FilterType.RACE -> raceId?.let { RaceFilter(it) }
        FilterType.CATEGORY -> categoryId?.let { CategoryFilter(it) }
        FilterType.LEVEL -> LevelFilter(cmp, value)
        FilterType.ATK -> AtkFilter(cmp, value)
        FilterType.DEF -> DefFilter(cmp, value)
        FilterType.POSITION -> PositionFilter(position)
        FilterType.NAME -> if (name.isBlank()) null else NameFilter(name.trim())
        FilterType.SUMMONED_BY_THIS -> SummonedByThisFilter()
        FilterType.HAS_EFFECT -> HasEffectFilter(hasEffect = true)
        FilterType.NO_EFFECT -> HasEffectFilter(hasEffect = false)
        FilterType.ANY_OF -> if (anyOf.isEmpty()) null else AnyFilter(anyOf)
        FilterType.NOT -> excluded?.let { NotFilter(it) }
        FilterType.AFFECTED_NAME -> AffectedNameFilter(exclude = false)
        FilterType.NOT_AFFECTED_NAME -> AffectedNameFilter(exclude = true)
    }

    // 開いたときの組み立て。「決定」のときにこれと同じなら（何も変えていなければ）、開いた絞り込みをそのまま返す。
    val opened = remember { build() }
    val built = build()
    // 開いた絞り込みは、欄が足りないように見えても（名前が空など）そのまま決定できる。新しく作るものは、欄が埋まるまで押せない。
    val untouched = initial != null && built == opened

    AppDialog(
        title = if (initial == null) "絞り込みを追加" else "絞り込みを編集",
        onDismiss = onDismiss,
        confirmLabel = "決定",
        onConfirm = {
            val result = if (untouched) initial else built
            if (result != null) onConfirm(result)
        },
        confirmEnabled = untouched || built != null,
        dismissOnOutsideTap = false
    ) {
        SheetSelect(
            label = "絞り込む要素",
            items = FilterType.entries.toList(),
            selected = type,
            itemLabel = { it.label },
            onSelect = { type = it }
        )
        when (type) {
            FilterType.KIND -> ChoiceField("カードの種類", CardKind.all, kind, { it.label }) { kind = it }

            FilterType.ATTRIBUTE -> ChoiceField(
                "属性", master.attributes, master.attributes.firstOrNull { it.id == attributeId }, { it.name }
            ) { attributeId = it.id }

            FilterType.RACE -> ChoiceField(
                "種族", master.races, master.races.firstOrNull { it.id == raceId }, { it.name }
            ) { raceId = it.id }

            FilterType.CATEGORY -> ChoiceField(
                "カテゴリ", master.categories, master.categories.firstOrNull { it.id == categoryId }, { it.name }
            ) { categoryId = it.id }

            FilterType.LEVEL, FilterType.ATK, FilterType.DEF -> {
                BoundedNumberField("数値", value) { value = it }
                ChoiceField("比較", Cmp.all, cmp, { it.label }) { cmp = it }
            }

            FilterType.POSITION -> ChoiceField("表示形式", Position.all, position, { it.label }) { position = it }

            FilterType.NAME -> AppTextField(
                value = name,
                onValueChange = { name = it },
                label = "カード名に含まれる文字"
            )

            FilterType.ANY_OF -> {
                HelpLine(
                    "並べた絞り込みのうち、どれか1つに当てはまるカードが対象になります。" +
                        "「闇属性モンスターまたはレベル4以下のモンスター」のように書けます。"
                )
                FilterChips(anyOf, master, addLabel = "「または」でつなぐ絞り込み") { anyOf = it }
            }

            FilterType.NOT -> {
                HelpLine(
                    "ここで選んだ絞り込みに当てはまらないカードだけを指します。" +
                        "「闇属性を除くモンスター」のように使います。"
                )
                FlowRowSimple {
                    excluded?.let { inner ->
                        InputChip(filterChipLabel(inner, master)) { excluded = null }
                    }
                    if (excluded == null) ActionChip("除く絞り込みを選ぶ") { pickingExcluded = true }
                }
            }

            FilterType.AFFECTED_NAME, FilterType.NOT_AFFECTED_NAME -> HelpLine(
                "直前の処理で扱ったカード（破壊した・墓地へ送った等）と同じ名前かどうかで絞り込みます。" +
                    "「破壊して、デッキから同名カードを」のような効果に使います。"
            )

            FilterType.HAS_EFFECT, FilterType.NO_EFFECT -> HelpLine(
                "効果が1つも書かれていないカード（いわゆる通常モンスター）かどうかで絞り込みます。"
            )

            FilterType.SUMMONED_BY_THIS -> HelpLine(
                "この効果を持つカードの効果で特殊召喚されたカードだけを指します。" +
                    "「このカードの効果によって特殊召喚されたモンスターは〜」と書きたいときに使います。"
            )
        }
        // いまの入力でできる絞り込み（チップに出るのと同じ言い方）。
        (if (untouched) initial else built)?.let { SentenceBox(filterChipLabel(it, master)) }
    }

    if (pickingExcluded) {
        FilterDialog(
            master = master,
            onDismiss = { pickingExcluded = false },
            onConfirm = {
                excluded = it
                pickingExcluded = false
            }
        )
    }
}

// ===========================================================================
// 対象指定（主語・目的語・修飾語）
// ===========================================================================

/**
 * 「誰の・どこの・どう選んで何枚・どんなカード」を決める欄。遊び方の「効果の文の組み立て」と同じ順に聞く。
 *
 * あまり使わない指定（出来事や直前のカードを名指しする、自身を除く、〜の数だけ、〜まで）は「詳しい指定」に畳む。
 * 開いたときにどれかが指定されていれば、最初から開いている。
 */
@Composable
fun CardScopeEditor(
    scope: CardScope,
    master: MasterData,
    /** 枚数と選び方を出すか。数を数えるだけの用途では不要。 */
    showCount: Boolean = true,
    onChange: (CardScope) -> Unit
) {
    // 返す対象指定は、重なる領域をまとめておく（「フィールド」と「モンスターゾーン」を一緒に選んだ古いデータを、
    // どこかを変えて決定したときに「フィールド」1つで保存する。何も触らなければ元の値のまま）。
    val emit: (CardScope) -> Unit = { onChange(it.normalized()) }
    var detailOpen by remember {
        mutableStateOf(
            scope.triggerCard != null || scope.excludeSelf || scope.upTo ||
                (showCount && scope.countSpec != null)
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
        // 名指しのカードを指している間は、ほかの指定は使わないので出さない。
        if (scope.triggerCard != null) {
            TriggerCardChips(scope, emit)
            HelpLine(
                if (scope.triggerCard == TriggerCardRef.LAST_HANDLED) {
                    "直前に効果が扱ったカードを指します。効果をまたいで残るので、" +
                        "「カードAで相手の手札を確認し、その後カードBでそれを破壊する」" +
                        "のように使えます。ターンが変わると忘れます。"
                } else {
                    "【条件】に書いた出来事のカードだけを指します。" +
                        "「攻撃してきたモンスターを破壊する」「そのカードを墓地へ送る」のように使います。"
                }
            )
            SentenceBox(EffectTextRenderer.scopeToText(scope, master))
            return@Column
        }

        CaptionedField("誰の") {
            FlowRowSimple(Modifier.selectableGroup()) {
                PlayerRef.all.forEach { who ->
                    ChoiceChip(who.label, selected = !scope.selfOnly && scope.who == who) {
                        emit(scope.copy(who = who, selfOnly = false))
                    }
                }
                ChoiceChip(SELF_ONLY_LABEL, selected = scope.selfOnly) { emit(scope.copy(selfOnly = true)) }
            }
        }

        if (scope.selfOnly) {
            HelpLine("この効果を持つカード自身を対象にします。")
            Fold(
                "詳しい指定", detailOpen, { detailOpen = !detailOpen },
                summary = "出来事や直前のカードを名指しする", animated = true
            ) {
                TriggerCardChips(scope, emit)
            }
            return@Column
        }

        CaptionedField("どこの（複数選べます）") {
            FlowRowSimple {
                ZoneType.all.forEach { candidate ->
                    ChoiceChip(candidate.label, selected = candidate in scope.zoneList, multi = true) {
                        // フィールドと2つのゾーンは重ねて選べない（[toggleZone]）。
                        val updated = toggleZone(scope.zoneList, candidate)
                        emit(scope.copy(zone = updated.first(), zones = updated))
                    }
                }
            }
            if (scope.zoneList.size > 1) {
                HelpLine("「" + scope.zoneList.joinToString("または") { it.label } + "」から選びます。")
            }
        }

        if (showCount) {
            ChoiceField("選び方", SelectionMode.all, scope.selection, { it.label }) {
                emit(scope.copy(selection = it))
            }
            if (scope.selection != SelectionMode.ALL && scope.countSpec == null) {
                NumberField("枚数／体数", scope.count, step = 1, min = 1, max = 9) {
                    emit(scope.copy(count = it.coerceIn(1, 9)))
                }
            }
        }

        CaptionedField("どんなカード（絞り込み）") {
            FilterChips(scope.filters, master) { emit(scope.copy(filters = it)) }
        }

        Fold(
            "詳しい指定", detailOpen, { detailOpen = !detailOpen },
            summary = detailSummary(scope, showCount),
            animated = true
        ) {
            TriggerCardChips(scope, emit)
            LabeledCheckbox(EXCLUDE_SELF_LABEL, scope.excludeSelf) { emit(scope.copy(excludeSelf = it)) }
            if (showCount && scope.selection != SelectionMode.ALL) {
                LabeledCheckbox("枚数を別のカードの枚数から決める", scope.countSpec != null) { useCount ->
                    emit(scope.copy(countSpec = if (useCount) CountValue(multiplier = 1) else null))
                }
                scope.countSpec?.let { spec ->
                    NestedBox("「〜の数だけ」の〜にあたるカード") {
                        CountSpecEditor(spec, master) { emit(scope.copy(countSpec = it)) }
                    }
                }
                LabeledCheckbox("「〜まで」（足りなくても発動できる）", scope.upTo) { emit(scope.copy(upTo = it)) }
            }
        }
    }
}

/** 「誰の」の4つ目の選択肢（この効果を持つカード自身を対象にする）。 */
internal const val SELF_ONLY_LABEL = "このカード自身"

/** 「詳しい指定」の中の、自身を除くチェック。 */
internal const val EXCLUDE_SELF_LABEL = "この効果を持つカード自身を除く"

/** 畳んだ「詳しい指定」に添える、いまの中身。何も指定していなければ、中に何があるか。 */
private fun detailSummary(scope: CardScope, showCount: Boolean): String {
    val set = listOfNotNull(
        "自身を除く".takeIf { scope.excludeSelf },
        "〜の数だけ".takeIf { showCount && scope.countSpec != null },
        "〜まで".takeIf { showCount && scope.upTo }
    )
    return if (set.isNotEmpty()) set.joinToString("・")
    else if (showCount) "名指し・自身を除く・〜の数だけ・〜まで" else "名指し・自身を除く"
}

/** 出来事のカード・直前のカードを名指しする指定。 */
@Composable
private fun TriggerCardChips(scope: CardScope, emit: (CardScope) -> Unit) {
    CaptionedField("特定のカードを名指しで指す（任意）") {
        FlowRowSimple(Modifier.selectableGroup()) {
            ChoiceChip("指定しない", selected = scope.triggerCard == null) {
                emit(scope.copy(triggerCard = null))
            }
            TriggerCardRef.all.forEach { candidate ->
                ChoiceChip(candidate.label, selected = scope.triggerCard == candidate) {
                    emit(scope.copy(triggerCard = candidate, selfOnly = false))
                }
            }
        }
    }
}
