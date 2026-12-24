package com.cardforge.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.cardforge.game.BattleOutcome
import com.cardforge.game.BoardSignal
import com.cardforge.game.BoardSignalKind
import com.cardforge.game.CardInstance
import com.cardforge.game.GameState
import com.cardforge.game.NegatedAction
import com.cardforge.game.isPublic
import com.cardforge.game.mayKnow
import com.cardforge.model.CardKind
import com.cardforge.model.ZoneType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// ===========================================================================
// デュエルの演出：合図の待ち行列と、盤面が演出に合わせて読む状態
//
// エンジンは盤面をすぐ書き換え、合図（[BoardSignal]）を積む。ここではその合図を
// 1つずつ取り出して、盤面の正しい場所に演出を重ねる。盤面の変化に演出が
// 追いつくまでは、
//   ・場を離れたカードは、元の場所に「残像」として描き続け、
//   ・場や手札に来たカード（召喚・セット・ドロー・手札に加える）は、その演出が着くまで隠し、
//   ・表になったカードは、反転の演出の番が来るまで裏のまま見せる。
// こうすると、攻撃が当たる前に相手のモンスターが消える、裏のまま砕ける、といったことが起きない。
//
// 絵は DuelFxEffects.kt、共通の部品は DuelFxParts.kt にある。
// ===========================================================================

/** 盤面に置かれたカードの位置（ウィンドウ座標）と、そのときの見た目。 */
data class Spot(
    val rect: Rect,
    val faceUp: Boolean,
    val rotated: Boolean,
    /** そのとき盤面に出ていた攻守。演出の写しにも同じ値を載せる。 */
    val atk: Int? = null,
    val def: Int? = null,
    /** 裏向きに置かれているか。持ち主には表が見えるが（[faceUp]）、伏せカードの見た目で描く。 */
    val set: Boolean = false
)

/** 名前の付いた場所。LP の欄やデッキの数字など、カード以外の目印。 */
object Anchor {
    fun panel(player: Int) = "panel$player"
    fun lp(player: Int) = "lp$player"
    fun deck(player: Int) = "deck$player"
    fun grave(player: Int) = "grave$player"
    fun banish(player: Int) = "banish$player"
    fun hand(player: Int) = "hand$player"
    const val CENTER = "center"
    const val BOARD = "board"
}

/** 再生中の演出1つ。位置は演出を始めた時点で決めておく（演出側の座標系）。 */
class FxPlay(
    val signal: BoardSignal,
    val durationMs: Int,
    /** 主役のカードがいた場所。 */
    val from: Spot?,
    /** 向かう先。攻撃なら攻撃された側、ダメージなら LP の欄など。 */
    val to: Rect?,
    /** 攻撃されたモンスターの見た目（直接攻撃なら null）。 */
    val targetSpot: Spot?,
    /** 演出のあとの見た目（反転・その場で裏にする、で変わる）。 */
    val after: Spot? = null,
    /** カードが来る元（手札にあった場所、デッキ・墓地・除外の札）。 */
    val source: Rect? = null,
    /** ドローで、1枚ずつの着く場所（引いた順）。 */
    val stops: List<Rect> = emptyList(),
    /** 見ている人に、このカードの表を見せてよいか（決定14）。だめなら裏だけを描く。 */
    val reveal: Boolean = false,
    /** 同じ側の欄で先に出ている数字の数。数字どうしが重ならないよう、その分ずらす。 */
    val lane: Int = 0,
    /** 無効にしたカードの場所（[BoardSignalKind.NEGATED]）。 */
    val byRect: Rect? = null,
    /** 攻撃が当たったとき、当てられたカードを押し戻す向きと量（px）。 */
    val pushX: Float = 0f,
    val pushY: Float = 0f,
    /** 戦闘で当てられて、ひびの入った見た目のまま、この演出（破壊など）を迎えたか（[DuelFx.woundOf]）。 */
    val wounded: Boolean = false
) {
    val progress = Animatable(0f)
}

/** 攻撃の構えが、どう終わるか。 */
enum class StanceEnd {
    /** まだ決着していない（相手の応答を待っている、など）。 */
    NONE,

    /** 当てて、元の枠へ戻る。 */
    HIT,

    /** 当てたが、はじき返された（相手の方が強い・守備で受けられた・相殺）。 */
    BOUNCE,

    /** 攻撃を無効にされて、押し戻された。 */
    REPEL,

    /** 攻撃が途中で終わり、そのまま戻る。 */
    RELEASE
}

/**
 * 攻撃を宣言したモンスターの「構え」。
 *
 * 宣言（ATTACK）で相手の手前まで飛び込み、決着（STRIKE か NEGATED）が付くまでそこに留まる。
 * 相手が罠で応答するかを聞かれている間も、裏側の相手が表になる間も、攻撃の途中だと見て分かる。
 * 演出の層がこのカードを描き、盤面の枠の方は隠す（[DuelFx.isHidden]）。
 */
@Stable
class Stance internal constructor(
    val card: CardInstance,
    val target: CardInstance?,
    home: Spot,
    aim: Rect,
    /** 直接攻撃か。 */
    val direct: Boolean,
    /** 攻撃の相手が横向き（守備表示）か。 */
    internal var aimRotated: Boolean = false
) {
    /** 元の枠（演出の座標系）。盤面が並べ直されたら入れ直す。 */
    var home: Spot by mutableStateOf(home)
        internal set

    /** 攻撃の相手のいる所（直接攻撃なら相手の LP の欄）。 */
    var aim: Rect by mutableStateOf(aim)
        internal set

    /** 飛び込みの進み。0 が元の枠、1 が構えの位置。 */
    val reach = Animatable(0f)

    /** 決着の動きの進み。 */
    val end = Animatable(0f)

    var mode: StanceEnd by mutableStateOf(StanceEnd.NONE)
        internal set

    /** 攻撃の相手が実際に占める四角（直接攻撃なら LP の欄）。照準はこれに合わせる。 */
    var aimBounds: Rect by mutableStateOf(aim)
        private set

    /** 元の枠から相手までの道のりのうち、構えで進む割合と、当てる瞬間にさらに踏み込む割合。 */
    private var ready = 0f
    private var jab = 0f

    init {
        measure()
    }

    internal fun measure() {
        aimBounds = if (direct) aim else cardBounds(aim, aimRotated)
        val a = home.rect.center
        val t = aim.center
        val dx = t.x - a.x
        val dy = t.y - a.y
        val dist = sqrt(dx * dx + dy * dy)
        if (dist < 1f) {
            ready = 0f
            jab = 0f
            return
        }
        if (direct) {
            // 直接攻撃は、相手の欄までは飛び込まない（欄の数字を覆ってしまう）。半ばで構え、当たりは光で届ける。
            ready = 0.4f
            jab = 0.06f
        } else {
            // 相手のカードの縁の少し手前で止まる。当てる瞬間に、相手の縁へ3割ほど食い込む。
            val mine = reachWithin(home.bounds(), dx, dy)
            val theirs = reachWithin(aimBounds, dx, dy)
            val gap = home.rect.height * 0.05f
            ready = ((dist - mine - theirs - gap) / dist).coerceIn(0.12f, 0.9f)
            jab = ((gap + theirs * 0.6f) / dist).coerceIn(0.02f, 0.4f)
        }
    }

    /** 飛び込みの曲線：少し引いて溜めてから、一気に出る。 */
    private fun lunge(x: Float): Float =
        if (x < 0.28f) -0.1f * easeOut(x / 0.28f)
        else ((x - 0.28f) / 0.72f).let { -0.1f + 1.1f * it * it }

    /** 道のりのうち、いま進んでいる割合。 */
    private fun along(): Float {
        val base = ready * lunge(reach.value)
        val e = end.value
        return when (mode) {
            StanceEnd.NONE -> base
            StanceEnd.HIT -> when {
                e < 0.12f -> lerp(base, ready + jab, easeOut(e / 0.12f))
                // 当たった所で一瞬止める（手応え）。
                e < 0.3f -> ready + jab
                else -> (ready + jab) * (1f - easeInOut(seg(e, 0.3f, 1f)))
            }

            StanceEnd.BOUNCE -> when {
                e < 0.1f -> lerp(base, ready + jab * 0.5f, easeOut(e / 0.1f))
                else -> {
                    // はじかれて、元の枠を少し行き過ぎてから戻る。
                    val back = easeOut(seg(e, 0.1f, 0.6f))
                    (ready + jab * 0.5f) * (1f - back) - 0.07f * sin(back * PI.toFloat())
                }
            }

            // 無効の印が押されるまではその場で止まり、それから押し戻される。
            StanceEnd.REPEL -> base * (1f - easeInOut(seg(e, 0.5f, 1f)))
            StanceEnd.RELEASE -> base * (1f - easeInOut(e))
        }
    }

    /** いまの位置のずれ（px）。描画の段階で読む。 */
    fun shift(): Offset {
        val a = home.rect.center
        val t = aim.center
        val k = along()
        var x = (t.x - a.x) * k
        // 無効にされたときは、押し戻される前に身震いする。
        if (mode == StanceEnd.REPEL) {
            val e = end.value
            if (e < 0.5f) x += sin(e * PI.toFloat() * 14f) * (1f - e * 2f) * home.rect.width * 0.07f
        }
        return Offset(x, (t.y - a.y) * k)
    }

    /** いまの浮き上がり（0〜1）。拡大と影に使う。 */
    fun lift(): Float = when (mode) {
        StanceEnd.NONE -> min(1f, reach.value * 3f)
        StanceEnd.REPEL -> 1f - seg(end.value, 0.7f, 1f)
        else -> 1f - seg(end.value, 0.55f, 1f)
    }

    /** いま見えている場所での見た目。構えの途中で場を離れるとき、そこから演出を始めるのに使う。 */
    internal fun currentSpot(): Spot = home.copy(rect = home.rect.translate(shift()))
}

/**
 * 演出の状態。盤面の位置の記録と、合図の再生を受け持つ。
 *
 * 位置の記録は毎回の配置で更新されるので、Compose の状態にはせず普通の変数に持つ。
 * 再生中の演出と、合図の待ち行列、攻撃の構えだけが画面の再描画を起こす。
 */
@Stable
class DuelFx(private val state: GameState) {

    private val spots = HashMap<String, Spot>()
    private val anchors = HashMap<String, Rect>()

    /**
     * 演出を待っているカードの、盤面が変わる前の位置と見た目。
     * 場を離れた・表になった・手札から場に出たカードは、新しい場所や見た目でも位置が記録されるので、
     * 演出の番が来るまでは、前のものを別に取っておく（残像・反転の前の見た目・飛んで来る元に使う）。
     */
    private val held = HashMap<String, Spot>()

    /** 演出を重ねる層の、ウィンドウ上の左上。 */
    var origin: Offset = Offset.Zero

    /** 演出を重ねる層の幅（px）。札や数字を、画面の外へはみ出させないのに使う。まだ分からなければ 0。 */
    var layerWidth: Float = 0f

    val playing: SnapshotStateList<FxPlay> = mutableStateListOf()

    /** 攻撃の構え。攻撃の宣言から決着まで。無ければ null。 */
    var stance: Stance? by mutableStateOf(null)
        private set
    private var stanceJob: Job? = null

    /**
     * 始めた演出の、次を始めるまでの間を待っているか。真なら、待ち行列の先頭は、前の演出が済むのを待っている。
     * 偽なら、すぐ始まる（盤面の並べ直しを待つ2コマのあと）。
     */
    private var spacing: Boolean by mutableStateOf(false)

    /**
     * 戦闘で破壊されると決まったカード。攻撃が当たった瞬間（STRIKE）から、そのカードが場を離れる演出が始まるまで。
     * 盤面の枠・残像・構えが、ひびの入った見た目で描く（[woundOf]）。
     */
    private val doomed = mutableStateListOf<CardInstance>()
    private var doomJob: Job? = null

    /** ひびが閉じていく進み（0〜1）。破壊が来ないと分かって、傷を消している間だけある。 */
    private var mending: Animatable<Float, AnimationVector1D>? by mutableStateOf(null)

    /**
     * 画面を見ている人（決定14）。この人が知ってはいけないカードは、演出でも裏だけを描く。
     * null は「どちらのプレイヤーにも見せてよいものだけ」。[DuelFxLayer] が入れる。
     */
    var viewer: Int? = null

    /**
     * エンジンが、いまの攻撃の続きを抱えているか（相手の応答を待っている、人の操作の処理がまだ続いている）。
     * 画面が差し替える。構えたまま決着の合図が来ないとき、これが偽なら「攻撃は途中で終わった」と見て構えを解く。
     */
    var engineHolds: () -> Boolean = { false }

    /**
     * 演出の速さ（設定の「演出の速さ」の倍率）。1 が標準で、大きいほど演出も間も短い。
     * 次に始まる演出から効く。再生中のものは、始めたときの速さのまま終える。
     */
    var speed: Float = 1f

    /**
     * 早送り中か（盤面の何も無い所を押した）。溜まっている演出が済むまで、演出と間を [HURRY] 倍に速める。
     * 済んだら自分で戻る。
     */
    var hurried: Boolean by mutableStateOf(false)
        private set

    /** 溜まっている演出を早送りする。何も再生していなければ何もしない。 */
    fun hurry() {
        if (!idle) hurried = true
    }

    /** 端末側のアニメーションの倍率。[run] を始めるときに、外側の文脈から受け取る。 */
    private var systemMotion: MotionDurationScale? = null

    /**
     * 端末の「アニメーションを無効にする」が入っているか。
     * 入っていても演出は消さず（何が起きたかを伝える手段なので）、いちばん速くして、画面は揺らさない。
     * デュエルの途中で設定を変えても、次の演出から効く。
     */
    val reducedMotion: Boolean get() = systemMotion?.scaleFactor == 0f

    /** 実際に使う速さ。 */
    val pace: Float
        get() {
            val asked = if (speed.isFinite()) speed.coerceIn(0.25f, 8f) else 1f
            val base = if (reducedMotion) max(asked, REDUCED_MOTION_SPEED) else asked
            return if (hurried) base * HURRY else base
        }

    fun place(
        card: CardInstance,
        rect: Rect,
        faceUp: Boolean,
        rotated: Boolean,
        atk: Int? = null,
        def: Int? = null,
        set: Boolean = false
    ) {
        val spot = Spot(rect, faceUp, rotated, atk, def, set)
        val old = spots[card.uid]
        if (old != null && old != spot && card.uid !in held && isPending(card)) {
            held[card.uid] = old
        }
        spots[card.uid] = spot
        // 盤面が並べ直されたら（2人対戦で上下が入れ替わった、など）、攻撃の構えの位置も合わせ直す。
        val s = stance
        if (s != null && old?.rect != rect && (s.card === card || s.target === card)) reanchor(s)
    }

    /** そのカードの出来事が、まだ演出を待っているか。 */
    private fun isPending(card: CardInstance): Boolean {
        val queue = state.signals
        for (i in queue.indices) if (queue[i].card === card) return true
        return false
    }

    /** そのカードの、まだ演出を待っている合図の数。 */
    private fun pendingCount(card: CardInstance): Int {
        val queue = state.signals
        var n = 0
        for (i in queue.indices) if (queue[i].card === card) n++
        return n
    }

    private fun isLeavingPending(card: CardInstance): Boolean {
        val queue = state.signals
        for (i in queue.indices) {
            val s = queue[i]
            if (s.kind.isLeaving && s.card === card) return true
        }
        return false
    }

    /**
     * プレイヤーがいま見ているはずの、そのカードの場所と見た目。
     * 場を離れる演出を待っているなら、離れる前の場所（残像を描いている所）。その場で見た目が変わるのを待っているなら、
     * 前の見た目。手札から場へ動いただけなら、いまの場所。
     */
    private fun seenSpot(card: CardInstance): Spot? {
        val now = spots[card.uid]
        val before = held[card.uid]
        val spot = when {
            before == null -> now
            now == null -> before
            isLeavingPending(card) -> before
            before.rect == now.rect -> before
            else -> now
        }
        return spot?.let(::localSpot)
    }

    /** そのカードが、いま場か手札にあるか（盤面のどこかの枠・手札が描いているか）。 */
    private fun isPlaced(card: CardInstance): Boolean {
        for (p in state.players) {
            if (p.monsterZones.any { it === card } || p.spellTrapZones.any { it === card } || p.hand.any { it === card }) {
                return true
            }
        }
        return false
    }

    /** そのカードが場や手札に着く演出（召喚・セット・手札に加える・手札に戻る）を、まだ待っているか。 */
    private fun isArrivalPending(card: CardInstance): Boolean {
        val queue = state.signals
        for (i in queue.indices) {
            val s = queue[i]
            if (s.card !== card) continue
            when (s.kind) {
                BoardSignalKind.SUMMONED, BoardSignalKind.ADDED_TO_HAND -> return true
                BoardSignalKind.SET -> if (s.from != s.to) return true
                BoardSignalKind.RETURNED -> if (s.to == ZoneType.HAND) return true
                else -> Unit
            }
        }
        return false
    }

    fun anchor(name: String, rect: Rect) {
        anchors[name] = rect
        val s = stance
        if (s != null && s.direct) reanchor(s)
    }

    private fun local(rect: Rect): Rect = rect.translate(-origin)
    private fun localSpot(spot: Spot): Spot = spot.copy(rect = local(spot.rect))
    fun spotOf(card: CardInstance): Spot? = spots[card.uid]?.let(::localSpot)
    fun anchorOf(name: String): Rect? = anchors[name]?.let(::local)

    // -- 盤面が参照する状態 ---------------------------------------------------

    /** 演出が全部済んで、画面が今の盤面に追いついているか。 */
    val idle: Boolean get() = state.signals.isEmpty() && playing.isEmpty()

    /**
     * 盤面がほかのもの（デュエルの上に重ねて開いた遊び方）に覆われていて、プレイヤーから見えていないか。
     * [DuelFxLayer] が、アプリの土台の知らせ（[LocalScreenCovered]）を写す。
     */
    var covered: Boolean by mutableStateOf(false)

    /**
     * 盤面が見えていて、演出がひと区切りついたか。問い合わせのダイアログや操作はこれを待って出す。
     * 最後まで待つと間延びするので、それぞれ山場を越えたところで区切りとする。
     * ターンの始まりの帯は、盤面を覆うので、帯が去り始めるまで待つ（[BANNER_SETTLE_AT]）。
     *
     * 遊び方に覆われている間は区切りにしない。問い合わせの窓は別の窓なので、出すと遊び方の上に重なり、
     * 盤面を見ないまま答えることになる（端末の「戻る」で遊び方を閉じたつもりが「いいえ」になる）。
     * 問い合わせは、遊び方を閉じたところで出る。
     *
     * 攻撃の構え（[stance]）は区切りを妨げない。相手の応答を聞くのは、構えたままの間。
     */
    val settled: Boolean
        get() {
            if (covered || state.signals.isNotEmpty()) return false
            // 再生中は毎コマ確かめ直されるので、並びをたどる道具を作らずに数える。
            for (i in playing.indices) {
                val p = playing[i]
                val needed = if (p.signal.kind == BoardSignalKind.TURN_START) BANNER_SETTLE_AT else SETTLE_AT
                if (p.progress.value < needed) return false
            }
            return true
        }

    /**
     * CPU が次の手を打ってよいほど、演出が追いついたか。待ち行列が空で、再生中の演出がどれも
     * [AI_RESUME_AT] まで進んでいる（山場を越えて、余韻だけが残っている）。
     *
     * 最後まで待つ（[idle]）と、1手ごとに余韻の分だけ間延びする（duel-fx-05）。次の手の演出は待ち行列で
     * 順番を待つので、演出どうしが重なることは無い。遊び方に覆われていても（[covered]）待たない（これまでどおり）。
     */
    val caughtUp: Boolean
        get() {
            if (state.signals.isNotEmpty()) return false
            for (i in playing.indices) if (playing[i].progress.value < AI_RESUME_AT) return false
            return true
        }

    /**
     * 演出が自分でカードを描くあいだ、盤面（枠・手札）の方は隠す。
     * 召喚・セット・手札に来たカードは、演出の番が来て、着くまで。攻撃の構えの間も。
     * 進み具合を読むので、描画の段階（graphicsLayer の中）から呼ぶこと。
     */
    fun isHidden(card: CardInstance): Boolean {
        if (stance?.card === card) return true
        val queue = state.signals
        for (i in queue.indices) {
            val s = queue[i]
            when (s.kind) {
                BoardSignalKind.SUMMONED, BoardSignalKind.ADDED_TO_HAND -> if (s.card === card) return true
                BoardSignalKind.SET -> if (s.card === card && s.from != s.to) return true
                BoardSignalKind.RETURNED -> if (s.card === card && s.to == ZoneType.HAND) return true
                BoardSignalKind.DRAW -> if (drawIndex(s, card) >= 0) return true
                else -> Unit
            }
        }
        for (i in playing.indices) {
            val p = playing[i]
            val s = p.signal
            when (s.kind) {
                BoardSignalKind.SUMMONED, BoardSignalKind.FLIPPED -> if (s.card === card) return true
                BoardSignalKind.SET ->
                    if (s.card === card) return s.from == s.to || p.progress.value < SET_LAND

                BoardSignalKind.ADDED_TO_HAND -> if (s.card === card) return p.progress.value < HAND_LAND
                BoardSignalKind.RETURNED ->
                    if (s.card === card && s.to == ZoneType.HAND) return p.progress.value < RETURN_LAND

                BoardSignalKind.DRAW -> {
                    val index = drawIndex(s, card)
                    if (index >= 0) return p.progress.value < drawLanding(index, s.cards.size)
                }

                else -> Unit
            }
        }
        return false
    }

    private fun drawIndex(signal: BoardSignal, card: CardInstance): Int {
        val cards = signal.cards
        for (i in cards.indices) if (cards[i] === card) return i
        return -1
    }

    /**
     * 盤面の枠が、まだ見せておく前の見た目。表になった（または、その場で裏になった）カードは、
     * その演出の番が来るまで、前の見た目のまま描く。変わるのを待っていなければ null。
     *
     * 伏せてあったカードの発動も同じ。エンジンは発動と同時に表にするので、そのまま描くと、攻撃に罠で応答したときに、
     * 攻撃が飛び込む前に罠だけが先に開き、何に応じたのかが逆に見える。
     */
    fun heldLook(card: CardInstance): Spot? {
        val queue = state.signals
        for (i in queue.indices) {
            val s = queue[i]
            if (s.card !== card) continue
            if (changesLook(s)) return held[card.uid] ?: spots[card.uid]
            if (s.kind == BoardSignalKind.ACTIVATED) (held[card.uid] ?: spots[card.uid])?.let { if (it.set) return it }
        }
        return null
    }

    /** その場で見た目が変わる合図か（反転、効果で裏にする）。 */
    private fun changesLook(signal: BoardSignal): Boolean =
        signal.kind == BoardSignalKind.FLIPPED ||
            (signal.kind == BoardSignalKind.SET && signal.from != null && signal.from == signal.to)

    /**
     * 盤面からはもう無くなったが、演出が追いつくまで元の場所に描いておくカード（残像）と、その場所。
     *
     * - 場を離れたカード：離れる演出の番が来るまで。
     * - 発動したカード・無効にしたカード：発動を終えた魔法・罠は、合図を出さずに墓地へ行く。発動の帯や、
     *   無効にする光が出ている間に枠が空になっていると、どのカードの発動か分からないので、その演出が済むまで表で残す。
     * - 手札から出るカード（召喚・セット）：すぐ飛び始めるなら、それまで手札のあった所に。盤面の並べ直しを待つ2コマの間、
     *   手札からも盤面からも消えて、ちらつくのを防ぐ。前の演出（リリース、発動の帯）が済むのを待つときは出さない。
     *   手札はもう詰めて並べ直しているので、隣の2枚の上に1枚だけ重なって居座って見える。
     */
    fun ghosts(): List<Pair<CardInstance, Spot>> {
        val out = ArrayList<Pair<CardInstance, Spot>>()
        fun add(card: CardInstance, faceUp: Boolean) {
            if (out.any { it.first === card }) return
            val spot = seenSpot(card) ?: return
            out += card to (if (faceUp) spot.copy(faceUp = true, set = false) else spot)
        }
        for (signal in state.signals) {
            val card = signal.card
            // 構えている攻撃モンスターは、構えの位置に描いている。
            if (signal.kind.isLeaving && card != null && stance?.card !== card) add(card, faceUp = false)
            // 伏せてあったカードは、発動の番が来るまで伏せたまま（[heldLook] と同じ決まり）。
            actingCard(signal)?.let { if (!isPlaced(it)) add(it, faceUp = signal === state.signals.first() || !isStillSet(it)) }
        }
        for (i in playing.indices) {
            actingCard(playing[i].signal)?.let { if (!isPlaced(it)) add(it, faceUp = true) }
        }
        val next = if (spacing) null else state.signals.firstOrNull()
        if (next != null && isLeavingHand(next)) {
            val card = next.card
            val spot = card?.let { held[it.uid] ?: spots[it.uid] }?.let(::localSpot)
            if (card != null && spot != null && isInHand(spot.rect)) out += card to spot
        }
        return out
    }

    /** 手札から場に出る合図か（召喚・セット。その場で裏にするセットは除く）。 */
    private fun isLeavingHand(signal: BoardSignal): Boolean =
        signal.kind == BoardSignalKind.SUMMONED || (signal.kind == BoardSignalKind.SET && signal.from != signal.to)

    /** 伏せたまま、発動の番を待っているカードか。 */
    private fun isStillSet(card: CardInstance): Boolean = heldLook(card)?.set == true

    /** その合図で「働いている」カード：発動したカード、無効にしたカード。どちらも、その間は誰が見てもよい。 */
    private fun actingCard(signal: BoardSignal): CardInstance? = when (signal.kind) {
        BoardSignalKind.ACTIVATED -> signal.card
        BoardSignalKind.NEGATED -> signal.by
        else -> null
    }

    /**
     * 残像の濃さ。演出が自分で描いている間（反転など）は 0。発動したカードの残像は、その演出の終わりに薄れて消える。
     * 描画の段階で読む。
     */
    fun ghostAlpha(card: CardInstance): Float {
        val queue = state.signals
        // 手札のあった所で、飛び始めるのを待っているカード（枠の方は、着くまで隠れている）。
        if (queue.isNotEmpty() && queue[0].card === card && isLeavingHand(queue[0])) return 1f
        if (isHidden(card)) return 0f
        for (i in queue.indices) {
            val s = queue[i]
            if (s.card === card || s.by === card) return 1f
        }
        var alpha = 0f
        for (i in playing.indices) {
            val p = playing[i]
            if (actingCard(p.signal) === card) alpha = max(alpha, 1f - seg(p.progress.value, 0.8f, 1f))
        }
        return alpha
    }

    /**
     * 手札から発動したカードの残像が、発動の帯に場所を譲って手札を離れる進み（0〜1）。描画の段階で読む。
     *
     * 問い合わせの無い魔法は、場の枠に並ぶ間もなく墓地へ行くので、残像の場所は手札のまま。手札はすぐに詰めて並べ直すので、
     * 帯が出ている間じゅう残しておくと、隣の手札の上に1枚だけ重なって居座って見える。カードの絵は帯の中にもあるので、
     * 帯が入ってくるのに合わせて送り出す。このあとまだ出番がある（無効にする・破壊される）カードは残す。
     */
    fun handGhostLeave(card: CardInstance): Float {
        val queue = state.signals
        for (i in queue.indices) if (queue[i].card === card || queue[i].by === card) return 0f
        var leave = 0f
        for (i in playing.indices) {
            val p = playing[i]
            if (p.signal.by === card) return 0f
            if (p.signal.kind == BoardSignalKind.ACTIVATED && p.signal.card === card) leave = seg(p.progress.value, 0.03f, 0.26f)
        }
        return leave
    }

    /** 画面に出している LP。ダメージの演出が始まるまでは、前の値のまま見せる。 */
    fun shownLife(playerIndex: Int): Int =
        state.signals.firstOrNull {
            (it.kind == BoardSignalKind.DAMAGE || it.kind == BoardSignalKind.RECOVER) &&
                it.playerIndex == playerIndex
        }?.lifeBefore ?: state.players[playerIndex].life

    /** ダメージを受けた側の欄を揺らす量（密度 2 の画面での px。使う側が画面の細かさに合わせる）。描画の段階で読む。 */
    fun panelShake(playerIndex: Int): Float {
        if (reducedMotion) return 0f
        for (i in playing.indices) {
            val signal = playing[i].signal
            if (signal.kind == BoardSignalKind.DAMAGE && signal.playerIndex == playerIndex) {
                val t = playing[i].progress.value
                if (t > 0.5f) return 0f
                return (sin(t * PI * 16).toFloat() * (1f - t * 2f)) * 14f
            }
        }
        return 0f
    }

    /** 大きなダメージ（[isBigHit]）のときに盤面ごと揺らす量（密度 2 の画面での px。使う側が画面の細かさに合わせる）。 */
    fun boardShake(): Float {
        if (reducedMotion) return 0f
        for (i in playing.indices) {
            val signal = playing[i].signal
            if (signal.kind == BoardSignalKind.DAMAGE && isBigHit(signal)) {
                val t = playing[i].progress.value
                if (t > 0.4f) return 0f
                return (sin(t * PI * 20).toFloat() * (1f - t / 0.4f)) * 10f
            }
        }
        return 0f
    }

    /**
     * 盤面を横切る帯 [play]（発動の帯・ターンの帯）を、あとから始まった発動の帯に場所を譲るために畳む割合（0〜1）。
     * 描画の段階で読む。
     * 発動が続くと（魔法に罠で応答した、など）、2つの帯の文字が同じ場所で重なって読めなくなるので、
     * 新しい帯が入ってくる最初の [BAND_FOLD_MS] で、前の帯を消す。ターンの帯も、去りきる前に発動の帯が来たら同じ。
     */
    fun bandFold(play: FxPlay): Float {
        var fold = 0f
        for (i in playing.indices) {
            val p = playing[i]
            if (p.signal.kind == BoardSignalKind.ACTIVATED && p.signal.id > play.signal.id) {
                fold = max(fold, (p.progress.value * p.durationMs / BAND_FOLD_MS).coerceIn(0f, 1f))
            }
        }
        return fold
    }

    /**
     * 浮かんでいるライフの数字 [play] を、同じプレイヤーの次の数字に場所を譲るために薄くする割合（0〜1）。
     * 描画の段階で読む。続けてダメージを受けると、数字は横にずらして出すが、幅の狭い画面では前の数字の端に
     * 重なる。新しい数字が出たら、前の数字はすぐに薄くして、新しい方を読めるようにする。
     */
    fun numberFold(play: FxPlay): Float {
        var fold = 0f
        for (i in playing.indices) {
            val p = playing[i]
            val kind = p.signal.kind
            if ((kind == BoardSignalKind.DAMAGE || kind == BoardSignalKind.RECOVER) &&
                p.signal.playerIndex == play.signal.playerIndex && p.signal.id > play.signal.id
            ) {
                fold = max(fold, (p.progress.value * p.durationMs / BAND_FOLD_MS).coerceIn(0f, 1f))
            }
        }
        return fold
    }

    /**
     * 対象の照準 [play] を、そのカードが場を離れ始めたので引っ込める割合（0〜1）。描画の段階で読む。
     */
    fun departFold(play: FxPlay): Float {
        for (i in playing.indices) {
            val p = playing[i]
            if (p.signal.kind.isLeaving && p.signal.card === play.signal.card && p.signal.id > play.signal.id) {
                return (p.progress.value * p.durationMs / BAND_FOLD_MS).coerceIn(0f, 1f)
            }
        }
        return 0f
    }

    /**
     * 攻撃が当たった瞬間に、当てられたカードを押し戻す量（px）。描画の段階で読む。
     * 盤面の枠も、演出の残像も、これで同じように押される。
     */
    fun recoilOf(card: CardInstance): Offset {
        if (reducedMotion) return Offset.Zero
        for (i in playing.indices) {
            val p = playing[i]
            if (p.signal.kind == BoardSignalKind.STRIKE && p.signal.target === card) {
                val t = p.progress.value
                // 一気に押されて、ゆっくり戻る。
                val k = if (t < 0.1f) easeOut(t / 0.1f) else 1f - easeOut(seg(t, 0.1f, 0.6f))
                return Offset(p.pushX * k, p.pushY * k)
            }
        }
        return Offset.Zero
    }

    /**
     * 攻撃が当たって破壊されると決まったカードの、「傷」の濃さ（0〜1）。描画の段階で読む。
     *
     * 戦闘の破壊は、ふつう当たった直後に始まる。けれど、戦闘ダメージで誘発した効果などが先に割り込むと、
     * 破壊の演出は1秒以上あとになる。その間、当てられたカードが無傷のまま立っていると、当たったのか、
     * 耐えたのかが分からない。当たった瞬間からひびを入れておき、「このカードは破壊される」と見せる。
     * 結果はエンジンが当たった瞬間に決めたもの（[com.cardforge.game.BattleResult.destroyed]）で、両方のプレイヤーが見てよい。
     */
    fun woundOf(card: CardInstance): Float {
        var found = false
        for (i in doomed.indices) if (doomed[i] === card) found = true
        if (!found) return 0f
        // 当たった光が引くのに合わせて、ひびが広がる。
        for (i in playing.indices) {
            val p = playing[i]
            if (p.signal.kind == BoardSignalKind.STRIKE && (p.signal.target === card || p.signal.card === card)) {
                return seg(p.progress.value, 0.02f, 0.24f)
            }
        }
        val closing = mending ?: return 1f
        return 1f - closing.value
    }

    private fun isDoomed(card: CardInstance): Boolean {
        for (i in doomed.indices) if (doomed[i] === card) return true
        return false
    }

    /**
     * 当たったカードに傷を付け、破壊の演出が来ないまま処理が終わったら（割り込んだ効果で破壊されなくなった、など）、
     * ひびを、伸びたときの逆に縁から中央へ閉じて、元の見た目に戻す（1コマで消すと、何が起きたのか分からない）。
     *
     * その戦闘のダメージで決着したときは、閉じない。盤面はそこで止まり、倒されかけた姿のまま結果の画面の後ろに残る。
     */
    private fun CoroutineScope.doom(cards: List<CardInstance>) {
        if (cards.isEmpty()) return
        // 前の戦闘のひびが閉じている途中なら、そちらはここで消す。
        if (mending != null) clearWounds()
        for (card in cards) if (!isDoomed(card)) doomed.add(card)
        doomJob?.cancel()
        doomJob = launch {
            while (doomed.isNotEmpty()) {
                snapshotFlow { doomed.isEmpty() || (state.signals.isEmpty() && playing.isEmpty() && !engineHolds()) }
                    .first { it }
                awaitGap(STANCE_GRACE_MS)
                if (state.finished) return@launch
                if (doomed.isNotEmpty() && state.signals.isEmpty() && playing.isEmpty() && !engineHolds()) {
                    val closing = Animatable(0f)
                    mending = closing
                    closing.animateTo(1f, tween((MEND_MS / pace).roundToInt().coerceAtLeast(MIN_DURATION_MS)))
                    clearWounds()
                }
            }
        }
    }

    private fun clearWounds() {
        doomed.clear()
        mending = null
    }

    /**
     * 盤面の小さな動き（攻守の増減の数字、カウンターの弾み）を、演出と同じ決まりで動かす：
     * 設定の「演出の速さ」で縮み、端末がアニメーションを無効にしていても消えない。[baseMs] は標準の速さでの長さ。
     */
    suspend fun animate(value: Animatable<Float, AnimationVector1D>, target: Float, baseMs: Int) {
        withContext(FullMotion) {
            value.animateTo(
                target,
                tween((baseMs / pace).roundToInt().coerceAtLeast(MIN_DURATION_MS), easing = LinearEasing)
            )
        }
    }

    // -- 攻撃の構え ----------------------------------------------------------

    private fun reanchor(s: Stance) {
        spotOf(s.card)?.let { s.home = it }
        val seen = s.target?.let(::seenSpot)
        val aim = seen?.rect ?: if (s.direct) directAim(s.card) else null
        if (aim != null) s.aim = aim
        if (seen != null) s.aimRotated = seen.rotated
        s.measure()
    }

    /** 直接攻撃の的：攻撃されるプレイヤーの LP の欄。 */
    private fun directAim(attacker: CardInstance): Rect? {
        val owner = state.players.indexOfFirst { p -> p.monsterZones.any { it === attacker } }
        if (owner < 0) return null
        return anchorOf(Anchor.lp(1 - owner)) ?: anchorOf(Anchor.panel(1 - owner))
    }

    private fun dropStance() {
        stanceJob?.cancel()
        stanceJob = null
        stance = null
    }

    /** 攻撃の宣言：構えを作り、飛び込ませる。決着の合図が来ないまま処理が終わったら、元の枠へ戻す。 */
    private fun CoroutineScope.beginStance(play: FxPlay) {
        dropStance()
        val card = play.signal.card ?: return
        val home = play.from ?: return
        val aim = play.to ?: return
        val s = Stance(
            card, play.signal.target, home, aim,
            direct = play.targetSpot == null, aimRotated = play.targetSpot?.rotated ?: false
        )
        stance = s
        val lungeMs = (play.durationMs * cueOf(BoardSignalKind.ATTACK)).roundToInt().coerceAtLeast(1)
        stanceJob = launch {
            s.reach.animateTo(1f, tween(lungeMs, easing = LinearEasing))
            while (true) {
                snapshotFlow { state.signals.isEmpty() && playing.isEmpty() && !engineHolds() }.first { it }
                // この待ちも、設定の「演出の速さ」で縮める（プレイヤーが待つ時間は、どれも同じ割合で短くなる）。
                awaitGap(STANCE_GRACE_MS)
                if (state.signals.isEmpty() && playing.isEmpty() && !engineHolds()) break
            }
            endStance(s, StanceEnd.RELEASE, (RELEASE_MS / pace).roundToInt())
        }
    }

    /** 構えを [mode] の動きで終える。動きが済んだら、盤面の枠のカードに戻す。 */
    private fun CoroutineScope.finishStance(s: Stance, mode: StanceEnd, durationMs: Int) {
        stanceJob?.cancel()
        s.mode = mode
        stanceJob = launch { endStance(s, mode, durationMs) }
    }

    private suspend fun endStance(s: Stance, mode: StanceEnd, durationMs: Int) {
        s.mode = mode
        s.end.animateTo(1f, tween(durationMs.coerceAtLeast(MIN_DURATION_MS), easing = LinearEasing))
        if (stance === s) stance = null
    }

    // -- 再生 ----------------------------------------------------------------

    /**
     * 合図を順に取り出して演出を始める。画面にいるあいだ回り続ける。
     * 時間はすべて画面のフレームで数えるので、端末の描画と必ず揃う。
     */
    suspend fun run(onStart: (BoardSignal) -> Unit, onCue: (BoardSignal) -> Unit = {}) {
        // 端末の「アニメーションを無効にする」は、Compose のアニメーションの長さを 0 倍にする。
        // そのまま回すと演出がすべて一瞬で終わり、攻撃もダメージも見えなくなるので、
        // 演出の中だけは長さを等倍に戻す（代わりに [pace] が最速にし、揺れを止める）。
        systemMotion = coroutineContext[MotionDurationScale]
        withContext(FullMotion) { loop(onStart, onCue) }
    }

    private suspend fun loop(onStart: (BoardSignal) -> Unit, onCue: (BoardSignal) -> Unit) = coroutineScope {
        // ここまでの合図は、盤面がその状態で並べ直されたあと、と分かっている番号。
        var laidOutUpTo = Long.MIN_VALUE
        var previous: BoardSignalKind? = null
        spacing = false
        while (isActive) {
            val next = snapshotFlow { state.signals.firstOrNull() }.filterNotNull().first()
            if (next.id > laidOutUpTo) {
                // 盤面が新しい状態で並べ直されるのを待ってから位置を読む。
                // 召喚されたカードなら、手札ではなく置かれた枠の位置が取れる。
                // 同じ処理で一緒に積まれた合図は、同じ盤面の上の出来事なので、まとめて1度だけ待つ
                // （合図ごとに待つと、合図の数だけ何も起きない2コマが挟まる）。
                val tail = state.signals.lastOrNull()?.id ?: next.id
                withFrameMillis { }
                withFrameMillis { }
                laidOutUpTo = max(laidOutUpTo, tail)
            }
            val play = prepare(next)
            // 待ち行列から外すのと再生中に入れるのを同時に行い、
            // 残像や隠しが1コマだけ途切れることの無いようにする。
            Snapshot.withMutableSnapshot {
                state.signals.remove(next)
                playing.add(play)
                spacing = true
                when (next.kind) {
                    BoardSignalKind.ATTACK -> beginStance(play)
                    BoardSignalKind.STRIKE -> {
                        strike(play)
                        markDoomed(play)
                    }

                    BoardSignalKind.NEGATED -> if (next.negated == NegatedAction.ATTACK) {
                        stance?.takeIf { it.card === next.card && it.mode == StanceEnd.NONE }?.let {
                            finishStance(it, StanceEnd.REPEL, play.durationMs)
                        }
                    }
                    // 次のターンまで構えが残ることは無い。傷も残さない。
                    BoardSignalKind.TURN_START -> {
                        dropStance()
                        clearWounds()
                    }

                    else -> Unit
                }
                // 場を離れる演出が始まったら、傷の見た目はその演出が引き継ぐ。
                if (next.kind.isLeaving) next.card?.let { gone -> doomed.removeAll { it === gone } }
            }
            onStart(next)
            launch {
                play.progress.animateTo(1f, tween(play.durationMs, easing = LinearEasing))
                playing.remove(play)
                if (idle) hurried = false
            }
            // 山場（召喚されたカードが降りる瞬間など）を知らせる。音と振動をそこに合わせる。
            // これもコマで数えるので、絵とずれない。
            val cue = cueOf(next.kind)
            val cueJob = if (cue > 0f) launch {
                awaitMillis((play.durationMs * cue).toLong())
                onCue(next)
            } else null
            // 溜まっているときは間を詰めて追いつく。
            val backlog = state.signals.size
            val catchUp = when {
                backlog > 6 -> 0.35f
                backlog > 2 -> 0.7f
                else -> 1f
            }
            val gap = gapAfter(play, state.signals.firstOrNull(), previous)
            previous = next.kind
            val tail = state.signals.lastOrNull()?.id
            val waited = awaitGap(gap * catchUp)
            // 間のあいだに2コマ以上過ぎていれば、間の前から積まれていた合図は、もう並べ直しを待たなくてよい。
            if (tail != null && waited >= 2) laidOutUpTo = max(laidOutUpTo, tail)
            // ただし、山場より先に次の演出を始めない。詰めた間が山場より短いと、
            // 攻撃したカードが届く前に、当たった音や、その戦闘のダメージの演出が出てしまう。
            // 山場のコマそのものでも始めない（届いたコマの、次のコマから）。間と山場が同じコマで終わることがあるので、
            // 山場のある演出のあとは、いつも1コマ置く。
            if (cueJob != null) {
                cueJob.join()
                withFrameMillis { }
            }
            // もう積まれている合図は、このまま続けて始まる。次に積まれるものから、すぐ始まる。
            if (state.signals.isEmpty()) spacing = false
        }
    }

    /**
     * いまの演出 [play] から、次の合図 [following] の演出を始めるまでの間（標準の速さでのミリ秒）。
     *
     * ふつうは [gapOf] のとおり。次のときは詰める（何が起きたかは変わらず、待つだけの時間が減る）。
     * - 見せる場所が無かった演出（デッキの中のカードを対象に取った、など）は、すぐ次へ。
     * - 戦闘の結果（ダメージと破壊）は、当たった瞬間からひとまとまりで見せる。
     * - 同じ出来事が別々のカードに続けて起きたとき（まとめて破壊・墓地へ・対象に取る）は、少しずつずらして重ねる。
     */
    private fun gapAfter(play: FxPlay, following: BoardSignal?, previous: BoardSignalKind?): Float {
        val signal = play.signal
        val base = gapOf(signal.kind).toFloat()
        if (shownNowhere(play)) return min(base, BLANK_GAP_MS)
        if (following == null) return base
        if (signal.kind == BoardSignalKind.DAMAGE && previous == BoardSignalKind.STRIKE &&
            following.kind == BoardSignalKind.DESTROYED
        ) return CLUSTER_GAP_MS
        if (following.kind == signal.kind && isStaggered(signal.kind) && following.card !== signal.card) {
            return STAGGER_GAP_MS
        }
        // 無効にされたカードが、そのまま破壊される・墓地へ行くときは、「無効」の印を読める間を置いてから。
        // すぐに砕くと、印が光と破片に埋もれて、なぜ砕けたのかが分からない。
        if (signal.kind == BoardSignalKind.NEGATED && following.kind.isLeaving && following.card === signal.card) {
            return max(base, NEGATED_READ_MS)
        }
        return base
    }

    /** 場所が分からず、絵を何も出せなかった演出か。 */
    private fun shownNowhere(play: FxPlay): Boolean = when (play.signal.kind) {
        BoardSignalKind.TARGETED, BoardSignalKind.SUMMONED, BoardSignalKind.SET,
        BoardSignalKind.FLIPPED, BoardSignalKind.RETURNED, BoardSignalKind.VANISHED -> play.from == null

        else -> false
    }

    private fun isStaggered(kind: BoardSignalKind): Boolean =
        kind == BoardSignalKind.DESTROYED || kind == BoardSignalKind.SENT_TO_GRAVEYARD ||
            kind == BoardSignalKind.BANISHED || kind == BoardSignalKind.RETURNED ||
            kind == BoardSignalKind.VANISHED || kind == BoardSignalKind.TARGETED

    /**
     * 当たった瞬間。構えているモンスターを踏み込ませて戻す。構えが無ければ（相手の応答が長引いて、いったん
     * 構えを解いたあとなど）、その場で作って一気に飛び込ませる。
     */
    private fun CoroutineScope.strike(play: FxPlay) {
        val card = play.signal.card ?: return
        // もう戻り始めている構え（解いている途中）は使わない。作り直して、元の枠から一気に飛び込ませる。
        var s = stance?.takeIf { it.card === card && it.mode == StanceEnd.NONE }
        if (s == null) {
            val home = play.from ?: return
            val aim = play.to ?: return
            dropStance()
            s = Stance(
                card, play.signal.target, home, aim,
                direct = play.targetSpot == null, aimRotated = play.targetSpot?.rotated ?: false
            )
            stance = s
        }
        val bounced = when (play.signal.battle?.outcome) {
            BattleOutcome.DEFENDER_WINS, BattleOutcome.BLOCKED, BattleOutcome.STANDOFF -> true
            else -> false
        }
        finishStance(s, if (bounced) StanceEnd.BOUNCE else StanceEnd.HIT, play.durationMs)
    }

    /** 当たった瞬間に、この戦闘で破壊されると決まったカードに傷を付ける。 */
    private fun CoroutineScope.markDoomed(play: FxPlay) {
        val destroyed = play.signal.battle?.destroyed ?: return
        doom(destroyed)
    }

    private fun knows(card: CardInstance): Boolean =
        viewer?.let { state.mayKnow(card, it) } ?: state.isPublic(card)

    private fun zoneAnchor(zone: ZoneType?, owner: Int): Rect? = when (zone) {
        ZoneType.DECK -> anchorOf(Anchor.deck(owner))
        ZoneType.GRAVEYARD -> anchorOf(Anchor.grave(owner))
        ZoneType.BANISHED -> anchorOf(Anchor.banish(owner))
        ZoneType.HAND -> anchorOf(Anchor.hand(owner))
        else -> null
    }

    private fun prepare(signal: BoardSignal): FxPlay {
        val kind = signal.kind
        val card = signal.card
        val owner = signal.playerIndex ?: 0
        val engaged = card?.let { c -> stance?.takeIf { it.card === c } }
        var after: Spot? = null
        var source: Rect? = null
        var stops: List<Rect> = emptyList()

        val from: Spot? = when {
            card == null -> null

            kind.isLeaving -> {
                // 攻撃の途中で場を離れるなら、いま見えている所（構えの位置）から。
                val at = engaged?.currentSpot() ?: seenSpot(card)
                if (engaged != null) dropStance()
                // そのあとどこにも置かれていないなら、古い位置は忘れる（墓地から戻ったときに、昔の枠から飛ばさない）。
                if (held.remove(card.uid) == null) spots.remove(card.uid)
                at
            }

            changesLook(signal) -> {
                val before = seenSpot(card)
                held.remove(card.uid)
                if (before != null) {
                    val onField = !isLeavingPending(card)
                    val now = if (onField) spotOf(card) ?: before else before
                    val monster = card.card.kind == CardKind.MONSTER
                    val look = Spot(
                        rect = now.rect,
                        // 表になったカードは誰が見てもよい。裏にしたカードは、見てよい人にだけ表を残す。
                        faceUp = kind == BoardSignalKind.FLIPPED || knows(card),
                        rotated = when {
                            kind == BoardSignalKind.SET -> monster
                            onField -> monster && card.displayPosition.isDefense
                            else -> before.rotated
                        },
                        atk = now.atk,
                        def = now.def,
                        set = kind == BoardSignalKind.SET
                    )
                    after = look
                    // このあと場を離れるカード（攻撃されて表になり、破壊される）は、残像も表にする。
                    if (!onField) held[card.uid] = look.copy(rect = look.rect.translate(origin))
                }
                before
            }

            kind == BoardSignalKind.SUMMONED || kind == BoardSignalKind.SET -> {
                // 手札から出たなら、手札にあった場所から飛ばす。それ以外（デッキ・墓地から）は、その札から。
                val was = held.remove(card.uid)?.let(::localSpot)
                val at = spotOf(card)
                source = was?.rect?.takeIf { at != null && isInHand(it) } ?: zoneAnchor(signal.from, owner)
                at
            }

            else -> {
                val at = when (kind) {
                    // 構えているなら、いま見えている所（相手の手前）から当てる。
                    BoardSignalKind.STRIKE ->
                        engaged?.takeIf { it.mode == StanceEnd.NONE }?.currentSpot() ?: spotOf(card)
                    BoardSignalKind.NEGATED -> engaged?.currentSpot() ?: seenSpot(card)
                    // デッキから選んで手札に加える・場に出すカードは、このあと飛んで来る演出で見せる。
                    // まだ見えていない行き先に照準を出しても、何を狙ったのか分からない。
                    BoardSignalKind.TARGETED -> if (isArrivalPending(card)) null else seenSpot(card)
                    BoardSignalKind.ACTIVATED -> seenSpot(card)
                    else -> spotOf(card)
                }
                // このカードを待っている演出がほかに無ければ、取っておいた前の見た目はもう要らない。
                if (pendingCount(card) <= 1) held.remove(card.uid)
                // まだあるなら、伏せてあったカードは、発動したところで表になったものとして覚え直す（このあと墓地へ行くときも表で）。
                else if (kind == BoardSignalKind.ACTIVATED) {
                    held[card.uid]?.let { if (it.set) held[card.uid] = it.copy(faceUp = true, set = false) }
                }
                at
            }
        }

        val targetSpot = signal.target?.let(::seenSpot)
        val to: Rect? = when (kind) {
            BoardSignalKind.ATTACK, BoardSignalKind.STRIKE ->
                targetSpot?.rect ?: anchorOf(Anchor.lp(1 - owner)) ?: anchorOf(Anchor.panel(1 - owner))

            BoardSignalKind.SENT_TO_GRAVEYARD -> {
                // 盤面に居場所の無かったカード（デッキから墓地へ送った）は、デッキの札から飛ばす。
                if (from == null) source = anchorOf(Anchor.deck(owner))
                anchorOf(Anchor.grave(owner))
            }

            BoardSignalKind.BANISHED -> anchorOf(Anchor.banish(owner))
            // 行き先はエンジンが合図に付ける（文は読まない）。手札へ戻るなら、手札の中のそのカードの場所へ。
            BoardSignalKind.RETURNED ->
                if (signal.to == ZoneType.DECK) anchorOf(Anchor.deck(owner))
                else card?.let(::spotOf)?.rect?.takeIf(::isInHand) ?: anchorOf(Anchor.hand(owner))

            BoardSignalKind.DAMAGE, BoardSignalKind.RECOVER ->
                anchorOf(Anchor.lp(owner)) ?: anchorOf(Anchor.panel(owner))

            BoardSignalKind.DRAW -> {
                source = anchorOf(Anchor.deck(owner))
                stops = signal.cards.mapNotNull { spotOf(it)?.rect?.takeIf(::isInHand) }
                anchorOf(Anchor.hand(owner))
            }

            BoardSignalKind.ADDED_TO_HAND -> {
                source = zoneAnchor(signal.from, owner)
                from?.rect?.takeIf(::isInHand) ?: anchorOf(Anchor.hand(owner))
            }

            BoardSignalKind.TURN_START -> anchorOf(Anchor.CENTER)
            BoardSignalKind.ACTIVATED -> {
                val center = anchorOf(Anchor.CENTER)
                val s = stance
                if (center != null && s != null) {
                    // 攻撃の途中の発動（罠での応答など）は、構えているカードと狙われたカードを隠さないよう、
                    // 帯を、攻撃する側の枠の向こう（相手と反対の側）へずらす。
                    val away = if (s.aim.center.y < s.home.rect.center.y) 1f else -1f
                    val y = s.home.rect.center.y + away * s.home.rect.height * 0.62f
                    center.translate(0f, y - center.center.y)
                } else center
            }
            // そのカードのいる場所。もう場に無ければ、盤面の中央で知らせる。
            BoardSignalKind.SET, BoardSignalKind.FLIPPED, BoardSignalKind.NEGATED ->
                from?.rect ?: anchorOf(Anchor.CENTER)

            else -> null
        }

        // 当てられたカードを、攻撃の向きへ少し押す。
        var pushX = 0f
        var pushY = 0f
        if (kind == BoardSignalKind.STRIKE && from != null && targetSpot != null) {
            val dx = targetSpot.rect.center.x - from.rect.center.x
            val dy = targetSpot.rect.center.y - from.rect.center.y
            val dist = sqrt(dx * dx + dy * dy)
            if (dist > 1f) {
                val amount = targetSpot.rect.height * 0.09f
                pushX = dx / dist * amount
                pushY = dy / dist * amount
            }
        }
        val lane = if (kind == BoardSignalKind.DAMAGE || kind == BoardSignalKind.RECOVER) {
            playing.count {
                (it.signal.kind == BoardSignalKind.DAMAGE || it.signal.kind == BoardSignalKind.RECOVER) &&
                    it.signal.playerIndex == signal.playerIndex
            }
        } else 0

        // 何枚も引いたときは、1枚ずつずらして飛ばす分だけ長くする。
        val extra = if (kind == BoardSignalKind.DRAW) DRAW_EXTRA_MS * (min(stops.size, 5) - 1).coerceAtLeast(0) else 0
        // 速くしても、目で追える長さは残す。
        val duration = ((durationOf(kind) + extra) / pace).roundToInt().coerceAtLeast(MIN_DURATION_MS)
        return FxPlay(
            signal, duration, from, to, targetSpot,
            after = after,
            source = source,
            stops = stops,
            // 表を描いてよいのは、見ている人が知ってよいカードだけ。
            reveal = card != null && signal.cardKnownTo(viewer),
            lane = lane,
            byRect = signal.by?.let(::seenSpot)?.rect,
            pushX = pushX,
            pushY = pushY,
            wounded = card != null && kind.isLeaving && isDoomed(card)
        )
    }

    /** その場所（演出の座標系）が、どちらかの手札の置き場の中か。 */
    internal fun isInHand(rect: Rect): Boolean {
        for (player in 0..1) {
            val hand = anchorOf(Anchor.hand(player)) ?: continue
            if (hand.inflate(4f).contains(rect.center)) return true
        }
        return false
    }

    /** 画面のフレームで、標準の速さでの [ms] ミリ秒（いまの速さに縮めて）待つ。過ぎたコマの数を返す。 */
    private suspend fun awaitGap(ms: Float): Int {
        if (ms <= 0f) return 0
        var frames = 0
        var last = withFrameMillis { it }
        var spent = 0f
        // 早送りが途中で入っても効くよう、コマごとにいまの速さで数える。
        while (spent < ms) {
            val now = withFrameMillis { it }
            spent += (now - last) * pace
            last = now
            frames++
        }
        return frames
    }

    companion object {
        /** 盤面ごと揺らすダメージの大きさ。 */
        const val BIG_HIT = 2000

        /** 演出がどこまで進めば、次の操作を受け付けてよいか。 */
        const val SETTLE_AT = 0.6f

        /** ターンの始まりの帯がどこまで進めば、操作を受け付けてよいか。帯が去り始め、盤面の暗がりが引くところ。 */
        const val BANNER_SETTLE_AT = 0.82f

        /**
         * 演出がどこまで進めば、CPU が次の手を打ってよいか（[caughtUp]）。
         * CPU はこのあと1手ごとの間（AiPacing）を置くので、次の手の演出は、いまの演出の余韻が消えるころに始まる。
         * 0.8 だと、余韻が消えてから何も起きない時間が、1手ごとに 0.1〜0.2 秒ずつ残っていた。
         */
        const val AI_RESUME_AT = 0.66f

        /** 端末がアニメーションを無効にしているときの、最低の速さ（設定の「最速」と同じ）。 */
        const val REDUCED_MOTION_SPEED = 2.5f

        /** どれだけ速くしても、1つの演出はこれより短くしない。 */
        const val MIN_DURATION_MS = 120

        /** 早送り（[hurry]）の倍率。 */
        const val HURRY = 3f

        /**
         * セットされたカードが枠に着く進み具合。ここから盤面の枠のカードを見せる。
         * セットの音（カードを置く、こつんという短い音）は演出の始まりに鳴るので、すばやく置いて、音と着地を合わせる。
         */
        const val SET_LAND = 0.24f

        /** 手札に来たカードが着く進み具合。ここから手札のカードを見せる。 */
        const val HAND_LAND = 0.86f

        /** 場から手札へ戻るカードが着く進み具合。戻る音（さっと引く音のあと、0.15 秒で弦の音）に合わせて早めに着く。 */
        const val RETURN_LAND = 0.5f

        /** 何枚も引いたとき、1枚増えるごとに演出を延ばす長さ。 */
        const val DRAW_EXTRA_MS = 70

        /** 発動の帯が続いたとき、前の帯を畳む長さ。 */
        private const val BAND_FOLD_MS = 130f

        /** 絵を出せなかった演出のあとの間。 */
        private const val BLANK_GAP_MS = 40f

        /** 戦闘のダメージと破壊のあいだ。 */
        private const val CLUSTER_GAP_MS = 50f

        /** 無効の印が出てから、そのカードが場を離れる演出を始めるまでの間。 */
        private const val NEGATED_READ_MS = 460f

        /** 同じ出来事が別々のカードに続くときの、ずらす間。 */
        private const val STAGGER_GAP_MS = 90f

        /** 構えたまま、決着の合図も問い合わせも無いときに、構えを解くまで待つ長さ。 */
        private const val STANCE_GRACE_MS = 160f

        /** 破壊されなかったカードの、ひびが閉じる長さ。 */
        private const val MEND_MS = 320f

        /** 構えを解いて戻る長さ。 */
        private const val RELEASE_MS = 260f

        /** 演出の中では、アニメーションの長さを端末の設定に関わらず等倍にする。 */
        internal val FullMotion = object : MotionDurationScale {
            override val scaleFactor: Float = 1f
        }

        /** 何枚も引いたとき、1枚ごとの飛ぶ長さ（演出全体を 1 として）。1枚ずつ少し遅らせて、順に手札へ着く。 */
        private fun drawSpan(count: Int): Float = 1f / (1f + DRAW_STEP * (min(count, 5).coerceAtLeast(1) - 1))

        /** 何枚も引いたときの [index] 枚目（0 から）が飛び始める進み具合（0〜1）。 */
        fun drawStart(index: Int, count: Int): Float =
            min(index, min(count, 5).coerceAtLeast(1) - 1) * DRAW_STEP * drawSpan(count)

        /** [index] 枚目が手札に着く進み具合。 */
        fun drawLanding(index: Int, count: Int): Float = drawStart(index, count) + drawSpan(count) * 0.82f

        private const val DRAW_STEP = 0.17f

        fun durationOf(kind: BoardSignalKind): Int = when (kind) {
            BoardSignalKind.TURN_START -> 1000
            BoardSignalKind.SUMMONED -> 800
            BoardSignalKind.ACTIVATED -> 1000
            BoardSignalKind.ATTACK -> 420
            BoardSignalKind.TARGETED -> 520
            BoardSignalKind.DESTROYED -> 700
            BoardSignalKind.SENT_TO_GRAVEYARD -> 520
            BoardSignalKind.BANISHED -> 700
            BoardSignalKind.RETURNED -> 500
            BoardSignalKind.VANISHED -> 480
            BoardSignalKind.DAMAGE -> 900
            BoardSignalKind.RECOVER -> 850
            BoardSignalKind.DRAW -> 460
            BoardSignalKind.SET -> 440
            BoardSignalKind.FLIPPED -> 460
            BoardSignalKind.STRIKE -> 460
            BoardSignalKind.NEGATED -> 640
            BoardSignalKind.ADDED_TO_HAND -> 520
        }

        /**
         * 演出の山場が、始まりからどれだけ進んだところにあるか（0〜1）。
         * 0 なら山場は無い（始まりが山場）。攻撃は攻撃したカードが相手の手前に届く瞬間、召喚はカードが枠に降りる瞬間。
         *
         * 次の演出は山場より先に始めない（[run]）。攻撃の山場には音も振動も付けないが（当たる音は STRIKE）、
         * 続く STRIKE（当たった瞬間）が、攻撃したカードが届く前に始まらないよう、順番の区切りとして残す。
         */
        fun cueOf(kind: BoardSignalKind): Float = when (kind) {
            BoardSignalKind.ATTACK -> 0.62f
            BoardSignalKind.SUMMONED -> 0.3f
            else -> 0f
        }

        /** 次の演出を始めるまでの間。演出どうしを少し重ねて、流れるように見せる。 */
        fun gapOf(kind: BoardSignalKind): Int = when (kind) {
            // ドローは手札の端で起きるので、帯が盤面の中央に出ている間に始めてよい。
            BoardSignalKind.TURN_START -> 560
            BoardSignalKind.SUMMONED -> 400
            // 帯の名前を読める間を置いてから、その効果の結果を見せる。帯はそのあともしばらく出ている。
            BoardSignalKind.ACTIVATED -> 600
            BoardSignalKind.ATTACK -> 260
            BoardSignalKind.TARGETED -> 180
            BoardSignalKind.DESTROYED -> 240
            BoardSignalKind.SENT_TO_GRAVEYARD -> 180
            BoardSignalKind.BANISHED -> 220
            BoardSignalKind.RETURNED -> 180
            BoardSignalKind.VANISHED -> 160
            BoardSignalKind.DAMAGE -> 320
            BoardSignalKind.RECOVER -> 280
            BoardSignalKind.DRAW -> 130
            BoardSignalKind.SET -> 220
            BoardSignalKind.FLIPPED -> 250
            BoardSignalKind.STRIKE -> 110
            BoardSignalKind.NEGATED -> 320
            BoardSignalKind.ADDED_TO_HAND -> 160
        }
    }
}

/** 画面のフレームで [ms] ミリ秒待つ。 */
internal suspend fun awaitMillis(ms: Long) {
    if (ms <= 0) return
    val start = withFrameMillis { it }
    while (withFrameMillis { it } - start < ms) {
        // フレームごとに経過を見る。
    }
}
