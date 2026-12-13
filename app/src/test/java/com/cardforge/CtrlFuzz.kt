package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import com.cardforge.ui.DuelConfig
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.io.File
import java.util.IdentityHashMap
import java.util.Random

/**
 * 画面の入口（[DuelController]）を通した、生成したカードでの自己対戦（レビュー b3 の r-engine-generated-2 が作り、b4 の
 * 3回目・4回目が使った道具を、そのまま入れたもの）。2人対戦（端末の受け渡しつき）か CPU 戦（画面と同じく startAiTurn で
 * CPU のターンを動かす）。問い合わせ（[DuelController.pendingPrompt]）には遊ぶ人のように答える（でたらめに選ぶ・ときどき
 * 「やめる」・「このターンは応答しない」）。ときどき降参もする。
 *
 * 確かめること：入口が例外を報告しない、必ず休みに戻る、CPU のターンが止まらない、決着のあとに問い合わせない、問い合わせの
 * 中身（同じカードが2度並ばない・枚数の範囲）、休みのときのエンジンの状態、盤面の決まり（1枚は1か所・ゾーン・持ち主）、
 * ログと字幕の隠れた情報（[RgHiddenWatch]）。
 *
 * いつも回るのは [GeneratedCardFuzzTest] の決まった種（[ctrlGame]）だけ。長く回すときは
 * `C_FIRST=… C_SETS=… C_GAMES=… ./gradlew :app:testDebugUnitTest --tests 'com.cardforge.CtrlFuzzTest'`（報告は RG_OUT）。
 */
class CtrlResult(val seed: Long, val turns: Int, val finished: Boolean, val violations: List<Violation>, val trace: List<String>, val reason: String = "", val acts: Int = 0, val prompts: Int = 0)

private object EngineRandom {
    val field = GameEngine::class.java.getDeclaredField("random").also { it.isAccessible = true }
}

fun ctrlPlay(seed: Long, library: Library, deckA: Deck, deckB: Deck, versusAi: Boolean, handover: Boolean, maxTurns: Int, scan: Boolean, strict: Boolean = false): CtrlResult {
    val rng = Random(seed)
    val lib = library.copy(decks = listOf(deckA, deckB))
    val c = DuelController(lib, DuelConfig(deckA.id, deckB.id, "A", "B", versusAi = versusAi, firstPlayer = rng.nextInt(2)))
    c.aiPauseScale = 1_000_000f
    c.handoverEnabled = handover
    // 2人で1台の厳しい窓（決定 D3）：選べるものの無い窓も渡す。
    c.hotseatStrictWindows = strict
    val state = c.state
    val engine = c.engine
    // デッキの順番とエンジンの乱数を種で決める（DuelController は種なしでシャッフルするので、並べ直す）。
    EngineRandom.field.set(engine, kotlin.random.Random(seed * 31 + 7))
    state.players.forEach { p ->
        val all = (p.hand + p.deck).sortedBy { it.card.name }.toMutableList()
        p.hand.clear(); p.deck.clear()
        p.deck.addAll(all.shuffled(Random(seed * 7 + p.index)))
        repeat(5) { p.hand.add(p.deck.removeAt(0)) }
    }
    val violations = ArrayList<Violation>()
    val trace = ArrayList<String>()
    fun violate(kind: String, detail: String) { violations += Violation(kind, detail); trace += "!! VIOLATION $kind: $detail" }
    val hidden = if (scan) RgHiddenWatch(state).also { it.engine = engine } else null
    var logLines = 0
    state.listener = object : GameStateListener {
        override fun logged(entry: LogEntry) {
            logLines++
            if (entry.text.startsWith("処理中に問題が起きたため")) violate("controller-exception", entry.text)
            if (System.getenv("RP_LOG") != null) trace += "      log[${entry.kind}]: ${entry.text} refs=${entry.cards.map { it.card.card.name + it.hiddenFrom }}"
            hidden?.logged(entry)
        }
        override fun signalled(signal: BoardSignal) { hidden?.signalled(signal) }
    }
    val original = IdentityHashMap<CardInstance, Int>()
    state.players.forEach { p -> (p.deck + p.hand).forEach { original[it] = p.index } }

    fun checkBoard(where: String) {
        val seen = IdentityHashMap<CardInstance, String>()
        for (p in state.players) {
            fun see(x: CardInstance, place: String) {
                seen.put(x, place)?.let { violate("card-in-two-places", "$where: ${x.card.name} in $it and $place") }
            }
            p.monsterZones.forEachIndexed { i, x -> if (x != null) { see(x, "P${p.index}.mz$i"); if (x.card.kind != CardKind.MONSTER) violate("wrong-zone", "$where ${x.card.name}"); if (x.faceDown && x.position == Position.ATTACK) violate("facedown-attack", "$where ${x.card.name}") } }
            p.spellTrapZones.forEachIndexed { i, x -> if (x != null) { see(x, "P${p.index}.st$i"); if (x.card.kind == CardKind.MONSTER) violate("wrong-zone", "$where ${x.card.name}") } }
            listOf("deck" to p.deck, "hand" to p.hand, "grave" to p.graveyard, "banished" to p.banished).forEach { (n, list) ->
                list.forEach { x ->
                    see(x, "P${p.index}.$n")
                    if (original[x] != null && original[x] != p.index) violate("owner-violated", "$where: P${original[x]}'s ${x.card.name} in P${p.index}.$n")
                    if (x.faceDown) violate("facedown-off-field", "$where ${x.card.name} in $n")
                    if (x.card.isToken) violate("token-off-field", "$where ${x.card.name} in $n")
                }
            }
            if (p.life < 0) violate("life-negative", "$where P${p.index}")
            if (p.life <= 0 && !state.finished && !c.busy) violate("life-zero-not-finished", "$where P${p.index}")
        }
        original.keys.forEach { x -> if (!seen.containsKey(x)) violate("card-lost", "$where: ${x.card.name}") }
    }

    if (hidden != null) c.awaitPresentation = { hidden.finish() }
    var turnsSeen = 0
    try {
        runBlocking {
            c.attach(this)
            var steps = 0
            var lastTurnKey = -1 to -1
            var idleOnAi = 0
            while (!state.finished && state.turn <= maxTurns) {
                if (++steps > 200_000) { violate("no-progress", "200000 driver steps, turn ${state.turn}"); break }
                if (violations.size > 20) break
                // 画面は（ターン、ターンプレイヤー）が変わると startAiTurn を呼ぶ。同じようにする。
                val key = state.turn to state.turnPlayerIndex
                if (key != lastTurnKey) {
                    lastTurnKey = key
                    turnsSeen++
                    if (versusAi) c.startAiTurn()
                }
                yield()
                if (c.waitingFor != null) {
                    if (c.pendingPrompt != null && c.shownPrompt != null) violate("prompt-shown-while-waiting", "${c.pendingPrompt?.message}")
                    trace += "  handover to P${c.waitingFor}"
                    c.confirmHandover()
                    continue
                }
                val prompt = c.pendingPrompt
                if (prompt != null) {
                    if (state.finished) violate("prompt-after-finish", prompt.message)
                    if (versusAi && prompt.playerIndex == 1) violate("prompt-for-cpu", prompt.message)
                    if (handover && prompt.playerIndex != c.holder) violate("prompt-to-non-holder", "${prompt.message} for P${prompt.playerIndex}, holder ${c.holder}")
                    checkBoard("at prompt '${prompt.message}'")
                    hidden?.finish()
                    // ときどき、問い合わせの途中で降参する。
                    if (rng.nextDouble() < 0.002) {
                        trace += "  concede P${prompt.playerIndex} during '${prompt.message}'"
                        c.concede(prompt.playerIndex)
                        continue
                    }
                    when (prompt) {
                        is DuelPrompt.CardSelection -> {
                            val ids = IdentityHashMap<CardInstance, Boolean>()
                            prompt.candidates.forEach { if (ids.put(it, true) != null) violate("prompt-duplicate", "'${prompt.message}' lists ${it.card.name} twice") }
                            if (prompt.min > prompt.max) violate("prompt-range", "'${prompt.message}' ${prompt.min}>${prompt.max}")
                            if (c.canDeclineResponsesThisTurn(prompt) && rng.nextDouble() < 0.1) {
                                trace += "  ? P${prompt.playerIndex} '${prompt.message}' = decline for the turn"
                                c.declineResponsesThisTurn(prompt)
                            } else if (prompt.cancellable && rng.nextDouble() < 0.25) {
                                trace += "  ? P${prompt.playerIndex} '${prompt.message}' = cancel"
                                if (!c.cancelPrompt(prompt)) violate("cancel-refused", prompt.message)
                            } else {
                                val upper = minOf(prompt.max, prompt.candidates.size)
                                val n = if (upper <= prompt.min) prompt.min else prompt.min + rng.nextInt(upper - prompt.min + 1)
                                val pick = prompt.candidates.shuffled(rng).take(n)
                                trace += "  ? P${prompt.playerIndex} '${prompt.message}' [${prompt.info.purpose}] = ${pick.map { it.card.name }}"
                                c.resolveSelection(pick, prompt)
                            }
                        }
                        is DuelPrompt.Confirm -> { val a = rng.nextBoolean(); trace += "  ? P${prompt.playerIndex} '${prompt.message}' = $a"; c.resolveConfirm(a, prompt) }
                        is DuelPrompt.Options -> {
                            if (prompt.cancellable && rng.nextDouble() < 0.2) { trace += "  ? '${prompt.message}' = cancel"; c.cancelPrompt(prompt) }
                            else { val a = rng.nextInt(prompt.options.size); trace += "  ? P${prompt.playerIndex} '${prompt.message}' = $a"; c.resolveOption(a, prompt) }
                        }
                    }
                    continue
                }
                if (c.busy) continue
                // 休み（何も動いていない）。
                checkBoard("at rest T${state.turn}")
                val left = runCatching { RgProbeAccess.leftovers(engine) }.getOrDefault(emptyList())
                if (left.isNotEmpty()) violate("engine-not-at-rest", "T${state.turn}: $left")
                hidden?.atRest("T${state.turn} ${state.phase}")
                if (state.finished) break
                val me = state.turnPlayer
                if (versusAi && me.index == 1) {
                    // CPU のターンなのに何も動いていない。画面は同じ（ターン、ターンプレイヤー）では startAiTurn を呼び直さない。
                    if (++idleOnAi > 3) { violate("cpu-turn-idle", "the CPU's turn ${state.turn} (${state.phase}) is idle and startAiTurn does nothing (started=${!c.startAiTurn()})"); break }
                    continue
                }
                idleOnAi = 0
                val moves = ArrayList<Pair<String, suspend GameEngine.() -> Unit>>()
                engine.activatableCards(me).forEach { x -> moves += "activate ${x.card.name}" to { activateCard(x, me) } }
                me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { x ->
                    if (engine.canNormalSummon(x, me, false)) moves += "summon ${x.card.name}" to { normalSummon(x, me, false) }
                    if (engine.canNormalSummon(x, me, true)) moves += "setMonster ${x.card.name}" to { normalSummon(x, me, true) }
                }
                me.hand.filter { engine.canSetSpellTrap(it, me) }.forEach { x -> moves += "setST ${x.card.name}" to { setSpellTrap(x, me) } }
                me.monsters.filter { engine.canChangePosition(it, me) }.forEach { x -> moves += "changePos ${x.card.name}" to { changePosition(x, me) } }
                me.monsters.filter { engine.canStartAttack(it) }.forEach { a ->
                    engine.attackTargets().forEach { t -> moves += "attack ${a.card.name}->${t.card.name}" to { declareAttack(a, t) } }
                    if (engine.canAttackDirectlyWith(a)) moves += "attack ${a.card.name}->direct" to { declareAttack(a, null) }
                }
                repeat(3) { moves += "nextPhase" to { advancePhase() } }
                moves += "endTurn" to { endTurnImmediately() }
                if (rng.nextDouble() < 0.003) {
                    trace += "T${state.turn} concede P${me.index} at rest"
                    c.concede(me.index)
                    continue
                }
                val (label, block) = moves[rng.nextInt(moves.size)]
                trace += "T${state.turn} ${state.phase} P${me.index} >> $label"
                val rev = c.revision
                if (!c.act(block)) violate("act-refused-at-rest", "'$label' refused while idle (busy=${c.busy} waiting=${c.waitingFor})")
                // 最初の問い合わせか、終わるまで進める。
                var g = 0
                while (c.busy && c.pendingPrompt == null && g++ < 100_000) yield()
                if (!c.busy && c.revision == rev) violate("revision-not-advanced", label)
            }
            // 動いているもの（降参、CPU のターン）を終わらせる。
            var g = 0
            while (c.busy && g++ < 100_000) {
                val p = c.pendingPrompt
                if (p != null) { if (state.finished) violate("prompt-after-finish", p.message); break }
                yield()
            }
            c.detach(this)
            // 操作の寿命はコントローラが持つ（画面の置き場の子ではない）。捨てるときと同じく閉じて止める。
            c.close()
            coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        }
    } catch (t: Throwable) {
        val top = t.stackTrace.take(14).joinToString(" <- ") { "${it.methodName}(${it.fileName}:${it.lineNumber})" }
        violate("exception", "${t::class.simpleName}: ${t.message} at $top")
    }
    hidden?.finish()
    hidden?.leaks?.distinct()?.take(10)?.forEach { violate("hidden-leak", it) }
    // デッキ切れが、負けた側の自分のドローフェイズ以外で起きた（効果のドロー・送る）。F3Fuzz と同じ手がかり（レビュー b5 の
    // 6回目が足した見張り）。一覧に出た発動が自分を負かした（F6-1、86330001）のを見つけた。自分で選んだ任意の手順・誘発の
    // 嵐・相手の効果でも起きるので、決まり破りかは種ごとに確かめる。
    state.outcome?.let { o ->
        if (o.reason == DuelEndReason.DECK_OUT && !(state.phase == Phase.DRAW && state.turnPlayerIndex == o.loserIndex)) {
            violate("deck-out-by-effect", "T${state.turn} ${state.phase} turnPlayer=${state.turnPlayerIndex}: ${o.text}; log: ${state.log.takeLast(10)}")
        }
    }
    state.listener = null
    return CtrlResult(seed, state.turn, state.finished, violations, trace, state.outcome?.reason?.name ?: "none", trace.count { it.contains(" >> ") }, trace.count { it.startsWith("  ? ") })
}

/**
 * 種 [seed]（= 組 × 1000 + 戦）の1戦を、[CtrlFuzzTest] と同じ組み立てで行う。戦の番号で、絞ったデッキ（奇数）・隠れた情報の
 * 見張り（4の倍数）・CPU 戦（偶数、それ以外は受け渡しつきの2人対戦）が決まる。[pool] は組の山（同じ組を続けて回すときに渡す）。
 */
fun ctrlGame(
    seed: Long,
    maxTurns: Int = 40,
    base: Library = RgCardGen.base(),
    pool: Pair<Library, List<CardDef>> = RgDecks.pool(seed / 1000, base, 40)
): Pair<String, CtrlResult> {
    val set = seed / 1000
    val g = (seed % 1000).toInt()
    val (lib0, made) = pool
    val rng = kotlin.random.Random(seed)
    val focused = g % 2 == 1
    val deckA = if (focused) Rg2Decks.focused(rng, lib0, made, 5, "A$seed") else RgDecks.deck(rng, lib0, made, 14, "A$seed")
    val deckB0 = if (focused) Rg2Decks.focused(rng, lib0, made, 5, "B$seed") else RgDecks.deck(rng, lib0, made, 14, "B$seed")
    val scan = g % 4 == 0
    val (lib, dA, dB) = if (scan) {
        val two = twoSided(lib0.copy(decks = listOf(deckA, deckB0)), deckB0)
        Triple(two.first, deckA, two.third)
    } else Triple(lib0, deckA, deckB0)
    val versusAi = g % 2 == 0
    // 2人対戦の半分は厳しい窓（決定 D3）で回す。
    val strict = !versusAi && g % 4 == 3
    val r = ctrlPlay(seed, lib, dA, dB, versusAi = versusAi, handover = !versusAi, maxTurns = maxTurns, scan = scan, strict = strict)
    return "set=$set game=$g ai=$versusAi scan=$scan strict=$strict" to r
}

/** 休みのときにエンジンに残っていてはいけないもの（広い自己対戦と同じ確かめ）。 */
internal object RgProbeAccess {
    private val cls = GameEngine::class.java
    private fun field(name: String) = runCatching { cls.getDeclaredField(name).also { it.isAccessible = true } }.getOrNull()
    private val fields = listOf("resolvingCards", "activationDepth", "triggerDepth", "responseDepth", "pendingAdvance", "summonReserve",
        "respondingWith", "turnStartDepth", "currentTrigger", "queryDepth").associateWith { field(it) }
    fun leftovers(engine: GameEngine): List<String> = fields.mapNotNull { (name, f) ->
        val v = f?.get(engine) ?: return@mapNotNull null
        val bad = when (v) { is Collection<*> -> v.isNotEmpty(); is Int -> v != 0; else -> true }
        if (bad) "$name=$v" else null
    }
}

class CtrlFuzzTest {
    @org.junit.Test
    fun `controller self-play`() {
        fun env(name: String) = System.getenv(name)
        org.junit.Assume.assumeTrue("set C_SETS to run", env("C_SETS") != null)
        val first = (env("C_FIRST") ?: "7001").toLong()
        val sets = env("C_SETS")!!.toInt()
        val games = (env("C_GAMES") ?: "4").toInt()
        val turns = (env("C_TURNS") ?: "40").toInt()
        val out = File(env("RG_OUT") ?: "build/ctrl-report.txt")
        val base = RgCardGen.base()
        val results = ArrayList<Pair<String, CtrlResult>>()
        val start = System.currentTimeMillis()
        for (set in first until first + sets) {
            // C_POOL=regular5：レビュー b5 の狙ったカード（[f5Pool]）で回す。
            val pool = if (env("C_POOL") == "regular5") f5Pool("regular5", set, F3Kit.base()) else RgDecks.pool(set, base, 40)
            for (g in 0 until games) results += ctrlGame(set * 1000 + g, turns, base, pool)
        }
        out.parentFile?.mkdirs()
        out.printWriter().use { w ->
            w.println("games=${results.size} elapsed=${(System.currentTimeMillis() - start) / 1000}s finished=${results.count { it.second.finished }}")
            w.println("reasons=" + results.groupingBy { it.second.reason }.eachCount() + " turns mean=" + results.map { it.second.turns }.average() + " acts=" + results.sumOf { it.second.acts } + " prompts=" + results.sumOf { it.second.prompts })
            val kinds = results.flatMap { (k, r) -> r.violations.map { it.kind to (k + " seed=" + r.seed) } }
            kinds.groupBy { it.first }.forEach { (kind, list) -> w.println("$kind: ${list.size} in ${list.map { it.second }.distinct().size} games, e.g. ${list.map { it.second }.distinct().take(8)}") }
            w.println("== failures")
            for ((k, r) in results.filter { it.second.violations.isNotEmpty() }) {
                w.println("-- $k seed=${r.seed} turns=${r.turns} finished=${r.finished}")
                r.violations.distinctBy { it.kind }.forEach { w.println("   ${it.kind}: ${it.detail.take(600)}") }
                val first = r.violations.first().kind
                val at = r.trace.indexOfFirst { it.startsWith("!! VIOLATION $first") }.coerceAtLeast(0)
                r.trace.subList(maxOf(0, at - 30), minOf(r.trace.size, at + 1)).forEach { w.println("   | $it") }
            }
        }
        println("ctrl report: ${out.absolutePath}")
    }
}
