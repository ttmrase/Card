package render

import com.cardforge.game.CardInstance
import com.cardforge.model.BranchMode
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.DamageAction
import com.cardforge.model.DiscardCost
import com.cardforge.model.DrawAction
import com.cardforge.model.EffectBranch
import com.cardforge.model.EffectClause
import com.cardforge.model.EffectText
import com.cardforge.model.PlayerRef
import com.cardforge.model.UsageLimit
import com.cardforge.model.newId
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelPrompt
import com.cardforge.ui.DuelTable
import java.io.File

/** デュエルの操作と演出の場面。書き方は Scenes.kt と README を参照。 */
object DuelScenes {

    /** 確かめる画面の大きさ。名前の後ろに付ける印、幅、高さ、文字の拡大率。 */
    private data class Size(val suffix: String, val w: Int, val h: Int, val font: Float)

    private val sizes = listOf(
        Size("", 400, 860, 1f),
        Size("-small", 360, 640, 1.3f)
    )

    fun all(): Map<String, () -> Unit> = linkedMapOf<String, () -> Unit>().apply {
        for (size in sizes) {
            put("duel-doubletap${size.suffix}") { doubleTap("duel-doubletap${size.suffix}", size, versusAi = true) }
            put("duel-doubletap-2p${size.suffix}") {
                doubleTap("duel-doubletap-2p${size.suffix}", size, versusAi = false)
            }
            put("duel-cancel${size.suffix}") { cancelSelections("duel-cancel${size.suffix}", size) }
            put("duel-options${size.suffix}") { optionPrompts("duel-options${size.suffix}", size) }
        }
    }

    /**
     * 選択肢の問い合わせ。どのカードの、どんな中身の選択かが出ること、
     * やめられるものには「やめる」があり、やめられないものには無いことを確かめる。
     */
    private fun optionPrompts(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        // 相手が割り込めるカードを持っていると別の問い合わせが挟まるので、場面を単純にしておく。
        cpu.hand.clear()
        cpu.spellTrapZones[2] = null
        // ①「1枚ドローする」②「相手に500ダメージを与える」を持つモンスター。
        val twoFaced = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "二つの顔", kind = CardKind.MONSTER, level = 4, atk = 1500, def = 1200,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)), limits = listOf(UsageLimit())),
                        EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 500)))
                    )
                )
            )
        )
        me.monsterZones[0] = twoFaced
        // 「1枚ドローする」か「相手に700ダメージを与える」かを選ぶ魔法。
        val either = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "二者択一", kind = CardKind.SPELL,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            branches = listOf(
                                EffectBranch(actions = listOf(DrawAction(PlayerRef.SELF, 1))),
                                EffectBranch(actions = listOf(DamageAction(PlayerRef.OPPONENT, 700)))
                            ),
                            branchMode = BranchMode.CHOOSE
                        )
                    )
                )
            )
        )
        me.hand.add(0, either)
        val notes = mutableListOf<String>()

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(300)
            val handBefore = me.hand.size
            val logBefore = s.log.toList()

            // --- どの効果を発動するか（やめられる） ---
            c.act { activateCard(twoFaced, me) }
            advance(300)
            val which = c.pendingPrompt as? DuelPrompt.Options
            check(which != null && which.cancellable) { "効果の選択が、やめられる形で出ていない" }
            notes += "問い合わせ: ${which.message} / 対象=${which.subject?.card?.name} / やめられる=${which.cancellable}"
            which.options.forEachIndexed { i, label -> notes += "  $label → ${which.textOf(i)}" }
            check(exists("二つの顔") && exists("ドロー") && exists("やめる")) { "カード名・効果の文・「やめる」のどれかが出ていない" }
            shot("0-which-effect")

            tap("やめる")
            advance(300)
            check(c.pendingPrompt == null && !c.busy) { "やめたあとも処理が残っている" }
            check(me.hand.size == handBefore && cpu.life == 8000) { "1つ目か2つ目が勝手に処理されている" }
            check(s.log.toList() == logBefore) { "ログに何か残っている" }
            notes += "やめたあと: 手札${me.hand.size}枚 相手LP${cpu.life} ログの増減なし"
            shot("1-effect-choice-cancelled")

            // --- 「1つを選ぶ」効果（発動したあとなので、やめられない） ---
            advance(2600)
            c.act { activateCard(either, me) }
            advance(900)
            val branch = c.pendingPrompt as? DuelPrompt.Options
            check(branch != null && !branch.cancellable) { "場合分けの選択が出ていない" }
            notes += "問い合わせ: ${branch.message} / 対象=${branch.subject?.card?.name} / やめられる=${branch.cancellable}"
            branch.options.forEachIndexed { i, label -> notes += "  $label → ${branch.textOf(i)}" }
            check(!exists("やめる")) { "やめられない選択に「やめる」が出ている" }
            shot("2-choose-one")

            // 閉じようとしても、勝手に1つ目が選ばれない。
            check(!c.cancelPrompt(branch) && c.pendingPrompt === branch) { "閉じる操作で問い合わせが消えた" }
            tap("2つ目の効果")
            advance(1500)
            check(cpu.life == 7300) { "選んだ2つ目が処理されていない（相手LP ${cpu.life}）" }
            notes += "2つ目を選んだあと: 相手LP${cpu.life}"
            shot("3-second-applied")
            println("$name ok: cpuLife=${cpu.life} busy=${c.busy}")
        }
        note(name, notes)
    }

    /** 場面の中で確かめたことを、文字化けしない形で残す（標準出力は日本語が「?」になる）。 */
    private fun note(name: String, lines: List<String>) {
        File(outDir, "$name-notes.txt").writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
    }

    /**
     * コストの選択と、リリースの選択を開いて「やめる」。
     * 何も払わず、カードが手札の元の位置に戻り、ログにも残らないことを確かめる。
     */
    private fun cancelSelections(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        // 「手札を1枚捨てて、1枚ドローする」魔法と、リリースが1体要るモンスターを手札に入れる。
        val spell = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "取り替えの術", kind = CardKind.SPELL,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(DrawAction(PlayerRef.SELF, 1)))
                    )
                )
            )
        )
        val big = CardInstance(
            newId(),
            CardDef(id = newId(), name = "大きな竜", kind = CardKind.MONSTER, level = 5, atk = 2400, def = 1800)
        )
        me.hand.add(0, big)
        me.hand.add(0, spell)
        val notes = mutableListOf<String>()

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(300)
            val handBefore = me.hand.toList()
            val logBefore = s.log.toList()
            val lifeBefore = me.life
            shot("0-board")

            // --- 発動のコスト ---
            c.act { activateCard(spell, me) }
            advance(300)
            val cost = c.pendingPrompt as? DuelPrompt.CardSelection
            check(cost != null && cost.cancellable) { "コストの選択が、やめられる形で出ていない" }
            check(exists("やめる")) { "「やめる」が出ていない" }
            notes += "コストの問い合わせ: ${cost.message} / 目的=${cost.info.purpose} / やめられる=${cost.cancellable}"
            shot("1-cost-selection")

            tap("やめる")
            advance(300)
            shot("2-cost-cancelled")
            check(c.pendingPrompt == null && !c.busy) { "やめたあとも処理が残っている" }
            check(me.hand.toList() == handBefore) { "手札が元の並びに戻っていない" }
            check(me.spellsAndTraps.none { it === spell }) { "魔法・罠ゾーンに残っている" }
            check(s.log.toList() == logBefore) { "ログに何か残っている" }
            check(me.life == lifeBefore && me.graveyard.isEmpty()) { "何かを払っている" }
            notes += "コストをやめたあと: 手札${me.hand.size}枚（元と同じ並び） ログの増減なし お知らせ=${c.toasts.map { it.text }}"

            // --- 通常召喚のリリース ---
            advance(2600)
            c.act { normalSummon(big, me, asSet = false) }
            advance(300)
            val tribute = c.pendingPrompt as? DuelPrompt.CardSelection
            check(tribute != null && tribute.cancellable) { "リリースの選択が、やめられる形で出ていない" }
            notes += "リリースの問い合わせ: ${tribute.message} / 目的=${tribute.info.purpose} / やめられる=${tribute.cancellable}"
            shot("3-tribute-selection")

            tap("やめる")
            advance(300)
            shot("4-tribute-cancelled")
            check(c.pendingPrompt == null && !c.busy) { "やめたあとも処理が残っている" }
            check(me.hand.toList() == handBefore) { "手札が元の並びに戻っていない" }
            check(me.monsters.size == 3 && me.normalSummonsUsed == 0) { "リリースか召喚が行われている" }
            notes += "リリースをやめたあと: 手札${me.hand.size}枚 場のモンスター${me.monsters.size}体 召喚回数=${me.normalSummonsUsed} お知らせ=${c.toasts.map { it.text }}"
            println("$name ok: hand=${me.hand.size} monsters=${me.monsters.size} busy=${c.busy}")
        }
        note(name, notes)
    }

    /**
     * 「ターン終了」を同じコマの中で2回押す。
     * ターンの数が1つだけ進み、相手（CPU）が自分のターンを普通に打つことを確かめる。
     */
    private fun doubleTap(name: String, size: Size, versusAi: Boolean) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi)
        val s = c.state
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(300)
            val before = s.turn
            println("$name before: turn=${s.turn} player=${s.turnPlayerIndex} phase=${s.phase} busy=${c.busy}")
            shot("0-before")

            node("ターン終了").doubleTapSameFrame()
            advance(64)
            println("$name after double tap: turn=${s.turn} player=${s.turnPlayerIndex} busy=${c.busy}")
            shot("1-after")
            check(s.turn == before + 1) { "ターンが ${s.turn - before} 進んだ（1つだけのはず）" }

            if (versusAi) {
                // CPU が自分のターンを打ち終えるまで進める。こちらへの確認には「発動しない」で答える。
                waitForMyTurn(c)
                println("$name after cpu turn: turn=${s.turn} player=${s.turnPlayerIndex} busy=${c.busy}")
                val from = s.log.indexOfLast { it.contains("ターン${before + 1}") }
                s.log.drop(from.coerceAtLeast(0)).forEach { println("  log: $it") }
                shot("2-my-turn-again")
                check(s.turn == before + 2 && s.turnPlayerIndex == 0) { "CPU のターンが終わっていない" }
            } else {
                advance(1500)
                println("$name later: turn=${s.turn} player=${s.turnPlayerIndex} busy=${c.busy}")
                shot("2-settled")
                check(s.turn == before + 1) { "あとからターンが進んだ" }
            }
        }
    }

    /** 相手の番が終わって自分の番に戻るまで時間を進める。途中の確認は断る。 */
    private fun Scene.waitForMyTurn(c: DuelController) {
        var guard = 0
        while ((c.state.turnPlayerIndex != 0 || c.busy) && !c.state.finished && guard++ < 400) {
            advance(100)
            if (c.pendingPrompt != null) {
                advance(200)
                when {
                    exists("発動しない") -> tap("発動しない")
                    exists("いいえ") -> tap("いいえ")
                }
            }
        }
        advance(1500)
    }
}
