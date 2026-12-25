package com.cardforge.game

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.cardforge.model.*

/**
 * デュエル中の1枚のカード。同じ [CardDef] から作られた複数のコピーを
 * 区別するため [uid] を持つ。表示状態やステータス変化はここに載る。
 */
class CardInstance(
    val uid: String,
    val card: CardDef
) {
    var position by mutableStateOf(Position.ATTACK)
    var faceDown by mutableStateOf(false)

    var atkMod by mutableIntStateOf(0)
    var defMod by mutableIntStateOf(0)

    /** 伏せられたターン。罠の「伏せたターンには発動できない」判定に使う。 */
    var setOnTurn by mutableIntStateOf(-1)
    var summonedOnTurn by mutableIntStateOf(-1)

    var hasAttacked by mutableStateOf(false)
    var positionChangedThisTurn by mutableStateOf(false)

    /** 発動する効果で与えられた、そのターンだけの耐性。 */
    val turnProtections: SnapshotStateList<ProtectionKind> = mutableStateListOf()

    /** 乗っているカウンター。種類の ID ごとに個数を持つ。 */
    val counters: SnapshotStateMap<String, Int> = mutableStateMapOf()

    /** [counterId] のカウンターの数。null なら全種類の合計。 */
    fun counterCount(counterId: String?): Int =
        if (counterId == null) counters.values.sum() else counters[counterId] ?: 0

    /** 発動する効果で、そのターン攻撃を封じられているか。 */
    var attackLockedThisTurn by mutableStateOf(false)

    /**
     * 発動した効果による攻撃力・守備力の増減を、1回ずつ出どころと一緒に残したもの。
     * 合計は [atkMod]・[defMod] に入っている（増減を直接書き換えた分は、ここには残らない）。
     * フィールドを離れると [atkMod]・[defMod] と一緒に消える。
     */
    val statChanges: SnapshotStateList<StatChange> = mutableStateListOf()

    /** そのターンだけの耐性（[turnProtections]）を与えた効果の出どころ。種類ごとに、最初に与えたもの。 */
    val turnProtectionOrigins: SnapshotStateMap<ProtectionKind, EffectOrigin> = mutableStateMapOf()

    /** そのターンの攻撃の封じ（[attackLockedThisTurn]）を掛けた効果の出どころ。最初に掛けたもの。 */
    var attackLockOrigin by mutableStateOf<EffectOrigin?>(null)

    /**
     * このカードを特殊召喚した効果を持つカードの uid。
     * 「このカードの効果によって特殊召喚されたモンスター」の判定に使う。
     */
    var summonedByUid by mutableStateOf<String?>(null)

    /**
     * 公開されている（相手にも見えている）ターン。
     * [PERMANENT_REVEAL] ならその領域にある限りずっと公開。-1 は非公開。
     */
    var revealedUntilTurn by mutableIntStateOf(-1)

    /**
     * このカードがいた場所を離れた回数（エンジンが数える。セットし直す・同じ領域の別の場所へ動くのも1回）。
     * 効果の処理の前後で比べて、効果がこのカード自身を動かしたかを知るのに使う（【発動後】の片付け）。
     * 領域の種類だけを比べると、「このカードをセットする」で魔法・罠ゾーンに伏せ直したカードを、動かなかったものとして
     * 墓地へ送ってしまう。「もしも」の盤面で数えた分は、ほかの状態と一緒に捨てられる。
     */
    var timesMoved by mutableIntStateOf(0)
        internal set

    /**
     * 効果で魔法・罠ゾーンに表側で置かれた（「魔法・罠ゾーンに表側で置く」）ターン。まだ発動していない間だけ。-1 はそうではない。
     * 表側で置かれた魔法・罠は、表側でセットされたカードとして扱う：永続の効果を持たないなら、カードの発動ができる
     * （罠は置いた次のターンから）。発動すると -1 に戻る。場を離れても -1 に戻る。
     * それまでは、表側で場にあるカードは「もう発動を終えた」ものとされ、発動時の効果しか持たない魔法・罠は、
     * 何もできないまま魔法・罠ゾーンを1つ埋め続けた。
     */
    var placedFaceUpOnTurn by mutableIntStateOf(-1)
        internal set

    /**
     * 持ち主（デッキに入れたプレイヤー）の番号。場を離れたカードは、いま操っているプレイヤーではなく
     * 持ち主の墓地・除外ゾーン・手札・デッキへ行く（相手の墓地から特殊召喚したモンスターも、破壊されれば相手の墓地へ）。
     * -1 はまだ決まっていない（テストで直接置いたカード）。エンジンが最初に動かすときに、そのときの場所の
     * プレイヤーを持ち主にする。デュエルの準備（[GameSetup]）ではデッキの持ち主を入れる。
     */
    var ownerIndex: Int = -1

    /** [turn] の時点で相手にも見えているか。 */
    fun isRevealed(turn: Int): Boolean =
        revealedUntilTurn == PERMANENT_REVEAL || revealedUntilTurn >= turn

    // 桁あふれしないよう、大きな数で足してから収める。
    val atkValue: Int get() = (card.atk.toLong() + atkMod).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    val defValue: Int get() = (card.def.toLong() + defMod).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    /** 効果の対象判定や表示に使う、実際の表示形式。 */
    val displayPosition: Position
        get() = when {
            faceDown -> Position.FACE_DOWN_DEFENSE
            else -> position
        }

    fun resetForNewTurn() {
        hasAttacked = false
        positionChangedThisTurn = false
        turnProtections.clear()
        turnProtectionOrigins.clear()
        attackLockedThisTurn = false
        attackLockOrigin = null
    }

    override fun toString(): String = "${card.name}#${uid.take(4)}"

    companion object {
        /** [revealedUntilTurn] に入れると、ずっと公開し続ける。 */
        const val PERMANENT_REVEAL = Int.MAX_VALUE
    }
}

/**
 * 画面に見せる出来事の種類。演出と音を選ぶのに使う。
 *
 * ## 合図を出す時と順番
 *
 * どの合図も、エンジンが盤面を書き換えた**あと**に積む。画面は合図の番が来るまで、場を離れたカードを
 * 残像で描き、召喚されたカードを隠す（DuelFx）。同じ処理の中の合図は、起きた順に積む:
 *
 * - 通常召喚: [SUMMONED]（相手の応答を聞いたあと）。無効にされたら [NEGATED] → [DESTROYED]。
 * - モンスターのセット・魔法罠のセット・効果でのセット: [SET]（置いたあと）。応答は無い。
 * - 反転召喚: [FLIPPED]（[BoardSignal.flip] = FLIP_SUMMON）。効果で表にした: [FLIPPED]（EFFECT）。
 *   効果で表のモンスターを裏にした: [SET]（[BoardSignal.from] = [BoardSignal.to] = MONSTER_ZONE）。
 * - 発動: [ACTIVATED] → （相手の応答の [ACTIVATED] …）→ 無効にされたら [NEGATED] → その後片付け
 *   （モンスターなら [DESTROYED]。魔法・罠が墓地へ行くのは合図にならない）。
 * - 攻撃: [ATTACK]（宣言）→ （攻撃の誘発・応答）→ 無効にされたら [NEGATED] で終わり。
 *   続くなら、裏側の相手を表にして [FLIPPED]（ATTACKED）→ [STRIKE]（当たった瞬間。戦闘の結果つき）
 *   → [DAMAGE]（戦闘ダメージがあれば）→ [DESTROYED]（攻撃された側が先、相打ちなら次に攻撃した側）。
 *   中断（フェイズが終わる・攻撃したモンスターが場を離れた・攻撃対象にできない）なら [STRIKE] は出ない。
 * - サーチ・墓地や除外からの回収: （選んだなら [TARGETED]）→ [ADDED_TO_HAND]。
 *   場から手札へ戻したときは [ADDED_TO_HAND] ではなく [RETURNED]（[BoardSignal.to] = HAND）。
 * - ドロー: [DRAW] 1つ（[BoardSignal.amount] 枚、[BoardSignal.cards] に引いたカード）。
 *   通常のドローにも効果のドローにも [ADDED_TO_HAND] は出さない（音と演出を二重にしないため）。
 */
enum class BoardSignalKind(val label: String) {
    TURN_START("ターン開始"),
    SUMMONED("召喚"),
    ACTIVATED("発動"),

    /** 攻撃の宣言。当たる瞬間は別の [STRIKE]。応答で無効になれば [STRIKE] は来ない。 */
    ATTACK("攻撃"),
    TARGETED("対象"),
    DESTROYED("破壊"),
    SENT_TO_GRAVEYARD("墓地へ"),
    BANISHED("除外"),

    /** 場から手札かデッキへ戻った。行き先は [BoardSignal.to]（HAND か DECK）。 */
    RETURNED("戻る"),
    VANISHED("消滅"),
    DAMAGE("ダメージ"),
    RECOVER("回復"),
    DRAW("ドロー"),

    /**
     * カードを裏向きで置いた。[BoardSignal.from] は元の場所（手札・デッキ・墓地、効果で裏にしたなら MONSTER_ZONE）、
     * [BoardSignal.to] は置いた場所（MONSTER_ZONE か SPELL_TRAP_ZONE）、[BoardSignal.text] はプレイヤーの名前。
     * 相手のカードの名前や表は、演出でも字幕でも見せないこと（[BoardSignal.cardHiddenFrom]）。
     */
    SET("セット"),

    /** 裏向きのカードが表になった。理由は [BoardSignal.flip]。表になったので名前は誰に見せてもよい。 */
    FLIPPED("反転"),

    /**
     * 攻撃が当たった瞬間（ダメージ計算の直前）。[ATTACK]（宣言）とは別に出す。
     * [BoardSignal.card] が攻撃したモンスター、[BoardSignal.target] が攻撃されたモンスター（直接攻撃なら null）、
     * [BoardSignal.amount] が戦闘ダメージ、[BoardSignal.battle] が結果（誰が破壊されるか、誰がダメージを受けるか）。
     */
    STRIKE("命中"),

    /**
     * 発動・召喚・攻撃が無効になった。何が無効になったかは [BoardSignal.negated]、無効にされたカードは
     * [BoardSignal.card]、無効にしたカードは [BoardSignal.by]。
     */
    NEGATED("無効"),

    /**
     * デッキ・墓地・除外ゾーンからカードを手札に加えた（通常のドロー以外。場からなら [RETURNED]）。
     * [BoardSignal.from] が元の場所、[BoardSignal.playerIndex] が手札の持ち主。
     */
    ADDED_TO_HAND("手札に加える");

    /** そのカードが元の場所から去る出来事か。 */
    val isLeaving: Boolean
        get() = this == DESTROYED || this == SENT_TO_GRAVEYARD || this == BANISHED ||
            this == RETURNED || this == VANISHED
}

/** 裏側のカードが表になった理由（[BoardSignalKind.FLIPPED]）。 */
enum class FlipCause {
    /** プレイヤーが表にした（反転召喚）。 */
    FLIP_SUMMON,

    /** 攻撃されて表になった。 */
    ATTACKED,

    /** 効果で表にした。 */
    EFFECT
}

/** 何が無効になったか（[BoardSignalKind.NEGATED]）。 */
enum class NegatedAction(val label: String) {
    ACTIVATION("発動"),
    SUMMON("召喚"),
    ATTACK("攻撃")
}

/** 戦闘の決着の形（攻撃した側から見て）。 */
enum class BattleOutcome {
    /** 直接攻撃。 */
    DIRECT,

    /** 攻撃した側の勝ち。攻撃されたモンスターが破壊される（耐性があれば残る）。 */
    ATTACKER_WINS,

    /** 攻撃表示の相手の方が強かった。攻撃したモンスターが破壊される。 */
    DEFENDER_WINS,

    /** 攻撃表示どうしで攻撃力が同じ。両方が破壊される。 */
    BOTH_DESTROYED,

    /** 守備表示の相手の守備力の方が高かった。どちらも破壊されず、攻撃した側がダメージを受ける。 */
    BLOCKED,

    /** 守備表示の相手の守備力と同じだった。何も起きない（相殺）。 */
    STANDOFF
}

/**
 * 戦闘1回の結果。[BoardSignalKind.STRIKE] に付ける。
 *
 * 当たった瞬間（ダメージ計算の直前）に、エンジンと同じ判定（耐性・「ダメージを与えられない／受けない」）で
 * 計算したもの。このあとの [BoardSignalKind.DAMAGE]・[BoardSignalKind.DESTROYED] が実際に起きたこと。
 * ダメージで決着がつくと破壊は起きないし、ダメージで誘発した効果が割り込めば、ずれることもある。
 */
data class BattleResult(
    val outcome: BattleOutcome,
    /** 攻撃したモンスター。 */
    val attacker: CardInstance,
    /** 攻撃されたモンスター。直接攻撃なら null。 */
    val defender: CardInstance?,
    val attackerPlayer: Int,
    val defenderPlayer: Int,
    /** 比べた値：攻撃したモンスターの攻撃力。 */
    val attack: Int,
    /** 比べた値：攻撃されたモンスターの攻撃力（攻撃表示）か守備力（守備表示）。直接攻撃なら null。 */
    val defense: Int? = null,
    /** 攻撃されたモンスターが守備表示だったか。 */
    val defenderInDefense: Boolean = false,
    /** この戦闘で破壊されるモンスター（耐性で残るものは入れない）。 */
    val destroyed: List<CardInstance> = emptyList(),
    /** 戦闘で破壊されるはずだったが、耐性で残るモンスター。 */
    val survived: List<CardInstance> = emptyList(),
    /** 戦闘ダメージ。無ければ 0。 */
    val damage: Int = 0,
    /** 戦闘ダメージを受けるプレイヤー。無ければ null。 */
    val damagedPlayer: Int? = null,
    /** ダメージが出るはずだったが、「与えられない・受けない」の制限で 0 になった。 */
    val damagePrevented: Boolean = false
)

/**
 * 画面に見せる出来事1つ。
 *
 * 演出を盤面の正しい場所に出せるよう、どのカード・どのプレイヤーの出来事かを添える。
 * 演出は [text] を読み解かずに、ここに並ぶデータで見せ方を決める（[text] は字幕にそのまま出す文）。
 */
data class BoardSignal(
    val id: Long,
    val kind: BoardSignalKind,
    /** 字幕に出す文。両方のプレイヤーが読むので、知ってはいけないカードの名前は入れない（決定14）。 */
    val text: String,
    /** 出来事の主役のカード。 */
    val card: CardInstance? = null,
    /** 出来事の起きた側のプレイヤー。ダメージなら受けた側。 */
    val playerIndex: Int? = null,
    /** ダメージ・回復の量、ドローした枚数、戦闘ダメージ（[BoardSignalKind.STRIKE]）。 */
    val amount: Int = 0,
    /** 攻撃宣言と命中で、攻撃されたモンスター。直接攻撃なら null。 */
    val target: CardInstance? = null,
    /** ダメージ・回復の直前のライフ。演出が始まるまで前の値を見せるのに使う。 */
    val lifeBefore: Int? = null,
    /** カードが元いた場所（[BoardSignalKind.SET]・[BoardSignalKind.ADDED_TO_HAND]・[BoardSignalKind.FLIPPED]）。 */
    val from: ZoneType? = null,
    /** カードの行き先（[BoardSignalKind.SET]・[BoardSignalKind.RETURNED]・[BoardSignalKind.ADDED_TO_HAND]）。 */
    val to: ZoneType? = null,
    /** [BoardSignalKind.FLIPPED] の理由。 */
    val flip: FlipCause? = null,
    /** [BoardSignalKind.NEGATED] で無効になったもの。 */
    val negated: NegatedAction? = null,
    /** [BoardSignalKind.NEGATED] で、無効にしたカード（応答で発動したカード）。 */
    val by: CardInstance? = null,
    /** [BoardSignalKind.STRIKE] の戦闘の結果。 */
    val battle: BattleResult? = null,
    /**
     * [BoardSignalKind.DRAW] で引いたカード（引いた順）。何のカードかは、引いた人にしか見せてはいけない
     * （[cardHiddenFrom] がそれを表す）。
     */
    val cards: List<CardInstance> = emptyList(),
    /**
     * 合図を出した時点で、[card] が何のカードかを知ってはいけないプレイヤー（決定14）。空なら両方が知ってよい。
     * 演出は、見ている人がここに入っていれば、そのカードの表や名前を描かない。
     *
     * - [card] が無く [cards] がある合図（[BoardSignalKind.DRAW]）では、[cards] のどれかを知ってはいけない人。
     * - カードが動いた合図（[BoardSignalKind.RETURNED]・[BoardSignalKind.ADDED_TO_HAND]）では、動く直前に
     *   見えていたかで決める。字幕が名前を書いたカードは、行き先の手札で見えなくなっても両方が知ってよい
     *   （相手もいま見ていた）。つまり、字幕に名前があるなら、ここは空。
     */
    val cardHiddenFrom: Set<Int> = emptySet(),
    /** [target] について同じ。 */
    val targetHiddenFrom: Set<Int> = emptySet()
) {
    /**
     * 見る人 [viewer] が、[card]（ドローなら [cards]）の表や名前を見てよいか。null は「両方のプレイヤー」
     * （2人で1台の画面や、字幕のように2人とも見るもの）。
     */
    fun cardKnownTo(viewer: Int?): Boolean =
        if (viewer == null) cardHiddenFrom.isEmpty() else viewer !in cardHiddenFrom
}

/**
 * 発動した効果が盤面に残したもの（攻守の増減・そのターンの耐性・攻撃の封じ・制限・許可・追加の通常召喚）の出どころ。
 * 「いま何が効いているか」を、どのカードのせいかと一緒に言えるようにするために残す。
 *
 * [card] は効果を発動したカード、[name] はその名前、[turn] は掛けたターン、[playerIndex] は発動したプレイヤー。
 * カードはそのあと別の場所へ動くことがあるので、見る人に名前を出してよいかは、出すときに決める
 * （[GameEngine.statusOf] など。裏側や手札に戻って見えなくなったカードは名前を出さない）。
 */
data class EffectOrigin(
    val card: CardInstance,
    val name: String,
    val turn: Int,
    val playerIndex: Int
)

/** 発動した効果による攻撃力・守備力の増減1回分（[CardInstance.statChanges]）。 */
data class StatChange(
    val stat: StatKind,
    val amount: Int,
    /** 増減させた効果の出どころ。分からなければ null。 */
    val origin: EffectOrigin? = null
)

/** 「このターン、〜は直接攻撃できる」のような許可。 */
data class PlayPermission(
    val kind: PermissionKind,
    val filters: List<CardFilter>,
    val except: Boolean,
    val untilTurn: Int,
    /** 許可を与えた効果の出どころ。分からなければ null。 */
    val origin: EffectOrigin? = null
)

/**
 * 「このターン、〜以外を特殊召喚できない」のような制限。
 *
 * [untilTurn] のターンが終わると消える。
 */
data class PlayRestriction(
    val kind: RestrictionKind,
    val filters: List<CardFilter>,
    /** true なら [filters] に当てはまるもの「以外」を禁止する。 */
    val except: Boolean,
    val untilTurn: Int,
    /** 制限を掛けた効果（【制限】ならその発動）の出どころ。分からなければ null。 */
    val origin: EffectOrigin? = null
)

/**
 * そのターンに発動した効果の記録。【制限】を同名カードやカテゴリの単位で
 * 数えられるよう、カード本体ではなくプレイヤー側に持たせる。
 *
 * [limitKeys] は、この発動が消費した制限の枠。制限は「枠」を共有する
 * カードどうしでだけ数え合うので、制限を書いていないカードが他のカードの
 * 枠を勝手に消費することはない。
 */
data class ActivationRecord(
    val instanceUid: String,
    val cardName: String,
    val categoryIds: List<String>,
    val clauseIndex: Int,
    val limitKeys: List<String> = emptyList(),
    /**
     * 発動した効果の印（GameEngine の clauseKeyOf：自前の効果は番号、与えられた効果は出どころ）。与えられた効果の番号は、
     * 与える効果が増減するとずれるので、「いずれか1つだけ」の【制限】はこれで比べる。
     */
    val clauseKey: String = clauseIndex.toString()
)

class PlayerState(
    val index: Int,
    val name: String
) {
    var life by mutableIntStateOf(DeckRules.STARTING_LIFE)

    val deck: SnapshotStateList<CardInstance> = mutableStateListOf()
    val hand: SnapshotStateList<CardInstance> = mutableStateListOf()
    val graveyard: SnapshotStateList<CardInstance> = mutableStateListOf()
    val banished: SnapshotStateList<CardInstance> = mutableStateListOf()

    val monsterZones: SnapshotStateList<CardInstance?> =
        mutableStateListOf<CardInstance?>().apply { repeat(DeckRules.ZONE_COUNT) { add(null) } }
    val spellTrapZones: SnapshotStateList<CardInstance?> =
        mutableStateListOf<CardInstance?>().apply { repeat(DeckRules.ZONE_COUNT) { add(null) } }

    /** そのターンに通常召喚（セット含む）を使った回数。 */
    var normalSummonsUsed by mutableIntStateOf(0)

    /** そのターンに通常召喚できる回数。効果で増やせる。 */
    var normalSummonLimit by mutableIntStateOf(1)

    /** そのターンの通常召喚の回数を増やした効果の出どころ（増やした順）。ターンが変わると消える。 */
    val extraSummonOrigins: SnapshotStateList<EffectOrigin> = mutableStateListOf()

    /** 通常召喚をもう使い切ったか。 */
    var normalSummonUsed: Boolean
        get() = normalSummonsUsed >= normalSummonLimit
        set(value) {
            normalSummonsUsed = if (value) normalSummonLimit else 0
        }

    /** そのターンに発動した効果の記録（【制限】の判定に使う）。 */
    val activationsThisTurn: SnapshotStateList<ActivationRecord> = mutableStateListOf()

    /** いま掛かっている制限。ターンが進むと期限切れのものが消える。 */
    val restrictions: SnapshotStateList<PlayRestriction> = mutableStateListOf()

    /** いま付いている許可。ターンが進むと期限切れのものが消える。 */
    val permissions: SnapshotStateList<PlayPermission> = mutableStateListOf()

    val monsters: List<CardInstance> get() = monsterZones.filterNotNull()
    val spellsAndTraps: List<CardInstance> get() = spellTrapZones.filterNotNull()

    val hasMonsters: Boolean get() = monsterZones.any { it != null }

    fun freeMonsterZones(): List<Int> =
        monsterZones.indices.filter { monsterZones[it] == null }

    fun freeSpellTrapZones(): List<Int> =
        spellTrapZones.indices.filter { spellTrapZones[it] == null }
}

class GameState(
    val players: List<PlayerState>,
    /** カード名・属性名などを引くための一覧。ログの文面に使う。 */
    val master: MasterData = MasterData()
) {
    var turn by mutableIntStateOf(1)
    var turnPlayerIndex by mutableIntStateOf(0)
    var phase by mutableStateOf(Phase.DRAW)

    /** 決着がついたら勝者のインデックス。引き分けは null のまま [finished] が true。 */
    var winnerIndex by mutableStateOf<Int?>(null)
    var finished by mutableStateOf(false)

    /**
     * 決着の中身（誰が・なぜ負けたか）。エンジンが決着をつけたときに入る。決着前は null
     * （[finished] を直接書き換えた場合も null のまま）。
     */
    var outcome by mutableStateOf<DuelOutcome?>(null)

    /** ログの文。両方のプレイヤーが読むので、知ってはいけないカードの名前は入れない（決定14）。 */
    val log: SnapshotStateList<String> = mutableStateListOf()

    /**
     * ログの各行をデータで表したもの。[log] と同じ行が同じ順に並ぶ（同じ数だけ古いものから捨てる）。
     * ターン・主語のプレイヤー・種類・出てくるカード（見る人ごとに見せてよいか）を持つので、
     * 画面はターンごとにまとめたり、自分のカードの名前だけを出したりできる。
     */
    val logEntries: SnapshotStateList<LogEntry> = mutableStateListOf()

    // -----------------------------------------------------------------------
    // スナップショットの外の値（p：CPU の考えを描画の糸の外へ）
    //
    // 発動中・見せている最中のカードの並び、このターンの出来事の記録、ログと合図の通し番号、受け口は、Compose の状態ではない
    // ただの値。「もしも」の盤面（スナップショット）に入っても写されず、中で書き換えると本物が変わる（いままでは、試す側が
    // 覚えて戻していた）。
    //
    // CPU が別の糸（スレッド）で考えている間（[CpuThought]）、その糸からは、考え始めたときに写した値（[Loose] の写し）が
    // 見える。ほかの糸（画面）からは本物が見える。だから考えの中の「もしも」がこれらを書き換えても、画面には見えないし、
    // 画面と同時に同じ並びを触ることもない。考えていない間は、どの糸からも本物が見える（いままでと同じ）。
    // -----------------------------------------------------------------------

    /** スナップショットの外の値の組。 */
    internal class Loose(
        val activating: MutableList<CardInstance> = mutableListOf(),
        val revealing: MutableList<CardInstance> = mutableListOf(),
        val eventsThisTurn: MutableList<GameEvent> = mutableListOf(),
        var listener: GameStateListener? = null,
        var logSeq: Long = 0L,
        var signalSeq: Long = 0L
    ) {
        /** 考えのための写し。並びは中身を写した別の物、受け口は無し（考えの中のログと合図は誰にも届けない）。 */
        fun copyForThought(): Loose = Loose(
            activating.toMutableList(), revealing.toMutableList(), eventsThisTurn.toMutableList(),
            listener = null, logSeq = logSeq, signalSeq = signalSeq
        )
    }

    /** 本物の値。 */
    private val real = Loose()

    /** いま考えている糸と、その糸から見える写し。考えていなければ null。 */
    @Volatile
    private var thinker: Thread? = null
    private var thought: Loose? = null

    /** この糸から見える値：考えている糸なら写し、ほかは本物。 */
    private val loose: Loose
        get() {
            val t = thinker ?: return real
            return if (t === Thread.currentThread()) thought ?: real else real
        }

    /** この糸が、この盤面について考えている最中か（[CpuThought]）。 */
    internal val thinkingHere: Boolean
        get() {
            val t = thinker ?: return false
            return t === Thread.currentThread()
        }

    /** いまの本物の値の写しを作る（考えを始める糸で呼ぶ。[CpuThought]）。 */
    internal fun copyLooseForThought(): Loose = real.copyForThought()

    /** この糸から [copy] が見えるようにする（考える糸で呼ぶ）。同じ盤面で同時に考えられるのは1つだけ。 */
    internal fun enterThought(copy: Loose) {
        check(thinker == null) { "この盤面は、もう別の糸で考えている" }
        thought = copy
        thinker = Thread.currentThread()
    }

    /** [enterThought] を戻す（考えた糸で呼ぶ）。 */
    internal fun leaveThought() {
        if (thinker === Thread.currentThread()) {
            thinker = null
            thought = null
        }
    }

    /**
     * 考え終えた写しの通し番号の進みを、本物に足す（考えを始めた糸で呼ぶ）。考えの中の「もしも」も、いままでどおりログと合図の
     * 通し番号を進めたことにする（CPU は1手で合図が増えたかを通し番号の差で見るので、同じ考えなら同じ数になるように）。
     */
    internal fun commitThought(logAdvance: Long, signalAdvance: Long) {
        real.logSeq += logAdvance
        real.signalSeq += signalAdvance
    }

    private var logSeq: Long
        get() = loose.logSeq
        set(value) { loose.logSeq = value }

    /** トークンを作るための定義。ライブラリのトークンカードを持ち込む。 */
    var tokenDefs: List<CardDef> = emptyList()

    /**
     * 画面に見せたい出来事。UI が拾って演出と音を出し、済んだら消す。
     */
    val signals: SnapshotStateList<BoardSignal> = mutableStateListOf()

    private var signalSeq: Long
        get() = loose.signalSeq
        set(value) { loose.signalSeq = value }

    /** これまでに積んだ合図の数（演出が済んで消えた分も、上限で捨てた分も数える）。CPU が「1手で何か起きたか」を見る。 */
    val signalCount: Long get() = signalSeq

    fun signal(
        kind: BoardSignalKind,
        text: String,
        card: CardInstance? = null,
        playerIndex: Int? = null,
        amount: Int = 0,
        target: CardInstance? = null,
        lifeBefore: Int? = null,
        from: ZoneType? = null,
        to: ZoneType? = null,
        flip: FlipCause? = null,
        negated: NegatedAction? = null,
        by: CardInstance? = null,
        battle: BattleResult? = null,
        cards: List<CardInstance> = emptyList(),
        /**
         * [card] を知ってはいけないプレイヤーを、呼ぶ側が決めるとき。カードが動いた合図で、動く前に見えていた
         * カード（字幕に名前を書いたもの）は、動いた先で見えなくなっても空にする。null なら積んだ時点の盤面で決める。
         */
        cardHiddenFrom: Set<Int>? = null
    ) {
        // 誰がそのカードを知ってよいかは、積んだ時点の盤面で決める（Visibility.kt）。
        // [card] が無く [cards] だけがある合図（ドロー）は、[cards] のどれかを知ってはいけない人。
        val hidden = cardHiddenFrom
            ?: card?.let { hiddenFrom(it) }
            ?: cards.flatMapTo(mutableSetOf()) { hiddenFrom(it) }
        val made = BoardSignal(
            signalSeq++, kind, text, card, playerIndex, amount, target, lifeBefore,
            from = from, to = to, flip = flip, negated = negated, by = by, battle = battle, cards = cards,
            cardHiddenFrom = hidden,
            targetHiddenFrom = target?.let { hiddenFrom(it) } ?: emptySet()
        )
        signals.add(made)
        // 画面が見ていない場合に溜まり続けないよう、古いものは捨てる。
        while (signals.size > MAX_SIGNALS) signals.removeAt(0)
        listener?.signalled(made)
    }

    /**
     * いま発動を処理している最中のカード。発動したカードは、その間は両方のプレイヤーに公開されている
     * （手札で発動した効果も、ログや問い合わせに名前が出る）。エンジンが出し入れする。
     */
    val activating: MutableList<CardInstance> get() = loose.activating

    /**
     * いま相手に見せている最中のカード（「見せる」コストや効果の処理中）。「その場で見せる」だけの
     * カードは公開の印（[CardInstance.revealedUntilTurn]）が付かないので、見せている間だけここに入れる。
     */
    val revealing: MutableList<CardInstance> get() = loose.revealing

    /**
     * ログや合図を書いた瞬間に知らせを受ける口。記録やテストに使う。
     * 画面は [log]・[signals] を読めばよく、これを使う必要は無い。
     */
    var listener: GameStateListener?
        get() = loose.listener
        set(value) { loose.listener = value }

    /**
     * このターンに起きた出来事。
     * 「〜されたターン」という条件を見るために残しておく。
     */
    val eventsThisTurn: MutableList<GameEvent> get() = loose.eventsThisTurn

    val turnPlayer: PlayerState get() = players[turnPlayerIndex]
    val nonTurnPlayer: PlayerState get() = players[1 - turnPlayerIndex]

    fun opponentOf(player: PlayerState): PlayerState = players[1 - player.index]

    /** ログに1行書く。種類も主語も分からない行（デュエルの外から書く説明など）。 */
    fun addLog(message: String) = addLog(message, LogKind.NOTE)

    /**
     * ログに1行書く。[actor] はその行の主語のプレイヤー、[cards] は文に出てくるカード。
     * カードごとに、書いた時点で誰が知ってよいか（[LogCardRef.hiddenFrom]）を決めて残す。
     *
     * 決めるのはカードそのもので、文の字面ではない。同じ名前のカードが両方の場にあるのはよくあることで、
     * 「Aの「竜」が攻撃宣言。」の「竜」は攻撃したカードの名前であって、裏側の攻撃対象（同じ「竜」）の名前ではない。
     * [shown] は、いまは見えていないが、この行が名前を書いてよいと決めたカード（破壊されて墓地へ行く直前の
     * 裏側のカード、表から裏にした直後のカードなど）。[cards] に無くても指しているカードとして加える。
     */
    fun addLog(
        message: String,
        kind: LogKind,
        actor: Int? = null,
        cards: List<CardInstance> = emptyList(),
        shown: List<CardInstance> = emptyList()
    ) {
        val refs = (cards + shown).distinctBy { System.identityHashCode(it) }.map { card ->
            val named = shown.any { it === card }
            LogCardRef(card, if (named) emptySet() else hiddenFrom(card))
        }
        val entry = LogEntry(logSeq++, turn, actor, kind, message, refs)
        log.add(message)
        logEntries.add(entry)
        while (log.size > MAX_LOG) log.removeAt(0)
        while (logEntries.size > MAX_LOG) logEntries.removeAt(0)
        listener?.logged(entry)
    }

    /** 最後の [count] 行を取り下げる（やめた発動の行を消すとき）。文とデータの両方から消す。 */
    fun withdrawLog(count: Int) {
        repeat(count) {
            if (log.isNotEmpty()) log.removeAt(log.lastIndex)
            if (logEntries.isNotEmpty()) logEntries.removeAt(logEntries.lastIndex)
        }
    }

    private companion object {
        /** 演出が追いつかないときに溜めておく合図の上限。 */
        const val MAX_SIGNALS = 40

        /** 残しておくログの行数。 */
        const val MAX_LOG = 300
    }
}

/** 決着の理由。 */
enum class DuelEndReason {
    /** ライフが0になった。 */
    LIFE_ZERO,

    /** ドローするカードがデッキに無かった。 */
    DECK_OUT,

    /** 降参した。 */
    SURRENDER,

    /** それ以外（エンジンの外から決着をつけた場合など）。 */
    OTHER
}

/**
 * 決着の中身（[GameState.outcome]）。[loserIndex] は負けた側（降参したなら降参した人）、[text] は
 * 「Aが降参した」「Bのライフが0になった」のような理由の文（ログの決着の行の前半と同じ）。
 */
data class DuelOutcome(
    val winnerIndex: Int?,
    val reason: DuelEndReason,
    val loserIndex: Int?,
    val text: String
) {
    /** 降参した人。降参で決着したのでなければ null。 */
    val concededBy: Int? get() = loserIndex.takeIf { reason == DuelEndReason.SURRENDER }
}

/** ログの1行の種類。画面が色分けや絞り込みに使う。 */
enum class LogKind {
    /** デュエルの始まり・ターンの始まり。 */
    TURN,

    /** フェイズの移り変わり（スキップ・エンドフェイズへ・ターンを終える）。 */
    PHASE,
    DRAW,

    /** 召喚・特殊召喚・トークン（出せなかったことも）。 */
    SUMMON,

    /** カードを裏向きで置いた。 */
    SET,

    /** 表示形式の変更・反転召喚・効果での表示形式の変更。 */
    POSITION,

    /** 発動した・発動できなかった。 */
    ACTIVATE,

    /** コストの支払い（ライフ・捨てる・リリース・除外など）。 */
    COST,

    /** 無効にした・無効になった。 */
    NEGATE,

    /** 攻撃の宣言・直接攻撃・攻撃の中断。 */
    ATTACK,

    /** 戦闘の中のこと（攻撃されて反転・相殺・戦闘ダメージが止められた）。 */
    BATTLE,
    DAMAGE,
    RECOVER,

    /** カードの移動（破壊・墓地へ・除外・手札へ・デッキへ・捨てる）。 */
    MOVE,

    /** 攻撃力・守備力の増減。 */
    STAT,
    COUNTER,

    /** 制限・許可・耐性・攻撃の封じ・通常召喚の回数。 */
    RULE,

    /** カードを相手に見せた。 */
    REVEAL,

    /** 決着。 */
    RESULT,

    /** それ以外の説明（処理できなかった理由など）。 */
    NOTE
}

/**
 * ログの1行が指しているカード。名前を伏せた行のカードも入る。
 * [hiddenFrom] は、行を書いた時点でそれが何のカードかを知ってはいけなかったプレイヤー（決定14）。
 * 画面は、見る人がここに入っていなければ名前を出し、詳細を開けるようにしてよい。
 */
data class LogCardRef(val card: CardInstance, val hiddenFrom: Set<Int>) {
    /** 見る人 [viewer] に、このカードの名前を見せてよいか。null は「両方のプレイヤー」。 */
    fun shownTo(viewer: Int?): Boolean = if (viewer == null) hiddenFrom.isEmpty() else viewer !in hiddenFrom
}

/**
 * ログの1行をデータで表したもの（[GameState.logEntries]）。[text] は [GameState.log] の同じ行と同じ文。
 */
data class LogEntry(
    /** 通し番号。取り下げた行の番号は使い回さない。 */
    val seq: Long,
    /** 書いたときのターン。 */
    val turn: Int,
    /** その行の主語のプレイヤー（行った人・受けた人）。決まらなければ null。 */
    val actor: Int?,
    val kind: LogKind,
    val text: String,
    /** 文に出てくるカード。 */
    val cards: List<LogCardRef> = emptyList()
) {
    /** 見る人 [viewer] に名前を見せてよいカード。null は「両方のプレイヤー」。 */
    fun cardsShownTo(viewer: Int?): List<CardInstance> = cards.filter { it.shownTo(viewer) }.map { it.card }
}

/**
 * [GameState] に書き込まれたものを、書いたその場で受け取る。
 * 呼ばれる時点の盤面は、書いたときのまま（次の処理はまだ動いていない）。
 */
interface GameStateListener {
    /** ログに1行書いた（[LogEntry.text] が [GameState.log] に加えた文）。 */
    fun logged(entry: LogEntry) {}

    /** 画面への合図を1つ積んだ。 */
    fun signalled(signal: BoardSignal) {}
}

/** デッキ構築の結果からデュエルの初期状態を作る。 */
object GameSetup {

    fun build(
        library: Library,
        deckA: Deck,
        nameA: String,
        deckB: Deck,
        nameB: String,
        firstPlayer: Int = 0,
        /** デッキのシャッフルに使う乱数。テストで種を決めると、同じ並びを再現できる。 */
        random: kotlin.random.Random = kotlin.random.Random.Default,
        /**
         * カードの実体の番号（[CardInstance.uid]）の作り方。既定はでたらめな番号。CPU の学習（a1）は、同じ種で同じ対戦に
         * なるよう、決まった番号を渡す（同じ中身のカードの間の並びに番号を使うところがあるため）。
         */
        newUid: () -> String = ::newId
    ): GameState {
        val p0 = PlayerState(0, nameA)
        val p1 = PlayerState(1, nameB)

        fillDeck(p0, library, deckA, random, newUid)
        fillDeck(p1, library, deckB, random, newUid)

        val state = GameState(listOf(p0, p1), library.master)
        state.tokenDefs = library.cards.filter { it.isToken }
        state.turnPlayerIndex = firstPlayer
        state.turn = 1
        state.phase = Phase.MAIN1

        repeat(DeckRules.STARTING_HAND) {
            drawInitial(p0)
            drawInitial(p1)
        }

        state.addLog("デュエル開始！ 先攻は ${state.turnPlayer.name}。", LogKind.TURN, state.turnPlayerIndex)
        state.signal(
            BoardSignalKind.TURN_START,
            "${state.turnPlayer.name}のターン",
            playerIndex = state.turnPlayerIndex,
            amount = state.turn
        )
        return state
    }

    private fun fillDeck(player: PlayerState, library: Library, deck: Deck, random: kotlin.random.Random, newUid: () -> String) {
        val instances = deck.cardIds.mapNotNull { id ->
            library.card(id)?.let { CardInstance(newUid(), it).also { inst -> inst.ownerIndex = player.index } }
        }
        player.deck.addAll(instances.shuffled(random))
    }

    private fun drawInitial(player: PlayerState) {
        if (player.deck.isNotEmpty()) {
            player.hand.add(player.deck.removeAt(0))
        }
    }
}
