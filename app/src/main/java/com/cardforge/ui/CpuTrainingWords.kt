package com.cardforge.ui

import com.cardforge.data.CpuReading
import com.cardforge.learn.CheckTally
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.CheckedModel
import com.cardforge.learn.CpuTrainingSummary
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
// - 差が見えなかったときに「変わらなかった」とは言わない。この回数の確かめでは、小さな差は見えないことが多い。
// - 数は、勝った数・負けた数・対戦した数のまま出す（割合や幅の数は出さない）。偶然の話は「たまたま」と言う。
// - 対戦は「320回」と数える（「局」「打つ」は、このアプリのほかの所では使わない言葉）。鍛える回のほうは「今回」「前回」。
// - CPU が2つあるとき（前に強くなった CPU を使い続けていて、新しく覚えた CPU がまだそこまで行かない）は、どちらの話かを
//   必ず名前で言う：[TrainWords.KEPT] と [TrainWords.NEWER]。
// - 確かめの途中の勝ち負けは出さない（中身の側も渡してこない。止めどきを勝ち負けで選べないようにするため）。
// - 相手のことは「CPU」、対戦の形は設定の画面と同じ「AI との対戦」、鍛える前のものは「学ぶ前の CPU」。
// ===========================================================================

/** 確かめの結果の言い方。[SAME] は「見える差が無かった」まで（同じ強さだとは言えない）。[UNKNOWN] は、まだどれとも言えないとき。 */
enum class TrainVerdict(val word: String, val politeWord: String) {
    STRONGER("強くなった", "強くなりました"),
    SAME("はっきりした差は出なかった", "はっきりした差は出ませんでした"),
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

    /** 約束しないこと。小さな差は、確かめても見えないことがある、まで言う。 */
    const val HONEST = "強くなるとしても少しだけです。変わらないことも、かえって弱くなることもあります。" +
        "差が小さいと、確かめても、どれだったかは分かりません。"

    /** 鍛えている間の端末のこと。先に、してほしいことを言う（電源ボタンで画面を消しても止まる）。 */
    const val DEVICE_NOTE = "終わるまで、画面を点けたまま、この画面を開いておいてください（自動では消えません）。" +
        "画面を消したり、ほかのアプリに切り替えたりすると止まります。スマホは熱くなり、電池を多く使います。"

    const val USE_SWITCH = "鍛えた CPU を使う"
    const val FORGET = "学習を消す"
    const val FORGET_TITLE = "学習を消しますか？"
    const val FORGET_MESSAGE = "CPU が覚えたことと、確かめの記録を全部消します。元には戻せません。カードとデッキは消えません。"
    const val FORGET_CONFIRM = "消す"

    const val STOP = "止める（ここまでを残す）"

    /** 確かめの途中の「止める」。その確かめは捨てるので、「ここまでを残す」とは言わない（押すと、止めてよいかを聞く）。 */
    const val STOP_CHECK = "止める"

    /** 前に「強くなった」と出て、対戦で使うことにしてある CPU（新しく覚えた CPU と並べて話すとき）。 */
    const val KEPT = "前に強くなった CPU"

    /** そのあとに鍛えて、まだ「強くなった」とは出ていない CPU。 */
    const val NEWER = "新しく覚えた CPU"

    /**
     * 何かを覚えはじめるまでの目安（最初に CPU が替わるのは、測った範囲では 200〜400 局、遅いと 600 局のあと）。これより先に
     * 「ここまで鍛えるとよい」という数は無い（1,600 局まで測って、そこまで強くなり続けるとは出なかった）ので、言わない。
     */
    const val FIRST_LEARNED = "覚えはじめるのは、ふつう${CpuTrainingSummary.FIRST_CHAMPION_GAMES}回ほど対戦してからです。"

    /** 前の回の速さがこれより遅い（1分あたりの局）カードは、スマホではほとんど鍛えられない。 */
    const val SLOW_GAMES_PER_MINUTE = 10.0

    /** 始めに選んである時間（分）。 */
    const val DEFAULT_MINUTES = 15

    /** 時間を選ぶ所の、いつも出す補足。 */
    const val TIME_NOTE = "終わりのほうの時間は、確かめの対戦に使います。一度に長く鍛えるほど、結果がはっきりしやすくなります。" +
        "分けて鍛えても、続きから始めます。"

    const val FIVE_MINUTES = "5分ではほとんど変わりません。前の続きを少しだけ進めます。"

    /** 鍛えたことはあるが、前の回が短くて速さを測れていないとき。 */
    const val SPEED_UNKNOWN = "このカードで1分に何回対戦できるかは、まだ測れていません。鍛えながら測ります。"

    /** アプリが裏へ回ったので止めた、という知らせ（電源ボタンで画面を消したときも、ここへ来る）。 */
    const val HIDDEN_STOP = "画面が消えたか、ほかのアプリに切り替わったので、鍛えるのを止めました。"

    /** 鍛えている途中でアプリごと止められた（戻ってきたら、回が無くなっていた）。 */
    const val INTERRUPTED = "鍛えている途中で、アプリが止まりました。止まる少し前までに覚えたことは残っています。"

    /** 「鍛えた CPU を使う」の選択を書けなかった・学習のファイルを消せなかった。 */
    const val USE_NOT_SAVED = "保存できませんでした。端末の空きを増やしてから、もう一度試してください。"
    const val NOT_FORGOTTEN = "消せませんでした。少し待ってから、もう一度試してください。"

    /** 設定の「CPU の読み」の下に出す文。 */
    const val READING_TITLE = "CPU の読み"
    const val READING_NOTE = "CPU が手を決める前に、どこまで先を読むかです。「はやい」は読みません。「ふつう」は、手に迷うところだけ、" +
        "そのターンの終わりまで読みます。「じっくり」は、同じところをさらに細かく読みます（CPU の番が長くなることがあります）。" +
        "次に始める AI との対戦から変わります。"

    /**
     * 確かめた読みが、いまのどの段のものでもないとき（前の版の「攻撃を先まで読む」で確かめた、など）に結果へ添える文。
     * [now] は、いまの段の名前。
     */
    fun checkedAtOldReading(now: String) = "この結果は、前の版の CPU の読みで確かめたものです。いまの「$now」でも同じになるとは限りません。"
}

/** 設定の「CPU の読み」の、短い言い方（デュエルの準備の1行などに使う。いまは、どの段も設定の選択肢の名前と同じ）。 */
val CpuReading.shortLabel: String
    get() = when (this) {
        CpuReading.FAST -> "はやい"
        CpuReading.NORMAL -> "ふつう"
        CpuReading.BATTLE -> "じっくり"
    }

/**
 * デュエルの準備に出す、相手の AI がどう打つかの1行。既定のまま（読みは「ふつう」で、鍛えたこともない。[everTrained]）なら
 * null：言うことが無いのに、知らない言葉を2つ並べることになるため。鍛えたことが無ければ、鍛えた CPU の話はしない。
 */
fun duelCpuLine(cpu: DuelCpu, everTrained: Boolean): String? {
    val parts = ArrayList<String>()
    // 短いほうを先に：狭い画面（幅 360dp）で2行になるとき、文字の大きさ 1.3 倍までは「・」のところで折れる。2.0 倍では
    // 「鍛えた」と「CPU」の間（「学ぶ前の」と「CPU」の間）で折れるが、行は切れずに全部読める（描画の確かめ r14）。
    if (cpu.trained) parts += "鍛えた CPU" else if (everTrained) parts += "学ぶ前の CPU"
    if (cpu.reading != CpuReading.NORMAL) parts += "読み「${cpu.reading.shortLabel}」"
    return if (parts.isEmpty()) null else "相手の AI：" + parts.joinToString("・")
}

/** 対戦や枚数の数（3桁ごとに区切る）。 */
internal fun count(n: Int): String = String.format(Locale.JAPAN, "%,d", n)

/** 「学ぶ前の CPU に 212 勝 188 敗」（引き分けなどがあれば添える）。確かめた対戦が無い・どれも勝ち負けがつかなかったなら null。 */
fun recordLine(tally: CheckTally): String? {
    if (tally.wins + tally.losses <= 0) return null
    val base = "学ぶ前の CPU に ${count(tally.wins)}勝 ${count(tally.losses)}敗"
    return if (tally.undecided > 0) "$base（引き分けなど ${count(tally.undecided)}回）" else base
}

/** 中身の側の判定を、画面の言い方に。 */
fun verdictOf(checked: CheckedModel?): TrainVerdict = when (checked?.verdict) {
    CheckVerdict.STRONGER -> TrainVerdict.STRONGER
    CheckVerdict.NO_DIFFERENCE -> TrainVerdict.SAME
    CheckVerdict.WEAKER -> TrainVerdict.WEAKER
    null -> TrainVerdict.UNKNOWN
}

/** 前の回の速さでは、このカードはスマホでほとんど鍛えられないか。 */
internal val CpuTrainingSummary.tooSlow: Boolean
    get() = gamesPerMinute > 0 && gamesPerMinute < TrainWords.SLOW_GAMES_PER_MINUTE

/** 覚えたカードを、どれも直した・消したか（覚えたカードの値が、もう1つも使えない）。 */
internal val CpuTrainingSummary.allCardsGone: Boolean
    get() = check != null && cardsDropped > 0 && cardsWithValues == 0

/** 判定に添える文（[checked] の確かめについて。[summary] は、いまの記録の説明）。 */
internal fun verdictDetail(checked: CheckedModel?, summary: CpuTrainingSummary): String = when (checked?.verdict) {
    CheckVerdict.STRONGER -> "確かめの対戦で、たまたまとは言えない差で勝ち越しました。"
    // 「変わっていない」とは言わない：この回数で見えない差は、あるかもしれない。
    CheckVerdict.NO_DIFFERENCE -> "勝ち負けの差は、たまたまでも起こるくらいでした。小さな差があっても、この回数では見分けられません。"
    CheckVerdict.WEAKER -> "確かめの対戦で、たまたまとは言えない差で負け越しました。"
    null -> when {
        checked == null && !summary.learned -> "対戦がまだ足りず、学ぶ前の CPU と同じです。" + when {
            // 続ければ覚える、とは言えないカード（時間を選ぶ所が、ほとんど鍛えられないと言う）。
            summary.tooSlow -> ""
            summary.totalGames < CpuTrainingSummary.FIRST_CHAMPION_GAMES -> TrainWords.FIRST_LEARNED
            else -> "覚えはじめるには、もっと対戦が要ります。"
        }
        checked == null && summary.check != null -> "新しく覚えた CPU の確かめは、まだできていません。"
        checked == null -> "覚えたことを、まだ確かめていません。次に鍛えるときに、確かめの対戦をします。"
        checked.tally.noneDecided -> "確かめの対戦${count(checked.tally.games)}回は、どれも勝ち負けがつかず、比べられませんでした。"
        else -> "確かめの対戦がまだ${count(checked.tally.games)}回と少なく、強くなったかは分かりません。長めの時間を選ぶと、はっきりしやすくなります。"
    }
}

// ---------------------------------------------------------------------------
// いまの状態
// ---------------------------------------------------------------------------

/** 「いまの状態」の箱に出すもの。 */
data class TrainStatus(
    /** 1回でも鍛えたことがあるか。 */
    val trained: Boolean,
    /** 対戦で使える（確かめた）CPU があるか。 */
    val checked: Boolean,
    val verdict: TrainVerdict,
    /** どの CPU の話か（新しく覚えた CPU が別にあるときだけ。[TrainWords.KEPT]）。 */
    val subject: String?,
    /** いちばん大きく出す言葉（「まだ鍛えていません」「強くなった」など）。 */
    val headline: String,
    /** 「学ぶ前の CPU に N 勝 M 敗」（無ければ null）。 */
    val record: String?,
    /** 判定に添える文。 */
    val detail: String,
    /** 「最後に鍛えた日」→「12月25日 14:30」のような、名前と値の並び。 */
    val facts: List<Pair<String, String>>,
    /** 知っておいてほしいこと（直したカードがある、確かめたときと読みが違う、など）。 */
    val notes: List<String>,
    /** 新しく覚えた CPU が、使っている CPU に代われないでいることの知らせ（無ければ null）。 */
    val newer: String?,
    /** 鍛えた記録を読めないとき、その理由（そのまま出せる文）。 */
    val problem: String?
)

private fun blankStatus(headline: String, problem: String?) = TrainStatus(
    trained = false, checked = false, verdict = TrainVerdict.UNKNOWN, subject = null, headline = headline, record = null,
    detail = "AI との対戦では、学ぶ前の CPU が相手をします。", facts = emptyList(), notes = emptyList(), newer = null, problem = problem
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
    summary.fileProblem?.let { return blankStatus("鍛えた記録を使えません", screenWords(it)) }
    if (!summary.trained) return blankStatus("まだ鍛えていません", null)
    val check = summary.check
    // 覚えたカードがもう1枚も使えないなら、前の「強くなった」は、いまの CPU の話ではない。過ぎた記録としてだけ残す。
    val gone = summary.allCardsGone
    val record = check?.let { recordLine(it.tally) }
    val facts = ArrayList<Pair<String, String>>()
    if (summary.lastTrainedAt > 0) facts += "最後に鍛えた日" to dayAndTime(summary.lastTrainedAt, now, zone)
    facts += "鍛えた対戦" to "${count(summary.totalGames)}回"
    if (gone && record != null) facts += "直す前の確かめ" to "${count(check.tally.wins)}勝 ${count(check.tally.losses)}敗"
    if (check != null && !gone) facts += "覚えたカード" to "${count(summary.cardsWithValues)}枚"

    val notes = ArrayList<String>()
    if (summary.cardsDropped > 0 && !gone) {
        notes += "鍛えたあとで直した・消したカードが ${count(summary.cardsDropped)}枚あります。そのカードについて覚えたことは使いません。" +
            "この結果は、直す前のカードで確かめたものです。"
    }
    if (check != null && check.tally.groups > 0 && !gone) {
        val checkedAt = readingOf(check.depth)
        // 段ではなく、段が組み立てる CPU（読みの組み立て）で比べる：2つの段が同じ CPU なら、確かめは、いまの段の CPU で打ったもの。
        // 言うのは確かめた CPU の読みで、そのときの設定ではない：版 1.2・1.3 の「ふつう」の確かめ（"OFF"）は、いまの「はやい」の読み
        // だが、そのプレイヤーは「はやい」を選んでいない。
        if (checkedAt != null && checkedAt.plan != reading.plan) {
            notes += "この結果は、「${checkedAt.shortLabel}」の読みの CPU で確かめたものです。" +
                "いまの「${reading.shortLabel}」でも同じになるとは限りません。"
        } else if (checkedAt == null && check.depth.isNotBlank()) {
            // いまのどの段の読みでもない名前（[readingOf]）：何で確かめたかを段の名前では言えないので、前の版のもの、とだけ言う。
            notes += TrainWords.checkedAtOldReading(reading.shortLabel)
        }
    }
    return TrainStatus(
        trained = true,
        checked = check != null,
        verdict = if (gone) TrainVerdict.UNKNOWN else verdictOf(check),
        subject = if (summary.candidate != null) TrainWords.KEPT else null,
        headline = when {
            gone -> "覚えたカードを、いまは使えません"
            check == null && !summary.learned -> "まだ何も覚えていない"
            else -> verdictOf(check).word
        },
        record = if (gone) null else record,
        detail = if (gone) "覚えたカードを、どれも直したか消したためです。もう一度鍛えると、覚え直します。" else verdictDetail(check, summary),
        facts = facts,
        notes = notes,
        newer = summary.candidate?.let { newerLine(it, summary.inUse) },
        problem = null
    )
}

/**
 * 使っている CPU より新しい CPU の知らせ。どう出たかは、その CPU 自身の確かめで言う（確かめ終わったものを「途中」と言わない）。
 * どちらを使うかは、スイッチが入のときだけ言う（切なら、どちらも使っていない）。
 */
private fun newerLine(newer: CheckedModel, inUse: Boolean): String {
    val games = "（${count(newer.tally.games)}回）"
    val result = when {
        newer.verdict != null -> "${TrainWords.NEWER} は、確かめで「${verdictOf(newer).word}」と出ています$games。"
        newer.tally.noneDecided -> "${TrainWords.NEWER} は、確かめの対戦で勝ち負けがつかず、比べられていません$games。"
        else -> "${TrainWords.NEWER} は、確かめている途中です$games。"
    }
    return result + if (inUse) "強くなったと出るまでは、${TrainWords.KEPT} を使います。" else "上の結果と下のスイッチは、${TrainWords.KEPT} のものです。"
}

/**
 * 確かめた読みの名前（保存の名前：段の読みの組み立ての名前。[plan]）を、設定の段に。いまのどの段の読みでもない名前（版 1.2 の
 * 「攻撃を先まで読む」で確かめた "BATTLE"、中身を替える前の組み立ての名前など）なら null。深く読まない確かめの名前 "OFF" は
 * 「はやい」（版 1.2 の「ふつう」と同じく、深く読まない）。
 */
internal fun readingOf(depthName: String): CpuReading? = CpuReading.entries.firstOrNull { it.plan.name == depthName }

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
        return TrainUse(false, false, "もう一度鍛えて確かめが済むと、選べるようになります。")
    }
    val on = summary.inUse
    // CPU が2つあるときは、このスイッチがどちらのものかを言う。
    val kept = summary.candidate != null
    val supporting = when {
        on && kept -> "AI との対戦で、${TrainWords.KEPT} が相手をします。"
        kept -> "AI との対戦では、学ぶ前の CPU が相手をします。入にすると、${TrainWords.KEPT} に替わります。"
        on && check.verdict == CheckVerdict.STRONGER -> "AI との対戦で、鍛えた CPU が相手をします。"
        on -> "AI との対戦で、鍛えた CPU が相手をします（強くなったとは出ていません）。"
        check.verdict == CheckVerdict.STRONGER -> "AI との対戦では、学ぶ前の CPU が相手をします（鍛えた CPU は強くなったと出ています）。"
        else -> "AI との対戦では、学ぶ前の CPU が相手をします。"
    }
    return TrainUse(true, on, supporting)
}

/** 鍛えている間のスイッチ：動かせない。使っているかどうかの話はせず、動かせない理由を言う。 */
private fun TrainUse.whileRunning(): TrainUse =
    if (available) copy(available = false, supporting = "鍛えている間は、切り替えられません。") else this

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
    if (summary.tooSlow) {
        // 重いカード：どの時間を選んでも、ほとんど対戦できない。
        val perMinute = if (speed < 1) "1回足らず" else "${count(speed.toInt())}回ほど"
        out += "このカードは、1回の対戦に時間がかかります（前回は1分に$perMinute）。スマホでは、ほとんど鍛えられません。"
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
 * 鍛えている間に出すもの。進み具合（[TrainingProgress]）は1秒に何度も変わるので、画面に出す粗さ（対戦の数・残りの分・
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
    /** 「今回の対戦」→「320回」のような、名前と値の並び。2つ目は、これまでの合計か、確かめの対戦の数。 */
    val facts: List<Pair<String, String>>,
    /** 止めたらどうなるか。 */
    val stopNote: String,
    /** 止めるボタンの言葉。 */
    val stopLabel: String,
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
    val stopNote = if (checking) {
        "いま止めると、今回の確かめは数えません（覚えたことは残ります）。強くなったかは、時間いっぱいまで続けた確かめだけで決めます。"
    } else {
        "いつ止めても、そこまでに覚えたことは残ります。次に鍛えるときは、続きから始めます。"
    }
    val notes = ArrayList<String>()
    if (p.reason == TrainingTexts.ONE_DECK) notes += "使えるデッキが1つなので、同じデッキどうしで対戦しています。"
    if (p.phase == TrainingPhase.TRAINING && p.totalGames < CpuTrainingSummary.FIRST_CHAMPION_GAMES && !p.championChanged) {
        notes += TrainWords.FIRST_LEARNED
    }
    return TrainRun(
        phase = p.phase, phaseLine = phaseLine, phaseDetail = phaseDetail, fraction = fraction, leftLine = "残り ${leftTime(p.leftMillis)}",
        facts = listOf(
            NOW_PLAYED to "${count(p.games)}回",
            if (checking) NOW_CHECKED to "${count(p.checkGames)}回" else "これまでの合計" to "${count(p.totalGames)}回"
        ),
        stopNote = stopNote, stopLabel = if (checking) TrainWords.STOP_CHECK else TrainWords.STOP, notes = notes
    )
}

/** 今回の対戦の数と、そのうちの確かめの数の、名前。鍛えている間と、終わったあとで同じ言い方をする。 */
private const val NOW_PLAYED = "今回の対戦"
private const val NOW_CHECKED = "うち確かめ"

/** 残りの時間：「約12分」。1分を切ったら「1分足らず」。 */
internal fun leftTime(leftMillis: Long): String {
    val minutes = (leftMillis.coerceAtLeast(0) + 59_999) / 60_000
    return if (leftMillis < 60_000) "1分足らず" else "約${minutes}分"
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

/** 最後まで進まない対戦が多すぎたときの文（[TrainingTexts.tooManyVoids]）の書き出し。 */
internal const val TOO_MANY_VOIDS_START = "このカードでは、最後まで進まない対戦が多すぎました"

// ---------------------------------------------------------------------------
// 終わった回の結果
// ---------------------------------------------------------------------------

/** 終わった回の結果の箱に出すもの。 */
data class TrainOutcome(
    val phase: TrainingPhase,
    /** 時間いっぱいまで鍛えた回の判定（途中で止めた・鍛えられなかった回は null）。 */
    val verdict: TrainVerdict?,
    /** どの CPU の話か（使っている CPU と別の、新しく覚えた CPU の結果のときだけ。[TrainWords.NEWER]）。 */
    val subject: String?,
    val headline: String,
    /** 「学ぶ前の CPU に N 勝 M 敗」。 */
    val record: String?,
    /** 記録に、前回までの確かめも足してあるときの断り（今回の確かめの数と合わないため）。 */
    val recordNote: String?,
    /** 説明の文（上から：何が起きたか、これからどうなるか）。 */
    val lines: List<String>,
    /** 今回の対戦の数（名前と値）。 */
    val facts: List<Pair<String, String>>,
    /** 鍛えられなかった・途中で止まったときの理由と、次にすること。 */
    val refusal: TrainRefusal?
)

/**
 * 終わった回（[p]）の結果。[after] は、その回が終わったあとに読み直した説明、[hidden] は、アプリが裏へ回ったために止めた回か。
 * [usedBefore] は、その回を始めたときに、対戦で鍛えた CPU を使っていたか（使わなくなったら、そう言う）。
 */
fun trainOutcome(
    p: TrainingProgress,
    after: CpuTrainingSummary,
    hidden: Boolean = false,
    usedBefore: Boolean = false
): TrainOutcome {
    val facts = ArrayList<Pair<String, String>>()
    if (p.games > 0) facts += NOW_PLAYED to "${count(p.games)}回"
    if (p.checkGames > 0) facts += NOW_CHECKED to "${count(p.checkGames)}回"
    fun plain(headline: String, lines: List<String>, refusal: TrainRefusal? = null) =
        TrainOutcome(p.phase, null, null, headline, null, null, lines, facts, refusal)
    return when (p.phase) {
        TrainingPhase.FAILED ->
            plain(if (p.games == 0) "鍛えられませんでした" else "途中で止まりました", emptyList(), trainRefusal(p.reason ?: TrainingTexts.BUG))
        TrainingPhase.STOPPED -> {
            val lines = ArrayList<String>()
            if (p.reason == TrainingTexts.FORGOTTEN) {
                lines += "学習を消したので、鍛えるのを止めました。"
            } else {
                if (hidden) lines += TrainWords.HIDDEN_STOP
                lines += "ここまでに覚えたことは残っています。次に鍛えるときは、続きから始めます。"
                if (p.reason == TrainingTexts.STOPPED_WHILE_CHECKING) lines += "確かめの途中だったので、今回の確かめは数えていません。"
            }
            plain("止めました", lines)
        }
        else -> {
            val result = p.result
            val verdict = verdictOf(result)
            TrainOutcome(
                phase = p.phase, verdict = verdict,
                subject = if (isNewer(result, after)) TrainWords.NEWER else null,
                // 何も覚えなかった回：分からないのではなく、学ぶ前と同じだと分かっている。
                headline = if (result == null && !after.learned) "まだ何も覚えていません" else verdict.politeWord,
                record = result?.let { recordLine(it.tally) },
                recordNote = when {
                    result == null || recordLine(result.tally) == null || result.tally.games <= p.checkGames -> null
                    // 前回までに十分に確かめてあって、今回は確かめずに鍛えた。
                    p.checkGames == 0 -> "前回までの確かめの数です。"
                    else -> "前回までの確かめも足した数です。"
                },
                lines = listOf(verdictDetail(result, after), nextLine(result, after, usedBefore)),
                facts = facts, refusal = null
            )
        }
    }
}

/** [result] は、使っている（前に強くなった）CPU とは別の、新しく覚えた CPU のものか。 */
private fun isNewer(result: CheckedModel?, after: CpuTrainingSummary): Boolean =
    result != null && after.candidate?.model?.key == result.model.key

/**
 * この回のあと、AI との対戦でどの CPU を使うか。[usedBefore]（始めたときは鍛えた CPU を使っていた）のに、使わなくなったなら、
 * 替わったことを言う：読みの設定を替えて確かめ直したときや、自分で使うことにした CPU が新しい CPU に替わったときに起きる。
 */
internal fun nextLine(result: CheckedModel?, after: CpuTrainingSummary, usedBefore: Boolean): String {
    val switch = "「${TrainWords.USE_SWITCH}」"
    val canSwitch = trainUse(after).available
    val switchedOff = !after.inUse && after.chosenByPlayer && canSwitch
    if (isNewer(result, after)) return when {
        after.inUse -> "AI との対戦では、${TrainWords.KEPT} をそのまま使います。"
        // スイッチで入り切りするのは、今回の CPU ではなく、前の CPU。
        switchedOff -> "${switch}が切なので、AI との対戦では学ぶ前の CPU を使います。入にすると、${TrainWords.KEPT} を使います。"
        else -> "AI との対戦では、学ぶ前の CPU を使います。"
    }
    val verdict = result?.verdict
    val isPlay = result != null && after.check?.model?.key == result.model.key
    return when {
        after.inUse && isPlay && verdict == CheckVerdict.STRONGER -> "これからの AI との対戦では、この鍛えた CPU を使います。"
        after.inUse && isPlay -> "${switch}が入なので、AI との対戦では、この鍛えた CPU を使います。"
        after.inUse -> "AI との対戦では、前に鍛えた CPU を使い続けます。"
        // 自分で切ったなら、判定がどうでも、理由はスイッチ（結果を見ながら入れて、また切ったときも）。
        switchedOff -> "${switch}が切なので、AI との対戦では学ぶ前の CPU を使います。"
        else -> {
            val why = when {
                verdict == CheckVerdict.WEAKER -> "弱くなったと出たので、"
                verdict == CheckVerdict.NO_DIFFERENCE -> "強くなったとは出なかったので、"
                !usedBefore -> ""
                result?.tally?.noneDecided == true -> "比べられなかったので、"
                else -> "まだ確かめが足りないので、"
            }
            val now = when {
                usedBefore -> "鍛えた CPU を使うのをやめ、学ぶ前の CPU に戻しました。"
                why.isEmpty() -> "AI との対戦では、学ぶ前の CPU を使います。"
                else -> "AI との対戦では学ぶ前の CPU を使います。"
            }
            // 弱くなった CPU は、すすめない（スイッチは、下にある）。
            val offer = canSwitch && (verdict == CheckVerdict.NO_DIFFERENCE || usedBefore && verdict != CheckVerdict.WEAKER)
            why + now + if (offer) "下の${switch}で、使うこともできます。" else ""
        }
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

/** 止める前に聞く文と、2つの答え。 */
data class StopQuestion(val title: String, val message: String, val stay: String, val stop: String)

/** 鍛えている途中で、画面を離れようとしたとき。[checking] は確かめの途中か、[leftMillis] は残りの時間。 */
fun leaveQuestion(checking: Boolean, leftMillis: Long = 0): StopQuestion = StopQuestion(
    title = "鍛えている途中です",
    message = "この画面を離れると、鍛えるのを止めます。ここまでに覚えたことは残ります。" +
        if (checking) "いまは確かめの途中です（残り ${leftTime(leftMillis)}）。止めると、今回の確かめは数えません。" else "",
    stay = "このまま鍛える",
    stop = "止めて戻る"
)

/** 確かめの途中で「止める」を押したとき。ここまでの確かめを捨てることになるので、聞いてから止める（覚えている間は聞かない）。 */
fun stopCheckQuestion(leftMillis: Long): StopQuestion = StopQuestion(
    title = "確かめの途中です",
    message = "残り ${leftTime(leftMillis)}で終わります。いま止めると、今回の確かめは数えません（覚えたことは残ります）。",
    stay = "このまま続ける",
    stop = "止める"
)

/** 画面の段。替わったら、中身が別の頁になるので、いちばん上から見せる。 */
enum class TrainPage {
    /** 始める前。 */
    READY,

    /** 鍛えている間。 */
    RUNNING,

    /** 終わったあと（結果か、止まったことの知らせが、いちばん上にある）。 */
    ENDED
}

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
    val canForget: Boolean,
    /** 「鍛えた CPU を使う」の選択や、学習を消すのに失敗したときの知らせ（無ければ null）。 */
    val fileTrouble: String?
) {
    val page: TrainPage
        get() = when {
            run != null -> TrainPage.RUNNING
            outcome != null || notice != null -> TrainPage.ENDED
            else -> TrainPage.READY
        }

    /**
     * 「いまの状態」の箱を出すか。鍛えている間は、前の確かめの結果があるときだけ出す（まだ無ければ「まだ鍛えていません」
     * 「次に鍛えるときに確かめます」としか言えず、いましていることと合わない）。
     */
    val statusShown: Boolean get() = run == null || status.checked

    /** 新しく覚えた CPU の知らせ。すぐ上の結果の箱が、その CPU の結果を出しているときは繰り返さない。 */
    val newerNote: String? get() = status.newer.takeIf { outcome?.subject == null }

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
 *   （どちらも画面の作り直しをまたいで覚えている）。[hidden] は、アプリが裏へ回ったためにその回を止めたか、[usedBefore] は、
 *   その回を始めたときに鍛えた CPU を使っていたか。
 * - [refusalReason] は、いま鍛えられない理由（鍛えられるなら null）。[minutes] は選んである時間。[fileTrouble] は、
 *   スイッチや「学習を消す」で書けなかったことの知らせ。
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
    zone: ZoneId = ZoneId.systemDefault(),
    usedBefore: Boolean = false,
    fileTrouble: String? = null
): TrainScreenModel {
    val offered = offeredMinutes(summary)
    val chosen = if (minutes in offered) minutes else TrainWords.DEFAULT_MINUTES
    val refusal = if (running) null else refusalReason?.let(::trainRefusal)
    var outcome = if (showsOutcome(mine, progress, running)) trainOutcome(progress!!, summary, hidden, usedBefore) else null
    // 同じ理由を2か所に出さない（始める前から分かっている断りと、その理由で終わった回）。
    if (outcome?.refusal != null && outcome.refusal?.text == refusal?.text) outcome = null
    return TrainScreenModel(
        status = trainStatus(summary, reading, now, zone),
        use = trainUse(summary).let { if (running) it.whileRunning() else it },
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
        canForget = !running && (summary.trained || summary.fileBytes > 0),
        fileTrouble = fileTrouble.takeIf { !running }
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
