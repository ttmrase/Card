package com.cardforge.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.cardforge.model.CardField
import com.cardforge.model.CardIssue
import com.cardforge.model.EffectPart
import com.cardforge.model.IssueTarget
import com.cardforge.ui.theme.GoldBright
import kotlinx.coroutines.delay

// ===========================================================================
// カード編集画面で、確かめ（model/CardValidation.kt）の結果を「どこに出すか」「どこへ連れて行くか」を決める。
//
// 文と重さは確かめる側が決めたものをそのまま使う。ここで決めるのは、画面の形に合わせた置き場所だけ:
//   - 問題の場所（IssueTarget）が、どのタブの、どの箱の中にあるか（[jumpPlan]）
//   - その場所の印（[anchorKeys]。行にこの印を付けておくと、「その欄へ」でそこまで送って光らせられる）
//   - ある行・ある欄・あるタブに出す問題の取り出し（[EditorIssues]）
// 画面を描く部分を含まない所は EditorIssuesTest で確かめている。
// ===========================================================================

/** カード編集画面のタブ。 */
internal enum class EditorTab(val label: String) {
    BASIC("基本"),
    EFFECT("効果"),
    TEXT("テキスト")
}

/** 問題の場所が、どのタブにあるか。 */
internal fun IssueTarget.editorTab(): EditorTab = when (this) {
    is IssueTarget.Field -> when (field) {
        CardField.EFFECT -> EditorTab.EFFECT
        CardField.TEXT_OVERRIDE -> EditorTab.TEXT
        else -> EditorTab.BASIC
    }

    is IssueTarget.Common, is IssueTarget.Clause -> EditorTab.EFFECT
}

/** 効果①②…の箱の中で、「詳しい設定」に畳んである欄。 */
private val CLAUSE_DETAIL_PARTS = setOf(
    EffectPart.LOCATION, EffectPart.QUICK, EffectPart.PLAY_LOCK, EffectPart.NO_RESPONSE,
    EffectPart.AFTER_ACTIVATION, EffectPart.BRANCH
)

/** 共通の指定の箱の中で、「詳しい設定」に畳んである欄。 */
private val COMMON_DETAIL_PARTS = setOf(
    EffectPart.PLAY_LOCK, EffectPart.NO_RESPONSE, EffectPart.AFTER_ACTIVATION
)

/**
 * 問題の場所へ連れて行くために、開いておくもの。
 *
 * [anchors] は、その場所の印（[anchorKeys]）。細かい順に並び、画面に出ている最初の印まで送る
 * （たとえば【制限】の行がまだ1つも無い効果を指す注意は、行の印が無いので【制限】の欄、それも無ければ効果の箱へ）。
 */
internal data class JumpPlan(
    val tab: EditorTab,
    val anchors: List<String>,
    /** 「召喚のしかた」の箱を開く。 */
    val openSummonRules: Boolean = false,
    /** 「全ての効果に共通する指定」の箱を開く。 */
    val openCommon: Boolean = false,
    /** 共通の指定の「詳しい設定」を開く。 */
    val openCommonDetail: Boolean = false,
    /** この番号（0 始まり）の効果の箱を開く。 */
    val openClause: Int? = null,
    /** その効果の「詳しい設定」を開く。 */
    val openClauseDetail: Boolean = false
)

/** [target] を見せるための段取り。 */
internal fun jumpPlan(target: IssueTarget): JumpPlan = when (target) {
    is IssueTarget.Field -> JumpPlan(
        tab = target.editorTab(),
        anchors = anchorKeys(target),
        openSummonRules = target.field == CardField.TOKEN || target.field == CardField.SUMMON_RULES
    )

    is IssueTarget.Common -> JumpPlan(
        tab = EditorTab.EFFECT,
        anchors = anchorKeys(target),
        openCommon = true,
        openCommonDetail = target.part in COMMON_DETAIL_PARTS
    )

    is IssueTarget.Clause -> JumpPlan(
        tab = EditorTab.EFFECT,
        anchors = anchorKeys(target),
        openClause = target.clause,
        // 場合分けの中の条件・処理も、「詳しい設定」の中にある。
        openClauseDetail = target.part in CLAUSE_DETAIL_PARTS || target.branch != null
    )
}

/**
 * [target] の印を、細かい順に並べる。先頭がその行そのもの、あとはそれを含む欄・箱。
 * 行や欄に `Modifier.editorAnchor(anchorKeys(その場所).first())` を付けておく。
 */
internal fun anchorKeys(target: IssueTarget): List<String> = when (target) {
    is IssueTarget.Field -> listOf("field:${target.field.name}")

    is IssueTarget.Common -> listOfNotNull(
        target.item?.let { "common:${target.part.name}:$it" },
        "common:${target.part.name}",
        "common"
    )

    is IssueTarget.Clause -> {
        val head = "clause:${target.clause}"
        val part = target.part
        val branch = target.branch ?: target.item.takeIf { part == EffectPart.BRANCH }
        val inBranch = branch != null && part != EffectPart.BRANCH
        listOfNotNull(
            // 行そのもの。
            if (part != null && target.item != null && part != EffectPart.BRANCH) {
                if (inBranch) "$head:branch:$branch:${part.name}:${target.item}" else "$head:${part.name}:${target.item}"
            } else null,
            // 場合分けの箱。
            branch?.let { "$head:branch:$it" },
            // 欄（【条件】【コスト】…）。場合分けの中の欄には印を付けない（箱まで送れば見える）。
            if (part != null && !inBranch) "$head:${part.name}" else null,
            head
        )
    }
}

/**
 * 確かめの結果を、画面の置き場所ごとに引けるようにしたもの。
 * `val issues = remember(check) { EditorIssues(check.issues) }`、行では `issues.at(IssueTarget.Clause(0, EffectPart.STEP, 1))`。
 */
internal class EditorIssues(val all: List<CardIssue>) {
    private val byTarget: Map<IssueTarget, List<CardIssue>> = all.groupBy { it.target }

    /** ちょうどその場所を指す問題。 */
    fun at(target: IssueTarget): List<CardIssue> = byTarget[target].orEmpty()

    /** 効果の外の欄を指す問題。 */
    fun field(field: CardField): List<CardIssue> = at(IssueTarget.Field(field))

    /** そのタブのどこかを指す問題。 */
    fun inTab(tab: EditorTab): List<CardIssue> = all.filter { it.target.editorTab() == tab }

    /** そのタブでいちばん重い問題の重さ。問題が無ければ null。 */
    fun worstIn(tab: EditorTab): CheckLevel? = worst(inTab(tab))

    /** 効果 [clause]（0 始まり）の箱のどこかを指す問題（畳んだ箱の見出しに出す）。 */
    fun inClause(clause: Int): List<CardIssue> =
        all.filter { (it.target as? IssueTarget.Clause)?.clause == clause }

    /** 共通の指定の箱のどこかを指す問題（畳んだ箱の見出しに出す）。 */
    fun inCommon(): List<CardIssue> = all.filter { it.target is IssueTarget.Common }

    /**
     * 効果 [clause] の「詳しい設定」に畳んである欄を指す問題（畳んだままでも、中に問題があると分かるように）。
     */
    fun inClauseDetail(clause: Int): List<CardIssue> = inClause(clause).filter {
        val target = it.target as IssueTarget.Clause
        target.part in CLAUSE_DETAIL_PARTS || target.branch != null
    }

    /** 共通の指定の「詳しい設定」に畳んである欄を指す問題。 */
    fun inCommonDetail(): List<CardIssue> =
        inCommon().filter { (it.target as IssueTarget.Common).part in COMMON_DETAIL_PARTS }

    companion object {
        val None = EditorIssues(emptyList())

        /** いちばん重い問題の重さ。空なら null。 */
        fun worst(issues: List<CardIssue>): CheckLevel? = issues.minOfOrNull { it.checkLevel }
    }
}

/**
 * 効果の箱が、[target] を指す問題を「その行・その欄のそば」に出せるか。
 * 出せない場所（もう無い行を指している、など）の問題は、箱のいちばん上にまとめて出す（黙って落とさないため）。
 */
internal fun com.cardforge.model.EffectClause.hasPlaceFor(target: IssueTarget.Clause): Boolean {
    val item = target.item
    val branch = target.branch
    if (branch != null && target.part != EffectPart.BRANCH) {
        val inner = branches.getOrNull(branch) ?: return false
        return when (target.part) {
            EffectPart.CONDITION -> item != null && item in inner.conditions.indices
            EffectPart.STEP -> item != null && item in inner.actions.indices
            else -> false
        }
    }
    return when (target.part) {
        null, EffectPart.MODE, EffectPart.QUICK, EffectPart.LOCATION, EffectPart.NO_RESPONSE,
        EffectPart.AFTER_ACTIVATION -> item == null

        EffectPart.CONDITION -> item == null || item in conditions.indices
        EffectPart.COST -> item == null || item in costs.indices
        EffectPart.LIMIT -> item == null || item in limits.indices
        EffectPart.PLAY_LOCK -> item == null || item in playLocks.indices
        EffectPart.STEP -> item == null || item in actions.indices
        EffectPart.BRANCH -> item != null && item in branches.indices
    }
}

/** 共通の指定の箱が、[target] を指す問題を「その行・その欄のそば」に出せるか。 */
internal fun com.cardforge.model.EffectText.hasPlaceFor(target: IssueTarget.Common): Boolean {
    val item = target.item
    return when (target.part) {
        EffectPart.LOCATION, EffectPart.NO_RESPONSE, EffectPart.AFTER_ACTIVATION -> item == null
        EffectPart.CONDITION -> item == null || item in conditions.indices
        EffectPart.COST -> item == null || item in costs.indices
        EffectPart.LIMIT -> item == null || item in limits.indices
        EffectPart.PLAY_LOCK -> item == null || item in playLocks.indices
        // 共通の指定に、発動タイプ・誘発即時・処理・場合分けの欄は無い。
        EffectPart.MODE, EffectPart.QUICK, EffectPart.STEP, EffectPart.BRANCH -> false
    }
}

/**
 * 「保存した／見た」注意を覚えておくための鍵。場所と文が同じなら、同じ注意として扱う
 * （効果の番号が変われば場所の言い方が変わるので、別の注意になる）。
 */
internal fun issueKey(issue: CardIssue): String = issue.target.label + "\n" + issue.message

/**
 * 保存のときに、まだ見せていない注意（保存はできるが、確かめてほしいこと）。
 * [acknowledged] は、もう見た注意の鍵（[issueKey]）。開いたときからあった注意と、「このまま保存」で通した注意が入る。
 */
internal fun unseenWarnings(warnings: List<CardIssue>, acknowledged: Set<String>): List<CardIssue> =
    warnings.filter { issueKey(it) !in acknowledged }

// ---------------------------------------------------------------------------
// 「その欄へ」で送る先の印
// ---------------------------------------------------------------------------

/**
 * 画面の行や欄に付けた印の置き場。[show] で、渡された印のうち画面に出ている最初のものまで送り、しばらく縁を光らせる。
 */
@OptIn(ExperimentalFoundationApi::class)
internal class EditorAnchors {
    private val requesters = HashMap<String, BringIntoViewRequester>()
    private val attached = HashSet<String>()

    /** 印を付けた要素の大きさ（px）と、送るときに見せる上の部分の高さ（px）。 */
    private val sizes = HashMap<String, IntSize>()
    private var headPx = 0f
    private var ringPx = 0f

    /** いま光らせている印。 */
    var flash by mutableStateOf<String?>(null)
        private set

    fun requester(key: String): BringIntoViewRequester = requesters.getOrPut(key) { BringIntoViewRequester() }

    fun attach(key: String) {
        attached += key
    }

    fun detach(key: String) {
        attached -= key
        sizes -= key
    }

    fun measured(key: String, size: IntSize, headPx: Float, ringPx: Float) {
        sizes[key] = size
        this.headPx = headPx
        this.ringPx = ringPx
    }

    /** [keys] のうち、画面に出ている最初の印まで送って光らせる。どれも出ていなければ false。 */
    suspend fun show(keys: List<String>): Boolean {
        val key = keys.firstOrNull { it in attached } ?: return false
        // 画面より背の高い箱（効果の箱など）は、上の部分が見えるように送る（全体を頼むと、見出しが画面の上に出てしまう）。
        val size = sizes[key]
        // 縁は印の外側にも描くので、その分だけ上に余裕を持たせて送る。
        val head = size?.let { Rect(0f, -ringPx, it.width.toFloat(), minOf(it.height.toFloat(), headPx)) }
        requesters[key]?.bringIntoView(head)
        flash = key
        delay(FLASH_MILLIS)
        if (flash == key) flash = null
        return true
    }

    private companion object {
        const val FLASH_MILLIS = 1800L
    }
}

/** 「その欄へ」で送ったときに、必ず見えるようにする上の部分の高さ（箱の見出しと、最初の数行）。 */
private val ANCHOR_HEAD = 200.dp

/** 送ったとき、印の上にあける幅（外側に描く縁と、タブとの間）。 */
private val ANCHOR_ROOM = 12.dp

/** カード編集画面が配る、印の置き場。画面の外（ダイアログの見本など）では null。 */
internal val LocalEditorAnchors = staticCompositionLocalOf<EditorAnchors?> { null }

/** 自分の箱を持たない欄（ラベルと入力欄など）の縁を、中身からどれだけ離すか。 */
internal val AnchorRing = 6.dp

/**
 * この要素に、確かめの「その欄へ」の送り先の印を付ける。[key] は [anchorKeys] の並びのどれか。null なら何もしない。
 * 送られて来たときは、金の縁がしばらく出る（縁の濃さは描くときにだけ読む）。
 *
 * 縁は、中身の外側に [ring] だけ離して描く（欄のラベルや枠の線に重ねると、文字が縁で切れて見える）。
 * 自分の箱（地の色）を持つ要素は、[ring] に 0dp、[corner] にその箱の角の丸みを渡す（既定の 14dp は SectionCard の角）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.editorAnchor(key: String?, ring: Dp = AnchorRing, corner: Dp = 14.dp): Modifier {
    val anchors = LocalEditorAnchors.current
    if (key == null || anchors == null) return this
    DisposableEffect(anchors, key) {
        anchors.attach(key)
        onDispose { anchors.detach(key) }
    }
    val glow = animateFloatAsState(
        targetValue = if (anchors.flash == key) 1f else 0f,
        animationSpec = tween(if (anchors.flash == key) 160 else 600),
        label = "anchorGlow"
    )
    val requester = remember(anchors, key) { anchors.requester(key) }
    val headPx = with(LocalDensity.current) { ANCHOR_HEAD.toPx() }
    val ringPx = with(LocalDensity.current) { ANCHOR_ROOM.toPx() }
    return this
        .bringIntoViewRequester(requester)
        .onSizeChanged { anchors.measured(key, it, headPx, ringPx) }
        .drawWithContent {
            drawContent()
            val alpha = glow.value
            if (alpha > 0.01f) {
                val stroke = 2.dp.toPx()
                // 線の真ん中を、要素の端から内側へどれだけ入れるか（外へ離すときはマイナス）。
                val inset = stroke / 2 - ring.toPx()
                drawRoundRect(
                    color = GoldBright.copy(alpha = alpha),
                    topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                    size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
                    cornerRadius = CornerRadius(corner.toPx() - stroke / 2),
                    style = Stroke(stroke)
                )
            }
        }
}
