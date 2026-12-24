package com.cardforge.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cardforge.data.LibraryRepository
import com.cardforge.data.SaveMessages
import com.cardforge.model.CardKind
import com.cardforge.ui.theme.*

// ===========================================================================
// 画面の中身を組む部品（セクション・案内の帯・空の状態・一覧の行）
//
//   SectionCard … 金の見出しが付いた、ひとまとまりの箱。畳めるようにもできる。
//   InfoBanner  … 文の途中に置く案内・注意・エラーの帯。
//   SaveFailedBanner … 端末に保存できなかったときの帯（もう一度保存する、のボタン付き）。
//   EmptyState  … 一覧が空のときの案内（絵・題・説明・次にすることのボタン）。
//   ListCard    … 一覧の1行の入れ物（押した跡が角の丸みからはみ出さない）。
//   ListRow     … ふつうの一覧の行（左に絵、題と補足、右に操作1つ）。
//   RowMenu     … 行の右端の「その他」メニュー（複製・削除など）。
// ===========================================================================

// ---------------------------------------------------------------------------
// セクション
// ---------------------------------------------------------------------------

/**
 * 金の見出しが付いた箱。画面の中身を、意味のまとまりごとに分けるのに使う。
 *
 * - [subtitle] は見出しの下の1〜2行の補足。畳めるセクションでは、畳んだままでも中身の要点が分かるように
 *   「制限なし」「指定なし」などの今の状態を書く。
 * - [trailing] は見出しの右の操作（「追加・編集」など）。
 * - [collapsible] を true にすると、見出しの行を押して開け閉めできる（右に向きの変わる矢印が出る）。
 *   最初に開いているかは [initiallyExpanded]。開け閉めの状態は、画面を行き来しても残る。
 * - 開け閉めを呼ぶ側で決めたいとき（「その欄へ」で畳んだ箱を開けて見せる、など）は、[expanded] に今の状態を渡し、
 *   [onExpandedChange] で見出しが押されたことを受け取る。[expanded] が null なら、これまでどおり箱が自分で覚える。
 */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
    subtitle: String? = null,
    collapsible: Boolean = false,
    initiallyExpanded: Boolean = true,
    expanded: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    var ownExpanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    // 呼ぶ側が状態を持つなら、それに従う。持たないなら、ここで覚えたものを使う。
    val expandedState = expanded ?: ownExpanded
    val open = !collapsible || expandedState
    val shape = MaterialTheme.shapes.medium
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Surface1)
            // 高さの変化をなめらかにするのは、畳めるセクションだけ（入力のたびに全部の箱が動かないように）。
            .then(if (collapsible) Modifier.animateContentSize(tween(Motion.Base, easing = Motion.Enter)) else Modifier)
    ) {
        val header = if (collapsible) {
            Modifier
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (open) "閉じる" else "開く"
                ) {
                    ownExpanded = !expandedState
                    onExpandedChange?.invoke(!expandedState)
                }
                .semantics { stateDescription = if (open) "開いています" else "閉じています" }
                .defaultMinSize(minHeight = Dimens.touchMin + Space.sm)
                .padding(start = Space.lg, end = Space.md, top = Space.xs, bottom = Space.xs)
        } else {
            // 右に操作（高さ 48dp）があるときは、その分だけ上の余白を詰めて、見出しの位置をそろえる。
            Modifier.padding(
                start = Space.lg,
                // 文字のボタンもアイコンのボタンも、中に 12dp の余白を持つ。外は 4dp にして、右の端を中身とそろえる。
                end = if (trailing != null) Space.xs else Space.lg,
                top = if (trailing != null) Space.xs else Space.lg
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(header),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = Gold,
                    modifier = Modifier.semantics { heading() }
                )
                if (subtitle != null) {
                    EvenText(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant,
                        maxLines = 2
                    )
                }
            }
            trailing?.invoke()
            if (collapsible) {
                val turn by animateFloatAsState(
                    targetValue = if (open) 180f else 0f,
                    animationSpec = tween(Motion.Base),
                    label = "sectionChevron"
                )
                Spacer(Modifier.width(Space.xs))
                Icon(
                    Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = OnSurfaceVariant,
                    // 向きは描くときにだけ読む。
                    modifier = Modifier.graphicsLayer { rotationZ = turn }
                )
            }
        }
        if (open) {
            Column(
                Modifier.padding(
                    start = Space.lg,
                    end = Space.lg,
                    top = if (collapsible || trailing != null) Space.xs else Space.md,
                    bottom = Space.lg
                ),
                verticalArrangement = Arrangement.spacedBy(Space.md),
                content = content
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 案内の帯
// ---------------------------------------------------------------------------

/** [InfoBanner] の調子。 */
enum class BannerTone {
    /** 補足の説明（目立たせない）。 */
    Info,

    /** 知っておいてほしい案内（金）。「レベル5以上はリリースが必要です」など。 */
    Notice,

    /** エラー・このままでは進めないこと（赤）。 */
    Danger,

    /** うまくいったこと（緑）。 */
    Success
}

/**
 * 文の途中に置く案内の帯。[tone] で色とアイコンが変わる。
 * [actionLabel] と [onAction] を渡すと、右に文字のボタンが付く（「絞り込みを解除」など）。
 */
@Composable
fun InfoBanner(
    text: String,
    modifier: Modifier = Modifier,
    tone: BannerTone = BannerTone.Notice,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val fill: Color
    val onFill: Color
    val mark: Color
    val icon: ImageVector
    when (tone) {
        BannerTone.Info -> {
            fill = Surface3; onFill = OnSurfaceVariant; mark = OnSurfaceVariant; icon = Icons.Rounded.Info
        }
        BannerTone.Notice -> {
            fill = GoldContainer; onFill = OnGoldContainer; mark = GoldBright; icon = Icons.Rounded.Lightbulb
        }
        BannerTone.Danger -> {
            fill = DangerContainer; onFill = OnDangerContainer; mark = DangerText; icon = Icons.Rounded.ErrorOutline
        }
        BannerTone.Success -> {
            fill = BoostContainer; onFill = OnBoostContainer; mark = Boost; icon = Icons.Rounded.CheckCircle
        }
    }
    val hasAction = actionLabel != null && onAction != null
    // ボタンの言い方が長いとき（「もう一度保存する」など）は、文の右に並べると文の幅が数文字ぶんしか残らず、
    // 縦に長い帯になる。そのときは、ボタンを文の下（右寄せ）に置く。
    val below = hasAction && actionLabel!!.length > BannerInlineActionChars
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(fill)
            // 印と文をひとまとまりで読ませる。エラーは、出たときに読み上げる。
            .semantics(mergeDescendants = true) { if (tone == BannerTone.Danger) liveRegion = LiveRegionMode.Polite }
            .padding(
                start = Space.md,
                end = if (hasAction && !below) Space.xs else Space.md,
                top = if (hasAction && !below) Space.xs else Space.md,
                bottom = if (hasAction) Space.xs else Space.md
            )
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 赤い帯は、色と印でしか「エラー」だと分からない。読み上げには言葉で添える（文の前に読まれる）。
            Icon(
                icon,
                contentDescription = if (tone == BannerTone.Danger) "エラー" else null,
                tint = mark,
                modifier = Modifier.size(Dimens.iconSmall)
            )
            Spacer(Modifier.width(Space.sm))
            EvenText(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = onFill,
                modifier = Modifier.weight(1f)
            )
            if (actionLabel != null && onAction != null && !below) {
                Spacer(Modifier.width(Space.xs))
                TextAction(actionLabel, onClick = onAction)
            }
        }
        if (actionLabel != null && onAction != null && below) {
            TextAction(actionLabel, Modifier.align(Alignment.End), onClick = onAction)
        }
    }
}

/** 案内の帯で、文の右に並べてよいボタンの言い方の長さ（文字数）。これより長ければ文の下に置く。 */
private const val BannerInlineActionChars = 5

/**
 * 端末への保存に失敗している間だけ出る、赤い帯（[LibraryRepository.saveFailed]）。保存できていれば何も出さない。
 *
 * 文は保存の側が用意したもの（[SaveMessages.NOT_SAVED]）。「もう一度保存する」で書き直す
 * （[LibraryRepository.retrySave]。書けたら帯は消える）。カードやデッキを保存する画面の、目に入る所に置く
 * （保存を押して前の画面に戻ったあとでも気付けるよう、一覧の画面にも置く）。
 */
@Composable
fun SaveFailedBanner(repository: LibraryRepository, modifier: Modifier = Modifier) {
    if (!repository.saveFailed) return
    InfoBanner(
        SaveMessages.NOT_SAVED,
        modifier,
        tone = BannerTone.Danger,
        actionLabel = "もう一度保存する",
        onAction = { repository.retrySave() }
    )
}

// ---------------------------------------------------------------------------
// 空の状態
// ---------------------------------------------------------------------------

/**
 * 一覧が空のときの案内。中央に紋章、題、説明、次にすることのボタンを置く。
 *
 * [kind] にカードの種類を渡すとその紋章（盾・輝き・逆三角）、null なら重ねたカードの絵になる
 * （デッキの一覧など、種類に関係ない場面）。
 * [actionLabel] は主な次の一歩（「カードを作る」「デッキを作る」「絞り込みを解除」）、
 * [secondaryLabel] は別の入り口（「ファイルから取り込む」）。
 */
@Composable
fun EmptyState(
    kind: CardKind?,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Space.xl, vertical = Space.xxl),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Canvas(Modifier.size(EmblemBox)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            // うっすらした紫の光。
            drawCircle(
                Brush.radialGradient(
                    listOf(Accent.copy(alpha = 0.22f), Color.Transparent),
                    center = center,
                    radius = size.minDimension / 2f
                ),
                radius = size.minDimension / 2f,
                center = center
            )
            val r = EmblemSize.toPx() / 2f
            if (kind != null) drawEmblem(kind, center, r, EmblemColor) else drawDeckEmblem(center, r, EmblemColor)
        }
        Spacer(Modifier.height(Space.md))
        EvenText(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = OnSurface,
            textAlign = TextAlign.Center,
            // 空の画面の主題。見出しとして辿れるようにする。
            modifier = Modifier.semantics { heading() }
        )
        Spacer(Modifier.height(Space.xs))
        EvenText(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = OnSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp)
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(Space.lg))
            PrimaryButton(actionLabel, Modifier.widthIn(min = 200.dp), onClick = onAction)
        }
        if (secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(Space.xs))
            TextAction(secondaryLabel, onClick = onSecondary)
        }
    }
}

/** 空の状態の紋章の大きさと、後ろの光を含めた枠の大きさ。 */
private val EmblemSize = 72.dp
private val EmblemBox = 112.dp

/** 空の状態の紋章の色。飾りなので控えめにする（区切り線の色を少し明るくしたもの）。 */
private val EmblemColor = Color(0xFF5A5088)

/** 種類に関係ない場面の紋章。少しずらして重ねた2枚のカード。 */
private fun DrawScope.drawDeckEmblem(center: Offset, r: Float, color: Color) {
    val w = r * 1.05f
    val h = w / 0.72f
    val corner = CornerRadius(r * 0.14f, r * 0.14f)
    val stroke = Stroke(maxOf(1.dp.toPx(), r * 0.09f))
    fun card(turn: Float, dx: Float, filled: Boolean) {
        val c = Offset(center.x + dx, center.y)
        rotate(turn, c) {
            val topLeft = Offset(c.x - w / 2f, c.y - h / 2f)
            if (filled) drawRoundRect(color.copy(alpha = color.alpha * 0.25f), topLeft, Size(w, h), corner)
            drawRoundRect(color, topLeft, Size(w, h), corner, style = stroke)
        }
    }
    card(-14f, -r * 0.28f, filled = false)
    card(8f, r * 0.22f, filled = true)
}

/**
 * 空であることを1文で伝えるだけの、小さな案内。
 * 次にすることを示せる場面では [EmptyState] を使う。
 *
 * 「・」で始まる行のある文（デッキごとの理由を並べた案内など）は、左にそろえる
 * （箇条書きを1行ずつ中央に寄せると、行の頭がそろわず、どこが項目の始まりか分からなくなる）。
 */
@Composable
fun EmptyHint(text: String) {
    val list = text.lineSequence().any { it.startsWith("・") }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(Space.xl),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = OnSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = if (list) TextAlign.Start else TextAlign.Center
        )
    }
}

// ---------------------------------------------------------------------------
// 一覧の行
// ---------------------------------------------------------------------------

/**
 * [ListCard] の地の色。ふだんは段1。シート（地が段1）の中では、[AppSheet] が段2に替える
 * （地と同じ色のままだと箱が見えず、中身が理由もなく字下げされた一覧に見える）。
 */
internal val LocalRowFill = staticCompositionLocalOf { Surface1 }

/**
 * 一覧の1行の入れ物。段1の色（シートの中では段2。[LocalRowFill]）、角は 14dp。押した跡（波紋）は角の丸みの内側に収まる。
 *
 * [onClick] が null なら押せない箱になる。[onLongClick] を付けると長押しも受ける
 * （カードの行では長押し＝詳細、が全画面共通。長押しが効いた瞬間に振動を1回返す）。[onClickLabel] [onLongClickLabel] は読み上げ用で、
 * 「編集」「1枚追加」「詳細を表示」のように「〜するにはダブルタップ」の「〜」に入る言い方にする。
 * [selected] の行は、1段明るい色に紫の縁になる。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListCard(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    onLongClickLabel: String? = if (onLongClick != null) "詳細を表示" else null,
    selected: Boolean = false,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(Space.md),
    content: @Composable () -> Unit
) {
    val shape = MaterialTheme.shapes.medium
    val feedback = LocalFeedback.current
    val fill = LocalRowFill.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            // 先に形で切り抜いてから押せるようにする（波紋が四角くはみ出さない）。
            .clip(shape)
            .background(if (!selected) fill else if (fill == Surface1) Surface2 else Surface3)
            .then(if (selected) Modifier.border(1.5.dp, Accent, shape) else Modifier)
            // 選ばれている行は、色と縁だけでなく読み上げにも伝える（「選択中」）。
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
            .then(
                if (onClick != null) {
                    Modifier.combinedClickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClickLabel = onClickLabel,
                        onLongClickLabel = onLongClickLabel,
                        // 長押しが効いた瞬間に振動を返す（tapOrHold と同じ手応え）。
                        onLongClick = onLongClick?.let { held -> { feedback.haptic(Haptic.HEAVY); held() } },
                        onClick = onClick
                    )
                } else Modifier
            )
            .padding(contentPadding),
        propagateMinConstraints = true
    ) {
        content()
    }
}

/**
 * ふつうの一覧の行。左に絵（[leading]。カードなら CardThumb）、題と補足、右に操作を1つ（[trailing]）。
 *
 * - 題は1行（入りきらなければ「…」）、[supporting] は2行まで（文でなく部品を置くなら [supportingContent]。
 *   カードの要約は [CardSummaryText]）。[tags] には [Tag] を並べる
 *   （幅に入りきらなければ次の段へ折り返す。1つで幅を超えるタグは「…」で省略される）。
 *   右の操作が幅を取る行（枚数の ± など）では [titleMaxLines] を 2 にして、名前が数文字で切れないようにする。
 * - [trailing] は1つだけ: 枚数の ± 、右向きの矢印、「その他」メニュー（[RowMenu]）のどれか。
 *   行の中に削除のボタンを直接置かない（メニューに入れる）。
 * - [trailingInset] は、右の操作と行の右端の間。アイコンのボタン（[RowMenu]・矢印）は自分の中に余白を持つので、
 *   既定では詰めてある。縁のある箱（[Stepper] など）を置くときは Space.md を渡す（ほかの三辺と同じ余白になる）。
 * - 高さは最小 72dp。文字が大きければ伸びる。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    leading: (@Composable () -> Unit)? = null,
    tags: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    titleMaxLines: Int = 1,
    onClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = if (onLongClick != null) "詳細を表示" else null,
    trailingInset: Dp = Space.xs,
    supportingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    ListCard(
        onClick = onClick,
        modifier = modifier,
        onLongClick = onLongClick,
        onClickLabel = onClickLabel,
        onLongClickLabel = onLongClickLabel,
        selected = selected,
        enabled = enabled,
        // 右の操作がアイコンのボタンなら、自分で 48dp の押せる範囲を持つので、右の余白は詰める（trailingInset の既定）。
        contentPadding = PaddingValues(
            start = Space.md,
            end = if (trailing != null) trailingInset else Space.md,
            top = Space.md,
            bottom = Space.md
        )
    ) {
        Row(
            Modifier.defaultMinSize(minHeight = Dimens.listRowMin - Space.md * 2),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(Space.md))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                EvenText(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) OnSurface else Disabled,
                    maxLines = titleMaxLines
                )
                if (supporting != null) {
                    EvenText(
                        supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (enabled) OnSurfaceVariant else Disabled,
                        maxLines = 2
                    )
                }
                supportingContent?.invoke()
                if (tags != null) {
                    // 折り返す行に並べる。1行に並べると、幅が足りないときに後ろのタグが幅 0 になり、
                    // 「…」も出ないまま黙って消える（右に枚数の ± を置いた行で起きていた）。
                    FlowRow(
                        Modifier.padding(top = Space.xxs),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(Space.xs)
                    ) { tags() }
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(Space.xs))
                trailing()
            }
        }
    }
}

/** [RowMenu] の1項目。取り返しのつかない操作（削除）は [danger] で赤くする。 */
class MenuAction(
    val label: String,
    val icon: ImageVector? = null,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

/**
 * 行の右端の「その他」メニュー（縦に3つの点）。行ごとの複製・削除などを、文字のラベル付きでまとめる。
 * 項目を選ぶとメニューを閉じてから実行する。[description] は読み上げ用（「アララギの守護竜の操作」など、
 * どの行のメニューか分かる言い方にする）。
 */
@Composable
fun RowMenu(
    actions: List<MenuAction>,
    modifier: Modifier = Modifier,
    description: String = "その他の操作"
) {
    OverflowMenu(modifier = modifier, description = description) { close ->
        actions.forEach { action ->
            AppMenuItem(
                action.label,
                icon = action.icon,
                danger = action.danger,
                enabled = action.enabled
            ) {
                close()
                action.onClick()
            }
        }
    }
}
