package com.cardforge.ui

import com.cardforge.data.CpuReading
import com.cardforge.learn.CheckTally
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.CheckedModel
import com.cardforge.learn.CpuTrainingSummary
import com.cardforge.learn.DepthNames
import com.cardforge.learn.TrainingPhase
import com.cardforge.learn.TrainingProgress
import com.cardforge.learn.TrainingRequest
import com.cardforge.learn.TrainingTexts
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

// ===========================================================================
// 「CPUを鍛える」と「CPU の読み」で、画面に出す言葉と、その元になる状態の読み替え。
//
// ここは画面の部品を使わない、ただの関数だけ（CpuTrainingWordsTest で、言葉と場合分けを確かめる）。画面
// （CpuTrainingScreen.kt）は、ここが作ったものを並べるだけにする。
//
// 言い方の決まり：
// - 「強くなった」と言うのは、確かめで強いと出たときだけ。約束はしない（強くなるとしても少しだけ、変わらないことも、
//   弱くなることもある）。
// - 数は、勝った局・負けた局・打った局のまま出す（割合や幅の数は出さない）。偶然の話は「たまたま」と言う。
// - 確かめの途中の勝ち負けは出さない（中身の側も渡してこない。止めどきを勝ち負けで選べないようにするため）。
// - 相手のことは「CPU」、対戦の形は設定の画面と同じ「AI との対戦」、鍛える前のものは「学ぶ前の CPU」。
// ===========================================================================

/** 確かめの結果の言い方。[UNKNOWN] は、まだどれとも言えないとき。 */
enum class TrainVerdict(val word: String, val politeWord: String) {
    STRONGER("強くなった", "強くなりました"),
    SAME("変わらなかった", "変わりませんでした"),
    WEAKER("弱くなった", "弱くなりました"),
    UNKNOWN("まだ分からない", "まだ分かりません")
}

/** 画面に出す決まった文。遊び方（HelpScreen）も同じ文を使う。 */
object TrainWords {
    const val TITLE = "CPUを鍛える"

    /** この画面が何をするか（短い3つの文）。 */
    val INTRO = listOf(
        "あなたのデッキを使って、CPU どうしを何度も対戦させます。",
        "対戦を重ねるうちに、あなたのカードのどれが大事かを CPU が覚えます。",
        "最後に、学ぶ前の CPU と対戦させて、強くなったかを確かめます。"
    )

    /** 上の説明を畳んでいる間の1行。 */
    const val INTRO_SHORT = "CPU に、あなたのカードを覚えさせます。"

    /** 約束しないこと。 */
    const val HONEST = "強くなるとしても少しだけです。変わらないことも、かえって弱くなることもあります。どれだったかは、確かめの結果で分かります。"

    /** 鍛えている間の端末のこと。 */
    const val DEVICE_NOTE = "鍛えている間は、スマホが熱くなり、電池を多く使います。その間、画面は点いたままです。" +
        "この画面を離れたり、ほかのアプリに切り替えたりすると止まります（そこまでに覚えたことは残ります）。"

    const val USE_SWITCH = "鍛えた CPU を使う"
    const val FORGET = "学習を消す"
    const val FORGET_TITLE = "学習を消しますか？"
    const val FORGET_MESSAGE = "CPU が覚えたことと、確かめの記録を全部消します。元には戻せません。カードとデッキは消えません。"
    const val FORGET_CONFIRM = "消す"

    const val STOP = "止める（ここまでを残す）"

    /** 鍛えた対戦の数の目安（a1・a2 の調べ：このくらい打つと、覚えた値が落ち着く）。 */
    const val GOAL_GAMES = 1600

    /** 前の回の速さがこれより遅い（1分あたりの局）カードは、スマホではほとんど鍛えられない。 */
    const val SLOW_GAMES_PER_MINUTE = 10.0

    /** 始めに選んである時間（分）。 */
    const val DEFAULT_MINUTES = 15

    /** 時間を選ぶ所の、いつも出す補足。 */
    const val TIME_NOTE = "終わりのほうの時間は、確かめの対戦に使います。長く鍛えるほど、結果がはっきりします。何回かに分けても、続きから鍛えます。"

    const val FIVE_MINUTES = "5分ではほとんど変わりません。前の続きを少しだけ進めます。"

    /** 鍛えたことはあるが、前の回が短くて速さを測れていないとき。 */
    const val SPEED_UNKNOWN = "このカードで1分に何局打てるかは、まだ測れていません。鍛えながら測ります。"

    /** アプリが裏へ回ったので止めた、という知らせ。 */
    const val HIDDEN_STOP = "アプリが画面から外れたので、鍛えるのを止めました。"

    /** 鍛えている途中でアプリごと止められた（戻ってきたら、回が無くなっていた）。 */
    const val INTERRUPTED = "鍛えている途中で、アプリが止まりました。止まる少し前までに覚えたことは残っています。"

    /** 設定の「CPU の読み」の下に出す文。 */
    const val READING_TITLE = "CPU の読み"
    const val READING_NOTE = "「攻撃を先まで読む」にすると、CPU が攻撃の順番を先まで読みます。モンスターで殴り合うデッキでは少し手強くなり、" +
        "ほかのデッキではほとんど変わりません。次に始める AI との対戦から変わります。"
}

/** 設定の「CPU の読み」の、短い言い方（「（実験）」を付けない。デュエルの準備の1行などに使う）。 */
val CpuReading.shortLabel: String
    get() = when (this) {
        CpuReading.NORMAL -> "ふつう"
        CpuReading.BATTLE -> "攻撃を先まで読む"
    }

/** デュエルの準備に出す、どの CPU が相手をするかの1行。 */
fun duelCpuLine(cpu: DuelCpu): String =
    "CPU の読みは「${cpu.reading.shortLabel}」、" + if (cpu.trained) "鍛えた CPU を使います。" else "鍛えた CPU は使いません。"

/** 局や枚数の数（3桁ごとに区切る）。 */
internal fun count(n: Int): String = String.format(Locale.JAPAN, "%,d", n)

/** 「学ぶ前の CPU に 212 勝 188 敗」（引き分けなどがあれば添える）。確かめた局が無ければ null。 */
fun recordLine(tally: CheckTally): String? {
    if (tally.groups <= 0) return null
    val base = "学ぶ前の CPU に ${count(tally.wins)} 勝 ${count(tally.losses)} 敗"
    return if (tally.undecided > 0) "$base（引き分けなど ${count(tally.undecided)} 局）" else base
}

/** 中身の側の判定を、画面の言い方に。 */
fun verdictOf(checked: CheckedModel?): TrainVerdict = when (checked?.verdict) {
    CheckVerdict.STRONGER -> TrainVerdict.STRONGER
    CheckVerdict.NO_DIFFERENCE -> TrainVerdict.SAME
    CheckVerdict.WEAKER -> TrainVerdict.WEAKER
    null -> TrainVerdict.UNKNOWN
}

/** 判定に添える文（[checked] の確かめについて。[learned] は、CPU が何かを覚えているか）。 */
internal fun verdictDetail(checked: CheckedModel?, learned: Boolean): String = when (checked?.verdict) {
    CheckVerdict.STRONGER -> "確かめの対戦で、たまたまとは言えない差で勝ち越しました。"
    CheckVerdict.NO_DIFFERENCE -> "確かめの対戦の勝ち負けの差は、たまたまの範囲でした。"
    CheckVerdict.WEAKER -> "確かめの対戦で、たまたまとは言えない差で負け越しました。"
    null -> when {
        checked == null && !learned -> "対戦がまだ足りず、CPU は何も覚えていません（学ぶ前の CPU と同じです）。続けて鍛えると、覚えはじめます。"
        checked == null -> "覚えたことを、まだ確かめていません。次に鍛えるときに、確かめの対戦をします。"
        checked.tally.noneDecided -> "確かめの対戦がどれも引き分けで、比べられませんでした。"
        else -> "確かめの対戦がまだ少なく（${count(checked.tally.games)} 局）、強くなったかは分かりません。続けて鍛えると、確かめの対戦が足されます。"
    }
}

// ---------------------------------------------------------------------------
// いまの状態
// ---------------------------------------------------------------------------

/** 「いまの状態」の箱に出すもの。 */
data class TrainStatus(
    /** 1局でも鍛えたことがあるか。 */
    val trained: Boolean,
    val verdict: TrainVerdict,
    /** いちばん大きく出す言葉（「まだ鍛えていません」「強くなった」など）。 */
    val headline: String,
    /** 「学ぶ前の CPU に N 勝 M 敗」（無ければ null）。 */
    val record: String?,
    /** 判定に添える文。 */
    val detail: String,
    /** 「最後に鍛えた日」→「12月25日 14:30」のような、名前と値の並び。 */
    val facts: List<Pair<String, String>>,
    /** 知っておいてほしいこと（直したカードがある、確かめている途中の CPU がある、など）。 */
    val notes: List<String>,
    /** 鍛えた記録を読めないとき、その理由（そのまま出せる文）。 */
    val problem: String?
)

/**
 * いまの状態（[summary] は中身の側の説明、[reading] は設定の「CPU の読み」、[now] はいまの時刻のミリ秒）。
 */
fun trainStatus(
    summary: CpuTrainingSummary,
    reading: CpuReading,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault()
): TrainStatus {
    summary.fileProblem?.let { problem ->
        return TrainStatus(
            trained = false, verdict = TrainVerdict.UNKNOWN, headline = "鍛えた記録を使えません", record = null,
            detail = "AI との対戦では、学ぶ前の CPU が相手をします。", facts = emptyList(), notes = emptyList(),
            problem = screenWords(problem)
        )
    }
    if (!summary.trained) {
        return TrainStatus(
            trained = false, verdict = TrainVerdict.UNKNOWN, headline = "まだ鍛えていません", record = null,
            detail = "AI との対戦では、学ぶ前の CPU が相手をします。", facts = emptyList(), notes = emptyList(), problem = null
        )
    }
    val check = summary.check
    val verdict = verdictOf(check)
    val headline = when {
        check == null && !summary.learned -> "まだ覚えていない"
        else -> verdict.word
    }
    val facts = ArrayList<Pair<String, String>>()
    if (summary.lastTrainedAt > 0) facts += "最後に鍛えた日" to dayAndTime(summary.lastTrainedAt, now, zone)
    facts += "鍛えた対戦" to "${count(summary.totalGames)} 局"
    // 目安に届くまでは、目安も並べる（値の欄に入れると、狭い画面で折れる）。
    if (summary.totalGames < TrainWords.GOAL_GAMES) facts += "対戦の目安" to "${count(TrainWords.GOAL_GAMES)} 局ほど"
    if (check != null) facts += "値を覚えたカード" to "${count(summary.cardsWithValues)} 枚"

    val notes = ArrayList<String>()
    if (summary.cardsDropped > 0) {
        notes += "鍛えたあとで直した・消したカードが ${count(summary.cardsDropped)} 枚あります。そのカードの覚えた値は使いません。"
    }
    summary.candidate?.let { c ->
        notes += "新しく覚えた CPU を確かめている途中です（${count(c.tally.games)} 局）。強くなったと出るまでは、前に鍛えた CPU を使います。"
    }
    if (check != null && check.tally.groups > 0) {
        val checkedAt = readingOf(check.depth)
        if (checkedAt != null && checkedAt != reading) {
            notes += "この結果は、CPU の読みが「${checkedAt.shortLabel}」のときのものです。" +
                "いまの読み（${reading.shortLabel}）での結果は、次に鍛えたときに確かめます。"
        }
    }
    return TrainStatus(
        trained = true, verdict = verdict, headline = headline, record = check?.let { recordLine(it.tally) },
        detail = verdictDetail(check, summary.learned), facts = facts, notes = notes, problem = null
    )
}

/** 「1,280 局（目安 1,600 局）」。目安に届いたら数だけ。 */
internal fun gamesSoFar(total: Int): String =
    if (total < TrainWords.GOAL_GAMES) "${count(total)} 局（目安 ${count(TrainWords.GOAL_GAMES)} 局）" else "${count(total)} 局"

/** 確かめた読みの深さの名前（保存の名前）を、設定の選択肢に。設定に無い深さなら null。 */
internal fun readingOf(depthName: String): CpuReading? = when (depthName) {
    DepthNames.OFF -> CpuReading.NORMAL
    DepthNames.BATTLE -> CpuReading.BATTLE
    else -> null
}

/** 「12月25日 14:30」。今年でなければ年も付ける。 */
internal fun dayAndTime(millis: Long, now: Long, zone: ZoneId): String {
    val t = Instant.ofEpochMilli(millis).atZone(zone)
    val year = Instant.ofEpochMilli(now).atZone(zone).year
    val day = "${t.monthValue}月${t.dayOfMonth}日 ${t.hour}:${"%02d".format(t.minute)}"
    return if (t.year == year) day else "${t.year}年$day"
}

/**
 * 中身の側の文に出てくるボタンの名前を、この画面のボタンの名前に合わせる（中身の側は「忘れる」と書いているが、
 * 画面のボタンは「学習を消す」）。
 */
internal fun screenWords(text: String): String = text.replace("「忘れる」", "「${TrainWords.FORGET}」")

// ---------------------------------------------------------------------------
// 「鍛えた CPU を使う」のスイッチ
// ---------------------------------------------------------------------------

/** スイッチの状態。[available] でなければ押せない。 */
data class TrainUse(val available: Boolean, val on: Boolean, val supporting: String)

fun trainUse(summary: CpuTrainingSummary): TrainUse {
    val check = summary.check
    if (summary.fileProblem != null || check == null || check.model.isEmpty) {
        return TrainUse(false, false, "確かめの済んだ CPU ができると、選べるようになります。")
    }
    // 覚えたカードをどれも直した・消したあとは、使える値が残っていない（入にしても、学ぶ前の CPU と同じ手になる）。
    if (summary.cardsWithValues == 0 && !summary.weightsChanged) {
        return TrainUse(false, false, "覚えたカードをどれも直した・消したので、使える値が残っていません。もう一度鍛えると、覚え直します。")
    }
    val on = summary.inUse
    val supporting = when {
        on && check.verdict == CheckVerdict.STRONGER -> "AI との対戦で、鍛えた CPU が相手をします。"
        on -> "AI との対戦で、鍛えた CPU が相手をします（強くなったとは出ていません）。"
        check.verdict == CheckVerdict.STRONGER -> "AI との対戦では、学ぶ前の CPU が相手をします（鍛えた CPU は強くなったと出ています）。"
        else -> "AI との対戦では、学ぶ前の CPU が相手をします。"
    }
    return TrainUse(true, on, supporting)
}

// ---------------------------------------------------------------------------
// 時間を選ぶ
// ---------------------------------------------------------------------------

/**
 * 選べる時間（分）。中身の側が出す時間（[TrainingRequest.OFFERED_MINUTES]）のうち、5分は「前の続きを少しだけ進める」ための
 * ものなので、鍛えたことがあるときだけ出す（5分だけでは、ほとんど何も覚えない）。
 */
fun offeredMinutes(summary: CpuTrainingSummary): List<Int> =
    TrainingRequest.OFFERED_MINUTES.filter { it > 5 || summary.trained }

/** 選んだ時間に添える文（上から）。 */
fun minutesNotes(summary: CpuTrainingSummary, minutes: Int): List<String> {
    val out = ArrayList<String>()
    val speed = summary.gamesPerMinute
    if (speed > 0 && speed < TrainWords.SLOW_GAMES_PER_MINUTE) {
        // 重いカード：どの時間を選んでも、ほとんど打てない。
        val perMinute = if (speed < 1) "1 局足らず" else "${count(speed.toInt())} 局ほど"
        out += "このカードは1局に時間がかかります（前の回は1分に$perMinute）。スマホでは、ほとんど鍛えられません。"
        return out
    }
    if (minutes <= 5) out += TrainWords.FIVE_MINUTES
    if (speed <= 0 && summary.trained) {
        // 中身の側は、速さをまだ測れていないと、いつも「初めて鍛えるときは…」と言う。前の回が短くて測れなかっただけの
        // ときは初めてではないので、こちらの文に替える。
        out += TrainWords.SPEED_UNKNOWN
    } else {
        summary.adviceFor(minutes)?.let { out += it }
    }
    return out
}

/** 始めるボタンの言葉。 */
fun startLabel(summary: CpuTrainingSummary, minutes: Int): String =
    if (summary.trained) "続きを鍛える（${minutes}分）" else "鍛える（${minutes}分）"

// ---------------------------------------------------------------------------
// 鍛えている間
// ---------------------------------------------------------------------------

/**
 * 鍛えている間に出すもの。進み具合（[TrainingProgress]）は1秒に何度も変わるので、画面に出す粗さ（局の数・残りの分・
 * 200 段の棒）に丸めてある：同じ見た目の間は等しいので、描き直さなくて済む。
 */
data class TrainRun(
    val phase: TrainingPhase,
    /** いましていること（短い言葉。折り返さない長さ）。 */
    val phaseLine: String,
    /** それを1つの文で。 */
    val phaseDetail: String,
    /** 選んだ時間のうち、過ぎた割合（0〜1。200 段）。 */
    val fraction: Float,
    /** 「残り 約12分」。 */
    val leftLine: String,
    /** 「この回の対戦：320 局」。 */
    val gamesLine: String,
    /** 「これまでの合計：1,280 局（目安 1,600 局）」。確かめの間は、確かめの対戦の数。 */
    val secondLine: String,
    /** 止めたらどうなるか。 */
    val stopNote: String,
    /** ほかに知らせること（使えるデッキが1つだけ、など）。 */
    val notes: List<String>
) {
    val checking: Boolean get() = phase == TrainingPhase.CHECKING
}

fun trainRun(p: TrainingProgress): TrainRun {
    val (phaseLine, phaseDetail) = when (p.phase) {
        TrainingPhase.PREPARING -> "準備しています" to "デッキと、前に覚えたことを読んでいます。"
        TrainingPhase.TRAINING -> "覚えています" to "CPU どうしで対戦しています。"
        TrainingPhase.CHECKING -> "確かめています" to "学ぶ前の CPU と対戦して、強くなったかを見ています。"
        TrainingPhase.FINISHED, TrainingPhase.STOPPED, TrainingPhase.FAILED -> "終わりました" to "結果をまとめています。"
    }
    val budget = p.budgetMillis.coerceAtLeast(1)
    val steps = 200
    val fraction = ((p.elapsedMillis.coerceIn(0, budget) * steps) / budget).toInt() / steps.toFloat()
    val checking = p.phase == TrainingPhase.CHECKING
    val second = if (checking) "確かめの対戦：${count(p.checkGames)} 局" else "これまでの合計：${gamesSoFar(p.totalGames)}"
    val stopNote = if (checking) {
        "確かめの途中で止めると、この回の確かめは数えません（覚えたことは残ります）。強くなったかは、時間いっぱいまで打った確かめだけで決めます。"
    } else {
        "いつ止めても、そこまでに覚えたことは残ります。次に鍛えるときは、続きから始めます。"
    }
    val notes = ArrayList<String>()
    if (p.reason == TrainingTexts.ONE_DECK) notes += "使えるデッキが1つなので、同じデッキどうしで対戦しています。"
    return TrainRun(
        phase = p.phase, phaseLine = phaseLine, phaseDetail = phaseDetail, fraction = fraction, leftLine = leftLine(p.leftMillis),
        gamesLine = "この回の対戦：${count(p.games)} 局", secondLine = second, stopNote = stopNote, notes = notes
    )
}

/** 「残り 約12分」。1分を切ったら「残り 1分足らず」。 */
internal fun leftLine(leftMillis: Long): String {
    val minutes = (leftMillis.coerceAtLeast(0) + 59_999) / 60_000
    return if (leftMillis < 60_000) "残り 1分足らず" else "残り 約${minutes}分"
}

// ---------------------------------------------------------------------------
// 鍛えられないとき
// ---------------------------------------------------------------------------

/** 断りの理由に添える、次にすること。 */
enum class RefusalAction {
    /** デッキの一覧を開く。 */
    OPEN_DECKS,

    /** 学習を消す。 */
    FORGET,

    /** 画面からできることは無い。 */
    NONE
}

/** 鍛えられない理由（[text]）と、どうすればよいか（[advice]）。 */
data class TrainRefusal(val text: String, val advice: String?, val action: RefusalAction)

/** 中身の側の理由の文（[TrainingTexts]）から、次にすることを決める。知らない文は、そのまま出す。 */
fun trainRefusal(reason: String): TrainRefusal = when {
    // 文そのものが、どのデッキがなぜ使えないかと、直し方を言っている（デッキの確かめの文）。
    reason.startsWith(NO_DECK_START) -> TrainRefusal(reason, null, RefusalAction.OPEN_DECKS)
    reason == TrainingTexts.FILE_DAMAGED || reason == TrainingTexts.FILE_OUT_OF_RANGE || reason == TrainingTexts.FILE_TOO_LARGE ->
        TrainRefusal(screenWords(reason), null, RefusalAction.FORGET)
    reason == TrainingTexts.FILE_UNREADABLE ->
        TrainRefusal(reason, "少し待ってから、この画面を開き直してください。直らなければ、「${TrainWords.FORGET}」で消すと、はじめから鍛えられます。", RefusalAction.FORGET)
    reason == TrainingTexts.FILE_NEWER ->
        TrainRefusal(reason, "アプリを新しい版にすると、また使えます。", RefusalAction.NONE)
    reason == TrainingTexts.BUSY -> TrainRefusal(reason, null, RefusalAction.NONE)
    reason.startsWith(TOO_MANY_VOIDS_START) || reason == TrainingTexts.WORKERS_LOST ->
        TrainRefusal(reason, "同じことをいつまでも繰り返す効果のカードが入っていないか、デッキを確かめてください。", RefusalAction.OPEN_DECKS)
    reason == TrainingTexts.SAVE_FAILED ->
        TrainRefusal(reason, "端末の空きを増やしてから、もう一度鍛えてください。", RefusalAction.NONE)
    reason == TrainingTexts.BUG ->
        TrainRefusal(reason, "もう一度鍛えると、続きから始めます。", RefusalAction.NONE)
    else -> TrainRefusal(screenWords(reason), null, RefusalAction.NONE)
}

/** 使えるデッキが無いときの文（[TrainingTexts.noDeck]）の書き出し。 */
internal const val NO_DECK_START = "鍛えるには、デュエルに使えるデッキが"

/** 最後まで打てない対戦が多すぎたときの文（[TrainingTexts.tooManyVoids]）の書き出し。 */
internal const val TOO_MANY_VOIDS_START = "このカードでは、最後まで打てない対戦が多すぎました"

// ---------------------------------------------------------------------------
// 終わった回の結果
// ---------------------------------------------------------------------------

/** 終わった回の結果の箱に出すもの。 */
data class TrainOutcome(
    val phase: TrainingPhase,
    /** 時間いっぱいまで鍛えた回の判定（途中で止めた・鍛えられなかった回は null）。 */
    val verdict: TrainVerdict?,
    val headline: String,
    /** 「学ぶ前の CPU に N 勝 M 敗」。 */
    val record: String?,
    /** 説明の文（上から：何が起きたか、これからどうなるか）。 */
    val lines: List<String>,
    /** 鍛えられなかった・途中で止まったときの理由と、次にすること。 */
    val refusal: TrainRefusal?
)

/**
 * 終わった回（[p]）の結果。[after] は、その回が終わったあとに読み直した説明、[hidden] は、アプリが裏へ回ったために止めた回か。
 */
fun trainOutcome(p: TrainingProgress, after: CpuTrainingSummary, hidden: Boolean = false): TrainOutcome {
    val played = "この回の対戦：${count(p.games)} 局" + if (p.checkGames > 0) "（うち確かめ ${count(p.checkGames)} 局）" else ""
    return when (p.phase) {
        TrainingPhase.FAILED -> {
            val refusal = trainRefusal(p.reason ?: TrainingTexts.BUG)
            TrainOutcome(
                phase = p.phase, verdict = null,
                headline = if (p.games == 0) "鍛えられませんでした" else "途中で止まりました",
                record = null, lines = if (p.games == 0) emptyList() else listOf(played), refusal = refusal
            )
        }
        TrainingPhase.STOPPED -> {
            val lines = ArrayList<String>()
            if (p.reason == TrainingTexts.FORGOTTEN) {
                lines += "学習を消したので、鍛えるのを止めました。"
            } else {
                if (hidden) lines += TrainWords.HIDDEN_STOP
                lines += "ここまでに覚えたことは残っています。次に鍛えるときは、続きから始めます。"
                if (p.reason == TrainingTexts.STOPPED_WHILE_CHECKING) lines += "確かめの途中だったので、この回の確かめは数えていません。"
                lines += played
            }
            TrainOutcome(p.phase, null, "止めました", null, lines, null)
        }
        else -> {
            val result = p.result
            val verdict = verdictOf(result)
            val lines = ArrayList<String>()
            lines += verdictDetail(result, after.learned)
            lines += nextLine(result, after)
            lines += played
            TrainOutcome(p.phase, verdict, verdict.politeWord, result?.let { recordLine(it.tally) }, lines, null)
        }
    }
}

/** この回のあと、AI との対戦でどの CPU を使うか。 */
internal fun nextLine(result: CheckedModel?, after: CpuTrainingSummary): String {
    val key = result?.model?.key
    val isPlay = key != null && after.check?.model?.key == key
    val isCandidate = key != null && after.candidate?.model?.key == key
    return when {
        after.inUse && isCandidate -> "強くなったと出るまでは、前に鍛えた CPU を使い続けます。"
        after.inUse && isPlay && result?.verdict == CheckVerdict.STRONGER -> "これからの AI との対戦では、この鍛えた CPU を使います。"
        after.inUse && isPlay -> "「${TrainWords.USE_SWITCH}」が入なので、AI との対戦では鍛えた CPU を使います。"
        after.inUse -> "AI との対戦では、前に鍛えた CPU を使い続けます。"
        result?.verdict == CheckVerdict.STRONGER ->
            "「${TrainWords.USE_SWITCH}」が切なので、AI との対戦では学ぶ前の CPU を使います。"
        result?.verdict == CheckVerdict.WEAKER -> "弱くなったと出たので、AI との対戦では学ぶ前の CPU を使います。"
        result?.verdict != null ->
            "強くなったとは出なかったので、AI との対戦では学ぶ前の CPU を使います。下の「${TrainWords.USE_SWITCH}」で、使うこともできます。"
        else -> "AI との対戦では、これまでどおり学ぶ前の CPU を使います。"
    }
}

// ---------------------------------------------------------------------------
// 画面を離れる・戻ってくる
// ---------------------------------------------------------------------------

/** 「戻る」を押したときにすること。 */
enum class LeaveStep {
    /** そのまま戻る。 */
    LEAVE,

    /** 鍛えている途中なので、残るか、止めて戻るかを聞く。 */
    ASK
}

/** 鍛えている回が動いている間は、黙って離れない。 */
fun leaveStep(running: Boolean): LeaveStep = if (running) LeaveStep.ASK else LeaveStep.LEAVE

/** 離れる前に聞く文。 */
data class LeaveQuestion(val title: String, val message: String, val stay: String, val stopAndLeave: String)

fun leaveQuestion(checking: Boolean): LeaveQuestion = LeaveQuestion(
    title = "鍛えている途中です",
    message = "この画面を離れると、鍛えるのを止めます。ここまでに覚えたことは残ります。" +
        if (checking) "いまは確かめの途中なので、この回の確かめは数えません。" else "",
    stay = "このまま鍛える",
    stopAndLeave = "止めて戻る"
)

/**
 * 画面に出すもの全部。[CpuTrainingContent] は、これを上から並べるだけ。
 *
 * 鍛えている間は [run] だけがあり、[outcome]・[refusal] は無い。始められるのは [canStart] のとき。
 */
data class TrainScreenModel(
    val status: TrainStatus,
    val use: TrainUse,
    /** 鍛えている間の進み具合（動いていなければ null）。 */
    val run: TrainRun?,
    /** 終わった回の結果（この画面を開いている間に終わった回だけ）。 */
    val outcome: TrainOutcome?,
    /** 始める前から分かっている、鍛えられない理由（使えるデッキが無い・記録を使えない）。 */
    val refusal: TrainRefusal?,
    /** いちばん上に出す知らせ（鍛えている途中でアプリが止まっていた、など）。 */
    val notice: String?,
    val minutesOffered: List<Int>,
    val minutes: Int,
    val minutesNotes: List<String>,
    val startLabel: String,
    val canStart: Boolean,
    val canForget: Boolean
) {
    /**
     * 「いまの状態」の箱に、判定と記録を出すか。終わった回の結果の箱が同じ判定・同じ記録を出しているときは、
     * 同じことを2度言わない（数と、使う／使わないだけを出す）。
     */
    val statusVerdictShown: Boolean
        get() = outcome?.verdict == null || outcome.verdict != status.verdict || outcome.record != status.record

    /**
     * 「いまの状態」の箱に出す、判定に添える文。鍛えた記録を読めないときは、その理由を出す。ただし、すぐ上の
     * 「いまは鍛えられません」の箱が同じ理由を出しているなら繰り返さない（使えるデッキも無いときは、上の箱はデッキの話を
     * しているので、記録の理由はここでしか読めない）。
     */
    val statusDetail: String
        get() = status.problem?.takeIf { it != refusal?.text } ?: status.detail
}

/**
 * 画面の状態を1つにまとめる。
 *
 * - [summary] は記録の説明（回が終わるたびに読み直したもの）、[reading] は設定の「CPU の読み」。
 * - [progress] は、いちばん新しい回の進み具合（アプリを起動してから一度も鍛えていなければ null）、[running] はその回が動いているか。
 * - [mine] は、この画面を開いている間に始めた回があるか。[open] は、その回がまだ終わったところを見ていないか
 *   （どちらも画面の作り直しをまたいで覚えている）。[hidden] は、アプリが裏へ回ったためにその回を止めたか。
 * - [refusalReason] は、いま鍛えられない理由（鍛えられるなら null）。[minutes] は選んである時間。
 */
fun trainScreenModel(
    summary: CpuTrainingSummary,
    reading: CpuReading,
    progress: TrainingProgress?,
    running: Boolean,
    mine: Boolean,
    open: Boolean,
    hidden: Boolean,
    refusalReason: String?,
    minutes: Int,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault()
): TrainScreenModel {
    val offered = offeredMinutes(summary)
    val chosen = if (minutes in offered) minutes else TrainWords.DEFAULT_MINUTES
    val refusal = if (running) null else refusalReason?.let(::trainRefusal)
    var outcome = if (showsOutcome(mine, progress, running)) trainOutcome(progress!!, summary, hidden) else null
    // 同じ理由を2か所に出さない（始める前から分かっている断りと、その理由で終わった回）。
    if (outcome?.refusal != null && outcome.refusal?.text == refusal?.text) outcome = null
    return TrainScreenModel(
        status = trainStatus(summary, reading, now, zone),
        use = trainUse(summary).let { if (running) it.copy(available = false) else it },
        run = if (running) trainRun(progress ?: TrainingProgress()) else null,
        outcome = outcome,
        refusal = refusal,
        notice = when {
            running || !wasInterrupted(open, progress != null) -> null
            // 裏へ回ったときに止めた回が、そのままアプリごと片付けられた。
            hidden -> TrainWords.HIDDEN_STOP + "止める前までに覚えたことは残っています。"
            else -> TrainWords.INTERRUPTED
        },
        minutesOffered = offered,
        minutes = chosen,
        minutesNotes = minutesNotes(summary, chosen),
        startLabel = startLabel(summary, chosen),
        canStart = !running && refusal == null,
        // 記録のファイルがあるときだけ（壊れていて読めないファイルも消せる）。鍛えている間は消させない。
        canForget = !running && (summary.trained || summary.fileBytes > 0)
    )
}

/**
 * 終わった回の結果を出すか。[mine] は、この画面を開いている間に始めた（または動いているのを見つけた）回があるか。
 * 前に開いたときの古い結果は出さない。
 */
fun showsOutcome(mine: Boolean, progress: TrainingProgress?, running: Boolean): Boolean =
    mine && !running && progress?.finished == true

/**
 * 鍛えている途中でアプリごと止められたか：この画面で始めた回が終わるところをまだ見ていないのに（[open]。画面の作り直しを
 * またいで覚えている）、その回がもう無い。終わったところを見たあとなら、回が無くなっていても何も言わない。
 */
fun wasInterrupted(open: Boolean, hasSession: Boolean): Boolean = open && !hasSession
