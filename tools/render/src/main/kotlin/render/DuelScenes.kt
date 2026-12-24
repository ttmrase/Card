package render

import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.getOrNull
import com.cardforge.game.CardInstance
import com.cardforge.game.PromptPurpose
import com.cardforge.game.hiddenLabel
import com.cardforge.game.isPublic
import com.cardforge.game.mayKnow
import com.cardforge.model.BranchMode
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.DamageAction
import com.cardforge.model.DiscardCost
import com.cardforge.model.DrawAction
import com.cardforge.model.EffectBranch
import com.cardforge.model.EffectClause
import com.cardforge.model.EffectText
import com.cardforge.model.EventCondition
import com.cardforge.model.GameEventType
import com.cardforge.model.Phase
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

    /**
     * 見た目を確かめる大きさ（決定11）：ふつうの画面、小さい画面、小さい画面で文字を大きく、ふつうの画面で文字を大きく。
     * 小さい画面で文字を大きくしたときに、下のボタンが画面の外へ押し出されないかを見る。
     */
    private val lookSizes = listOf(
        Size("", 400, 860, 1f),
        Size("-s10", 360, 640, 1f),
        Size("-s13", 360, 640, 1.3f),
        Size("-l13", 400, 860, 1.3f)
    )

    fun all(): Map<String, () -> Unit> = linkedMapOf<String, () -> Unit>().apply {
        for (size in lookSizes) {
            // 盤面・手札・カードの欄・攻撃の相手・ログ・墓地・メニュー・決着の見た目。
            put("duel-look${size.suffix}") { look("duel-look${size.suffix}", size) }
            // 問い合わせの欄（はい／いいえ・選択肢・カードの選択・応答・手札の上限）の見た目。
            put("duel-prompts${size.suffix}") { promptLooks("duel-prompts${size.suffix}", size) }
        }
        for (size in sizes) {
            put("duel-doubletap${size.suffix}") { doubleTap("duel-doubletap${size.suffix}", size, versusAi = true) }
            put("duel-doubletap-2p${size.suffix}") {
                doubleTap("duel-doubletap-2p${size.suffix}", size, versusAi = false)
            }
            put("duel-cancel${size.suffix}") { cancelSelections("duel-cancel${size.suffix}", size) }
            put("duel-options${size.suffix}") { optionPrompts("duel-options${size.suffix}", size) }
            put("duel-response${size.suffix}") { responsePrompts("duel-response${size.suffix}", size) }
            put("duel-hidden${size.suffix}") { hiddenCards("duel-hidden${size.suffix}", size) }
            put("duel-endturn${size.suffix}") { endTurnConfirm("duel-endturn${size.suffix}", size) }
            put("duel-empty-window${size.suffix}") { emptyWindow("duel-empty-window${size.suffix}", size) }
            // 降参：メニューから降参して、決着の画面（もう一度ができる）まで。AI 戦と2人対戦。
            put("duel-surrender${size.suffix}") { surrender("duel-surrender${size.suffix}", size) }
            // カードの欄：できない理由、攻撃の見通し、攻守の内訳。
            put("duel-why${size.suffix}") { whyNot("duel-why${size.suffix}", size) }
            // 直接攻撃：欄の「直接攻撃」の行と、相手の欄そのもの。
            put("duel-direct${size.suffix}") { directAttack("duel-direct${size.suffix}", size) }
        }
        // 2人で1台の受け渡し：覆い・問い合わせ・お知らせ・ログが、端末を持っている人のものだけになること。
        put("duel-handover") { handover("duel-handover", strict = false) }
        put("duel-handover-strict") { handover("duel-handover-strict", strict = true) }
        // 「厳しい受け渡し」の切り替え：デュエルのメニューと設定のシートが、同じ1つの設定であること。
        put("duel-handover-setting") { handoverSetting("duel-handover-setting") }
        for (size in lookSizes) {
            put("duel-handover-look${size.suffix}") { handoverLook("duel-handover-look${size.suffix}", size) }
        }
        // 1局を最後まで、画面のボタンだけで打つ：AI 戦、2人対戦（受け渡しあり）、2人対戦（厳しい受け渡し）。
        put("duel-full-cpu") { fullDuel("duel-full-cpu", versusAi = true) }
        put("duel-full-2p") { fullDuel("duel-full-2p", versusAi = false) }
        put("duel-full-2p-strict") { fullDuel("duel-full-2p-strict", versusAi = false, strict = true) }
        // 手札が多いとき（13枚）：全部が見えて、どのカードも押せる。小さい画面とふつうの画面。
        put("duel-hand") { manyCards("duel-hand", lookSizes[0]) }
        put("duel-hand-s10") { manyCards("duel-hand-s10", lookSizes[1]) }
        put("duel-hand-s13") { manyCards("duel-hand-s13", lookSizes[2]) }
        // 戻る（ハーネスでは BackPresses）の扱い。見た目ではなく振る舞いの確認なので、大きさは1つだけ。
        put("duel-back") { backPresses("duel-back", sizes.first()) }
        // エンジンが出す合図（セット・反転・無効・命中・手札に加える）と、その音の順番。振る舞いの確認なので1つだけ。
        put("duel-signals") { engineSignals("duel-signals", sizes.first()) }
        // CPU の1ターンを、演出の速さ3段階で通す（止まらないこと・おおよその長さ）。振る舞いの確認なので1つだけ。
        put("duel-cpu-pace") { cpuPace("duel-cpu-pace") }
        // CPU の1ターンを、いつも同じ手札・同じデッキで通し、演出の時刻表を残す（どこに何も起きない時間があるか）。
        put("duel-cpu-turn") { cpuTurnTimeline("duel-cpu-turn") }
        // CPU の1ターン（duel-cpu-turn と同じ手札・同じデッキ）を、標準の速さでコマ送りに撮る。相手の召喚・発動・攻撃が、
        // 自分の側からどう見えるか。
        put("duel-fx-cpu") { fxCpuTurn("duel-fx-cpu", lookSizes[0]) }
        put("duel-fx-cpu-s13") { fxCpuTurn("duel-fx-cpu-s13", lookSizes[2]) }
        // 重い瞬間（4枚が同時に砕け、手札から2枚が墓地へ飛び、大ダメージで盤面が揺れる）の、1コマあたりの
        // 組み立て直しの回数・確保したメモリ・かかった時間を計る。
        put("duel-fx-heavy") { fxHeavy("duel-fx-heavy") }
        // 2人で1台：攻撃の構えが、端末を渡して上下が入れ替わったあとも、正しい場所に出ること。
        put("duel-fx-handover") { fxHandover("duel-fx-handover") }
        // 盤面のカードに出る印（攻守の札・伏せ・カウンター・耐性・攻撃できない・そのほかの効果）。4つの大きさ。
        for (size in lookSizes) {
            put("duel-fx-status${size.suffix}") { fxStatus("duel-fx-status${size.suffix}", size) }
        }
        // 直前の出来事の字幕が、相手の手札に重ならないこと。4つの大きさ。
        for (size in lookSizes) {
            put("duel-fx-caption${size.suffix}") { fxCaption("duel-fx-caption${size.suffix}", size) }
        }
        // 演出のコマ送り（標準の速さ）。出来事ごとに、本物のエンジンを通して撮る。大きさは、ふつうの画面と、小さい画面で文字を大きく。
        for (size in listOf(lookSizes[0], lookSizes[2])) {
            put("duel-fx-battle${size.suffix}") { fxBattle("duel-fx-battle${size.suffix}", size) }
            put("duel-fx-set${size.suffix}") { fxSetFlip("duel-fx-set${size.suffix}", size) }
            put("duel-fx-negate${size.suffix}") { fxNegate("duel-fx-negate${size.suffix}", size) }
            put("duel-fx-hand${size.suffix}") { fxHand("duel-fx-hand${size.suffix}", size) }
            put("duel-fx-moves${size.suffix}") { fxMoves("duel-fx-moves${size.suffix}", size) }
        }
        // 当たってから破壊までに別の効果が割り込む戦闘：その間、当てられたモンスターにひびが入っている。
        put("duel-fx-wound") { fxWound("duel-fx-wound", lookSizes[0]) }
        put("duel-fx-wound-s13") { fxWound("duel-fx-wound-s13", lookSizes[2]) }
        // 演出の絵そのものを確かめる、寄りのコマ送り。カードも盤面もいつも同じなので、直す前と後の絵をそのまま比べられる。
        put("duel-fx-close-moves") { fxCloseMoves("duel-fx-close-moves") }
        put("duel-fx-close-leave") { fxCloseLeave("duel-fx-close-leave") }
        put("duel-fx-close-battle") { fxCloseBattle("duel-fx-close-battle") }
        put("duel-fx-close-life") { fxCloseLife("duel-fx-close-life") }
        put("duel-fx-close-bands") { fxCloseBands("duel-fx-close-bands") }
        // 同じ演出を、設定の「最速」で（16ms 刻み）。速くしても、何が起きたかが読めること。
        val fastest = com.cardforge.data.FxSpeed.FASTEST
        put("duel-fx-close-moves-fastest") { fxCloseMoves("duel-fx-close-moves-fastest", fastest) }
        put("duel-fx-close-leave-fastest") { fxCloseLeave("duel-fx-close-leave-fastest", fastest) }
        put("duel-fx-close-life-fastest") { fxCloseLife("duel-fx-close-life-fastest", fastest) }
        put("duel-fx-close-bands-fastest") { fxCloseBands("duel-fx-close-bands-fastest", fastest) }
        // いちばん大きい数字（6桁の攻撃力）：浮かぶ数字と、比べた数字の札が、小さい画面でも切れない。
        put("duel-fx-close-numbers-s13") { fxCloseNumbers("duel-fx-close-numbers-s13", lookSizes[2]) }
        // 設定の「最速」での戦闘（32ms 刻み）。速くしても、宣言 → 当たり → 結果の順が追えること。
        put("duel-fx-battle-fastest") {
            fxBattle("duel-fx-battle-fastest", lookSizes[0], com.cardforge.data.FxSpeed.FASTEST)
        }
        // 2つのコストで同じカードを見せたあと「直前に扱ったカード」から選ぶ（レビュー b4 第4回 F4-11：一覧に同じカードが
        // 2度並び、画面が落ちていた）。振る舞いの確認なので1つだけ。
        put("duel-reveal-twice") { revealTwiceSelect("duel-reveal-twice", sizes.first()) }
        // ---- レビュー（wave 2・RY）で見つかったことの見張り ----
        // 小さい画面、小さい画面で文字を大きく、ふつうの画面で文字を大きく、の3つで見る。
        for (size in lookSizes.drop(1)) {
            // RY-1：問い合わせの欄が出ている間のお知らせは、欄の下敷きにならず、欄の中に出る。
            put("duel-notice-prompt${size.suffix}") { noticeInPrompt("duel-notice-prompt${size.suffix}", size) }
            // RY-4・RY-5：いちばん長い名前（8文字）の2人でも、覆い・盤面の欄・ターンの帯で名前とライフが切れない。
            put("duel-names${size.suffix}") { longNames("duel-names${size.suffix}", size) }
            // RY-6：召喚できる手札のモンスターの欄で、読む所が4行ぶん残る。
            put("duel-card-room${size.suffix}") { cardRoom("duel-card-room${size.suffix}", size) }
        }
        // RY-2：決着の音・振動・出てくる動きは、盤面を見て戻ってきても繰り返さない。
        put("duel-result-once") { resultOnce("duel-result-once") }
        // RY-3：見せ終えたお知らせは、端末を渡したあと、次に受け取ったときに蒸し返さない。
        put("duel-handover-notice") { passedNotice("duel-handover-notice") }
        // 盤面の静かなときの見た目：手札の枚数（0・1・5・8・10・13）、お知らせ、字幕の3つの組み方、5桁と6桁のライフ、
        // カードと絵はいつも同じなので、直す前と後の絵をそのまま比べられる。4つの大きさ。
        for (size in lookSizes) {
            put("duel-rest${size.suffix}") { restingBoard("duel-rest${size.suffix}", size) }
        }
        // カードの欄が出てくるところ（ぱっと現れず、せり上がる）。コマ送り。
        put("duel-panel-enter") { panelEnters("duel-panel-enter", lookSizes[1]) }
        // 欄から欄へ替わるところ。間に盤面が透けない（1コマずつ、画素で確かめる）。
        put("duel-panel-swap") { panelSwaps("duel-panel-swap", lookSizes[1]) }
        // 12枚の候補に、長い名前が1枚：高くなるのはその段だけ。
        for (size in lookSizes.drop(1)) {
            put("duel-prompt-tiles${size.suffix}") { promptTiles("duel-prompt-tiles${size.suffix}", size) }
        }
        // 欄を開いたままのお知らせが最後まで読める。2行の字幕の縁が、薄れている間も切れない。
        put("duel-notice-panel-s13") { noticeOverPanel("duel-notice-panel-s13", lookSizes[2]) }
    }

    /**
     * F4-11：「このカードを見せ、このカードを見せる」をコストに「直前に扱ったカードを手札に加える」効果を、実際の画面から
     * 発動する。選ぶ一覧にはそのカードが1度だけ並び、画面は落ちない（前は同じカードが2度並び、一覧の行の鍵が重なって
     * `IllegalArgumentException: Key ... was already used` で落ちた）。
     */
    private fun revealTwiceSelect(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val me = c.state.players[0]
        val self = com.cardforge.model.CardScope(selfOnly = true)
        val card = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "二度見せの札", kind = CardKind.MONSTER, level = 4, atk = 1000, def = 1000,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            costs = listOf(com.cardforge.model.RevealCost(self), com.cardforge.model.RevealCost(self)),
                            actions = listOf(
                                DamageAction(PlayerRef.OPPONENT, 100),
                                com.cardforge.model.ToHandAction(
                                    com.cardforge.model.CardScope(triggerCard = com.cardforge.model.TriggerCardRef.LAST_HANDLED)
                                )
                            )
                        )
                    )
                )
            )
        ).also { it.ownerIndex = 0; it.summonedOnTurn = 1 }
        me.monsterZones[0] = card
        // 応答の問い合わせを挟まないように、両方の伏せカードを片付けておく。
        c.state.players[1].spellTrapZones[2] = null
        me.spellTrapZones[0] = null

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1500)
            check(ui { c.act { activateCard(card, me) } }) { "$name: activation refused" }
            var guard = 0
            while (c.pendingPrompt !is DuelPrompt.CardSelection && guard++ < 60) advance(100)
            val pick = c.pendingPrompt as? DuelPrompt.CardSelection
                ?: error("$name: no selection prompt; log=${c.state.log.takeLast(6)}")
            println("$name: candidates=${pick.candidates.map { it.card.name }}")
            check(pick.candidates.size == 1) { "$name: the same card is listed ${pick.candidates.size} times" }
            var shown = 0
            while (!exists("手札に加える") && shown++ < 80) advance(100)
            advance(300)
            shot("0-select")
            ui { c.resolveSelection(pick.candidates, pick) }
            advance(1500)
            check(me.hand.any { it === card }) { "$name: the card did not go to the hand; log=${c.state.log.takeLast(6)}" }
            shot("1-done")
        }
    }

    /**
     * 決定14：相手の裏側のカードは、タップしても詳細が開かない。表のカードは開き、いまの攻守が札に出る。
     * 効果の対象を選ぶ一覧では、相手の伏せたカードは裏のまま「CPUの裏側のカード」と出て、名前も効果も出ない。
     */
    private fun hiddenCards(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        val alma = cpu.monsterZones[1]!!
        alma.atkMod = 300
        val breaker = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "砕きの術", kind = CardKind.SPELL,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            actions = listOf(
                                com.cardforge.model.DestroyAction(
                                    com.cardforge.model.CardScope(
                                        who = PlayerRef.OPPONENT, zone = com.cardforge.model.ZoneType.FIELD
                                    )
                                )
                            )
                        )
                    )
                )
            )
        )
        me.hand.add(0, breaker)
        // デッキに無い名前にしておく（自分の手札に同じ名前があると、画面に名前があっても見分けられない）。
        cpu.monsterZones[3] = CardInstance(
            newId(), CardDef(id = newId(), name = "秘密の門番", kind = CardKind.MONSTER, level = 4, atk = 1000, def = 2000)
        ).also { it.faceDown = true; it.position = com.cardforge.model.Position.DEFENSE }
        cpu.spellTrapZones[2] = CardInstance(
            newId(), CardDef(id = newId(), name = "秘密の結界", kind = CardKind.TRAP)
        ).also { it.faceDown = true }
        val notes = mutableListOf<String>()
        val secretNames = listOf("秘密の門番", "秘密の結界")

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            // RY-7：裏側のカードの枠にも、読み上げる名前がある（だれの、どの枠の、裏側のカードか）。中身の名前は入らない。
            val spokenNow = nodesAround("ターン終了").flatMap { it.spoken() }
            val hiddenSpoken = spokenNow.filter { it.contains("CPUの裏側のカード") }
            notes += "spoken names of the CPU's face-down cards: $hiddenSpoken"
            check(hiddenSpoken.size == 2 && hiddenSpoken.any { "魔法・罠 3列目" in it } && hiddenSpoken.any { "モンスター 4列目" in it }) {
                "the CPU's face-down cards have no spoken name: $hiddenSpoken"
            }
            check(secretNames.none { secret -> spokenNow.any { secret in it } }) { "a face-down card is named in a spoken description" }
            // 相手の裏側のカード（文字の無い、押せる枠）を、上から順に押す：魔法・罠ゾーンの伏せカード、裏側守備のモンスター。
            val faceDown = faceDownSlots(name).filter { it.y < hDp / 2f }
            check(faceDown.size == 2) { "the CPU's two face-down cards were not found: $faceDown" }
            for ((i, slot) in faceDown.withIndex()) {
                tapAt(slot.cx, slot.cy)
                advance(400)
                val leaked = secretNames.filter { exists(it) }
                notes += "tap on the CPU's face-down card ${i + 1}: names on screen=$leaked, notice=${exists("裏側のカードは確認できません")}"
                if (i == 1) shot("0-tap-face-down")
                check(leaked.isEmpty()) { "face-down card opened: $leaked" }
                check(exists("裏側のカードは確認できません")) { "no notice after the tap on a face-down card" }
                longPressAt(slot.cx, slot.cy)
                advance(400)
                check(secretNames.none { exists(it) }) { "face-down card opened by a long press" }
                advance(2200)
            }
            // 表のカードは、押すとカードの欄が開き、いまの攻撃力（2100 + 300）が出る。
            tapNow("機械騎士アルマ")
            advance(500)
            shot("1-tap-face-up")
            notes += "tap on a face-up monster: live ATK 2400 shown=${exists("2400")}, owner line=${exists("CPUのフィールド")}"
            check(exists("2400") && exists("CPUのフィールド")) { "the card panel did not open with the live ATK" }
            check(!exists("効果を発動する") && !exists("攻撃する")) { "the opponent's card offers actions" }
            back()
            check(!exists("CPUのフィールド")) { "Back did not close the card panel" }
            check(ui { c.act { activateCard(breaker, me) } }) { "activate refused" }
            var guard = 0
            // 問い合わせは、発動の帯が過ぎてから出る。
            while (!exists("破壊するカードを選択") && guard++ < 60) advance(100)
            advance(300)
            val pick = c.pendingPrompt as? DuelPrompt.CardSelection
            check(pick != null) { "no selection" }
            val hidden = pick.candidates.filter { pick.isHidden(it) }
            notes += "candidates=${pick.candidates.size} hidden=${hidden.size}"
            val leaked = secretNames.filter { exists(it) }
            notes += "secret names on screen: $leaked; label shown: ${exists("CPUの裏側のカード")}"
            shot("2-select")
            check(hidden.size == 2 && leaked.isEmpty() && exists("CPUの裏側のカード")) { "hidden candidates shown" }
            ui { c.resolveSelection(listOf(alma), pick) }
            advance(1500)
            shot("3-done")
            println("$name ok: hidden=${hidden.size}")
        }
        note(name, notes)
    }

    /** 端末の「戻る」。画面の受け手（BackHandler）に届ける。受け手がいれば true。 */
    private fun Scene.back(): Boolean {
        val handled = ui { androidx.activity.compose.BackPresses.press() }
        advance(400)
        return handled
    }

    /** 押せる要素1つの場所（dp）。 */
    private data class Spot(val x: Float, val y: Float, val w: Float, val h: Float, val text: String?) {
        val cx: Float get() = x + w / 2
        val cy: Float get() = y + h / 2
    }

    /**
     * 盤面の、裏向きで文字の無いカードの枠（長押しもできる、文字の無い押せる要素）を、上から下・左から右の順に返す。
     * 場面の大きさが変わっても押せるよう、決め打ちの座標ではなく、いまの画面の押せる要素の一覧から探す。
     */
    private fun Scene.faceDownSlots(scene: String): List<Spot> =
        cardSpots(scene).filter { it.text == null }.sortedWith(compareBy({ it.y }, { it.x }))

    /** いまの画面の、カード（長押しもできる押せる要素）の場所の一覧。文字のあるものは、その文字（名前から始まる）付き。 */
    private fun Scene.cardSpots(scene: String): List<Spot> {
        dumpClickables("probe")
        val line = Regex("""\[.{5}] (\d+)x(\d+) at\((-?\d+),(-?\d+)\) role=\S+ long=(true|false) text=(.*?) cd=(.*)""")
        return File(outDir, "clickables-$scene-probe.txt").readLines().mapNotNull { row ->
            val m = line.find(row) ?: return@mapNotNull null
            val (w, h, x, y, long, text, cd) = m.destructured
            // 表向きのカードは読み上げ用の説明（名前から始まる）を持つ。裏向きのカードは、文字は無く、説明は
            // 「〇〇の裏側のカード　モンスター 4列目」。カードでない、説明付きの長押し要素は除く。
            val isCard = cd.startsWith("null") || cd.contains("の裏側のカード") ||
                (text != "null" && cd.startsWith(text.substringBefore('|')))
            if (long != "true" || !isCard) null
            else Spot(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), text.takeIf { it != "null" })
        }
    }

    /**
     * 手札のカード [cardName] を押す。重なった手札では、カードの真ん中は右隣のカードの下にあるので、左端の
     * 見えている帯（人が実際に押す所）を押す。
     */
    private fun Scene.tapHandCard(scene: String, cardName: String) {
        // 一覧の文字は28字で切ってあるので、名前の頭で探す。
        val spot = cardSpots(scene).lastOrNull { it.text?.startsWith(cardName.take(20)) == true }
            ?: error("$scene: no card on screen: $cardName")
        tapAt(spot.x + 8f, spot.cy)
    }

    /**
     * 問い合わせの欄に並んでいる候補のカードの場所（左上から右へ、上から下へ）。欄のボタンの下に隠れている段は除く。
     *
     * 候補を名前で押すと、同じ名前のカードが2枚あるときに、どちらに当たるかがシャッフルしだいになる（1枚を選んで、
     * もう1度押して外してしまう）。人が押すのと同じく、並んでいる場所で押す。
     */
    private fun Scene.candidateTiles(scene: String): List<Spot> {
        dumpClickables("probe")
        val rows = File(outDir, "clickables-$scene-probe.txt").readLines()
        // 欄の中身は、欄をたたむボタン（「盤面を見る」）のあとに並ぶ。
        val from = rows.indexOfLast { it.contains("cd=盤面を見る") }
        check(from >= 0) { "$scene: no prompt panel on screen" }
        val line = Regex("""\[.{5}] (\d+)x(\d+) at\((-?\d+),(-?\d+)\) role=(\S+) long=(true|false) text=(.*?) cd=(.*)""")
        val inPanel = rows.drop(from + 1).mapNotNull { line.find(it)?.destructured }
        // 欄の下に固定されたボタンの上端。そこより下にはみ出す段は、ボタンの下に隠れている。
        // 候補より上にある押せる行（問い合わせのもとになったカードの行）は、固定のボタンではない。
        val firstTile = inPanel.filter { (_, _, _, _, _, long) -> long == "true" }.minOfOrNull { (_, _, _, y) -> y.toFloat() } ?: 0f
        val buttonsTop = inPanel.filter { (_, _, _, y, role) -> role == "Button" && y.toFloat() > firstTile }
            .minOfOrNull { (_, _, _, y) -> y.toFloat() } ?: hDp.toFloat()
        return inPanel
            .filter { (_, _, _, _, _, long) -> long == "true" }
            .map { (w, h, x, y, _, _, text) -> Spot(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), text.takeIf { it != "null" }) }
            .filter { it.y + it.h <= buttonsTop + 1f }
            .sortedWith(compareBy({ it.y }, { it.x }))
    }

    /**
     * 同じ文言の要素のうち、いちばん後ろのものを押す。欄の中の候補と、欄の下に隠れた盤面のカードが同じ名前のとき、
     * 欄の方（あとから置かれた方）を押すため。
     */
    private fun Scene.tapLast(text: String) {
        for (index in 3 downTo 0) {
            if (runCatching { tapNow(text, index) }.isSuccess) return
        }
        error("no element with the text: $text")
    }

    /**
     * 頼まれた音（間引く前）をすべて [SfxLog] に書く出力。1回の攻撃で当たる音が2度頼まれていないかを見るため、
     * 鳴らすかどうかを決める前の段階で記録する。
     */
    private class AskLog : com.cardforge.ui.SoundOutput {
        override fun prepare() {}
        override fun play(sfx: com.cardforge.audio.Sfx, volume: Float, rate: Float, limited: Boolean): Boolean {
            android.media.SfxLog.add("ask ${sfx.name}")
            return true
        }
        override val preparing: Boolean get() = false
    }

    /** 本物の Feedback（音は [AskLog]、振動は置き換えの View）を渡し、記録の時刻を画面のコマに合わせる。 */
    @androidx.compose.runtime.Composable
    private fun Recorded(repo: com.cardforge.data.LibraryRepository, content: @androidx.compose.runtime.Composable () -> Unit) {
        val feedback = androidx.compose.runtime.remember {
            com.cardforge.ui.Feedback(AskLog(), android.view.View()) { repo.settings }
        }
        val base = androidx.compose.runtime.remember { android.media.SfxLog.now + 10_000 }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            while (true) androidx.compose.runtime.withFrameMillis { android.media.SfxLog.now = base + it }
        }
        androidx.compose.runtime.CompositionLocalProvider(com.cardforge.ui.LocalFeedback provides feedback) { content() }
    }

    /**
     * 本物のエンジンを通して、新しい合図を1つずつ出す: モンスターと罠のセット（SET）、反転召喚（FLIPPED）、
     * 罠で無効にされる攻撃（ATTACK → ACTIVATED → NEGATED。当たる音は出ない）、裏側守備の相手への攻撃
     * （ATTACK → FLIPPED → STRIKE → DESTROYED）、デッキからのサーチ（TARGETED → ADDED_TO_HAND）。
     * 合図の並びと、頼まれた音の時刻を notes に残し、当たる音が STRIKE と同じ数だけ頼まれたことを確かめる。
     */
    private fun engineSignals(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        // 相手の伏せ罠（静寂の結界：無効にする）を、このターンに使えるようにしておく。
        cpu.spellTrapZones[2]!!.setOnTurn = 1
        val vel = me.monsterZones[3]!!
        val dragon = me.monsterZones[1]!!
        val alma = cpu.monsterZones[1]!!
        val guardian = cpu.monsterZones[3]!!
        val setMonster = CardInstance(
            newId(), CardDef(id = newId(), name = "伏せる兵", kind = CardKind.MONSTER, level = 3, atk = 900, def = 900)
        )
        val setTrapCard = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "伏せる罠", kind = CardKind.TRAP,
                effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
            )
        )
        val search = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "探索の書", kind = CardKind.SPELL,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            actions = listOf(
                                com.cardforge.model.ToHandAction(
                                    com.cardforge.model.CardScope(
                                        who = PlayerRef.SELF, zone = com.cardforge.model.ZoneType.DECK
                                    )
                                )
                            )
                        )
                    )
                )
            )
        )
        me.hand.add(0, search)
        me.hand.add(0, setTrapCard)
        me.hand.add(0, setMonster)

        val notes = mutableListOf<String>()
        val signals = mutableListOf<com.cardforge.game.BoardSignal>()
        s.listener = object : com.cardforge.game.GameStateListener {
            override fun signalled(signal: com.cardforge.game.BoardSignal) {
                signals += signal
                notes += "%5d ms  signal %s %s".format(android.media.SfxLog.elapsed, signal.kind, signal.text)
            }
        }

        sceneAt(name, size.w, size.h, size.font, content = { Recorded(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
            /**
             * 画面が前の操作のあとを描き終えるのを待ってから操作する（入口は、描き直す前の古い画面からの操作を断る）。
             * 断られ続けたら、そのときの様子を書いて止める。
             */
            fun actWhenReady(what: String, block: suspend com.cardforge.game.GameEngine.() -> Unit) {
                repeat(40) {
                    if (ui { c.act(block) }) return
                    advance(100)
                }
                error(
                    "$what: refused (busy=${c.busy} revision=${c.revision} prompt=${c.pendingPrompt?.javaClass?.simpleName} " +
                        "signals=${s.signals.size} log=${s.log.size})"
                )
            }

            /** 自分への問い合わせには控えめに答えながら [ms] 進める。 */
            fun pump(ms: Long) {
                var left = ms
                while (left > 0) {
                    advance(100)
                    left -= 100
                    when (val p = c.pendingPrompt) {
                        is DuelPrompt.CardSelection ->
                            if (p.playerIndex == 0) ui { c.resolveSelection(if (p.min == 0) emptyList() else p.candidates.take(p.min), p) }
                        is DuelPrompt.Confirm -> if (p.playerIndex == 0) ui { c.resolveConfirm(false, p) }
                        is DuelPrompt.Options -> if (p.playerIndex == 0) ui { c.resolveOption(0, p) }
                        null -> Unit
                    }
                }
            }
            advance(1800)
            android.media.SfxLog.reset()
            notes += "--- set a monster and a trap"
            actWhenReady("set monster") { normalSummon(setMonster, me, asSet = true) }
            advance(200)
            shot("0-set-monster")
            pump(800)
            actWhenReady("set trap") { setSpellTrap(setTrapCard, me) }
            pump(900)
            notes += "--- flip summon"
            actWhenReady("flip summon") { changePosition(vel, me) }
            advance(200)
            shot("1-flip")
            pump(900)
            notes += "--- to the battle phase"
            actWhenReady("to battle") { advancePhase() }
            pump(1800)
            notes += "--- attack that the CPU negates"
            actWhenReady("first attack") { declareAttack(vel, alma) }
            pump(1600)
            shot("2-negated")
            pump(1600)
            notes += "--- attack on a face-down defender"
            actWhenReady("second attack") { declareAttack(dragon, guardian) }
            advance(400)
            shot("3-attack")
            advance(300)
            shot("4-strike")
            pump(2400)
            notes += "--- to main phase 2, search the deck"
            actWhenReady("to main 2") { advancePhase() }
            pump(1600)
            actWhenReady("search") { activateCard(search, me) }
            var guard = 0
            while (c.pendingPrompt == null && guard++ < 60) advance(100)
            val pick = c.pendingPrompt as? DuelPrompt.CardSelection
            check(pick != null && pick.playerIndex == 0) { "サーチの選択が出ていない: ${c.pendingPrompt?.message}" }
            ui { c.resolveSelection(listOf(pick.candidates.first()), pick) }
            advance(500)
            shot("5-added-to-hand")
            pump(1500)

            val sfx = android.media.SfxLog.snapshot()
            notes += "--- requested sounds and haptics"
            notes += sfx
            val strikes = signals.count { it.kind == com.cardforge.game.BoardSignalKind.STRIKE }
            val hits = sfx.count { it.endsWith("ask ATTACK_HIT") }
            val kinds = signals.map { it.kind }.toSet()
            notes += "--- checks"
            notes += "STRIKE signals: $strikes, ATTACK_HIT requests: $hits"
            notes += "kinds seen: $kinds"
            notes += "defender still on the field: ${cpu.monsterZones.any { it === guardian }}"
            notes += "searched card in hand: ${me.hand.size} cards; state.signals left: ${s.signals.size}; busy=${c.busy}"
            check(hits == strikes) { "当たる音の数（$hits）が STRIKE の数（$strikes）と違う" }
            for (k in listOf("SET", "FLIPPED", "NEGATED", "STRIKE", "ADDED_TO_HAND")) {
                check(kinds.any { it.name == k }) { "$k が出ていない: $kinds" }
            }
            check(s.signals.isEmpty() && !c.busy) { "演出か操作が止まったまま（残り ${s.signals.size}、busy=${c.busy}）" }
            println("$name ok: strikes=$strikes hits=$hits kinds=${kinds.size}")
        }
        s.listener = null
        note(name, notes)
    }

    /**
     * 問い合わせの欄が出ているときに、端末の「戻る」を押す。欄の外（盤面）を押しても何も答えない。
     * やめられる選択は「やめる」、選ばなくてよい応答は「発動しない」、はい／いいえは「いいえ」になる。
     * 選ばないと進めない問い合わせ（手札の上限）では、戻るを押しても何も起きない。
     */
    private fun backPresses(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = false)
        val s = c.state
        val me = s.players[0]
        val foe = s.players[1]
        foe.hand.clear()
        val trap = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "待ち伏せ", kind = CardKind.TRAP,
                effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
            )
        ).also { it.faceDown = true; it.setOnTurn = 1 }
        foe.spellTrapZones[2] = trap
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
        val scout = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "引く斥候", kind = CardKind.MONSTER, level = 3, atk = 1000, def = 1000,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            conditions = listOf(EventCondition(event = GameEventType.SUMMONED, selfOnly = true)),
                            actions = listOf(DrawAction(PlayerRef.SELF, 1))
                        )
                    )
                )
            )
        )
        me.hand.add(0, scout)
        me.hand.add(0, spell)
        val notes = mutableListOf<String>()

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = noHandover) }) {
            advance(1800)

            // --- やめられるコストの選択：戻る＝やめる ---
            check(ui { c.act { activateCard(spell, me) } }) { "activation refused" }
            waitFor("コスト：") { exists("やめる") }
            val cost = c.pendingPrompt as? DuelPrompt.CardSelection
            check(cost != null && cost.cancellable) { "コストの選択が出ていない" }
            // 欄の外（相手の欄のあたり）を押しても、答えにならない。
            tapAt(wDp / 2f, 110f)
            check(c.pendingPrompt === cost) { "欄の外を押しただけで答えてしまった" }
            check(back()) { "戻るを受ける画面が無い" }
            shot("0-cost-back")
            notes += "コストの選択で戻る: 残った問い合わせ=${c.pendingPrompt?.message} お知らせ=${c.toasts.map { it.text }}"
            check(c.pendingPrompt == null && me.hand.any { it === spell }) { "戻るで、やめにならなかった" }
            advance(2600)

            // --- 選ばなくてよい応答：戻る＝発動しない ---
            check(ui { c.act { normalSummon(scout, me, asSet = false) } }) { "summon refused" }
            waitFor("応答") { exists("発動しない") }
            val response = c.pendingPrompt as? DuelPrompt.CardSelection
            check(response != null && response.info.purpose == PromptPurpose.RESPONSE) { "応答の問い合わせが出ていない" }
            tapAt(wDp / 2f, 110f)
            check(c.pendingPrompt === response) { "欄の外を押しただけで答えてしまった" }
            back()
            advance(600)
            notes += "応答で戻る: 罠は伏せたまま=${trap.faceDown} 次の問い合わせ=${c.pendingPrompt?.message}"
            check(trap.faceDown) { "戻るで応答してしまった" }

            // --- はい／いいえ：欄の外では答えず、戻る＝いいえ ---
            waitFor("誘発効果の確認") { exists("いいえ") }
            val confirm = c.pendingPrompt as? DuelPrompt.Confirm
            check(confirm != null && confirm.info.purpose == PromptPurpose.OPTIONAL_TRIGGER) { "誘発効果の確認が出ていない" }
            val handBefore = me.hand.size
            tapAt(wDp / 2f, 110f)
            shot("1-confirm-after-outside-tap")
            check(c.pendingPrompt === confirm) { "欄の外を押しただけで「いいえ」と答えてしまった" }
            back()
            advance(600)
            notes += "確認で戻る: 残った問い合わせ=${c.pendingPrompt?.message} 手札 $handBefore → ${me.hand.size}"
            check(c.pendingPrompt == null && me.hand.size == handBefore) { "戻るで「いいえ」にならなかった" }

            // --- 問い合わせが無いとき：戻る＝メニュー（いきなりは抜けない）。メニューの「キャンセル」で元に戻る ---
            advance(2000)
            back()
            shot("2-menu")
            check(exists("デュエルのメニュー") && exists("降参する")) { "戻るでメニューが出ない" }
            tapNow("キャンセル")
            advance(300)
            check(!exists("デュエルのメニュー")) { "キャンセルでメニューが閉じない" }
            notes += "問い合わせの無いときの戻る: メニューが出て、キャンセルで閉じた"
            println("$name ok")
        }
        note(name, notes)
    }

    /**
     * 応答まわりの問い合わせ。
     * 「〜できる」誘発効果の確認に効果の文が添えられること、相手の攻撃への応答に
     * 「何に対するものか」のデータが付いていること、「このターンは応答しない」で
     * 同じターンの次の問い合わせが出なくなることを確かめる。2人対戦（1台）で動かす。
     */
    private fun responsePrompts(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = false)
        val s = c.state
        val me = s.players[0]
        val foe = s.players[1]
        foe.hand.clear()
        // 相手の伏せカードを、いつでも応答できる罠（1枚ドロー）に差し替える。
        val trap = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "待ち伏せ", kind = CardKind.TRAP,
                effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
            )
        ).also { it.faceDown = true; it.setOnTurn = 1 }
        foe.spellTrapZones[2] = trap
        // 召喚されたときに「1枚ドローできる」モンスター。
        val scout = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "引く斥候", kind = CardKind.MONSTER, level = 3, atk = 1000, def = 1000,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            conditions = listOf(EventCondition(event = GameEventType.SUMMONED, selfOnly = true)),
                            actions = listOf(DrawAction(PlayerRef.SELF, 1))
                        )
                    )
                )
            )
        )
        me.hand.add(0, scout)
        val notes = mutableListOf<String>()

        // ここで見るのは問い合わせの中身。端末の受け渡しは切っておく（受け渡しは duel-handover で見る）。
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = noHandover) }) {
            advance(1800)

            // --- 召喚 → 相手への応答の問い合わせ → 自分の「〜できる」効果の確認 ---
            ui { c.act { normalSummon(scout, me, asSet = false) } }
            waitFor("応答") { exists("発動しない") }
            val response = c.pendingPrompt as? DuelPrompt.CardSelection
            check(response != null && response.info.purpose == PromptPurpose.RESPONSE) { "召喚への応答の問い合わせが出ていない" }
            val t = response.info.trigger
            notes += "応答の問い合わせ: 相手=${s.players[response.playerIndex].name} 文面=${response.message}"
            notes += "  データ: 種類=${t?.kind} した人=${t?.playerIndex} カード=${t?.card?.card?.name} 対象=${t?.target?.card?.name} 要約=${t?.summary}"
            // 応答の欄：だれへの問い合わせか、何に対するものか、応答できるカード、「このターンは応答しない」。
            check(exists("相手の行動への応答") && exists("待ち伏せ") && exists("このターンは応答しない")) {
                "応答の欄に、目的・候補・「このターンは応答しない」のどれかが出ていない"
            }
            shot("0-response-to-summon")
            declineResponse()
            waitFor("誘発効果の確認") { exists("いいえ") }

            val confirm = c.pendingPrompt as? DuelPrompt.Confirm
            check(confirm != null && confirm.info.purpose == PromptPurpose.OPTIONAL_TRIGGER) { "誘発効果の確認が出ていない" }
            notes += "確認: ${confirm.message} / 効果の文=${confirm.info.optionTexts} / きっかけ=${confirm.info.trigger?.summary}"
            check(exists("ドローする")) { "確認に効果の文が出ていない" }
            shot("1-optional-trigger")
            tapNow("いいえ")
            advance(900)
            check(!c.busy) { "召喚の処理が終わっていない" }

            // --- 攻撃 → 応答の問い合わせ →「このターンは応答しない」 ---
            ui { s.phase = Phase.BATTLE }
            val attacker = me.monsterZones[1]!!
            val defender = foe.monsterZones[1]!!
            advance(2600)
            ui { c.act { declareAttack(attacker, defender) } }
            waitFor("攻撃への応答") { exists("発動しない") }
            val onAttack = c.pendingPrompt as? DuelPrompt.CardSelection
            check(onAttack != null && onAttack.info.purpose == PromptPurpose.RESPONSE) { "攻撃への応答の問い合わせが出ていない" }
            val a = onAttack.info.trigger
            notes += "攻撃への応答: 種類=${a?.kind} 攻撃するカード=${a?.card?.card?.name} 攻撃されるカード=${a?.target?.card?.name} 直接攻撃=${a?.directAttack}"
            check(a?.target === defender) { "攻撃されるモンスターが伝わっていない" }
            // 文面は「〇〇の攻撃」までなので、欄にだれが攻撃されるのかが出ていること。
            check(exists("攻撃の相手：「${defender.card.name}」")) { "攻撃されるモンスターが欄に出ていない" }
            shot("2-response-to-attack")

            tapNow("このターンは応答しない")
            advance(200)
            check(c.skipsResponses(1)) { "「このターンは応答しない」のボタンが効かない" }
            // 戦闘で破壊された「機械騎士アルマ」の効果や、それを受けた手札の「〜できる」効果の確認が
            // 出ることがある（手札は毎回ちがう）。応答の問い合わせでなければ断って先へ進める。
            var settle = 0
            while (settle++ < 60) {
                advance(200)
                val p = c.pendingPrompt ?: if (c.busy) continue else break
                check(p.info.purpose != PromptPurpose.RESPONSE) { "「このターンは応答しない」のあとに、また応答を聞かれた" }
                notes += "  応答ではない問い合わせ: ${p.message}（${p.info.purpose}）"
                when (p) {
                    is DuelPrompt.Confirm -> ui { c.resolveConfirm(false, p) }
                    is DuelPrompt.Options -> ui { c.resolveOption(0, p) }
                    is DuelPrompt.CardSelection ->
                        ui { c.resolveSelection(if (p.min == 0) emptyList() else p.candidates.take(p.min), p) }
                }
            }
            advance(3000)
            check(!c.busy && c.skipsResponses(1)) { "攻撃の処理が終わっていない" }
            val lifeAfterFirst = foe.life
            notes += "「このターンは応答しない」のあと: 相手LP=${foe.life} 罠は伏せたまま=${trap.faceDown}"

            // 同じターンの次の攻撃では、もう聞かれない（相手の伏せモンスターへ攻撃する）。
            val second = me.monsterZones[0]!!
            val hidden = foe.monsterZones[3]!!
            val logFrom = s.log.size
            ui { c.act { declareAttack(second, hidden) } }
            // 応答は聞かれない。カードの「〜できる」効果の確認など、ほかの問い合わせは出てよい
            // （手札は毎回ちがうので、出ることも出ないこともある）。断って先へ進める。
            var guard = 0
            while (c.busy && guard++ < 60) {
                advance(200)
                val p = c.pendingPrompt ?: continue
                check(p.info.purpose != PromptPurpose.RESPONSE) { "同じターンなのに、また応答を聞かれた" }
                notes += "  応答ではない問い合わせ: ${p.message}（${p.info.purpose}）"
                when (p) {
                    is DuelPrompt.Confirm -> ui { c.resolveConfirm(false, p) }
                    is DuelPrompt.Options -> ui { c.resolveOption(0, p) }
                    is DuelPrompt.CardSelection ->
                        ui { c.resolveSelection(if (p.min == 0) emptyList() else p.candidates.take(p.min), p) }
                }
            }
            advance(3000)
            check(second.hasAttacked && !hidden.faceDown) { "2回目の攻撃が行われていない" }
            notes += "次の攻撃: 問い合わせなし（相手LP ${lifeAfterFirst} → ${foe.life}）"
            s.log.drop(logFrom).forEach { notes += "  ログ: $it" }
            shot("3-no-more-questions")
            println("$name ok: foeLife=${foe.life} skips=${c.skipsResponses(1)}")
        }
        note(name, notes)
    }

    /**
     * 2人で1台（端末の受け渡し）の厳しい窓（決定 D3）では、相手は応答できるカードが無くても応答の窓が来る
     * （レビュー b6 の F8-5：覆いが応答できるときだけ出ると、伏せたカードが応答できる罠だと分かった）。窓は候補の無い
     * カードの選択として出る（画面の覆いはまだ無いので、ここでは問い合わせの見た目だけを確かめる）。
     */
    private fun emptyWindow(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = false)
        val s = c.state
        val me = s.players[0]
        val foe = s.players[1]
        // 相手の伏せカードは、応答できない魔法（同じ文の罠なら応答できる）。相手の手札は見えない。
        foe.spellTrapZones[2] = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "伏せた魔法", kind = CardKind.SPELL,
                effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
            )
        ).also { it.faceDown = true; it.setOnTurn = 1; it.ownerIndex = 1 }
        val recruit = CardInstance(
            newId(), CardDef(id = newId(), name = "新兵", kind = CardKind.MONSTER, level = 3, atk = 1000, def = 1000)
        ).also { it.ownerIndex = 0 }
        me.hand.add(0, recruit)
        val notes = mutableListOf<String>()
        // 選べるものの無い窓は「厳しい受け渡し」のときだけ出る（決定 D3）。画面は設定から受け渡しを入れる。
        val strict = com.cardforge.data.AppSettings(hotseatHandover = true, hotseatStrictWindows = true)

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = strict) }) {
            advance(1800)
            check(c.waitingFor == 0 && exists("あなた に端末を渡してください")) { "$name: 始めの覆いが出ていない" }
            takePhone()
            advance(300)
            ui { c.act { normalSummon(recruit, me, asSet = false) } }
            var guard = 0
            while (c.pendingPrompt == null && guard++ < 40) advance(100)
            val window = c.pendingPrompt as? DuelPrompt.CardSelection
            check(window != null && window.info.purpose == PromptPurpose.RESPONSE && window.playerIndex == 1) {
                "$name: 応答の窓が出ていない: ${c.pendingPrompt}"
            }
            notes += "応答の窓: 宛先=${s.players[window.playerIndex].name} 候補=${window.candidates.size} 待っている人=${c.waitingFor}"
            check(c.waitingFor == 1) { "$name: 相手に渡すのを待っていない" }
            waitFor("相手への覆い") { exists("CPU に端末を渡してください") }
            check(!exists("進む")) { "$name: 覆いの上に問い合わせが出ている" }
            takePhone()
            waitFor("空の窓") { exists("進む") }
            shot("0-empty-response-window")
            check(exists("ここで選べるカードはありません。") && exists("このターンは応答しない")) { "$name: 空の窓の中身が違う" }
            tapNow("進む")
            guard = 0
            while (c.busy && guard++ < 40) advance(100)
            notes += "発動しないで進んだ: 処理中=${c.busy} 待っている人=${c.waitingFor}"
            println("$name ok: waiting=${c.waitingFor}")
        }
        note(name, notes)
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
            advance(1500)
            ui { c.act { activateCard(twoFaced, me) } }
            waitFor("効果の選択") { exists("やめる") }
            val which = c.pendingPrompt as? DuelPrompt.Options
            check(which != null && which.cancellable) { "効果の選択が、やめられる形で出ていない" }
            notes += "問い合わせ: ${which.message} / 対象=${which.subject?.card?.name} / やめられる=${which.cancellable}"
            which.options.forEachIndexed { i, label -> notes += "  $label → ${which.textOf(i)}" }
            check(exists("二つの顔") && exists("ドロー") && exists("やめる")) { "カード名・効果の文・「やめる」のどれかが出ていない" }
            shot("0-which-effect")

            tapNow("やめる")
            advance(300)
            check(c.pendingPrompt == null && !c.busy) { "やめたあとも処理が残っている" }
            check(me.hand.size == handBefore && cpu.life == 8000) { "1つ目か2つ目が勝手に処理されている" }
            check(s.log.toList() == logBefore) { "ログに何か残っている" }
            notes += "やめたあと: 手札${me.hand.size}枚 相手LP${cpu.life} ログの増減なし"
            shot("1-effect-choice-cancelled")

            // --- 「1つを選ぶ」効果（発動したあとなので、やめられない） ---
            advance(2600)
            ui { c.act { activateCard(either, me) } }
            waitFor("場合分けの選択") { exists("2つ目の効果") }
            val branch = c.pendingPrompt as? DuelPrompt.Options
            check(branch != null && !branch.cancellable) { "場合分けの選択が出ていない" }
            notes += "問い合わせ: ${branch.message} / 対象=${branch.subject?.card?.name} / やめられる=${branch.cancellable}"
            branch.options.forEachIndexed { i, label -> notes += "  $label → ${branch.textOf(i)}" }
            check(!exists("やめる")) { "やめられない選択に「やめる」が出ている" }
            shot("2-choose-one")

            // 閉じようとしても、勝手に1つ目が選ばれない。
            check(!ui { c.cancelPrompt(branch) } && c.pendingPrompt === branch) { "閉じる操作で問い合わせが消えた" }
            // 端末の「戻る」でも、やめられない選択には答えない。
            back()
            check(c.pendingPrompt === branch) { "戻るで、やめられない選択に答えてしまった" }
            tapNow("2つ目の効果")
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
            advance(1800)
            val handBefore = me.hand.toList()
            val logBefore = s.log.toList()
            val lifeBefore = me.life
            shot("0-board")

            // --- 発動のコスト ---
            ui { c.act { activateCard(spell, me) } }
            waitFor("コストの選択") { exists("やめる") }
            val cost = c.pendingPrompt as? DuelPrompt.CardSelection
            check(cost != null && cost.cancellable) { "コストの選択が、やめられる形で出ていない" }
            check(exists("やめる")) { "「やめる」が出ていない" }
            notes += "コストの問い合わせ: ${cost.message} / 目的=${cost.info.purpose} / やめられる=${cost.cancellable}"
            // 1枚だけ選ぶ問い合わせでは、別の候補を押すと選び直しになる（外してから選び直さなくてよい）。
            val (firstName, secondName) = cost.candidates.map { it.card.name }.distinct().take(2)
            tapLast(firstName)
            tapLast(secondName)
            advance(200)
            check(exists("選択 1 / 1")) { "選び直しになっていない" }
            shot("1-cost-selection")

            tapNow("やめる")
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
            ui { c.act { normalSummon(big, me, asSet = false) } }
            waitFor("リリースの選択") { exists("やめる") }
            val tribute = c.pendingPrompt as? DuelPrompt.CardSelection
            check(tribute != null && tribute.cancellable) { "リリースの選択が、やめられる形で出ていない" }
            notes += "リリースの問い合わせ: ${tribute.message} / 目的=${tribute.info.purpose} / やめられる=${tribute.cancellable}"
            shot("3-tribute-selection")

            tapNow("やめる")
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
        // ここで見るのは2回押しの扱い。「ターン終了」の前の確認は切っておく（確認は duel-endturn で見る）。
        // 2人対戦の方は、端末の受け渡しも切っておく（受け渡しは duel-handover で見る）。
        val noConfirm = com.cardforge.data.AppSettings(confirmEndTurn = false, hotseatHandover = false)
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = noConfirm) }) {
            advance(1800)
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

    /**
     * CPU の1ターンの長さを、設定の「演出の速さ」3段階で計る（AiPacing と DuelFx.caughtUp）。
     *
     * 3つの速さで、同じ手札・同じデッキの同じターンを通す（[cpuTurnTimeline] と同じ並び）。前はデッキを毎回
     * シャッフルしたままだったので、速さごとに CPU の手が違い、「標準」と「速い」が同じ長さになることがあった
     * （手数の少ない標準と、手数の多い速い、を比べていた）。速さの効き方は、同じターンでないと比べられない。
     * 50ms 刻みで、問い合わせには 200ms おいて答えるので、長さはおおよそ。細かい時刻表は duel-cpu-turn。
     */
    private fun cpuPace(name: String) {
        val notes = mutableListOf<String>()
        for (speed in com.cardforge.data.FxSpeed.entries) {
            val repo = freshRepository()
            val c = stagedDuel(repo, versusAi = true)
            stack(c, 0, listOf("岩石の門番", "先読みの書", "宵の帰還", "警告の妖精", "知識の巻物"))
            stack(c, 1, listOf("アララギの巫女", "知識の巻物", "累なる怨嗟", "宵の帰還", "機械騎士ヴェル"))
            repeat(2) { c.state.players[1].graveyard.add(cardOf(repo, "岩石の門番", owner = 1)) }
            val settings = com.cardforge.data.AppSettings(confirmEndTurn = false, fxSpeed = speed)
            val scene = "$name-${speed.name.lowercase()}"
            sceneAt(scene, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}, settings = settings) }) {
                advance(600)
                val logFrom = c.state.log.size
                tap("ターン終了")
                var elapsed = 0L
                var guard = 0
                while ((c.state.turnPlayerIndex != 0 || c.busy) && !c.state.finished && guard++ < 900) {
                    advance(50)
                    elapsed += 50
                    if (c.pendingPrompt != null) {
                        advance(200)
                        elapsed += 200
                        when {
                            exists("発動しない") -> declineResponse()
                            exists("いいえ") -> tapNow("いいえ")
                        }
                    }
                }
                check(c.state.turnPlayerIndex == 0 && !c.busy) { "$scene: CPU のターンが終わらない" }
                shot("0-back-to-me")
                val moves = c.state.log.drop(logFrom).count { it.contains("CPU") }
                notes += "${speed.label}（×${speed.factor}）: ターン終了から自分の番まで ${elapsed}ms、CPU の行のログ $moves 行"
                println("$scene ok: ${elapsed}ms")
            }
        }
        note(name, notes)
    }

    /**
     * 「ターン終了」の前の確認（duel-ux-07）。まだ攻撃できるモンスターがいれば、共通の確認ダイアログで聞く。
     * 「キャンセル」ならターンはそのまま、「終了する」でターンが終わる。攻撃できるモンスターがいなければ聞かずに終わる。
     */
    private fun endTurnConfirm(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val notes = mutableListOf<String>()
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(600)
            val check = ui { c.engine.endTurnCheck(s.players[0]) }
            notes += "確認の文: ${check.sentence}（攻撃できる: ${check.attackers.map { it.card.name }}、通常召喚: ${check.canNormalSummon}）"
            tap("ターン終了")
            advance(400)
            shot("1-confirm")
            check(exists("ターンを終了しますか？")) { "確認が出ない" }
            check(s.turn == 3) { "確認の前にターンが進んだ" }

            tap("キャンセル")
            advance(400)
            check(!exists("ターンを終了しますか？") && s.turn == 3 && s.phase == Phase.MAIN1) { "キャンセルでターンが動いた" }
            notes += "キャンセル: ターン${s.turn} ${s.phase.label}のまま"

            tap("ターン終了")
            advance(400)
            tap("終了する")
            advance(400)
            check(s.turn == 4) { "「終了する」でターンが終わらない: ターン${s.turn}" }
            notes += "終了する: ターン${s.turn}（${s.turnPlayer.name}のターン）"
            waitForMyTurn(c)

            // 攻撃できるモンスターがいなければ（バトルフェイズのあと）、聞かずに終わる。
            ui { s.phase = Phase.MAIN2 }
            advance(400)
            val turn = s.turn
            val quiet = ui { c.engine.endTurnCheck(s.players[0]) }
            tap("ターン終了")
            advance(200)
            shot("2-no-confirm")
            check(!exists("ターンを終了しますか？")) { "攻撃できるモンスターがいないのに確認が出た" }
            check(s.turn == turn + 1) { "確認なしでターンが終わらない" }
            notes += "メインフェイズ2: 確認なしでターン${turn}→${s.turn}（文: ${quiet.sentence}）"
            println("$name ok")
        }
        note(name, notes)
    }

    /** 端末の受け渡しを使わない設定。2人対戦の場面で、受け渡し以外のことを見るときに使う。 */
    private val noHandover = com.cardforge.data.AppSettings(hotseatHandover = false)

    /** [ready] が成り立つまで時間を進める（最大8秒）。成り立たなければ、[what] を書いて止める。 */
    private fun Scene.waitFor(what: String, ready: () -> Boolean) {
        var guard = 0
        while (!ready()) {
            if (guard++ > 80) error("waited 8 s for: $what")
            advance(100)
        }
        advance(300)
    }

    /** 端末を渡す覆いの「受け取りました」を押す（演出が終わってボタンが押せるようになるのを待つ）。 */
    private fun Scene.takePhone() {
        var guard = 0
        while (exists("に端末を渡してください")) {
            if (guard++ > 80) error("the hand-over cover did not go away")
            tapNow("受け取りました")
            advance(100)
        }
        advance(200)
    }

    /**
     * 応答の問い合わせの「発動しない」を押す。
     * 見出しの文にも「発動しない」が入っているので、文字で探すと見出しのほうが先に当たる。
     * ボタンは後ろにあるので、見出しに入っているときは2つ目を押す。
     */
    private fun Scene.declineResponse() {
        val inTitle = exists("発動しない場合は")
        tapNow("発動しない", if (inTitle) 1 else 0)
    }

    /** 相手の番が終わって自分の番に戻るまで時間を進める。途中の確認は断る。 */
    private fun Scene.waitForMyTurn(c: DuelController) {
        var guard = 0
        while ((c.state.turnPlayerIndex != 0 || c.busy) && !c.state.finished && guard++ < 400) {
            advance(100)
            if (c.pendingPrompt != null) {
                advance(200)
                when {
                    exists("発動しない") -> declineResponse()
                    exists("いいえ") -> tapNow("いいえ")
                }
            }
        }
        advance(1500)
    }
    // =======================================================================
    // 見た目の場面（4つの大きさ）
    // =======================================================================

    /** 名前で初期データのカードを1枚作る。 */
    private fun cardOf(repo: com.cardforge.data.LibraryRepository, name: String, owner: Int = 0): CardInstance =
        CardInstance(newId(), repo.library.cards.first { it.name == name }).also { it.ownerIndex = owner }

    /** 自分（プレイヤー0）への問い合わせに控えめに答えながら、処理が終わるまで進める。 */
    private fun Scene.settle(c: DuelController, maxMs: Long = 12_000) {
        var left = maxMs
        while (left > 0) {
            advance(100)
            left -= 100
            when (val p = c.pendingPrompt) {
                is DuelPrompt.CardSelection -> ui { c.resolveSelection(if (p.min == 0) emptyList() else p.candidates.take(p.min), p) }
                is DuelPrompt.Confirm -> ui { c.resolveConfirm(false, p) }
                is DuelPrompt.Options -> ui { c.resolveOption(0, p) }
                null -> if (!c.busy) break
            }
        }
        advance(1500)
    }

    /**
     * 盤面と、そこから開くもの（カードの欄・攻撃の相手・ログ・墓地・メニュー・カードの大きな表示・決着）の見た目。
     * 手札は8枚にして、7枚以上でも全部が見えて押せることを見る。
     */
    private fun look(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        // 手札を決まった8枚にする（場のカードと同じ名前は入れない。名前で押し分けるため）。
        me.hand.clear()
        listOf("残響の巨神", "先読みの書", "宵の帰還", "アララギの巫女", "警告の妖精", "アララギの号令", "嘆きの巫子", "知識の巻物")
            .forEach { me.hand.add(cardOf(repo, it)) }
        listOf("先読みの書", "機械騎士アルマ", "アララギの巫女").forEach { me.graveyard.add(cardOf(repo, it)) }
        // 相手は何もしない（場面の流れを毎回同じにする）。
        cpu.hand.clear()
        cpu.spellTrapZones[2] = CardInstance(newId(), CardDef(id = newId(), name = "伏せ札", kind = CardKind.TRAP))
            .also { it.faceDown = true; it.ownerIndex = 1 }
        val notes = mutableListOf<String>()

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            shot("0-board")
            dumpClickables("board")

            // 手札のカードを押す：カードの欄（召喚・セット・効果）。別のカードを押すと、欄はそのカードに替わる。
            tapNow("アララギの巫女")
            advance(400)
            check(exists("通常召喚する") && exists("自分の手札")) { "$name: no panel for the hand card" }
            shot("1-hand-monster")
            // 重なった手札の、後ろの方のカードも押せる。
            tapNow("知識の巻物")
            advance(400)
            check(exists("自分の手札") && !exists("通常召喚する")) { "$name: the panel did not switch to the other hand card" }
            tapNow("宵の帰還")
            advance(400)
            shot("2-hand-trap")
            check(exists("セットする")) { "$name: no set button for the trap" }
            // 開いているカードをもう一度押すと、欄が閉じる（欄の下の自分の場が見える）。
            tapNow("宵の帰還")
            advance(400)
            check(!exists("自分の手札")) { "$name: the panel did not close on a second tap" }
            // 盤面の何も無い所（ここでは相手の手札の行）を押しても、欄が閉じる。
            tapNow("アララギの巫女")
            advance(400)
            check(exists("自分の手札")) { "$name: the panel did not open again" }
            tapNow("手札 0")
            advance(400)
            check(!exists("自分の手札")) { "$name: the panel did not close on a tap on the empty board" }

            // 場のモンスター：攻守の内訳。
            tapNow("アララギの守護竜")
            advance(400)
            shot("3-field-monster")
            check(exists("攻撃力 3500（元々の攻撃力 2500）")) { "$name: no ATK breakdown" }
            dumpClickables("card-panel")
            // カードを大きく見る（欄のカードの絵を押す）。
            tapDesc("カードを大きく見る")
            advance(400)
            shot("4-full-card")
            tapNow("閉じる")
            advance(300)
            tapDesc("閉じる")
            advance(300)

            // 相手の表のカード：中身だけ（操作は出ない）。
            tapNow("機械騎士アルマ")
            advance(400)
            shot("5-opponent-card")
            check(exists("CPUのフィールド") && !exists("攻撃する")) { "$name: wrong panel for the opponent's card" }
            tapDesc("閉じる")
            advance(300)

            // バトルフェイズ：攻撃できるモンスターを押すと、そのまま攻撃の相手選びになる。相手ごとに結果の見通しが出る。
            tapNow("次のフェイズ")
            advance(1200)
            check(s.phase == Phase.BATTLE) { "$name: not in the battle phase (${s.phase})" }
            tapNow("アララギの守護竜")
            advance(400)
            shot("6-attack-targets")
            check(exists("攻撃する相手を選ぶ") && exists("裏側のモンスターなので、結果は分からない。")) { "$name: wrong attack panel" }
            dumpClickables("attack-panel")
            // 行を押して攻撃する。
            tapLast("機械騎士アルマ")
            settle(c)
            notes += "攻撃のあと: 相手LP=${cpu.life} アルマは墓地=${cpu.graveyard.any { it.card.name == "機械騎士アルマ" }}"
            shot("7-after-attack")

            // ログ（ターンごとの見出し、種類、カードの絵）。
            tapDesc("デュエルログ")
            advance(600)
            shot("8-log")
            check(exists("デュエルログ")) { "$name: no log sheet" }
            // 開いたときに見えるのは、いちばん新しい数行。攻撃の行は、低い画面では、その上に少し送った所にある。
            if (!exists("攻撃")) {
                // ゆっくり短く（勢いよく下へなぞると、シートごと閉じる）。
                swipe(size.w / 2f, size.h * 0.5f, size.w / 2f, size.h * 0.5f + 120f, ms = 800)
                advance(600)
            }
            check(exists("攻撃")) { "$name: the attack is not in the log" }
            tapNow("閉じる")
            advance(600)

            // 墓地の中身。
            tapNow("墓地", 1)
            advance(600)
            shot("9-graveyard")
            check(exists("あなたの墓地")) { "$name: graveyard sheet did not open" }
            tapNow("閉じる")
            advance(600)

            // メニュー。
            tapDesc("メニュー")
            advance(400)
            shot("10-menu")
            check(exists("デュエルのメニュー") && exists("降参する") && exists("デュエルを中断して戻ります")) { "$name: wrong menu" }
            tapNow("降参する")
            advance(400)
            shot("11-concede-confirm")
            tapNow("降参する")
            waitFor("決着の画面") { exists("もう一度") }
            advance(1500)
            shot("12-result")
            check(exists("敗北") && exists("あなたが降参した。")) { "$name: wrong result screen" }
            tapNow("盤面を見る")
            advance(400)
            shot("13-result-peek")
            check(exists("結果に戻る")) { "$name: no way back to the result while peeking" }
            println("$name ok")
        }
        note(name, notes)
    }

    /**
     * 問い合わせの欄の見た目：はい／いいえ（誘発効果）、選択肢、相手の行動への応答、見えない候補のあるカードの選択、
     * たたんだ欄、手札の上限（9枚から3枚）。2人対戦（受け渡しなし）で動かして、相手への問い合わせも同じ画面で見る。
     */
    private fun promptLooks(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = false)
        val s = c.state
        val me = s.players[0]
        val foe = s.players[1]
        foe.hand.clear()
        foe.spellTrapZones[2] = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "待ち伏せ", kind = CardKind.TRAP,
                effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
            )
        ).also { it.faceDown = true; it.setOnTurn = 1; it.ownerIndex = 1 }
        val scout = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "引く斥候", kind = CardKind.MONSTER, level = 3, atk = 1000, def = 1000,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            conditions = listOf(EventCondition(event = GameEventType.SUMMONED, selfOnly = true)),
                            actions = listOf(DrawAction(PlayerRef.SELF, 1))
                        )
                    )
                )
            )
        ).also { it.ownerIndex = 0 }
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
        ).also { it.ownerIndex = 0; it.summonedOnTurn = 1 }
        val breaker = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "砕きの術", kind = CardKind.SPELL,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            actions = listOf(
                                com.cardforge.model.DestroyAction(
                                    com.cardforge.model.CardScope(who = PlayerRef.OPPONENT, zone = com.cardforge.model.ZoneType.FIELD)
                                )
                            )
                        )
                    )
                )
            )
        ).also { it.ownerIndex = 0 }
        me.monsterZones[0] = twoFaced
        me.hand.clear()
        me.hand.add(scout)
        me.hand.add(breaker)
        listOf("先読みの書", "宵の帰還", "アララギの巫女", "警告の妖精", "アララギの号令", "嘆きの巫子", "知識の巻物", "残響の巨神")
            .forEach { me.hand.add(cardOf(repo, it)) }
        val quiet = com.cardforge.data.AppSettings(hotseatHandover = false, confirmEndTurn = false)

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = quiet) }) {
            advance(1800)

            // --- 選択肢（どの効果を発動するか。やめられる） ---
            check(ui { c.act { activateCard(twoFaced, me) } }) { "$name: activation refused" }
            waitFor("効果の選択") { exists("やめる") }
            shot("0-options")
            dumpClickables("options")
            tapNow("やめる")
            advance(2600)

            // --- 召喚 → 相手の応答 → 自分の誘発効果の確認 ---
            check(ui { c.act { normalSummon(scout, me, asSet = false) } }) { "$name: summon refused" }
            waitFor("応答") { exists("このターンは応答しない") }
            shot("1-response")
            dumpClickables("response")
            // たたむと、欄の下の盤面が見える。もう一度押すと開く。
            tapDesc("盤面を見る")
            advance(300)
            shot("2-response-collapsed")
            check(!exists("このターンは応答しない")) { "$name: buttons still there when collapsed" }
            tapDesc("欄を開く")
            advance(300)
            check(exists("このターンは応答しない")) { "$name: the panel did not expand" }
            tapNow("発動しない")
            waitFor("誘発効果の確認") { exists("いいえ") }
            shot("3-confirm")
            dumpClickables("confirm")
            tapNow("はい")
            settle(c)

            // --- 見えない候補のあるカードの選択（相手の場のカードを1枚破壊） ---
            check(ui { c.act { activateCard(breaker, me) } }) { "$name: activation refused" }
            // 相手の応答（待ち伏せ）は断る。
            waitFor("応答") { exists("発動しない") }
            tapNow("発動しない")
            waitFor("対象の選択") { exists("決定") }
            shot("4-select-hidden")
            dumpClickables("select")
            val pick = c.pendingPrompt as DuelPrompt.CardSelection
            check(pick.candidates.count { pick.isHidden(it) } == 2 && exists("CPUの裏側のカード") && !exists("待ち伏せ")) {
                "$name: hidden candidates shown wrongly"
            }
            // 欄をたたんで、盤面のカードを押しても選べる（相手の表のモンスター）。開くと、選んだ数が入っている。
            tapDesc("盤面を見る")
            advance(300)
            tapNow("機械騎士アルマ")
            advance(200)
            shot("5-select-on-board")
            tapDesc("欄を開く")
            advance(300)
            check(exists("選択 1 / 1")) { "$name: cannot pick by tapping the board card" }
            // 欄の候補をもう一度押すと外れ、また押すと選ばれる。
            tapLast("機械騎士アルマ")
            advance(200)
            check(exists("選択 0 / 1")) { "$name: the pick was not removed" }
            tapLast("機械騎士アルマ")
            advance(200)
            shot("5-select-picked")
            tapNow("決定")
            settle(c)
            check(foe.monsterZones[1] == null) { "$name: the picked card was not destroyed" }

            // --- 手札の上限（選ばないと進めない。戻るでも答えにならない） ---
            check(ui { c.act { endTurnImmediately() } }) { "$name: end turn refused" }
            waitFor("手札の上限") { exists("手札の上限") }
            val discard = c.pendingPrompt as DuelPrompt.CardSelection
            shot("6-hand-limit")
            dumpClickables("hand-limit")
            check(!exists("やめる") && !exists("発動しない") && !exists("選ばない")) { "$name: the discard prompt has an escape button" }
            ui { androidx.activity.compose.BackPresses.press() }
            advance(300)
            check(c.pendingPrompt === discard) { "$name: Back answered the discard prompt" }
            // 候補は、並んでいる場所で押す（名前で押すと、同じ名前の候補が2枚あるときに、片方を選んで外してしまう）。
            val tiles = candidateTiles(name)
            check(tiles.size >= discard.min) { "$name: only ${tiles.size} candidate tiles on screen, need ${discard.min}" }
            tiles.take(discard.min).forEach { tapAt(it.cx, it.cy) }
            advance(200)
            shot("7-hand-limit-picked")
            check(exists("選択 ${discard.min} / ${discard.max}")) { "$name: wrong pick count" }
            // 候補を下へ送っても、「選択 n / m」は欄の見出しの下に残る（前は一覧の先頭の行で、送ると画面の外へ出た）。
            val first = tiles.first()
            swipe(first.cx, first.cy + first.h * 0.3f, first.cx, first.cy - first.h * 1.2f)
            advance(1200)
            shot("8-hand-limit-scrolled")
            check(exists("選択 ${discard.min} / ${discard.max}")) { "$name: the pick count left the screen when the candidates were scrolled" }
            tapNow("決定")
            settle(c)
            check(s.turnPlayerIndex == 1) { "$name: the turn did not pass" }
            println("$name ok")
        }
    }

    // =======================================================================
    // 降参
    // =======================================================================

    /**
     * 降参（must 1）。AI 戦：メニュー →「降参する」→ 確認 → 敗北の画面（理由は「あなたが降参した」）→「盤面を見る」→
     * 「結果に戻る」→「もう一度」。2人対戦（受け渡しあり）：端末を持っている人が降参する。渡している途中は降参を出さない。
     */
    private fun surrender(name: String, size: Size) {
        val notes = mutableListOf<String>()
        run {
            val repo = freshRepository()
            val c = stagedDuel(repo, versusAi = true)
            var rematches = 0
            var exits = 0
            sceneAt("$name-cpu", size.w, size.h, size.font, content = {
                DuelTable(c, repo.library.master, onExit = { exits++ }, onRematch = { rematches++ })
            }) {
                advance(1800)
                check(back()) { "戻るを受ける画面が無い" }
                shot("0-menu")
                check(exists("デュエルのメニュー") && exits == 0) { "戻るでいきなり抜けた、またはメニューが出ない" }
                tapNow("降参する")
                advance(400)
                shot("1-confirm")
                check(exists("降参しますか？") && exists("このデュエルはあなたの負けになります。")) { "降参の確認が違う" }
                check(!c.state.finished) { "確認の前に降参した" }
                // 確認の「キャンセル」では降参しない。
                tapNow("キャンセル")
                advance(300)
                check(!c.state.finished && !exists("降参しますか？")) { "キャンセルで降参した" }
                tapDesc("メニュー")
                advance(300)
                tapNow("降参する")
                advance(300)
                tapNow("降参する")
                waitFor("決着の画面") { exists("もう一度") }
                advance(1500)
                shot("2-result")
                val outcome = c.state.outcome
                notes += "AI 戦: 決着=${c.state.finished} 勝者=${c.state.winnerIndex} 降参した人=${outcome?.concededBy} 理由=${outcome?.text}"
                check(c.state.finished && outcome?.concededBy == 0 && c.state.winnerIndex == 1) { "降参で決着していない" }
                check(exists("敗北") && exists("あなたが降参した。")) { "決着の画面に負けと理由が出ていない" }
                tapNow("盤面を見る")
                advance(400)
                shot("3-peek")
                tapNow("結果に戻る")
                advance(400)
                tapNow("もう一度")
                advance(200)
                check(rematches == 1 && exits == 0) { "「もう一度」が呼ばれていない" }
                notes += "AI 戦: 盤面を見る → 結果に戻る → もう一度（$rematches 回）"
            }
        }
        run {
            val repo = freshRepository()
            val deck = repo.library.decks.first()
            val c = DuelController(repo.library, com.cardforge.ui.DuelConfig(deck.id, deck.id, "1P", "2P", false, firstPlayer = 0))
            val settings = com.cardforge.data.AppSettings(confirmEndTurn = false)
            sceneAt("$name-2p", size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = settings) }) {
                advance(1800)
                // 始めの覆い。だれも端末を持っていない間は、メニューに降参が無い。
                check(exists("1P に端末を渡してください")) { "始めの覆いが出ていない" }
                back()
                check(exists("デュエルのメニュー") && !exists("降参する")) { "渡している途中に降参が出ている" }
                shot("0-menu-while-passing")
                tapNow("キャンセル")
                advance(300)
                takePhone()
                tapNow("ターン終了")
                waitFor("2P への覆い") { exists("2P に端末を渡してください") }
                takePhone()
                advance(1500)
                // 2P が端末を持っている。降参するのは 2P。
                tapDesc("メニュー")
                advance(300)
                tapNow("降参する")
                advance(300)
                shot("1-confirm")
                check(exists("このデュエルは2Pの負けになります。")) { "降参する人が、端末を持っている人になっていない" }
                tapNow("降参する")
                waitFor("決着の画面") { exists("もう一度") }
                advance(1500)
                shot("2-result")
                val outcome = c.state.outcome
                notes += "2人対戦: 勝者=${c.state.winnerIndex} 降参した人=${outcome?.concededBy} 理由=${outcome?.text}"
                check(outcome?.concededBy == 1 && c.state.winnerIndex == 0) { "端末を持っている人（2P）の降参になっていない" }
                check(exists("1Pの勝利") && exists("2Pが降参した。")) { "決着の画面が違う" }
            }
        }
        note(name, notes)
        println("$name ok")
    }

    // =======================================================================
    // できない理由・攻撃の見通し・攻守の内訳
    // =======================================================================

    /**
     * must 4・5。押したカードの欄に、できない操作とその理由（エンジンの whyCannot… の文）が出ること。
     * 攻撃の相手ごとに、エンジンの previewAttack の文が出ること（裏側の相手は「分からない」）。
     * その見通しどおりの結果になること。攻守の内訳（statBreakdown）と掛かっている効果（statusOf）が出ること。
     */
    private fun whyNot(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        cpu.hand.clear()
        cpu.spellTrapZones[2] = null
        me.hand.clear()
        listOf("アララギの巫女", "先読みの書", "宵の帰還", "残響の巨神").forEach { me.hand.add(cardOf(repo, it)) }
        // このターンは、もう通常召喚した。
        me.normalSummonsUsed = 1
        val dragon = me.monsterZones[1]!!
        val gate = me.monsterZones[2]!!
        val vel = me.monsterZones[3]!!
        // 守護竜に、このターンの間だけの耐性を付けておく（掛かっている効果の一覧を見るため）。
        dragon.turnProtections.add(com.cardforge.model.ProtectionKind.BATTLE_DESTRUCTION)
        vel.summonedOnTurn = 3
        val alma = cpu.monsterZones[1]!!
        val hiddenGuard = cpu.monsterZones[3]!!
        val notes = mutableListOf<String>()

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            fun reason(text: String?) = text ?: "（できる）"

            // --- 手札のモンスター：召喚できない理由 ---
            val miko = me.hand[0]
            val summon = ui { c.engine.whyCannotNormalSummon(miko, me) }
            tapNow("アララギの巫女")
            advance(400)
            shot("0-hand-monster")
            notes += "手札のモンスター: 通常召喚 → ${reason(summon?.text)}"
            check(summon != null && exists(summon.text) && exists("いまはできないこと")) { "summon reason missing" }
            check(exists("召喚 済み")) { "own panel does not show the used normal summon" }

            // --- 手札の罠：発動は「自分から使うものではない」、セットはできる ---
            val trap = me.hand[2]
            val activate = ui { c.engine.activationRefusal(trap, me) }
            tapNow("宵の帰還")
            advance(400)
            shot("1-hand-trap")
            notes += "手札の罠: 発動 → ${reason(activate?.text)}（${activate?.kind}）"
            check(activate != null && exists(activate.text) && exists("セットする")) { "trap: reason or set button missing" }
            tapDesc("閉じる")
            advance(300)

            // --- 場のモンスター（メインフェイズ）：攻撃できない理由、攻守の内訳、掛かっている効果 ---
            val attack = ui { c.engine.whyCannotStartAttack(dragon) }
            val parts = ui { c.engine.statBreakdown(dragon, com.cardforge.model.StatKind.ATK, me) }!!
            val status = ui { c.engine.statusOf(dragon, me) }.filter { it.kind != com.cardforge.game.StatusKind.STAT }
            tapNow("アララギの守護竜")
            advance(400)
            shot("2-field-monster")
            notes += "場のモンスター: 攻撃 → ${reason(attack?.text)}"
            notes += "  内訳: ${parts.headline} / ${parts.parts.map { it.text }}"
            notes += "  掛かっている効果: ${status.map { it.sentence }}"
            check(attack != null && exists(attack.text)) { "attack reason missing" }
            check(exists(parts.headline) && parts.parts.all { exists(it.text) }) { "ATK breakdown missing" }
            check(status.isNotEmpty() && status.all { exists(it.sentence) }) { "status lines missing: ${status.size}" }
            tapDesc("閉じる")
            advance(300)

            // --- 裏側の自分のモンスター（セットしたターン）：表にできない理由 ---
            val flip = ui { c.engine.whyCannotFlipSummon(vel, me) }
            tapNow("機械騎士ヴェル")
            advance(400)
            shot("3-face-down-monster")
            notes += "裏側のモンスター: 反転召喚 → ${reason(flip?.text)}"
            check(flip != null && exists(flip.text) && exists("反転召喚する")) { "flip: reason missing" }
            tapDesc("閉じる")
            advance(300)

            // --- 守備表示のモンスター：攻撃表示にできる（ボタン）、攻撃はできない（理由） ---
            val gateAttack = ui { c.engine.whyCannotStartAttack(gate) }
            tapNow("岩石の門番")
            advance(400)
            shot("4-defense-monster")
            notes += "守備表示のモンスター: 攻撃 → ${reason(gateAttack?.text)}、表示形式 → ${reason(ui { c.engine.whyCannotChangePosition(gate, me) }?.text)}"
            check(exists("攻撃表示にする") && gateAttack != null && exists(gateAttack.text)) { "wrong panel for the defense monster" }
            tapDesc("閉じる")
            advance(300)

            // --- バトルフェイズ：攻撃の相手ごとの見通し ---
            tapNow("次のフェイズ")
            advance(1200)
            check(s.phase == Phase.BATTLE) { "not in the battle phase" }
            val onAlma = ui { c.engine.previewAttack(dragon, alma, 0) }
            val onHidden = ui { c.engine.previewAttack(dragon, hiddenGuard, 0) }
            tapNow("アララギの守護竜")
            advance(400)
            shot("5-attack-preview")
            notes += "攻撃の見通し: アルマ → ${onAlma.text} / 裏側 → ${onHidden.text}"
            check(exists(onAlma.text) && exists(onHidden.text)) { "attack previews missing" }
            check(onHidden is com.cardforge.game.AttackPreview.Unknown && !exists(hiddenGuard.card.name) && exists("CPUの裏側のカード")) {
                "the face-down target shows a name or a result"
            }
            // 盤面の相手を押しても攻撃できる（小さい画面では欄の下に隠れるので、欄の行を押す）。結果は見通しどおり。
            val lifeBefore = cpu.life
            if (size.suffix.isEmpty()) tapNow("機械騎士アルマ") else tapLast("機械騎士アルマ")
            settle(c)
            shot("6-after-attack")
            val battle = (onAlma as com.cardforge.game.AttackPreview.Battle).result
            notes += "結果: 相手LP $lifeBefore → ${cpu.life}（見通しのダメージ ${battle.damage}）、アルマは場に${if (cpu.monsterZones[1] == null) "いない" else "いる"}"
            check(lifeBefore - cpu.life == battle.damage && (cpu.monsterZones[1] == null) == battle.destroyed.any { it === alma }) {
                "the attack result differs from the preview"
            }
            // 攻撃したモンスターは、もう攻撃できない（理由が替わる）。
            val again = ui { c.engine.whyCannotStartAttack(dragon) }
            tapNow("アララギの守護竜")
            advance(400)
            notes += "攻撃のあと: 攻撃 → ${reason(again?.text)}"
            check(again != null && exists(again.text)) { "reason after attacking missing" }
            shot("7-attacked")
            println("$name ok")
        }
        note(name, notes)
    }
    // =======================================================================
    // 2人で1台：端末の受け渡し（must 2）
    // =======================================================================

    /**
     * どのカードも、だれの何枚目かが名前で分かるようにする（「岩石の門番・1P07」）。
     * 画面に出ている名前から「いま、どのカードが見えているか」を1枚ずつ調べるため（同じ名前のカードが何枚もあると、
     * 見えてよい1枚と、見えてはいけない1枚の区別が付かない）。デュエルを始める前（だれも何も見ていない間）に呼ぶ。
     */
    private fun uniqueNames(c: DuelController) {
        for (player in c.state.players) {
            var n = 0
            for (zone in listOf(player.deck, player.hand)) {
                for (i in zone.indices) {
                    val old = zone[i]
                    n++
                    zone[i] = CardInstance(old.uid, old.card.copy(name = "${old.card.name}・${player.name}%02d".format(n)))
                        .also { it.ownerIndex = old.ownerIndex }
                }
            }
        }
    }

    /**
     * いま画面に出ている文字の中の、[viewer] が知ってはいけないカードの名前（決定14）。空なら漏れていない。
     * [viewer] が null なら「だれも端末を持っていない」（渡している途中）：2人とも知ってよいカードの名前だけが許される。
     *
     * 調べるのは、手札・デッキ・場のカードのうち、エンジンの決まり（Visibility.kt）でその人が知ってはいけないもの。
     * ただし、ログに名前が出たことのあるカードは除く（ログは2人とも読める記録で、そこに出た名前は、公開されていた
     * ときに2人とも知ったもの。手札に戻ったあとも、字幕やログにその名前が残るのは漏れではない）。
     * [uniqueNames] で名前を1枚ずつ別にしてあるので、名前が出ていれば、そのカード自身が出ている。
     */
    private fun Scene.leaks(c: DuelController, viewer: Int?): List<String> {
        val forbidden = ui {
            val s = c.state
            val logged = s.log.joinToString("\n")
            s.players
                .flatMap { p -> p.hand + p.deck + p.monsterZones.filterNotNull() + p.spellTrapZones.filterNotNull() }
                .filter { card -> if (viewer == null) !s.isPublic(card) else !s.mayKnow(card, viewer) }
                .map { it.card.name }
                .filter { it !in logged }
        }
        if (forbidden.isEmpty()) return emptyList()
        // 文字だけでなく、読み上げ用の説明（カードの絵は名前を説明に持つ）も調べる。
        val texts = dumpTexts() + runCatching { nodesAround("").flatMap { it.spoken() } }.getOrDefault(emptyList())
        return forbidden.filter { name -> texts.any { it.contains(name) } }
    }

    /** 端末を渡す覆いが出ているか。 */
    private fun Scene.coverUp(): Boolean = exists("に端末を渡してください")

    /** いま画面を見ている人：覆いが出ていれば「だれも」（null）、そうでなければ端末を持っている人。 */
    private fun Scene.viewerNow(c: DuelController): Int? = if (coverUp()) null else c.holder

    /** 見てはいけないカードが画面に出ていないことを確かめ、確かめた回数を数える。 */
    private class LeakWatch(val scene: String) {
        var checks = 0
        var underCover = 0
        fun check(s: Scene, c: DuelController, where: String, leaksOf: Scene.(DuelController, Int?) -> List<String>, viewer: Int?) {
            val found = s.leaksOf(c, viewer)
            checks++
            if (viewer == null) underCover++
            if (found.isNotEmpty()) {
                runCatching { s.shot("leak") }
                error("$scene: hidden cards on screen at [$where] for viewer $viewer: $found")
            }
        }
    }

    /**
     * 端末の受け渡し（must 2）の振る舞い。[strict] が真なら「厳しい受け渡し」（相手が何も発動できなくても渡す）。
     *
     * - 始まりは覆い。覆いの間は、どちらの手札も伏せたカードも画面に無い。画面を触っても進まず、進むのはボタンだけ。
     * - 受け取った人の手札だけが表で出る。相手の手札と伏せたカードは出ない。相手あてのお知らせも出ない。
     * - 相手に問い合わせ（応答）が出ると、覆いになる。問い合わせは、受け取った人にだけ出る。
     * - ターンが替わると覆いになり、直前の出来事（ログ）が出る。
     * - メニューの「応答の機会ごとに、必ず渡す」で、厳しさを切り替えられる。
     */
    private fun handover(name: String, strict: Boolean) {
        val repo = freshRepository()
        val deck = repo.library.decks.first()
        val c = DuelController(repo.library, com.cardforge.ui.DuelConfig(deck.id, deck.id, "1P", "2P", false, firstPlayer = 0))
        uniqueNames(c)
        val s = c.state
        val p1 = s.players[0]
        val p2 = s.players[1]
        // 2P は、相手の召喚に応答できる罠を伏せている。1P の手札には、すぐ出せるモンスターを入れておく。
        val trap = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "待ち伏せ・2P罠", kind = CardKind.TRAP,
                effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
            )
        ).also { it.faceDown = true; it.setOnTurn = 0; it.ownerIndex = 1 }
        if (!strict) p2.spellTrapZones[2] = trap
        val recruit = CardInstance(
            newId(), CardDef(id = newId(), name = "新兵・1P", kind = CardKind.MONSTER, level = 3, atk = 1000, def = 1000)
        ).also { it.ownerIndex = 0 }
        p1.hand.add(0, recruit)
        val settingsState = androidx.compose.runtime.mutableStateOf(
            com.cardforge.data.AppSettings(confirmEndTurn = false, hotseatHandover = true, hotseatStrictWindows = strict)
        )
        val notes = mutableListOf<String>()
        val watch = LeakWatch(name)

        sceneAt(name, 400, 860, 1f, content = {
            DuelTable(
                c, repo.library.master, {}, {},
                settings = settingsState.value,
                onChangeSettings = { change -> settingsState.value = change(settingsState.value) }
            )
        }) {
            fun look(where: String) = watch.check(this, c, where, { cc, v -> leaks(cc, v) }, viewerNow(c))
            // いまの手札の名前（手札は動くので、確かめるたびに取り直す）。
            fun hand1() = p1.hand.map { it.card.name }
            fun hand2() = p2.hand.map { it.card.name }

            // --- 始まり：覆い。どちらの手札も出ていない ---
            advance(300)
            look("first frames")
            check(coverUp() && c.waitingFor == 0 && c.holder == null) { "no cover at the start" }
            check((hand1() + hand2()).none { exists(it) }) { "a hand is on screen under the first cover" }
            shot("0-start-cover")
            // 画面を触っても進まない。演出が済むまではボタンも押せない。
            tapAt(200f, 300f)
            tapAt(200f, 700f)
            check(coverUp() && c.holder == null) { "a stray tap confirmed the hand-over" }
            takePhone()
            check(c.holder == 0 && !coverUp()) { "1P did not get the phone" }
            advance(600)
            look("1P holds")
            check(hand1().all { exists(it) }) { "1P does not see the own hand" }
            check(hand2().none { exists(it) } && !exists(trap.card.name)) { "1P sees 2P's hand or set card" }
            shot("1-1p-holds")

            // --- 相手あてのお知らせは、相手が端末を持つまで出さない ---
            ui { c.toast("2Pだけへのお知らせ", 1) }
            ui { c.toast("1Pへのお知らせ", 0) }
            advance(300)
            check(exists("1Pへのお知らせ") && !exists("2Pだけへのお知らせ")) { "a notice for 2P is shown to 1P" }
            notes += "notice for 2P while 1P holds the phone: shown=${exists("2Pだけへのお知らせ")}; notice for 1P: shown=${exists("1Pへのお知らせ")}"
            advance(3200)

            // --- 1P が召喚 → 2P の応答の窓 → 覆い → 2P にだけ問い合わせ ---
            tapNow(recruit.card.name)
            waitFor("card panel") { exists("通常召喚する") }
            tapNow("通常召喚する")
            var guard = 0
            while (c.waitingFor != 1 && guard++ < 60) advance(100)
            check(c.waitingFor == 1) { "no window for 2P after the summon (strict=$strict): prompt=${c.pendingPrompt?.message}" }
            // 覆いは、召喚の演出がひと区切りついてから出る。それまでは、1P の画面のまま（問い合わせは出ない）。
            look("after the summon, before the cover")
            check(!exists("発動しない") && !exists("進む")) { "2P's prompt is shown while 1P holds the phone" }
            waitFor("cover for 2P") { coverUp() }
            look("cover for 2P")
            check((hand1() + hand2()).none { exists(it) } && !exists(trap.card.name)) { "cards on screen under the cover" }
            check(!exists("発動しない") && !exists("進む")) { "the prompt is shown over the cover" }
            shot("2-cover-for-2p")
            takePhone()
            check(c.holder == 1) { "2P did not get the phone" }
            waitFor("2P's prompt") { exists(if (strict) "進む" else "発動しない") }
            look("2P answers")
            check(hand2().all { exists(it) } && hand1().none { exists(it) }) { "2P sees the wrong hand" }
            check(exists("2Pだけへのお知らせ")) { "the notice for 2P did not wait for 2P" }
            notes += "notice for 2P once 2P holds the phone: shown=${exists("2Pだけへのお知らせ")}"
            if (strict) {
                check(exists("ここで選べるカードはありません。")) { "strict: the empty window looks wrong" }
                shot("3-2p-empty-window")
                tapNow("進む")
            } else {
                check(exists(trap.card.name)) { "2P does not see the own trap among the candidates" }
                shot("3-2p-response")
                tapNow("発動しない")
            }
            // --- 答えたあとは、手番の 1P に戻す ---
            guard = 0
            while (c.waitingFor != 0 && guard++ < 80) {
                advance(100)
                // 厳しい受け渡しでは、同じ操作の中で 2P にもう一度窓が来ることがある（召喚の出来事ごとの窓）。
                if (c.holder == 1 && c.waitingFor == null && exists("進む")) tapNow("進む")
            }
            check(c.waitingFor == 0) { "the phone does not go back to 1P: holder=${c.holder} waiting=${c.waitingFor} prompt=${c.pendingPrompt?.message}" }
            waitFor("cover for 1P") { coverUp() }
            look("cover back to 1P")
            takePhone()
            advance(600)
            look("1P again")
            check(hand2().none { exists(it) }) { "1P sees 2P's hand after the hand-over" }

            // --- ログは、端末を持っている人に見せてよいカードだけ ---
            tapDesc("デュエルログ")
            advance(600)
            look("log sheet for 1P")
            shot("4-log-1p")
            tapNow("閉じる")
            advance(600)

            // --- メニュー：厳しさの切り替え ---
            tapDesc("メニュー")
            advance(400)
            check(exists(STRICT_SWITCH)) { "no strict switch in the menu" }
            shot("5-menu-switch")
            tapNow(STRICT_SWITCH)
            advance(300)
            check(c.hotseatStrictWindows == !strict) { "the switch did not change the mode" }
            tapNow(STRICT_SWITCH)
            advance(300)
            check(c.hotseatStrictWindows == strict) { "the switch did not change the mode back" }
            notes += "strict switch in the menu: toggled to ${!strict} and back to $strict"
            tapNow("キャンセル")
            advance(300)

            // --- ターン終了 → 覆い（直前の出来事つき）→ 2P のターン ---
            // 厳しい受け渡しでは、フェイズの切れ目ごとに手番でない人へ窓が来るので、覆いが何度か出る。
            // 2P が自分のターンに端末を持って、問い合わせが無くなるまで、覆いと窓を順に片付ける。
            guard = 0
            var turnCovers = 0
            while (!(s.turnPlayerIndex == 1 && c.holder == 1 && c.waitingFor == null && c.pendingPrompt == null && !c.busy)) {
                if (guard++ > 400) error("2P's turn did not start: turn=${s.turn} holder=${c.holder} waiting=${c.waitingFor} prompt=${c.pendingPrompt?.message}")
                if (!c.busy && c.waitingFor == null && c.pendingPrompt == null && s.turnPlayerIndex == 0 && c.holder == 0) tapNow("ターン終了")
                advance(100)
                look("end of turn")
                if (coverUp()) {
                    look("turn-change cover")
                    check(!exists("進む") && !exists("発動しない")) { "a prompt is shown over the cover" }
                    if (s.turnPlayerIndex == 1 && turnCovers++ == 0) {
                        check(exists("直前の出来事")) { "the cover after the turn change has no recap" }
                        shot("6-turn-change-cover")
                    }
                    takePhone()
                    advance(200)
                    look("after the turn-change cover")
                } else if (c.waitingFor == null && exists("進む")) {
                    tapNow("進む")
                }
            }
            advance(1500)
            look("2P's turn")
            check(turnCovers > 0) { "no cover at the turn change" }
            check(p2.hand.map { it.card.name }.all { exists(it) } && p1.hand.map { it.card.name }.none { exists(it) }) {
                "2P's turn: wrong hand on screen"
            }
            shot("7-2p-turn")
            notes += "covers from the end of 1P's turn until 2P could play: $turnCovers after the turn change"
            notes += "leak checks: ${watch.checks} (under the cover: ${watch.underCover}), all clean"
            println("$name ok: checks=${watch.checks}")
        }
        note(name, notes)
    }

    /** 「厳しい受け渡し」の切り替えの名前。デュエルのメニューと、設定のシートで同じ。 */
    private const val STRICT_SWITCH = "応答の機会ごとに、必ず渡す"

    /**
     * 「厳しい受け渡し」は1つの設定（7b）。デュエルのメニューの切り替えと、設定のシートの行は、どちらで切り替えても
     * もう一方に出て、動いているデュエル（コントローラ）にもすぐ効く。画面のつなぎ方は DuelScreen と同じ
     * （設定は repository.settings、書き換えは repository.updateSettings、歯車で設定のシート）。
     */
    private fun handoverSetting(name: String) {
        val repo = freshRepository()
        val deck = repo.library.decks.first()
        val c = DuelController(repo.library, com.cardforge.ui.DuelConfig(deck.id, deck.id, "1P", "2P", false, firstPlayer = 0))
        repo.updateSettings { it.copy(confirmEndTurn = false, hotseatHandover = true, hotseatStrictWindows = false) }
        val notes = mutableListOf<String>()
        sceneAt(name, 360, 640, 1.3f, content = {
            val showSettings = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            DuelTable(
                c, repo.library.master, {}, {},
                settings = repo.settings,
                onOpenSettings = { showSettings.value = true },
                onChangeSettings = repo::updateSettings
            )
            if (showSettings.value) com.cardforge.ui.SettingsSheet(repo, onDismiss = { showSettings.value = false })
        }) {
            fun both(expected: Boolean, where: String) {
                check(repo.settings.hotseatStrictWindows == expected) { "$name: $where: the stored setting is ${repo.settings.hotseatStrictWindows}" }
                check(c.hotseatStrictWindows == expected) { "$name: $where: the running duel has ${c.hotseatStrictWindows}" }
                notes += "$where: setting=${repo.settings.hotseatStrictWindows} duel=${c.hotseatStrictWindows}"
            }
            advance(300)
            takePhone()
            advance(600)
            both(false, "start")

            // 1) メニューで入れる → 設定のシートの行も入になっている。
            tapDesc("メニュー")
            advance(400)
            check(exists(STRICT_SWITCH)) { "$name: no strict switch in the menu" }
            shot("0-menu-off")
            tapNow(STRICT_SWITCH)
            advance(300)
            both(true, "switched on in the duel menu")
            shot("1-menu-on")
            tapNow("キャンセル")
            advance(400)
            tapDesc("設定")
            advance(800)
            // 設定のシートは下まで長く、行は見える所に来るまで置かれない。出てくるまで送ってから押す。
            var swipes = 0
            while (!exists(STRICT_SWITCH) && swipes++ < 10) {
                swipe(wDp / 2f, hDp * 0.8f, wDp / 2f, hDp * 0.35f)
                advance(1200)
            }
            check(exists(STRICT_SWITCH)) { "$name: no strict row in the settings sheet" }
            // 行の全体が画面に入るよう、もうひと送りしてから撮る。
            swipe(wDp / 2f, hDp * 0.8f, wDp / 2f, hDp * 0.6f)
            advance(1200)
            shot("2-settings-shows-on")
            tapNow(STRICT_SWITCH)
            advance(300)
            // 押す前の絵（入になっている）は、押したあとの値で確かめる：入だったから、押して切になった。
            both(false, "switched off in the settings sheet")
            shot("2b-settings-off")
            // 2) 設定のシートで入れる → メニューの切り替えも入になっている。
            tapNow(STRICT_SWITCH)
            advance(300)
            both(true, "switched on in the settings sheet")
            shot("3-settings-on")
            // シートの外（上に残っている幕）を押して閉じる。
            tapAt(wDp / 2f, 24f)
            advance(900)
            check(!exists(STRICT_SWITCH)) { "$name: the settings sheet did not close" }
            tapDesc("メニュー")
            advance(400)
            shot("4-menu-shows-on")
            // メニューの切り替えを押すと切になる（＝入で出ていた）。
            tapNow(STRICT_SWITCH)
            advance(300)
            both(false, "switched off in the duel menu")
            shot("5-menu-off-again")
            tapNow("キャンセル")
            advance(300)
            println("$name ok")
        }
        note(name, notes)
    }

    /** 覆いの見た目（始まりと、ターンが替わったとき）を、4つの大きさで撮る。小さい画面でも下のボタンが押せること。 */
    private fun handoverLook(name: String, size: Size) {
        val repo = freshRepository()
        val deck = repo.library.decks.first()
        val c = DuelController(repo.library, com.cardforge.ui.DuelConfig(deck.id, deck.id, "1P", "2P", false, firstPlayer = 0))
        val settings = com.cardforge.data.AppSettings(confirmEndTurn = false)
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = settings) }) {
            advance(1800)
            shot("0-start")
            dumpClickables("cover")
            takePhone()
            advance(800)
            shot("1-board-1p")
            // 何手か動かしてから渡す（直前の出来事が何行か出る）。
            val p1 = c.state.players[0]
            val monster = ui { p1.hand.firstOrNull { c.engine.canNormalSummon(it, p1) } }
            if (monster != null) {
                ui { c.act { normalSummon(monster, p1, asSet = false) } }
                var guard = 0
                while ((c.busy || c.pendingPrompt != null) && guard++ < 80) {
                    advance(100)
                    val p = c.pendingPrompt ?: continue
                    if (coverUp()) takePhone()
                    when (p) {
                        is DuelPrompt.CardSelection -> ui { c.resolveSelection(if (p.min == 0) emptyList() else p.candidates.take(p.min), p) }
                        is DuelPrompt.Confirm -> ui { c.resolveConfirm(true, p) }
                        is DuelPrompt.Options -> ui { c.resolveOption(0, p) }
                    }
                }
            }
            advance(1500)
            if (coverUp()) takePhone()
            // 「ターン終了」は、演出が済んで押せるようになってから効く。効くまで押す。
            var presses = 0
            while (!(coverUp() && c.waitingFor == 1)) {
                if (presses++ > 60) error("$name: no cover for 2P after the end of the turn")
                if (!c.busy && c.waitingFor == null && c.state.turnPlayerIndex == 0) tapNow("ターン終了")
                advance(200)
            }
            advance(600)
            shot("2-turn-change")
            takePhone()
            advance(800)
            check(c.holder == 1) { "$name: the button on the cover could not be pressed" }
            shot("3-board-2p")
            println("$name ok")
        }
    }
    // =======================================================================
    // 1局を最後まで（must 8）
    // =======================================================================

    /**
     * デュエルを1局、始めから決着まで、画面のボタンとカードを押すだけで打つ。
     *
     * 手番の人は、毎ターン同じ手順で打つ：手札のモンスターを通常召喚 → 発動できる魔法を1枚発動 → 罠を1枚セット →
     * バトルフェイズへ進んで、攻撃できるモンスター全部で攻撃（相手は攻撃の相手の欄から選ぶ）→ ターン終了（確認が出たら
     * 「終了する」）。問い合わせには、出ている欄のボタンと候補を押して答える。2人対戦では、覆いが出るたびに
     * 「受け取りました」を押して、2人分を順に打つ（[strict] は厳しい受け渡し）。AI 戦では、相手は本物の CPU。
     *
     * 進めるたびに、画面に出ている文字の中に、見ている人が知ってはいけないカードの名前が無いことを確かめる
     * （[leaks]。覆いが出ている間は「だれも見てはいけない」として調べる）。要所で撮る：始まり、手札のカードの欄、
     * 攻撃の相手、問い合わせ、覆い、5ターンごとの盤面、決着。[maxTurns] を超えたら、手番の人がメニューから降参する。
     */
    private fun fullDuel(name: String, versusAi: Boolean, strict: Boolean = false, maxTurns: Int = 60) {
        val repo = freshRepository()
        val deck = repo.library.decks.first()
        val config = com.cardforge.ui.DuelConfig(
            deck.id, deck.id, if (versusAi) "あなた" else "1P", if (versusAi) "CPU" else "2P", versusAi, firstPlayer = 0
        )
        val c = DuelController(repo.library, config)
        if (versusAi) {
            // AI 戦の最初の手札に、リリース無しで出せるモンスターを2体入れておく（デッキのカードと入れ替える）。
            // 手札が上級モンスターばかりだと、召喚も攻撃も1度も通らないまま負けて、画面の操作を見られない。
            val me = c.state.players[0]
            fun light(card: CardInstance) = card.card.kind == CardKind.MONSTER && card.card.tributesRequired == 0
            var need = 2 - me.hand.count { light(it) }
            while (need > 0) {
                val out = me.hand.indexOfFirst { !light(it) }
                val from = me.deck.indexOfFirst { light(it) }
                if (out < 0 || from < 0) break
                val swapped = me.hand[out]
                me.hand[out] = me.deck[from]
                me.deck[from] = swapped
                need--
            }
        }
        uniqueNames(c)
        val s = c.state
        // 演出は最速（場面を短くするため）。ターン終了の前の確認は入れたまま（確認の窓も通る）。
        val settings = com.cardforge.data.AppSettings(
            fxSpeed = com.cardforge.data.FxSpeed.FASTEST, hotseatHandover = true, hotseatStrictWindows = strict
        )
        val humans = if (versusAi) listOf(0) else listOf(0, 1)
        val watch = LeakWatch(name)
        val notes = mutableListOf<String>()
        val started = System.currentTimeMillis()

        sceneAt(name, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}, settings = settings) }) {
            val rng = java.util.Random(11)
            var prompts = 0
            var fallbackAnswers = 0
            var covers = 0
            var summons = 0
            var spells = 0
            var sets = 0
            var attacks = 0
            var endTurnConfirms = 0
            val taken = mutableSetOf<String>()
            fun once(label: String) {
                if (taken.add(label)) shot(label)
            }
            fun viewer(): Int? = if (versusAi) 0 else viewerNow(c)
            fun look(where: String) = watch.check(this, c, where, { cc, v -> leaks(cc, v) }, viewer())
            fun closePanel() {
                runCatching { tapDesc("閉じる") }
                advance(100)
            }

            /** 出ている問い合わせに、欄のボタンと候補を押して答える。答えたら true。 */
            fun answer(p: DuelPrompt): Boolean {
                when (p) {
                    is DuelPrompt.Confirm -> {
                        if (!exists("はい")) return false
                        once("prompt-confirm")
                        tapNow(if (rng.nextInt(4) == 0) "いいえ" else "はい")
                    }

                    is DuelPrompt.Options -> {
                        val label = p.options[rng.nextInt(p.options.size)]
                        if (!exists(label)) return false
                        once("prompt-options")
                        tapLast(label)
                    }

                    is DuelPrompt.CardSelection -> {
                        val activation = p.info.purpose == PromptPurpose.RESPONSE ||
                            p.info.purpose == PromptPurpose.PHASE_ACTIVATION ||
                            p.info.purpose == PromptPurpose.OPTIONAL_TRIGGER
                        if (p.candidates.isEmpty()) {
                            if (!exists("進む")) return false
                            once("prompt-empty-window")
                            tapNow("進む")
                        } else {
                            if (!exists("選択 0 / ${p.max}")) return false
                            once(
                                when {
                                    activation -> "prompt-response"
                                    p.info.purpose == PromptPurpose.HAND_LIMIT -> "prompt-hand-limit"
                                    p.candidates.any { p.isHidden(it) } -> "prompt-select-hidden"
                                    else -> "prompt-select"
                                }
                            )
                            if (p.min == 0 && !p.cancellable && rng.nextInt(2) == 0) {
                                tapNow(if (activation) "発動しない" else "選ばない")
                            } else {
                                val n = maxOf(p.min, 1)
                                val seen = HashMap<String, Int>()
                                for (card in p.candidates.take(n)) {
                                    if (p.isHidden(card)) {
                                        // 見えない候補は、どれも同じ呼び名で並ぶ。同じ呼び名の何番目かで押す。
                                        val label = ui { s.hiddenLabel(card) }
                                        val k = seen.getOrDefault(label, 0)
                                        seen[label] = k + 1
                                        runCatching { tapNow(label, k) }
                                    } else {
                                        runCatching { tapLast(card.card.name) }
                                    }
                                }
                                advance(100)
                                if (exists("選択 $n / ${p.max}")) {
                                    tapNow(if (activation) "発動する" else "決定")
                                } else {
                                    // 画面から選べなかった（候補が欄の外にある、など）。数えておいて、先へ進める。
                                    fallbackAnswers++
                                    notes += "could not pick through the UI: ${p.message} (${p.candidates.size} candidates, need $n)"
                                    ui { c.resolveSelection(p.candidates.take(n), p) }
                                }
                            }
                        }
                    }
                }
                advance(100)
                if (c.pendingPrompt === p) return false
                prompts++
                return true
            }

            /** 覆いと問い合わせを片付ける。何かしたら true。 */
            fun service(): Boolean {
                if (s.finished) return false
                if (coverUp()) {
                    look("cover")
                    covers++
                    // 覆いの文字は少し遅れて浮かぶ。撮るのは出きってから。
                    if (covers == 1 || (s.turn >= 2 && "cover-later" !in taken)) advance(300)
                    if (covers == 1) once("cover-start") else if (s.turn >= 2) once("cover-later")
                    takePhone()
                    advance(200)
                    look("after the cover")
                    return true
                }
                val p = c.pendingPrompt ?: return false
                if (c.waitingFor != null) return false
                if (p.playerIndex !in humans) return false
                return answer(p)
            }

            advance(300)
            look("start")
            shot("0-start")
            var lastTurn = -1
            var stage = 0
            var tries = 0
            var spellsThisTurn = 0
            // このターン、攻撃をやめたモンスター（見通しが悪かった）。
            val heldBack = mutableSetOf<CardInstance>()
            var attacksCalledOff = 0
            var iterations = 0
            var conceded = false
            while (!s.finished && iterations++ < 40_000) {
                advance(100)
                look("turn ${s.turn}")
                if (service()) continue
                if (c.busy || c.pendingPrompt != null || c.waitingFor != null) continue
                val me = s.turnPlayerIndex
                if (me !in humans) continue
                if (!versusAi && c.holder != me) continue
                if (s.turn != lastTurn) {
                    lastTurn = s.turn
                    stage = 0
                    tries = 0
                    spellsThisTurn = 0
                    heldBack.clear()
                    advance(300)
                    if (s.turn % 5 == 0) once("turn-${s.turn}")
                    continue
                }
                val player = s.players[me]
                if (s.turn > maxTurns && !conceded) {
                    // 長引いたら、手番の人がメニューから降参する。
                    tapDesc("メニュー")
                    advance(300)
                    tapNow("降参する")
                    advance(300)
                    tapNow("降参する")
                    advance(300)
                    conceded = true
                    continue
                }
                if (tries++ > 60) {
                    // 同じ段で進まなくなったら、次の段へ（押せないボタンを押し続けない）。
                    stage = minOf(stage + 1, 5)
                    tries = 0
                }
                when (stage) {
                    0 -> {
                        val m = ui { player.hand.firstOrNull { it.card.kind == CardKind.MONSTER && c.engine.canNormalSummon(it, player) } }
                        if (m == null) {
                            stage = 1; tries = 0
                        } else {
                            tapNow(m.card.name)
                            advance(250)
                            if (exists("通常召喚する")) {
                                once("card-panel-hand")
                                tapNow("通常召喚する")
                                advance(150)
                            }
                            if (c.busy || player.hand.none { it === m }) {
                                summons++
                                stage = 1; tries = 0
                            } else closePanel()
                        }
                    }

                    1 -> {
                        val spell = if (spellsThisTurn >= 1) null
                        else ui { player.hand.firstOrNull { it.card.kind == CardKind.SPELL && c.engine.isActivatable(it, player) } }
                        if (spell == null) {
                            stage = 2; tries = 0
                        } else {
                            tapNow(spell.card.name)
                            advance(250)
                            if (exists("自分の手札")) {
                                once("card-panel-spell")
                                runCatching { tapNow("発動する") }
                                advance(150)
                            }
                            if (c.busy || player.hand.none { it === spell }) {
                                spells++
                                spellsThisTurn++
                            } else closePanel()
                        }
                    }

                    2 -> {
                        val trap = ui { player.hand.firstOrNull { it.card.kind == CardKind.TRAP && c.engine.canSetSpellTrap(it, player) } }
                        if (trap == null) {
                            stage = 3; tries = 0
                        } else {
                            tapNow(trap.card.name)
                            advance(250)
                            if (exists("自分の手札")) {
                                runCatching { tapNow("セットする") }
                                advance(150)
                            }
                            if (c.busy || player.hand.none { it === trap }) {
                                sets++
                                stage = 3; tries = 0
                            } else closePanel()
                        }
                    }

                    3 -> {
                        if (s.turn == 1 || s.phase != Phase.MAIN1) {
                            stage = 4; tries = 0
                        } else {
                            tapNow("次のフェイズ")
                            advance(300)
                        }
                    }

                    4 -> {
                        val attacker = if (s.phase != Phase.BATTLE) null
                        else ui { player.monsters.firstOrNull { it !in heldBack && c.engine.canStartAttack(it) } }
                        if (attacker == null) {
                            stage = 5; tries = 0
                        } else {
                            tapNow(attacker.card.name)
                            advance(250)
                            if (exists("攻撃する相手を選ぶ")) {
                                once("attack-panel")
                                val logged = s.logEntries.size
                                if (exists("直接攻撃")) {
                                    once("attack-direct")
                                    tapNow("直接攻撃")
                                } else {
                                    // 欄に出ている見通しを読んで決める（人が読むのと同じ文のもと）：自分のモンスターだけが
                                    // 破壊される・自分だけがダメージを受ける攻撃は、やめる。
                                    val targets = ui { c.engine.attackTargets() }
                                    val target = targets.firstOrNull { candidate ->
                                        when (val preview = ui { c.engine.previewAttack(attacker, candidate, me) }) {
                                            is com.cardforge.game.AttackPreview.Battle ->
                                                preview.result.destroyed.none { it === attacker } && preview.result.damagedPlayer != me
                                            is com.cardforge.game.AttackPreview.Unknown -> true
                                            else -> false
                                        }
                                    }
                                    if (target == null) {
                                        once("attack-called-off")
                                        heldBack += attacker
                                        attacksCalledOff++
                                        // 欄の「やめる」を押す（相手が多くて欄が高いと、帯の「やめる」は欄の下に隠れる）。
                                        tapLast("やめる")
                                        advance(150)
                                        check(!exists("攻撃する相手を選ぶ")) { "$name: 「やめる」 did not leave the attack mode" }
                                    } else if (ui { s.mayKnow(target, me) }) tapLast(target.card.name)
                                    else tapNow(ui { s.hiddenLabel(target) })
                                }
                                advance(150)
                                // 攻撃を宣言したら、ログに攻撃の行が増える（攻撃したモンスターが破壊されて場を離れても数えられる）。
                                if (s.logEntries.drop(logged).any { it.kind == com.cardforge.game.LogKind.ATTACK }) attacks++
                            } else closePanel()
                        }
                    }

                    else -> {
                        tapNow("ターン終了")
                        advance(200)
                        if (exists("ターンを終了しますか？")) {
                            endTurnConfirms++
                            once("endturn-confirm")
                            tapNow("終了する")
                            advance(100)
                        }
                    }
                }
            }
            check(s.finished) { "the duel did not finish: turn ${s.turn}, stage $stage, busy=${c.busy}, prompt=${c.pendingPrompt?.message}" }
            waitFor("result") { exists("もう一度") }
            advance(1200)
            look("result")
            shot("9-result")
            // 決着の画面から、ログ（ターンごとの見出し）と最後の盤面を見る。
            tapNow("ログを見る")
            advance(700)
            look("log after the result")
            check(exists("デュエルログ") && exists("ターン${s.turn}：")) { "the log sheet has no header for the last turn" }
            shot("9-result-log")
            tapNow("閉じる")
            advance(700)
            tapNow("盤面を見る")
            advance(400)
            look("board after the result")
            shot("9-result-board")
            val outcome = s.outcome
            notes += "finished on turn ${s.turn}: winner=${s.winnerIndex?.let { s.players[it].name }} reason=${outcome?.text} " +
                "life=${s.players.map { "${it.name} ${it.life}" }} conceded by the pilot=$conceded"
            notes += "through the UI: summons=$summons spells=$spells sets=$sets attacks=$attacks (called off after reading the preview: $attacksCalledOff) prompts answered=$prompts " +
                "(answered without the UI: $fallbackAnswers) end-turn confirmations=$endTurnConfirms hand-over covers=$covers"
            notes += "hidden-information checks: ${watch.checks} (under the cover: ${watch.underCover}), all clean"
            notes += "shots: ${taken.sorted()}"
            notes += "log lines: ${s.log.size}; wall time ${(System.currentTimeMillis() - started) / 1000}s; loop iterations $iterations"
            println("$name ok: turn=${s.turn} winner=${s.winnerIndex} covers=$covers checks=${watch.checks} fallback=$fallbackAnswers")
        }
        note(name, notes)
    }
    /**
     * 手札が多いとき（must 7）。13枚でも横に送らずに全部が見え、端のカードも重なった真ん中のカードも押して選べる。
     * 選んだカードはせり上がって手前に出る。1枚減ると、残りが詰め直される。
     */
    private fun manyCards(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val me = c.state.players[0]
        c.state.players[1].hand.clear()
        me.hand.clear()
        // 1枚ずつ名前を変えて、押したカードがどれかを欄の見出しで確かめられるようにする。
        val names = listOf(
            "残響の巨神", "先読みの書", "宵の帰還", "アララギの巫女", "警告の妖精", "アララギの号令", "嘆きの巫子",
            "知識の巻物", "巡りの祈り", "累なる怨嗟", "終わらない祝祭", "アララギの儀式", "静寂の結界"
        )
        names.forEachIndexed { i, n ->
            val def = repo.library.cards.first { it.name == n }
            me.hand.add(CardInstance(newId(), def.copy(name = "$n・${i + 1}")).also { it.ownerIndex = 0 })
        }
        val notes = mutableListOf<String>()
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            shot("0-thirteen")
            dumpClickables("hand")
            // 左端・真ん中・右端のカードを順に押す。押したカードの欄が開く（見出しがそのカードの名前）。
            // 欄を開いたまま、隣のカード（7 → 8）にも替えられる（選んだカードが隣の帯を覆わない）。
            for (i in listOf(0, 6, 7, 12, 3, 11)) {
                val target = me.hand[i].card.name
                tapHandCard(name, target)
                advance(350)
                // 欄の見出しと手札の2か所にその名前があれば、そのカードの欄が開いている。
                val opened = dumpTexts().count { it == target } >= 2
                notes += "tap on card ${i + 1} of ${me.hand.size}: panel opened for it = $opened"
                check(opened) { "$name: the tap on hand card ${i + 1} did not open its panel" }
                if (i == 6) shot("1-middle-selected")
            }
            tapDesc("閉じる")
            advance(300)
            // 1枚セットすると、残りの12枚が詰め直される。
            val trap = me.hand[2]
            tapHandCard(name, trap.card.name)
            advance(350)
            tapNow("セットする")
            advance(1500)
            check(me.hand.size == 12 && me.hand.none { it === trap }) { "$name: the trap was not set" }
            shot("2-twelve")
            notes += "after setting one card: ${me.hand.size} cards in hand"
            println("$name ok")
        }
        note(name, notes)
    }
    /**
     * 直接攻撃（duel-ux-05）。相手の場にモンスターがいないとき、攻撃の相手の欄に「直接攻撃」が見通し付きで出る。
     * その行を押しても、赤く縁取られた相手の欄（名前とライフのあたり）を押しても、直接攻撃になる。
     * 「やめる」で攻撃役を選び直せる。
     */
    private fun directAttack(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        cpu.hand.clear()
        cpu.spellTrapZones[2] = null
        cpu.monsterZones[1] = null
        cpu.monsterZones[3] = null
        // 攻撃表示のモンスターを2体にする（守護竜 3500 と、表にした門番 1800）。
        val dragon = me.monsterZones[1]!!
        val gate = me.monsterZones[2]!!
        gate.position = com.cardforge.model.Position.ATTACK
        s.phase = Phase.BATTLE
        val notes = mutableListOf<String>()

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            val preview = ui { c.engine.previewAttack(dragon, null, 0) }
            tapNow("アララギの守護竜")
            advance(400)
            shot("0-direct-offered")
            check(exists("直接攻撃") && exists(preview.text)) { "$name: no direct attack row with its preview" }
            notes += "direct attack preview: ${preview.text}"
            // 「やめる」で取り消して、別のモンスターで選び直す。
            tapNow("やめる")
            advance(300)
            check(!exists("攻撃する相手を選ぶ") && !dragon.hasAttacked) { "$name: cancel did not leave the attack mode" }
            tapNow("岩石の門番")
            advance(400)
            check(exists("攻撃する相手を選ぶ")) { "$name: the other monster did not enter the attack mode" }
            // 相手の欄（名前）を押して直接攻撃。
            val before = cpu.life
            tapNow("CPU")
            settle(c)
            notes += "tap on the opponent's panel: CPU life $before -> ${cpu.life}, attacker has attacked = ${gate.hasAttacked}"
            check(before - cpu.life == 1800 && gate.hasAttacked) { "$name: the tap on the opponent's panel did not attack directly" }
            shot("1-after-panel-tap")
            // 欄の「直接攻撃」の行を押して直接攻撃。
            tapNow("アララギの守護竜")
            advance(400)
            val mid = cpu.life
            tapLast("直接攻撃")
            settle(c)
            notes += "tap on the direct attack row: CPU life $mid -> ${cpu.life}"
            check(mid - cpu.life == 3500 && dragon.hasAttacked) { "$name: the direct attack row did not attack" }
            shot("2-after-row-tap")
            println("$name ok")
        }
        note(name, notes)
    }

    // =======================================================================
    // 演出の場面（時刻表・コマ送り）
    // =======================================================================

    /** [player] の手札とデッキを、いつも同じ並びにする。手札は [hand] の名前のカード、デッキは残りを名前の順に。 */
    private fun stack(c: DuelController, player: Int, hand: List<String>) {
        val p = c.state.players[player]
        val rest = (p.hand + p.deck).sortedBy { it.card.name }.toMutableList()
        p.hand.clear()
        p.deck.clear()
        for (name in hand) {
            val i = rest.indexOfFirst { it.card.name == name }
            if (i >= 0) p.hand.add(rest.removeAt(i))
        }
        p.deck.addAll(rest)
    }

    /**
     * CPU の1ターンを、いつも同じ手札・同じデッキで通して、演出の時刻表を残す（3つの速さ）。
     *
     * 合図が待ち行列から出たコマを「演出の始まり」として拾い、長さ（[com.cardforge.ui.DuelFx.durationOf] ÷ 速さ）を足して、
     * ターンの間に「演出が何も出ていないコマ」（問い合わせに答えている間は除く）がどれだけあるかを数える。
     * 残す数字は3つ：ターン終了を押してから自分の番になるまで、演出がすべて終わるまで、その間の何も出ていない時間。
     */
    private fun cpuTurnTimeline(name: String) {
        val notes = mutableListOf<String>()
        for (speed in com.cardforge.data.FxSpeed.entries) {
            val repo = freshRepository()
            val c = stagedDuel(repo, versusAi = true)
            val s = c.state
            stack(c, 0, listOf("岩石の門番", "先読みの書", "宵の帰還", "警告の妖精", "知識の巻物"))
            stack(c, 1, listOf("アララギの巫女", "知識の巻物", "累なる怨嗟", "宵の帰還", "機械騎士ヴェル"))
            // 相手の墓地にモンスターを2体（「累なる怨嗟」のダメージが出るように）。
            repeat(2) { s.players[1].graveyard.add(cardOf(repo, "岩石の門番", owner = 1)) }
            val settings = com.cardforge.data.AppSettings(confirmEndTurn = false, fxSpeed = speed)
            val scene = "$name-${speed.name.lowercase()}"
            val queued = LinkedHashMap<Long, com.cardforge.game.BoardSignal>()
            s.listener = object : com.cardforge.game.GameStateListener {
                override fun signalled(signal: com.cardforge.game.BoardSignal) {
                    queued[signal.id] = signal
                }
            }
            sceneAt(scene, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}, settings = settings) }) {
                advance(600)
                val logFrom = s.log.size
                queued.clear()
                tap("ターン終了")
                var now = 150L   // tap が進めた分
                val started = LinkedHashMap<Long, Long>()
                var promptMs = 0L
                var backAt = -1L
                var lastEnd = 0L
                val busyFrames = ArrayList<Long>()
                // 帯に出ているフェイズの名前が、演出を追い越さないこと。エンジンが CPU のフェイズを進めた時刻と、
                // 帯の名前が変わった時刻を比べる。
                val phaseNames = mapOf(Phase.DRAW to "ドロー", Phase.MAIN1 to "メイン1", Phase.BATTLE to "バトル", Phase.MAIN2 to "メイン2", Phase.END to "エンド")
                var enginePhase = s.phase to s.turn
                var enginePhaseAt = 0L
                var stripPhase = s.phase
                val stripNotes = ArrayList<String>()
                var guard = 0
                fun pace() = speed.factor
                fun lengthOf(kind: com.cardforge.game.BoardSignalKind) =
                    (com.cardforge.ui.DuelFx.durationOf(kind) / pace()).toLong().coerceAtLeast(com.cardforge.ui.DuelFx.MIN_DURATION_MS.toLong())
                while (guard++ < 2500) {
                    advance(16)
                    now += 16
                    val inQueue = s.signals.map { it.id }.toSet()
                    for ((id, signal) in queued) {
                        if (id !in started && id !in inQueue) {
                            started[id] = now
                            lastEnd = maxOf(lastEnd, now + lengthOf(signal.kind))
                        }
                    }
                    if (s.phase to s.turn != enginePhase) {
                        enginePhase = s.phase to s.turn
                        enginePhaseAt = now
                    }
                    if (s.turnPlayerIndex == 1 && !exists(phaseNames.getValue(stripPhase))) {
                        val shown = phaseNames.entries.firstOrNull { exists(it.value) }?.key
                        if (shown != null) {
                            stripPhase = shown
                            // 前のフェイズの演出（変わる前に始まったもの）が、まだ出ているか。新しい演出が始まっていれば、もうよい。
                            val left = started.filter { (id, at) -> at <= enginePhaseAt && now < at + lengthOf(queued.getValue(id).kind) - 48 }
                            val newer = started.any { it.value > enginePhaseAt }
                            stripNotes += "  %5d  帯が「%s」に（エンジンは %d、前の演出の残り %d）".format(now, phaseNames[shown], enginePhaseAt, left.size)
                            check(s.phase != shown || left.isEmpty() || newer || shown == Phase.MAIN1 || shown == Phase.DRAW) {
                                "$scene: the strip says ${phaseNames[shown]} while ${left.keys.map { queued.getValue(it).kind }} still plays"
                            }
                        }
                    }
                    if (c.pendingPrompt != null) {
                        // 問い合わせが画面に出たら、すぐに断る。待たされた分は、何も起きない時間に数えない。
                        promptMs += 16
                        when {
                            exists("発動しない") -> { declineResponse(); now += 150; promptMs += 150 }
                            exists("いいえ") -> { tapNow("いいえ"); now += 150; promptMs += 150 }
                        }
                    }
                    val mine = s.turnPlayerIndex == 0 && !c.busy
                    if (mine && backAt < 0) backAt = now
                    if (!mine) busyFrames += now
                    if (mine && s.signals.isEmpty() && started.size == queued.size && now >= lastEnd) break
                    if (s.finished) break
                }
                check(backAt >= 0) { "$scene: CPU のターンが終わらない" }
                shot("0-back-to-me")
                // 演出が出ていた区間。
                val spans = started.map { (id, at) -> at to at + lengthOf(queued.getValue(id).kind) }
                fun covered(t: Long) = spans.any { t >= it.first && t < it.second }
                // CPU の番の間で、演出が何も出ておらず、問い合わせも出ていなかったコマ。
                val dead = busyFrames.count { !covered(it) } * 16L - promptMs.coerceAtMost(busyFrames.count { !covered(it) } * 16L)
                val lines = s.log.drop(logFrom)
                notes += "== ${speed.label}（×${speed.factor}）"
                notes += "ターン終了から自分の番まで ${backAt}ms ／ 演出がすべて終わるまで ${lastEnd}ms ／ 何も出ていない時間 ${dead}ms（問い合わせ待ち ${promptMs}ms は除く）"
                notes += "合図 ${queued.size} 個、ログ ${lines.size} 行（CPU の行 ${lines.count { it.contains("CPU") }}）"
                for ((id, at) in started) {
                    val signal = queued.getValue(id)
                    notes += "  %5d - %5d  %-18s %s".format(at, at + lengthOf(signal.kind), signal.kind, signal.text)
                }
                notes += "-- 帯のフェイズ"
                notes += stripNotes
                if (speed == com.cardforge.data.FxSpeed.NORMAL) {
                    notes += "-- ログ"
                    notes += lines.map { "  $it" }
                }
                println("$scene ok: back=${backAt}ms end=${lastEnd}ms dead=${dead}ms signals=${queued.size}")
            }
            s.listener = null
        }
        note(name, notes)
    }

    // ---- コマ送り ----------------------------------------------------------

    /** 撮る範囲（dp）。 */
    private data class Crop(val x: Int, val y: Int, val w: Int, val h: Int)

    /**
     * [ms] ミリ秒を [step] 刻みで進めながら撮り、コマを4列×2段に並べた紙（[label]-p1.png, -p2.png …）にする。
     * 1コマずつ目で追うためのもの。コマの左上に、撮り始めからの時刻（ms）を入れる。
     */
    private fun Scene.film(
        scene: String, label: String, ms: Int, step: Int = 48, crop: Crop? = null, scale: Float = 0.5f,
        /** 1コマごとに確かめること（見えてはいけない名前が出ていないか、など）。 */
        each: (() -> Unit)? = null
    ) {
        val shots = ArrayList<Pair<Int, File>>()
        var t = 0
        while (t < ms) {
            advance(step.toLong())
            t += step
            shots += t to shot("$label-%04d".format(t))
            each?.invoke()
        }
        val c = crop ?: Crop(0, 0, wDp, hDp)
        val cellW = (c.w * density * scale).toInt()
        val cellH = (c.h * density * scale).toInt()
        val cols = 4
        val perPage = 8
        val paint = org.jetbrains.skia.Paint().apply { color = 0xFFFFFFFF.toInt() }
        val shade = org.jetbrains.skia.Paint().apply { color = 0xCC000000.toInt() }
        val font = org.jetbrains.skia.Font(null, 22f)
        shots.chunked(perPage).forEachIndexed { page, chunk ->
            val rows = (chunk.size + cols - 1) / cols
            val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(cellW * cols, cellH * rows)
            chunk.forEachIndexed { i, (at, file) ->
                val image = org.jetbrains.skia.Image.makeFromEncoded(file.readBytes())
                val x = (i % cols) * cellW
                val y = (i / cols) * cellH
                surface.canvas.drawImageRect(
                    image,
                    org.jetbrains.skia.Rect.makeXYWH(c.x * density, c.y * density, c.w * density, c.h * density),
                    org.jetbrains.skia.Rect.makeXYWH(x.toFloat(), y.toFloat(), cellW.toFloat(), cellH.toFloat())
                )
                surface.canvas.drawRect(org.jetbrains.skia.Rect.makeXYWH(x.toFloat(), y.toFloat(), 86f, 28f), shade)
                surface.canvas.drawString("$at", x + 6f, y + 22f, font, paint)
                file.delete()
            }
            val out = File(outDir, "$scene-film-$label-p${page + 1}.png")
            out.writeBytes(surface.makeImageSnapshot().encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes)
            println("film: ${out.name} (${chunk.size} frames)")
        }
    }

    /**
     * 場に並べたカードにも、1枚ずつ別の名前を付ける（[uniqueNames] は手札とデッキだけ）。
     * 場の裏側のカードと同じ名前のカードが手札にあると、名前だけでは「見えてはいけない方が出た」のかどうか分からない。
     */
    private fun uniqueFieldNames(c: DuelController) {
        for (player in c.state.players) {
            for ((tag, zone) in listOf("M" to player.monsterZones, "S" to player.spellTrapZones)) {
                for (i in zone.indices) {
                    val old = zone[i] ?: continue
                    zone[i] = CardInstance(old.uid, old.card.copy(name = "${old.card.name}・${player.name}$tag$i")).also {
                        it.ownerIndex = old.ownerIndex
                        it.position = old.position
                        it.faceDown = old.faceDown
                        it.atkMod = old.atkMod
                        it.setOnTurn = old.setOnTurn
                        it.summonedOnTurn = old.summonedOnTurn
                    }
                }
            }
        }
    }

    /** 画面が前の操作を描き終えるのを待ってから、エンジンを動かす。 */
    private fun Scene.actNow(c: DuelController, what: String, block: suspend com.cardforge.game.GameEngine.() -> Unit) {
        repeat(40) {
            if (ui { c.act(block) }) return
            advance(100)
        }
        error("$what: refused (busy=${c.busy} prompt=${c.pendingPrompt?.javaClass?.simpleName})")
    }

    /** 盤面のあたり（プレイヤーの欄から手札まで）を撮る範囲。 */
    private fun boardCrop(size: Size) = Crop(0, 48, size.w, size.h - 48)

    /**
     * 戦闘の演出：攻撃した側が勝つ（破壊とダメージ）、裏側守備の相手を攻撃（表になってから当たる）、
     * 守備で受けられる（盾の輪、自分にダメージ）、攻撃した側が負ける、直接攻撃（大ダメージ）。
     */
    private fun fxBattle(name: String, size: Size, speed: com.cardforge.data.FxSpeed = com.cardforge.data.FxSpeed.NORMAL) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        // 相手の罠は外す（攻撃を止められないように）。
        cpu.spellTrapZones[2] = null
        val dragon = me.monsterZones[1]!!
        val gate = me.monsterZones[2]!!
        val alma = cpu.monsterZones[1]!!
        val guardian = cpu.monsterZones[3]!!
        // 攻撃役を増やす：攻撃表示の門番（1800）と、もう1体の騎士（1700）。
        gate.position = com.cardforge.model.Position.ATTACK
        val knight = cardOf(repo, "機械騎士ヴェル").also { it.summonedOnTurn = 1 }
        me.monsterZones[0] = knight
        me.monsterZones[3] = null
        val second = cardOf(repo, "機械騎士アルマ", owner = 1).also { it.summonedOnTurn = 1 }
        cpu.monsterZones[0] = second
        listOf(dragon, gate, alma, guardian).forEach { it.summonedOnTurn = 1 }
        s.phase = Phase.BATTLE
        val crop = boardCrop(size)
        val settings = com.cardforge.data.AppSettings(fxSpeed = speed)
        // 速いほど、細かく撮る。
        val step = if (speed == com.cardforge.data.FxSpeed.NORMAL) 48 else 32
        val scale = { ms: Int -> (ms / speed.factor).toInt() / step * step + step }
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = settings) }) {
            advance(1800)
            shot("0-before")
            // 1) 攻撃した側が勝つ：守護竜 3500 → アルマ 2100。
            actNow(c, "win") { declareAttack(dragon, alma) }
            film(name, "1-win", scale(1400), step = step, crop = crop)
            settle(c)
            // 2) 攻撃した側が負ける：騎士 1700 → もう1体のアルマ 2100。
            actNow(c, "lose") { declareAttack(knight, second) }
            film(name, "2-lose", scale(1400), step = step, crop = crop)
            settle(c)
            // 3) 裏側守備の相手：門番 1800 → 不滅の守護者（守備 2800）。表になって、守られる。
            actNow(c, "blocked") { declareAttack(gate, guardian) }
            film(name, "3-blocked", scale(1700), step = step, crop = crop)
            settle(c)
            // 4) 直接攻撃（相手の場を空にして、守護竜をもう一度）。
            ui {
                cpu.monsterZones[0] = null
                cpu.monsterZones[3] = null
                dragon.hasAttacked = false
            }
            advance(300)
            actNow(c, "direct") { declareAttack(dragon, null) }
            film(name, "4-direct", scale(1500), step = step, crop = crop)
            settle(c)
            shot("5-after")
            println("$name ok: my LP ${me.life} cpu LP ${cpu.life}")
        }
    }

    /**
     * 当たってから破壊までに別の効果が割り込む戦闘（must 2「破壊されるモンスターは、破壊されると読める」）。
     *
     * 相手の手札に「嘆きの巫子」（戦闘ダメージを受けたときに手札から発動して回復する）を入れておき、守護竜 3500 で
     * アルマ 2100 を攻撃する。合図の並びは 命中 → ダメージ → 発動（巫子）→ 回復 → 破壊 で、破壊は当たってから
     * 1.5 秒ほどあとになる。その間、当てられたアルマには、ひびが入ったまま（無傷で立っていない）。
     */
    private fun fxWound(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        cpu.spellTrapZones[2] = null
        val dragon = me.monsterZones[1]!!
        val alma = cpu.monsterZones[1]!!
        listOf(dragon, alma).forEach { it.summonedOnTurn = 1 }
        // 相手の手札を「嘆きの巫子」1枚だけにする（割り込む効果を、いつも同じにする）。
        cpu.deck.addAll(cpu.hand)
        cpu.hand.clear()
        cpu.hand.add(cardOf(repo, "嘆きの巫子", owner = 1))
        s.phase = Phase.BATTLE
        val crop = boardCrop(size)
        val queued = ArrayList<com.cardforge.game.BoardSignalKind>()
        s.listener = object : com.cardforge.game.GameStateListener {
            override fun signalled(signal: com.cardforge.game.BoardSignal) {
                queued += signal.kind
            }
        }
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            queued.clear()
            actNow(c, "attack") { declareAttack(dragon, alma) }
            film(name, "1-hit-then-trigger", 2400, crop = crop)
            settle(c)
            shot("2-after")
            val kinds = queued.joinToString(" ") { it.name }
            println("$name: signals = $kinds")
            val strike = queued.indexOf(com.cardforge.game.BoardSignalKind.STRIKE)
            val destroyed = queued.indexOf(com.cardforge.game.BoardSignalKind.DESTROYED)
            check(strike >= 0 && destroyed > strike + 2) { "$name: nothing came between the hit and the destruction ($kinds)" }
            check(cpu.monsterZones[1] == null) { "$name: the monster was not destroyed" }
            println("$name ok")
        }
        s.listener = null
    }

    /**
     * セットと反転の演出：自分のモンスターと罠のセット、相手のセット（裏のまま。名前も表も出ない）、
     * 反転召喚、効果で裏にする。
     */
    private fun fxSetFlip(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        // 相手の手札を4枚にしておく（そこから伏せる）。
        while (cpu.hand.size < 4) cpu.hand.add(cpu.deck.removeAt(0))
        // 名前を1枚ずつ別にして、見えてはいけないカードの名前が画面に出ないことを、1コマごとに確かめる。
        uniqueNames(c)
        uniqueFieldNames(c)
        val vel = me.monsterZones[3]!!
        val monster = cardOf(repo, "岩石の門番")
        val trap = cardOf(repo, "宵の帰還")
        me.hand.add(0, trap)
        me.hand.add(0, monster)
        val crop = boardCrop(size)
        var frames = 0
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            val noLeak = {
                frames++
                val seen = leaks(c, 0)
                check(seen.isEmpty()) { "$name: hidden cards named on screen: $seen" }
            }
            advance(1800)
            actNow(c, "set monster") { normalSummon(monster, me, asSet = true) }
            film(name, "1-set-monster", 720, crop = crop, each = noLeak)
            settle(c)
            actNow(c, "set trap") { setSpellTrap(trap, me) }
            film(name, "2-set-trap", 720, crop = crop, each = noLeak)
            settle(c)
            // 相手のセット（エンジンと同じ形の合図を積む：置いたあと、名前は書かない）。
            val theirs = ui {
                // 相手の手札の2枚目を、モンスターにしておく（デッキのモンスターと入れ替える）。
                val monsterAt = cpu.deck.indexOfFirst { it.card.kind == CardKind.MONSTER }
                if (cpu.hand[1].card.kind != CardKind.MONSTER && monsterAt >= 0) {
                    val swap = cpu.hand[1]
                    cpu.hand[1] = cpu.deck[monsterAt]
                    cpu.deck[monsterAt] = swap
                }
                cpu.hand[1]
            }
            advance(300)
            ui {
                cpu.hand.remove(theirs)
                theirs.faceDown = true
                theirs.position = com.cardforge.model.Position.DEFENSE
                cpu.monsterZones[4] = theirs
                s.signal(
                    com.cardforge.game.BoardSignalKind.SET, cpu.name, card = theirs, playerIndex = 1,
                    from = com.cardforge.model.ZoneType.HAND, to = com.cardforge.model.ZoneType.MONSTER_ZONE
                )
            }
            film(name, "3-their-set", 720, crop = crop, each = noLeak)
            advance(600)
            actNow(c, "flip summon") { changePosition(vel, me) }
            film(name, "4-flip-summon", 800, crop = crop, each = noLeak)
            settle(c)
            shot("5-after")
            println("$name ok: $frames frames checked, no hidden card named")
        }
    }

    /**
     * 直前の出来事の字幕（7e）。字幕は相手の手札の行の右側に出て、手札には重ならない。長い名前は行の中で切れる。
     * 相手の手札が少ないとき・いちばん詰まるとき（12枚）、名前の無い字幕・長い名前の字幕を、4つの大きさで撮る。
     */
    private fun fxCaption(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val cpu = s.players[1]
        while (cpu.hand.size < 5) cpu.hand.add(cpu.deck.removeAt(0))
        val long = CardInstance(
            newId(),
            CardDef(id = newId(), name = "とても長い名前の決戦兵器ギガント", kind = CardKind.MONSTER, level = 4, atk = 1500, def = 1000)
        ).also {
            it.ownerIndex = 1
            it.summonedOnTurn = 1
        }
        cpu.monsterZones[0] = long
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            // 1) 相手が手札から伏せる：手札から出て行くところが、字幕に隠れない。
            ui {
                val card = cpu.hand[0]
                cpu.hand.remove(card)
                card.faceDown = true
                cpu.spellTrapZones[4] = card
                s.signal(
                    com.cardforge.game.BoardSignalKind.SET, cpu.name, card = card, playerIndex = 1,
                    from = com.cardforge.model.ZoneType.HAND, to = com.cardforge.model.ZoneType.SPELL_TRAP_ZONE
                )
            }
            advance(96)
            shot("0-set-leaving-the-hand")
            advance(200)
            shot("1-set-caption")
            check(exists("セット")) { "$name: no caption for the set" }
            advance(1800)
            // 2) 長い名前のカードの破壊：字幕は行の中で切れ、手札にも欄にも掛からない。
            ui {
                cpu.monsterZones[0] = null
                cpu.graveyard.add(long)
                s.signal(com.cardforge.game.BoardSignalKind.DESTROYED, "「${long.card.name}」", card = long, playerIndex = 1)
            }
            advance(330)
            shot("2-long-name")
            advance(1800)
            // 3) 相手の手札がいちばん詰まるとき（12枚）に、デッキから1枚加える：着く所が字幕に隠れない。
            ui { while (cpu.hand.size < 12) cpu.hand.add(cpu.deck.removeAt(0)) }
            advance(500)
            ui {
                val card = cpu.deck.removeAt(0)
                cpu.hand.add(card)
                s.signal(
                    com.cardforge.game.BoardSignalKind.ADDED_TO_HAND, "カード（デッキから）", card = card, playerIndex = 1,
                    from = com.cardforge.model.ZoneType.DECK, to = com.cardforge.model.ZoneType.HAND,
                    cardHiddenFrom = setOf(0)
                )
            }
            advance(360)
            shot("3-added-to-a-full-hand")
            advance(1500)
            println("$name ok")
        }
    }

    /** 無効の演出：攻撃を相手の罠で無効にされる（斬撃は出ない。攻撃したカードは押し戻される）。 */
    private fun fxNegate(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        cpu.spellTrapZones[2]!!.setOnTurn = 1
        val dragon = me.monsterZones[1]!!
        val alma = cpu.monsterZones[1]!!
        listOf(dragon, alma).forEach { it.summonedOnTurn = 1 }
        s.phase = Phase.BATTLE
        val crop = boardCrop(size)
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            val before = cpu.life
            actNow(c, "attack") { declareAttack(dragon, alma) }
            film(name, "1-attack", 480, crop = crop)
            film(name, "2-answer", 768, step = 96, crop = crop)
            film(name, "3-negated", 1152, crop = crop)
            settle(c)
            shot("4-after")
            check(cpu.life == before && cpu.monsterZones[1] === alma) { "$name: the attack was not negated" }

            // 発動を無効にされる：自分の魔法の発動 → 相手の罠の発動 → 無効 → その魔法は破壊される。
            // エンジンと同じ並びの合図を、エンジンと同じく「盤面を書き換えたあと」に積む（魔法も罠も、もう墓地にある）。
            val spell = cardOf(repo, "知識の巻物")
            val barrier = cardOf(repo, "静寂の結界", owner = 1).also { it.faceDown = true }
            ui {
                me.spellTrapZones[3] = spell
                cpu.spellTrapZones[0] = barrier
            }
            advance(500)
            ui {
                me.spellTrapZones[3] = null
                me.graveyard.add(spell)
                cpu.spellTrapZones[0] = null
                barrier.faceDown = false
                cpu.graveyard.add(barrier)
                val kind = com.cardforge.game.BoardSignalKind.ACTIVATED
                s.signal(kind, "「${spell.card.name}」", card = spell, playerIndex = 0)
                s.signal(kind, "「${barrier.card.name}」", card = barrier, playerIndex = 1)
                s.signal(
                    com.cardforge.game.BoardSignalKind.NEGATED, "「${spell.card.name}」の発動", card = spell, playerIndex = 0,
                    negated = com.cardforge.game.NegatedAction.ACTIVATION, by = barrier
                )
                s.signal(com.cardforge.game.BoardSignalKind.DESTROYED, "「${spell.card.name}」", card = spell, playerIndex = 0)
            }
            advance(1100)
            film(name, "5-activation-negated", 1344, crop = crop)
            advance(800)
            println("$name ok")
        }
    }

    /**
     * 手札に来る演出：自分のサーチ（表で飛ぶ）、ドロー2枚、相手の手札に加わる（裏で飛ぶ。名前は出ない）、
     * 墓地からの回収（相手も見ていたカードなので表）。
     */
    private fun fxHand(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        cpu.spellTrapZones[2] = null
        val search = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "探索の書", kind = CardKind.SPELL,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            actions = listOf(
                                com.cardforge.model.ToHandAction(
                                    com.cardforge.model.CardScope(who = PlayerRef.SELF, zone = com.cardforge.model.ZoneType.DECK)
                                )
                            )
                        )
                    )
                )
            )
        ).also { it.ownerIndex = 0 }
        val draw2 = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "二枚引きの書", kind = CardKind.SPELL,
                effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 2)))))
            )
        ).also { it.ownerIndex = 0 }
        while (cpu.hand.size < 3) cpu.hand.add(cpu.deck.removeAt(0))
        // 名前を1枚ずつ別にして、見えてはいけないカードの名前が画面に出ないことを、1コマごとに確かめる。
        uniqueNames(c)
        uniqueFieldNames(c)
        me.hand.clear()
        me.hand.addAll(listOf(search, draw2, cardOf(repo, "岩石の門番"), cardOf(repo, "宵の帰還")))
        val fallen = CardInstance(newId(), repo.library.cards.first { it.name == "アララギの巫女" }.copy(name = "アララギの巫女・墓地"))
            .also { it.ownerIndex = 1 }
        cpu.graveyard.add(fallen)
        val crop = boardCrop(size)
        var frames = 0
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            val noLeak = {
                frames++
                val seen = leaks(c, 0)
                check(seen.isEmpty()) { "$name: hidden cards named on screen: $seen" }
            }
            advance(1800)
            actNow(c, "search") { activateCard(search, me) }
            waitFor("the search prompt") { c.pendingPrompt != null }
            val pick = c.pendingPrompt as DuelPrompt.CardSelection
            ui { c.resolveSelection(listOf(pick.candidates.first()), pick) }
            film(name, "1-search", 960, crop = crop, each = noLeak)
            settle(c)
            actNow(c, "draw two") { activateCard(draw2, me) }
            advance(900)
            film(name, "2-draw-two", 860, crop = crop, each = noLeak)
            settle(c)
            // 相手がデッキから手札に加える（中身は見せない）と、墓地から回収する（相手も見ていたカード）。
            val hidden = cpu.deck[0]
            ui {
                cpu.deck.remove(hidden)
                cpu.hand.add(hidden)
                s.signal(
                    com.cardforge.game.BoardSignalKind.ADDED_TO_HAND, "カード（デッキから）", card = hidden, playerIndex = 1,
                    from = com.cardforge.model.ZoneType.DECK, to = com.cardforge.model.ZoneType.HAND,
                    cardHiddenFrom = setOf(0)
                )
            }
            film(name, "3-their-search", 720, crop = crop, each = noLeak)
            advance(400)
            ui {
                cpu.graveyard.remove(fallen)
                cpu.hand.add(fallen)
                s.signal(
                    com.cardforge.game.BoardSignalKind.ADDED_TO_HAND, "「${fallen.card.name}」（墓地から）", card = fallen, playerIndex = 1,
                    from = com.cardforge.model.ZoneType.GRAVEYARD, to = com.cardforge.model.ZoneType.HAND,
                    cardHiddenFrom = emptySet()
                )
            }
            // 墓地にあったカードは相手も見ていたので、表で飛ぶ（名前が出てよい。合図の字幕にも名前がある）。
            var shownFace = false
            film(name, "4-their-salvage", 720, crop = crop, each = {
                if (dumpTexts().any { it.contains(fallen.card.name) }) shownFace = true
            })
            check(shownFace) { "$name: the salvaged card (public) was not shown" }
            advance(600)
            shot("5-after")
            println("$name ok: $frames frames checked, no hidden card named")
        }
    }

    /**
     * 盤面のカードに出る印（G2 (a)）。攻守が上がった・下がったカード、戦闘では破壊されないカード、攻撃できないカード、
     * カウンターの乗ったカード、「自分は攻撃できない」などの決まりを持つカードを並べ、押して開く欄の「適用中」と
     * 食い違わないことを確かめる。そのあと攻守を動かして、動いた量が浮かぶところを撮る。
     */
    private fun fxStatus(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        val dragon = me.monsterZones[1]!!
        val gate = me.monsterZones[2]!!
        val alma = cpu.monsterZones[1]!!
        // 守護竜：戦闘では破壊されない＋攻撃できない＋カウンター3つ。門番：攻撃力が下がっている。
        dragon.turnProtections.add(com.cardforge.model.ProtectionKind.BATTLE_DESTRUCTION)
        dragon.attackLockedThisTurn = true
        dragon.counters["c1"] = 3
        gate.atkMod = -600
        gate.defMod = 300
        // 相手のアルマ：効果の対象にならない＋カウンター12個。相手のもう1体は、決まりを3つとも持つ。
        alma.turnProtections.add(com.cardforge.model.ProtectionKind.NOT_TARGETED)
        alma.counters["c1"] = 12
        val heavy = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "縛られた巨人", kind = CardKind.MONSTER, level = 8, atk = 123456, def = 98765,
                selfRestrictions = listOf(com.cardforge.model.RestrictionKind.CHANGE_POSITION)
            )
        ).also {
            it.ownerIndex = 1
            it.summonedOnTurn = 1
            it.turnProtections.add(com.cardforge.model.ProtectionKind.EFFECT_DESTRUCTION)
            it.attackLockedThisTurn = true
        }
        cpu.monsterZones[0] = heavy
        val notes = mutableListOf<String>()
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            shot("0-board")
            // 印と、エンジンの言う「適用中」が合っていること。
            for (card in listOf(dragon, gate, alma, heavy)) {
                val lines = ui { c.engine.statusOf(card, me) }
                val marks = com.cardforge.ui.slotStatusOf(lines)
                notes += "${card.card.name}: 印 = 耐性 ${marks?.protections}, 攻撃できない ${marks?.attackLock}, ほか ${marks?.others}"
                notes += lines.map { "    ${it.kind} ${it.sentence}" }
            }
            // 押して開く欄にも同じことが出る。
            tapNow("アララギの守護竜")
            advance(400)
            shot("1-panel")
            check(exists("戦闘では破壊されない") && exists("攻撃できない")) { "$name: the card panel does not list what the marks stand for" }
            back()
            advance(300)
            // 攻守を動かす：守護竜の攻撃力 +800、門番の守備力 −500。動いた量が浮かぶ。
            ui {
                dragon.atkMod += 800
                gate.defMod -= 500
                dragon.counters["c1"] = 4
            }
            film(name, "2-stat-float", 1056, step = 96, crop = Crop(0, size.h / 2 - 40, size.w, size.h / 2 - 60), scale = 0.75f)
            shot("3-after")
            println("$name ok")
        }
        note(name, notes)
    }

    /** CPU の1ターンを、標準の速さで、80ms 刻みのコマ送りにする。問い合わせが出たら、すぐに断る。 */
    private fun fxCpuTurn(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        stack(c, 0, listOf("岩石の門番", "先読みの書", "宵の帰還", "警告の妖精", "知識の巻物"))
        stack(c, 1, listOf("アララギの巫女", "知識の巻物", "累なる怨嗟", "宵の帰還", "機械騎士ヴェル"))
        repeat(2) { s.players[1].graveyard.add(cardOf(repo, "岩石の門番", owner = 1)) }
        val settings = com.cardforge.data.AppSettings(confirmEndTurn = false)
        val crop = boardCrop(size)
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = settings) }) {
            advance(600)
            tap("ターン終了")
            var page = 0
            var guard = 0
            while (guard++ < 40) {
                page++
                film(name, "turn-%02d".format(page), 640, step = 80, crop = crop, each = {
                    if (c.pendingPrompt != null) {
                        when {
                            exists("発動しない") -> declineResponse()
                            exists("いいえ") -> tapNow("いいえ")
                        }
                    }
                })
                if (s.turnPlayerIndex == 0 && !c.busy && s.signals.isEmpty()) break
            }
            film(name, "turn-%02d".format(page + 1), 640, step = 80, crop = crop)
            println("$name ok: $page pages")
        }
    }

    /**
     * 重い瞬間を計る。1コマ（16ms）ごとに
     *   ・組み立て直しが反映されたか（Recomposer の changeCount）
     *   ・画面のスレッドと場面のスレッドが確保したメモリ（バイト）
     *   ・1コマを進めるのにかかった時間
     * を記録する。計るのは3つ：何も起きていない盤面、場のモンスター4体の同時の破壊と手札2枚の墓地送り（カードが
     * 何枚も飛んでいる間）、2400 のダメージ（盤面が揺れ、ライフを数え下げる間）。
     * デスクトップの JVM での値で、実機の値ではない（前後を比べて傾向を見るためのもの）。
     */
    private fun fxHeavy(name: String) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        cpu.spellTrapZones[2] = null
        // 両方のモンスターゾーンを表側のモンスターで埋める。
        for (i in 0 until 5) {
            if (me.monsterZones[i] == null || me.monsterZones[i]!!.faceDown) me.monsterZones[i] = cardOf(repo, "機械騎士ヴェル")
            if (cpu.monsterZones[i] == null || cpu.monsterZones[i]!!.faceDown) cpu.monsterZones[i] = cardOf(repo, "機械騎士アルマ", owner = 1)
        }
        val notes = mutableListOf<String>()
        val bean = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        sceneAt(name, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            val testThread = Thread.currentThread().id
            fun changes(): Long = androidx.compose.runtime.Recomposer.runningRecomposers.value.sumOf { it.changeCount }

            class Sample(val recompositions: Long, val bytes: Long, val nanos: Long)
            fun measure(frames: Int): List<Sample> {
                // 画面のスレッドは、しばらく用が無いと作り直されることがあるので、計るたびに調べ直す。
                val uiThread = ui { Thread.currentThread().id }
                val out = ArrayList<Sample>()
                repeat(frames) {
                    val c0 = changes()
                    val b0 = bean.getThreadAllocatedBytes(uiThread) + bean.getThreadAllocatedBytes(testThread)
                    val t0 = System.nanoTime()
                    advance(16)
                    out += Sample(
                        changes() - c0,
                        bean.getThreadAllocatedBytes(uiThread) + bean.getThreadAllocatedBytes(testThread) - b0,
                        System.nanoTime() - t0
                    )
                }
                return out
            }
            fun report(label: String, samples: List<Sample>) {
                val bytes = samples.map { it.bytes }.sorted()
                val nanos = samples.map { it.nanos }.sorted()
                notes += "%s: %d コマ、組み立て直しが反映されたコマ %d、確保 合計 %d KB・中央 %d KB・最大 %d KB、時間 中央 %.1f ms・最大 %.1f ms".format(
                    label, samples.size, samples.count { it.recompositions > 0 },
                    bytes.sum() / 1024, bytes[bytes.size / 2] / 1024, bytes.last() / 1024,
                    nanos[nanos.size / 2] / 1e6, nanos.last() / 1e6
                )
                notes += "   コマごと（確保 KB）: " + samples.joinToString(" ") { (it.bytes / 1024).toString() }
                notes += "   コマごと（組み立て直し）: " + samples.joinToString("") { if (it.recompositions > 0) "x" else "." }
            }
            fun refill() {
                ui {
                    for (i in listOf(0, 4)) {
                        me.monsterZones[i] = cardOf(repo, "機械騎士ヴェル")
                        cpu.monsterZones[i] = cardOf(repo, "機械騎士アルマ", owner = 1)
                    }
                    while (me.hand.size < 5) me.hand.add(me.deck.removeAt(0))
                }
                advance(900)
            }
            fun destroyFour() {
                ui {
                    val victims = listOf(me.monsterZones[0]!!, me.monsterZones[4]!!, cpu.monsterZones[0]!!, cpu.monsterZones[4]!!)
                    me.monsterZones[0] = null
                    me.monsterZones[4] = null
                    cpu.monsterZones[0] = null
                    cpu.monsterZones[4] = null
                    victims.forEachIndexed { i, card ->
                        val owner = if (i < 2) 0 else 1
                        s.players[owner].graveyard.add(card)
                        s.signal(com.cardforge.game.BoardSignalKind.DESTROYED, "「${card.card.name}」", card = card, playerIndex = owner)
                    }
                    val discards = me.hand.take(2)
                    discards.forEach { card ->
                        me.hand.remove(card)
                        me.graveyard.add(card)
                        s.signal(com.cardforge.game.BoardSignalKind.SENT_TO_GRAVEYARD, "「${card.card.name}」", card = card, playerIndex = 0)
                    }
                }
            }
            fun bigHit() {
                ui {
                    me.life -= 2400
                    s.signal(com.cardforge.game.BoardSignalKind.DAMAGE, me.name, playerIndex = 0, amount = 2400, lifeBefore = me.life + 2400)
                }
            }
            // 温める（JIT と、初回だけの確保を除く）：それぞれ1度、計らずに流す。
            measure(30)
            destroyFour(); advance(2600)
            bigHit(); advance(1600)
            refill()
            measure(20)

            report("何も起きていない盤面", measure(60))
            destroyFour()
            // 演出がすべて終わるまで（前は4枚を1枚ずつ、いまは少しずつずらして重ねる。どちらも終わりまで入る長さ）。
            report("4体の破壊と手札2枚の墓地送り（始まりから 2.4 秒）", measure(150))
            advance(600)
            refill()
            destroyFour()
            advance(64)
            shot("0-heavy")
            advance(160)
            shot("1-heavy")
            advance(2400)
            measure(10)
            bigHit()
            report("2400 のダメージ（始まりから 1.3 秒）", measure(80))
            println("$name ok")
        }
        note(name, notes)
    }

    /**
     * カードが動く演出：手札からの召喚、デッキからの特殊召喚、手札に戻る、除外、場から墓地へ、デッキから墓地へ（2枚）、
     * 回復、続けて受けるダメージ（数字が重ならない）。エンジンと同じ形の合図を、盤面を書き換えたあとに積む。
     */
    private fun fxMoves(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        cpu.spellTrapZones[2] = null
        val dragon = me.monsterZones[1]!!
        val gate = me.monsterZones[2]!!
        val alma = cpu.monsterZones[1]!!
        val fresh = cardOf(repo, "岩石の門番")
        me.hand.add(2, fresh)
        val crop = boardCrop(size)
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            // 1) 手札からの通常召喚（本物のエンジン）。
            actNow(c, "summon") { normalSummon(fresh, me, asSet = false) }
            film(name, "1-summon", 864, crop = crop)
            settle(c)
            // 2) デッキからの特殊召喚（出どころの位置が無い：光の中から現れる）。
            val special = ui {
                val card = cpu.deck.first { it.card.kind == CardKind.MONSTER }
                cpu.deck.remove(card)
                cpu.monsterZones[2] = card
                s.signal(com.cardforge.game.BoardSignalKind.SUMMONED, "「${card.card.name}」", card = card, playerIndex = 1)
                card
            }
            film(name, "2-special-summon", 864, crop = crop)
            // 3) 場から手札に戻る。
            ui {
                me.monsterZones[2] = null
                me.hand.add(gate)
                s.signal(com.cardforge.game.BoardSignalKind.RETURNED, "「${gate.card.name}」（手札へ）", card = gate, playerIndex = 0, to = com.cardforge.model.ZoneType.HAND)
            }
            film(name, "3-return", 576, crop = crop)
            advance(300)
            // 4) 除外。
            ui {
                cpu.monsterZones[1] = null
                cpu.banished.add(alma)
                s.signal(com.cardforge.game.BoardSignalKind.BANISHED, "「${alma.card.name}」", card = alma, playerIndex = 1)
            }
            film(name, "4-banish", 768, crop = crop)
            advance(300)
            // 5) 場から墓地へ、続けて相手のデッキから2枚が墓地へ。
            ui {
                me.monsterZones[1] = null
                me.graveyard.add(dragon)
                s.signal(com.cardforge.game.BoardSignalKind.SENT_TO_GRAVEYARD, "「${dragon.card.name}」", card = dragon, playerIndex = 0)
                repeat(2) {
                    val card = cpu.deck.removeAt(0)
                    cpu.graveyard.add(card)
                    s.signal(com.cardforge.game.BoardSignalKind.SENT_TO_GRAVEYARD, "「${card.card.name}」", card = card, playerIndex = 1)
                }
            }
            film(name, "5-graveyard", 864, crop = crop)
            advance(300)
            // 6) 回復のあと、続けてダメージを2回。
            ui {
                me.life += 800
                s.signal(com.cardforge.game.BoardSignalKind.RECOVER, me.name, playerIndex = 0, amount = 800, lifeBefore = me.life - 800)
                cpu.life -= 800
                s.signal(com.cardforge.game.BoardSignalKind.DAMAGE, cpu.name, playerIndex = 1, amount = 800, lifeBefore = cpu.life + 800)
                cpu.life -= 1200
                s.signal(com.cardforge.game.BoardSignalKind.DAMAGE, cpu.name, playerIndex = 1, amount = 1200, lifeBefore = cpu.life + 1200)
            }
            film(name, "6-life", 1344, step = 96, crop = crop)
            advance(900)
            // 7) 消滅（場を離れたトークンなど。墓地にも手札にも行かず、その場で消える）。
            val token = ui {
                val card = CardInstance(
                    newId(), CardDef(id = newId(), name = "羊トークン", kind = CardKind.MONSTER, level = 1, atk = 0, def = 0, isToken = true)
                ).also {
                    it.ownerIndex = 0
                    it.summonedOnTurn = 1
                }
                me.monsterZones[4] = card
                card
            }
            advance(500)
            ui {
                me.monsterZones[4] = null
                s.signal(com.cardforge.game.BoardSignalKind.VANISHED, "「${token.card.name}」", card = token, playerIndex = 0)
            }
            film(name, "7-vanish", 576, crop = crop)
            advance(600)
            shot("8-after")
            println("$name ok: special=${special.card.name}")
        }
    }

    /**
     * 2人で1台。1P が攻撃を宣言し、2P に応答を聞くために端末を渡す。受け取った 2P の画面では、盤面の上下が入れ替わる。
     * 攻撃を宣言したモンスターが、入れ替わった盤面の正しい場所（上の列から、狙った相手の手前）で構えていること、
     * 「発動しない」のあと、そこから当たること、見えてはいけない名前が出ないことを確かめる。
     */
    private fun fxHandover(name: String) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = false)
        val s = c.state
        val p1 = s.players[0]
        val p2 = s.players[1]
        uniqueNames(c)
        uniqueFieldNames(c)
        val dragon = p1.monsterZones[1]!!
        val alma = p2.monsterZones[1]!!
        // 2P の伏せ罠を、このターンに使えるようにする。
        p2.spellTrapZones[2]!!.setOnTurn = 1
        listOf(dragon, alma).forEach { it.summonedOnTurn = 1 }
        s.phase = Phase.BATTLE
        val settings = com.cardforge.data.AppSettings(confirmEndTurn = false)
        var checks = 0
        sceneAt(name, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}, settings = settings) }) {
            fun noLeak(where: String) {
                checks++
                val seen = leaks(c, viewerNow(c))
                check(seen.isEmpty()) { "$name ($where): hidden cards named on screen: $seen" }
            }
            advance(1200)
            takePhone()
            advance(800)
            noLeak("1P's board")
            actNow(c, "attack") { declareAttack(dragon, alma) }
            film(name, "1-declared", 480, crop = boardCrop(lookSizes[0]), each = { noLeak("declared") })
            waitFor("the cover for 2P") { coverUp() && c.waitingFor == 1 }
            noLeak("cover for 2P")
            shot("2-cover")
            takePhone()
            advance(900)
            noLeak("2P's board")
            // 2P の画面：上下が入れ替わり、1P のモンスターが上の列から、2P のモンスター（下）の手前で構えている。
            shot("3-p2-asked")
            check(c.pendingPrompt != null) { "$name: 2P was not asked" }
            declineResponse()
            film(name, "4-strike", 960, crop = boardCrop(lookSizes[0]), each = { noLeak("strike") })
            settle(c)
            if (coverUp()) takePhone()
            advance(600)
            noLeak("back with 1P")
            shot("5-after")
            check(p2.monsterZones.none { it === alma }) { "$name: the attack did not go through" }
            println("$name ok: $checks leak checks")
        }
    }

    // ---- 演出の絵を寄りで見る ------------------------------------------------

    /**
     * いつも同じ絵になる盤面。[stagedDuel] は手札とデッキが毎回混ざり、カードの絵も毎回変わる（ID から描くので）。
     * ここでは手札・場のカードと ID を決めておき、直す前と後を、コマごとに同じ絵で比べられるようにする。
     */
    private fun fixedTable(repo: com.cardforge.data.LibraryRepository): DuelController {
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        for (p in s.players) {
            for (i in p.monsterZones.indices) p.monsterZones[i] = null
            for (i in p.spellTrapZones.indices) p.spellTrapZones[i] = null
            p.deck.addAll(p.hand)
            p.hand.clear()
        }
        listOf("嘆きの巫子", "先読みの書", "巡りの祈り", "崩落の罠").forEach { me.hand.add(fixedCard(repo, it)) }
        listOf("知識の巻物", "宵の帰還", "岩石の門番", "先読みの書").forEach { cpu.hand.add(fixedCard(repo, it, owner = 1)) }
        me.monsterZones[1] = fixedCard(repo, "アララギの守護竜")
        me.monsterZones[2] = fixedCard(repo, "岩石の門番").also { it.position = com.cardforge.model.Position.DEFENSE }
        me.spellTrapZones[1] = fixedCard(repo, "アララギの旗印")
        cpu.monsterZones[1] = fixedCard(repo, "機械騎士アルマ", owner = 1)
        cpu.monsterZones[2] = fixedCard(repo, "機械騎士ヴェル", owner = 1)
        cpu.spellTrapZones[2] = fixedCard(repo, "静寂の結界", owner = 1).also { it.faceDown = true }
        return c
    }

    private fun fixedCard(repo: com.cardforge.data.LibraryRepository, name: String, owner: Int = 0): CardInstance =
        CardInstance(newId(), repo.library.cards.first { it.name == name }.copy(id = "fixed-$name")).also {
            it.ownerIndex = owner
            it.summonedOnTurn = 1
        }

    /** 盤面の静かなときの見た目。[fixedTable] の盤面で、手札の枚数・お知らせ・字幕・ライフの桁だけを変えて撮る。 */
    private fun restingBoard(name: String, size: Size) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        val names = listOf(
            "残響の巨神", "先読みの書", "宵の帰還", "アララギの巫女", "警告の妖精", "アララギの号令", "嘆きの巫子",
            "知識の巻物", "巡りの祈り", "累なる怨嗟", "終わらない祝祭", "アララギの儀式", "静寂の結界"
        )
        fun deal(player: com.cardforge.game.PlayerState, count: Int) {
            player.hand.clear()
            names.take(count).forEach { player.hand.add(fixedCard(repo, it, owner = player.index)) }
        }
        fun caption(kind: com.cardforge.game.BoardSignalKind, text: String) = s.signal(kind, text, playerIndex = 1)
        deal(me, 5)
        deal(cpu, 5)
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            fun hands(mine: Int, theirs: Int) {
                ui {
                    deal(me, mine)
                    deal(cpu, theirs)
                }
                advance(500)
            }
            advance(1800)
            shot("0-five")
            hands(1, 0)
            shot("1-one-none")
            hands(8, 8)
            shot("2-eight")
            hands(10, 10)
            shot("3-ten")
            hands(13, 13)
            shot("4-thirteen")
            // お知らせ：短いもの、エンジンのいちばん長い決まり文句。
            hands(5, 10)
            ui { c.toast("発動をやめた。") }
            advance(400)
            shot("5-toast-short")
            advance(3200)
            ui { c.toast("その組み合わせでは、残りのコストを払えない。選び直してください。") }
            advance(400)
            shot("6-toast-long")
            advance(3200)
            ui {
                c.toast(
                    "CPUが公開：「アララギの守護竜」、「残響の巨神」、「機械騎士アルマ」、「アララギの旗印」、「アララギの儀式」"
                )
            }
            advance(400)
            shot("6b-toast-longest")
            advance(3200)
            // 字幕：1行、2行（何が・どこから）、長い名前。場に無いカードの出来事として出す（演出は字幕だけになる）。
            val kinds = com.cardforge.game.BoardSignalKind.entries.associateBy { it.name }
            ui { caption(kinds.getValue("SET"), "CPU") }
            advance(400)
            shot("7-caption-short")
            advance(2000)
            ui { caption(kinds.getValue("ADDED_TO_HAND"), "カード（墓地から）") }
            advance(400)
            shot("8-caption-from")
            check(exists("手札に加える") && exists("カード（墓地から）")) { "$name: the caption lost a part" }
            advance(2000)
            ui { caption(kinds.getValue("DESTROYED"), "「とても長い名前の決戦兵器ギガント」") }
            advance(400)
            shot("9-caption-long")
            advance(2000)
            // ライフの桁：盤面は動かない（自分の欄の上の端が同じ所にある）。
            ui {
                me.life = 12000
                cpu.life = 3200
            }
            advance(1200)
            shot("10-five-digits")
            ui {
                me.life = 123456
                cpu.life = 900
            }
            advance(1200)
            shot("11-six-digits")
            // 何も無い除外ゾーン。
            tapDesc("${me.name}の除外ゾーン")
            advance(700)
            shot("12-empty-zone")
            println("$name ok")
        }
    }

    /** 手札のカードを押してから、欄が出そろうまで。 */
    private fun panelEnters(name: String, size: Size) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val me = c.state.players[0]
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            // tapNow は押したあと時計を進めるので、ここでは押すだけにして、そのあとを1コマずつ撮る。
            node(me.hand[0].card.name).performClick()
            film(name, "1-card-panel", 256, step = 32, scale = 0.7f)
            println("$name ok")
        }
    }

    /**
     * 欄から欄へ：手札の魔法の欄で「発動する」→ コストを選ぶ欄、攻撃の相手選び → 「ほかの操作」。前の欄が消えて盤面が
     * 一瞬見え、そこへ次の欄が薄く重なってくる、というちらつきの見張り。欄の左の余白（文の無い所）の色を、1コマずつ見る。
     */
    private fun panelSwaps(name: String, size: Size) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val me = c.state.players[0]
        c.state.players[1].hand.clear()
        c.state.players[1].spellTrapZones[2] = null
        val spell = CardInstance(
            newId(),
            CardDef(
                id = "fixed-swap", name = "捨てて引く術", kind = CardKind.SPELL,
                effect = EffectText(
                    clauses = listOf(EffectClause(costs = listOf(DiscardCost(1)), actions = listOf(DrawAction(PlayerRef.SELF, 1))))
                )
            )
        ).also { it.ownerIndex = 0 }
        me.hand.add(0, spell)
        val quiet = com.cardforge.data.AppSettings(confirmEndTurn = false)
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = quiet) }) {
            // 欄の左の余白（枠のすぐ内側）が、欄の地の色のままか。
            fun swap(button: String, label: String, y: Int) {
                node(button).performClick()
                repeat(12) { frame ->
                    advance(16)
                    val file = shot("$label-%02d".format(frame))
                    val image = javax.imageio.ImageIO.read(file)
                    val rgb = image.getRGB((10 * density).toInt(), (y * density).toInt()) and 0xFFFFFF
                    check(rgb == 0x262140) { "$name: $label frame $frame: the board shows through (%06x)".format(rgb) }
                    if (frame !in listOf(0, 2, 5, 11)) file.delete()
                }
            }
            advance(1800)
            tapHandCard(name, spell.card.name)
            advance(600)
            shot("0-card-panel")
            swap("発動する", "1-to-cost", 440)
            check(exists("やめる")) { "$name: no cost prompt" }
            tapNow("やめる")
            settle(c)
            tapNow("バトルへ")
            settle(c)
            advance(600)
            tapAt(size.w * 0.305f, size.h * 0.61f)
            advance(500)
            shot("2-attack-panel")
            swap("ほかの操作", "3-to-card", 440)
            println("$name ok")
        }
    }

    /** 手札の上限で12枚から選ぶ。名前はプレイヤーが付けるので、1枚だけ長い名前が混ざることがふつうにある。 */
    private fun promptTiles(name: String, size: Size) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val me = c.state.players[0]
        c.state.players[1].hand.clear()
        c.state.players[1].spellTrapZones[2] = null
        me.hand.clear()
        listOf(
            "残響の巨神", "先読みの書", "宵の帰還", "アララギの巫女", "警告の妖精", "アララギの号令", "嘆きの巫子",
            "知識の巻物", "巡りの祈り", "累なる怨嗟", "終わらない祝祭"
        ).forEach { me.hand.add(fixedCard(repo, it)) }
        me.hand.add(
            CardInstance(
                newId(),
                CardDef(
                    id = "fixed-long", name = "とても長い名前の決戦兵器ギガントマキア", kind = CardKind.MONSTER,
                    level = 4, atk = 123456, def = 98765
                )
            ).also { it.ownerIndex = 0 }
        )
        val quiet = com.cardforge.data.AppSettings(hotseatHandover = false, confirmEndTurn = false)
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = quiet) }) {
            advance(1800)
            check(ui { c.act { endTurnImmediately() } }) { "$name: end turn refused" }
            waitFor("hand limit") { exists("手札の上限") }
            advance(500)
            shot("0-limit")
            println("$name ok")
        }
    }

    /** お知らせが出ている間に、カードの欄を開いて閉じる。続けて、2行に組んだ字幕が薄れて出て、薄れて消える。 */
    private fun noticeOverPanel(name: String, size: Size) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val me = c.state.players[0]
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            ui { c.toast("CPUが公開：「アララギの守護竜」、「残響の巨神」") }
            advance(400)
            shot("0-notice")
            tapHandCard(name, me.hand[0].card.name)
            advance(600)
            shot("1-over-panel")
            tapDesc("閉じる")
            advance(300)
            shot("2-panel-closed")
            // 欄の開け閉めで出し直さない：出てから 2.8 秒で消える。
            advance(1800)
            check(!exists("CPUが公開")) { "$name: the notice started over when the panel opened" }
            ui { c.state.signal(com.cardforge.game.BoardSignalKind.DESTROYED, "「アララギの守護竜」", playerIndex = 1) }
            film(name, "3-caption", 1920, step = 120, crop = Crop(size.w / 2 - 40, 90, size.w / 2 + 40, 75), scale = 1f)
            println("$name ok")
        }
    }

    /** 寄りのコマ送りで撮る場所（400×860dp の画面で）。 */
    private val closeOwn = Crop(0, 230, 240, 580)
    private val closeTop = Crop(0, 48, 400, 270)
    private val closeMiddle = Crop(0, 270, 240, 340)

    /** 標準の速さでの長さ [ms] と刻み [step] で撮る。標準より速いときは、その分だけ短く、1コマ（16ms）ずつ撮る。 */
    private fun Scene.closeFilm(
        speed: com.cardforge.data.FxSpeed, scene: String, label: String, ms: Int, step: Int = 48, crop: Crop, scale: Float
    ) {
        if (speed == com.cardforge.data.FxSpeed.NORMAL) film(scene, label, ms, step, crop, scale)
        else film(scene, label, (ms / speed.factor).toInt() / 16 * 16 + 32, 16, crop, scale)
    }

    /** 召喚・セット・反転・ドロー。 */
    private fun fxCloseMoves(name: String, speed: com.cardforge.data.FxSpeed = com.cardforge.data.FxSpeed.NORMAL) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        val kinds = com.cardforge.game.BoardSignalKind.entries.associateBy { it.name }
        fun kind(k: String) = kinds.getValue(k)
        val hand = com.cardforge.model.ZoneType.HAND
        val monsters = com.cardforge.model.ZoneType.MONSTER_ZONE
        val summoned = fixedCard(repo, "警告の妖精")
        val setOne = fixedCard(repo, "岩石の門番")
        me.hand.add(2, summoned)
        me.hand.add(0, setOne)
        sceneAt(name, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}, settings = com.cardforge.data.AppSettings(fxSpeed = speed)) }) {
            advance(1800)
            // 1) 手札から召喚。
            ui {
                me.hand.remove(summoned)
                me.monsterZones[0] = summoned
                s.signal(kind("SUMMONED"), "「${summoned.card.name}」", card = summoned, playerIndex = 0)
            }
            closeFilm(speed, name, "1-summon", 768, crop = closeOwn, scale = 0.8f)
            advance(700)
            // 2) デッキから特殊召喚（出どころの位置が無い）。
            ui {
                val card = fixedCard(repo, "残響の巨神", owner = 1)
                cpu.monsterZones[0] = card
                s.signal(kind("SUMMONED"), "「${card.card.name}」", card = card, playerIndex = 1)
            }
            closeFilm(speed, name, "2-special", 768, crop = Crop(0, 48, 240, 370), scale = 0.8f)
            advance(700)
            // 3) 自分のセット（モンスター）。
            ui {
                me.hand.remove(setOne)
                setOne.faceDown = true
                setOne.position = com.cardforge.model.Position.DEFENSE
                me.monsterZones[3] = setOne
                s.signal(kind("SET"), me.name, card = setOne, playerIndex = 0, from = hand, to = monsters)
            }
            closeFilm(speed, name, "3-set", 512, step = 32, crop = Crop(0, 400, 400, 460), scale = 0.5f)
            advance(700)
            // 4) 相手のセット（魔法・罠）。
            ui {
                val card = cpu.hand[0]
                cpu.hand.remove(card)
                card.faceDown = true
                cpu.spellTrapZones[4] = card
                s.signal(kind("SET"), cpu.name, card = card, playerIndex = 1, from = hand, to = com.cardforge.model.ZoneType.SPELL_TRAP_ZONE)
            }
            closeFilm(speed, name, "4-their-set", 384, step = 32, crop = closeTop, scale = 0.5f)
            advance(700)
            // 5) 反転召喚。
            ui {
                setOne.faceDown = false
                setOne.position = com.cardforge.model.Position.ATTACK
                s.signal(
                    kind("FLIPPED"), "「${setOne.card.name}」", card = setOne, playerIndex = 0,
                    flip = com.cardforge.game.FlipCause.FLIP_SUMMON
                )
            }
            closeFilm(speed, name, "5-flip", 512, step = 32, crop = Crop(200, 430, 160, 160), scale = 1f)
            advance(700)
            // 6) ドロー（裏で飛んで来て、手札で表になる）。
            ui {
                val card = fixedCard(repo, "巡りの祈り")
                me.hand.add(card)
                s.signal(kind("DRAW"), me.name, playerIndex = 0, cards = listOf(card))
            }
            closeFilm(speed, name, "6-draw", 512, step = 32, crop = Crop(160, 690, 240, 170), scale = 0.8f)
            println("$name ok")
        }
    }

    /** 場を離れる演出：破壊・墓地へ・除外・手札に戻る・消滅。 */
    private fun fxCloseLeave(name: String, speed: com.cardforge.data.FxSpeed = com.cardforge.data.FxSpeed.NORMAL) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        val k = com.cardforge.game.BoardSignalKind.entries.associateBy { it.name }
        val dragon = me.monsterZones[1]!!
        val gate = me.monsterZones[2]!!
        val alma = cpu.monsterZones[1]!!
        val vel = cpu.monsterZones[2]!!
        sceneAt(name, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}, settings = com.cardforge.data.AppSettings(fxSpeed = speed)) }) {
            advance(1800)
            ui {
                cpu.monsterZones[1] = null
                cpu.graveyard.add(alma)
                s.signal(k.getValue("DESTROYED"), "「${alma.card.name}」", card = alma, playerIndex = 1)
            }
            closeFilm(speed, name, "1-destroyed", 768, crop = Crop(0, 210, 260, 290), scale = 0.75f)
            advance(700)
            ui {
                me.monsterZones[1] = null
                me.graveyard.add(dragon)
                s.signal(k.getValue("SENT_TO_GRAVEYARD"), "「${dragon.card.name}」", card = dragon, playerIndex = 0)
            }
            closeFilm(speed, name, "2-graveyard", 576, crop = Crop(60, 430, 300, 330), scale = 0.65f)
            advance(700)
            ui {
                cpu.monsterZones[2] = null
                cpu.banished.add(vel)
                s.signal(k.getValue("BANISHED"), "「${vel.card.name}」", card = vel, playerIndex = 1)
            }
            closeFilm(speed, name, "3-banished", 768, step = 64, crop = Crop(100, 230, 200, 200), scale = 1f)
            advance(700)
            ui {
                me.monsterZones[2] = null
                me.hand.add(gate)
                s.signal(
                    k.getValue("RETURNED"), "「${gate.card.name}」（手札へ）", card = gate, playerIndex = 0,
                    to = com.cardforge.model.ZoneType.HAND
                )
            }
            closeFilm(speed, name, "4-returned", 512, step = 32, crop = Crop(140, 430, 260, 430), scale = 0.6f)
            advance(700)
            val token = ui {
                CardInstance(
                    newId(), CardDef(id = "fixed-token", name = "羊トークン", kind = CardKind.MONSTER, level = 1, atk = 0, def = 0, isToken = true)
                ).also {
                    it.summonedOnTurn = 1
                    me.monsterZones[1] = it
                }
            }
            advance(500)
            ui {
                me.monsterZones[1] = null
                s.signal(k.getValue("VANISHED"), "「${token.card.name}」", card = token, playerIndex = 0)
            }
            closeFilm(speed, name, "5-vanished", 512, crop = Crop(42, 420, 160, 180), scale = 1f)
            // 効果の対象に取られて、そのまま破壊される。
            advance(700)
            val victim = ui { fixedCard(repo, "機械騎士アルマ", owner = 1).also { cpu.monsterZones[1] = it } }
            advance(500)
            ui {
                cpu.monsterZones[1] = null
                cpu.graveyard.add(victim)
                s.signal(k.getValue("TARGETED"), "「${victim.card.name}」", card = victim, playerIndex = 1)
                s.signal(k.getValue("DESTROYED"), "「${victim.card.name}」", card = victim, playerIndex = 1)
            }
            closeFilm(speed, name, "6-targeted", 768, crop = Crop(0, 210, 260, 290), scale = 0.75f)
            println("$name ok")
        }
    }

    /**
     * 戦闘の演出：攻撃した側が勝つ、直接攻撃、守られる、当たったのに破壊が来ない（ひびが閉じる）。
     * エンジンが積むのと同じ並びの合図を、盤面を書き換えたあとに積む。
     */
    private fun fxCloseBattle(name: String) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val s = c.state
        val cpu = s.players[1]
        s.phase = Phase.BATTLE
        val k = com.cardforge.game.BoardSignalKind.entries.associateBy { it.name }
        val dragon = s.players[0].monsterZones[1]!!
        val alma = cpu.monsterZones[1]!!
        val vel = cpu.monsterZones[2]!!
        fun battle(
            outcome: com.cardforge.game.BattleOutcome, target: CardInstance?, def: Int?, dead: List<CardInstance>, damage: Int = 0
        ) = com.cardforge.game.BattleResult(
            outcome = outcome, attacker = dragon, defender = target, attackerPlayer = 0, defenderPlayer = 1,
            attack = 2500, defense = def, destroyed = dead, damage = damage, damagedPlayer = if (damage > 0) 1 else null
        )
        sceneAt(name, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            ui {
                val hit = battle(com.cardforge.game.BattleOutcome.ATTACKER_WINS, alma, 2100, listOf(alma), 400)
                s.signal(k.getValue("ATTACK"), "「${dragon.card.name}」", card = dragon, playerIndex = 0, target = alma)
                s.signal(k.getValue("STRIKE"), "", card = dragon, playerIndex = 0, target = alma, battle = hit)
                cpu.life -= 400
                s.signal(k.getValue("DAMAGE"), cpu.name, playerIndex = 1, amount = 400, lifeBefore = cpu.life + 400)
                cpu.monsterZones[1] = null
                cpu.graveyard.add(alma)
                s.signal(k.getValue("DESTROYED"), "「${alma.card.name}」", card = alma, playerIndex = 1)
            }
            film(name, "1-win", 1152, crop = closeMiddle, scale = 0.8f)
            advance(900)
            ui {
                val hit = battle(com.cardforge.game.BattleOutcome.DIRECT, null, null, emptyList(), 2500)
                s.signal(k.getValue("ATTACK"), "「${dragon.card.name}」", card = dragon, playerIndex = 0)
                s.signal(k.getValue("STRIKE"), "", card = dragon, playerIndex = 0, battle = hit)
                cpu.life -= 2500
                s.signal(k.getValue("DAMAGE"), cpu.name, playerIndex = 1, amount = 2500, lifeBefore = cpu.life + 2500)
            }
            film(name, "2-direct", 1152, crop = Crop(0, 48, 400, 380), scale = 0.5f)
            advance(1200)
            ui {
                val hit = battle(com.cardforge.game.BattleOutcome.BLOCKED, vel, 2800, emptyList())
                s.signal(k.getValue("ATTACK"), "「${dragon.card.name}」", card = dragon, playerIndex = 0, target = vel)
                s.signal(k.getValue("STRIKE"), "", card = dragon, playerIndex = 0, target = vel, battle = hit)
            }
            film(name, "3-blocked", 768, crop = Crop(60, 270, 240, 340), scale = 0.8f)
            advance(900)
            // 破壊されるはずだったのに、破壊の合図が来ない（割り込んだ効果が守った）：ひびが閉じる。
            ui {
                val hit = battle(com.cardforge.game.BattleOutcome.ATTACKER_WINS, vel, 1700, listOf(vel))
                s.signal(k.getValue("ATTACK"), "「${dragon.card.name}」", card = dragon, playerIndex = 0, target = vel)
                s.signal(k.getValue("STRIKE"), "", card = dragon, playerIndex = 0, target = vel, battle = hit)
            }
            advance(560)
            film(name, "4-saved", 1024, step = 64, crop = Crop(100, 260, 200, 170), scale = 1f)
            advance(600)
            shot("5-after")
            // 伏せてあった罠で、攻撃を無効にされる：罠は、攻撃が飛び込んだあと、自分の発動の番に開く。
            val trap = cpu.spellTrapZones[2]!!
            ui {
                trap.faceDown = false
                s.signal(k.getValue("ATTACK"), "「${dragon.card.name}」", card = dragon, playerIndex = 0, target = vel)
                s.signal(k.getValue("ACTIVATED"), "「${trap.card.name}」", card = trap, playerIndex = 1)
                s.signal(
                    k.getValue("NEGATED"), "「${dragon.card.name}」の攻撃", card = dragon, playerIndex = 0,
                    negated = com.cardforge.game.NegatedAction.ATTACK, by = trap
                )
            }
            film(name, "6-answered", 1536, step = 64, crop = Crop(0, 140, 400, 440), scale = 0.5f)
            println("$name ok")
        }
    }

    /** ライフの演出：小さいダメージ、大きいダメージ、回復、続けて2回、少ない数字のとどめ。 */
    private fun fxCloseLife(name: String, speed: com.cardforge.data.FxSpeed = com.cardforge.data.FxSpeed.NORMAL) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        val damage = com.cardforge.game.BoardSignalKind.DAMAGE
        val recover = com.cardforge.game.BoardSignalKind.RECOVER
        val bottom = Crop(0, 590, 400, 270)
        sceneAt(name, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}, settings = com.cardforge.data.AppSettings(fxSpeed = speed)) }) {
            fun hit(player: com.cardforge.game.PlayerState, amount: Int) {
                player.life = maxOf(0, player.life - amount)
                s.signal(damage, player.name, playerIndex = player.index, amount = amount, lifeBefore = player.life + amount)
            }
            advance(1800)
            ui { hit(me, 800) }
            closeFilm(speed, name, "1-damage", 1024, step = 64, crop = bottom, scale = 0.5f)
            advance(700)
            ui { hit(cpu, 3000) }
            closeFilm(speed, name, "2-big", 1024, step = 64, crop = Crop(0, 48, 400, 812), scale = 0.4f)
            advance(700)
            ui {
                me.life += 1000
                s.signal(recover, me.name, playerIndex = 0, amount = 1000, lifeBefore = me.life - 1000)
            }
            closeFilm(speed, name, "3-recover", 1024, step = 64, crop = bottom, scale = 0.5f)
            advance(700)
            ui {
                hit(cpu, 800)
                hit(cpu, 1200)
            }
            closeFilm(speed, name, "4-twice", 1024, step = 64, crop = closeTop, scale = 0.5f)
            advance(900)
            // とどめ：数字は小さくても、いちばん重い出来事。
            ui {
                cpu.life = 500
            }
            advance(900)
            ui { hit(cpu, 500) }
            closeFilm(speed, name, "5-lethal", 1024, step = 64, crop = Crop(0, 48, 400, 812), scale = 0.4f)
            println("$name ok")
        }
    }

    /** 6桁の攻撃力どうしの戦闘と、5桁・6桁のダメージ。攻撃されるのは、いちばん端の枠。 */
    private fun fxCloseNumbers(name: String, size: Size) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        s.phase = Phase.BATTLE
        val k = com.cardforge.game.BoardSignalKind.entries.associateBy { it.name }
        val dragon = me.monsterZones[1]!!
        val edge = fixedCard(repo, "機械騎士アルマ", owner = 1)
        cpu.monsterZones[0] = edge
        fun hit(player: com.cardforge.game.PlayerState, amount: Int) {
            val before = player.life
            player.life = maxOf(0, before - amount)
            s.signal(k.getValue("DAMAGE"), player.name, playerIndex = player.index, amount = amount, lifeBefore = before)
        }
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            ui {
                val battle = com.cardforge.game.BattleResult(
                    outcome = com.cardforge.game.BattleOutcome.ATTACKER_WINS, attacker = dragon, defender = edge,
                    attackerPlayer = 0, defenderPlayer = 1, attack = 999999, defense = 987654, destroyed = listOf(edge)
                )
                s.signal(k.getValue("ATTACK"), "「${dragon.card.name}」", card = dragon, playerIndex = 0, target = edge)
                s.signal(k.getValue("STRIKE"), "", card = dragon, playerIndex = 0, target = edge, battle = battle)
                hit(cpu, 12345)
                cpu.monsterZones[0] = null
                cpu.graveyard.add(edge)
                s.signal(k.getValue("DESTROYED"), "「${edge.card.name}」", card = edge, playerIndex = 1)
            }
            advance(352)
            shot("0-compare-5-digits")
            advance(144)
            shot("1-largest")
            advance(200)
            shot("2-settled")
            advance(1500)
            ui { hit(me, 999999) }
            advance(170)
            shot("3-6-digits-largest")
            advance(300)
            shot("4-6-digits-settled")
            advance(1500)
            // 文字を大きくする設定でも、発動の帯の3行（種類・名前・誰の）が切れない。
            ui { s.signal(k.getValue("ACTIVATED"), "「${dragon.card.name}」", card = dragon, playerIndex = 0) }
            advance(450)
            shot("5-band")
            println("$name ok")
        }
    }

    /** 盤面を横切る帯：自分の発動、相手の発動、それぞれのターンの始まり。 */
    private fun fxCloseBands(name: String, speed: com.cardforge.data.FxSpeed = com.cardforge.data.FxSpeed.NORMAL) {
        val repo = freshRepository()
        val c = fixedTable(repo)
        val s = c.state
        val me = s.players[0]
        val cpu = s.players[1]
        val activated = com.cardforge.game.BoardSignalKind.ACTIVATED
        val turn = com.cardforge.game.BoardSignalKind.TURN_START
        val band = Crop(0, 330, 400, 200)
        sceneAt(name, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}, settings = com.cardforge.data.AppSettings(fxSpeed = speed)) }) {
            advance(1800)
            ui { s.signal(activated, "「アララギの旗印」", card = me.spellTrapZones[1]!!, playerIndex = 0) }
            closeFilm(speed, name, "1-mine", 1088, step = 68, crop = band, scale = 0.5f)
            advance(600)
            ui { s.signal(activated, "「機械騎士アルマ」", card = cpu.monsterZones[1]!!, playerIndex = 1) }
            closeFilm(speed, name, "2-theirs", 1088, step = 68, crop = band, scale = 0.5f)
            advance(600)
            ui { s.signal(turn, cpu.name, playerIndex = 1, amount = 4) }
            closeFilm(speed, name, "3-their-turn", 1088, step = 68, crop = band, scale = 0.5f)
            advance(600)
            ui { s.signal(turn, me.name, playerIndex = 0, amount = 5) }
            closeFilm(speed, name, "4-my-turn", 1088, step = 68, crop = band, scale = 0.5f)
            advance(600)
            // 1枚で大きさどおりに見る。
            ui { s.signal(activated, "「機械騎士アルマ」", card = cpu.monsterZones[1]!!, playerIndex = 1) }
            advance(500)
            shot("5-band")
            advance(1200)
            ui { s.signal(turn, cpu.name, playerIndex = 1, amount = 6) }
            advance(450)
            shot("6-turn")
            advance(1200)
            // 手札から発動して、その場で済んだ魔法（問い合わせが無いと、場の枠に並ぶ間もなく墓地へ行く）。
            ui {
                val spell = me.hand[1]
                me.hand.remove(spell)
                me.graveyard.add(spell)
                s.signal(activated, "「${spell.card.name}」", card = spell, playerIndex = 0)
            }
            closeFilm(speed, name, "7-from-hand", 1152, step = 96, crop = Crop(0, 330, 400, 530), scale = 0.5f)
            println("$name ok")
        }
    }

    // =======================================================================
    // レビュー（wave 2・RY）で見つかったことの見張り
    // =======================================================================

    /**
     * いちばん手前でない窓も含めず、[anchor] の文字を持つ要素と同じ窓の、すべての要素。
     * 意味の木を根までたどって、そこから下を集める（文字の無い要素の説明や、文字の置かれ方を調べるため）。
     */
    private fun Scene.nodesAround(anchor: String): List<androidx.compose.ui.semantics.SemanticsNode> {
        var root = node(anchor).fetchSemanticsNode()
        while (true) root = root.parent ?: break
        val out = mutableListOf<androidx.compose.ui.semantics.SemanticsNode>()
        fun walk(n: androidx.compose.ui.semantics.SemanticsNode) {
            out += n
            n.children.forEach(::walk)
        }
        walk(root)
        return out
    }

    private fun androidx.compose.ui.semantics.SemanticsNode.texts(): List<String> =
        config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.map { it.text }.orEmpty()

    /** 読み上げ用の説明（contentDescription）。 */
    private fun androidx.compose.ui.semantics.SemanticsNode.spoken(): List<String> =
        config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription).orEmpty()

    /** その要素の文字の置かれ方（文字を持たない要素では null）。 */
    private fun androidx.compose.ui.semantics.SemanticsNode.textLayout(): androidx.compose.ui.text.TextLayoutResult? {
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return results.firstOrNull()
    }

    /**
     * 文字が入りきらずに切れている（「…」になっている、行が足りずに途中で終わっている、枠の外へはみ出している）か。
     * `hasVisualOverflow` は使わない：ここで受け取る置かれ方は、段落を「使える最大の幅」で置いたもので、文字の幅しか
     * 取らない要素（ボタンの文言など）では、入りきっていても「幅が足りない」になる。
     */
    private fun androidx.compose.ui.semantics.SemanticsNode.isCut(): Boolean {
        val layout = textLayout() ?: return false
        if (layout.multiParagraph.didExceedMaxLines || layout.didOverflowHeight) return true
        return (0 until layout.lineCount).any { line ->
            // 行の幅で比べる（中央寄せの行は、段落の幅の真ん中に置かれているので、右端の位置では比べられない）。
            layout.isLineEllipsized(line) || layout.getLineRight(line) - layout.getLineLeft(line) > layout.size.width + 0.5f
        }
    }

    /** dp での、要素の上端と下端（窓の中での位置）。 */
    private fun Scene.topOf(n: androidx.compose.ui.semantics.SemanticsNode): Float = n.positionInWindow.y / density
    private fun Scene.bottomOf(n: androidx.compose.ui.semantics.SemanticsNode): Float =
        (n.positionInWindow.y + n.size.height) / density

    /**
     * RY-1：エンジンのお知らせが、問い合わせの欄の下敷きにならない。
     *
     * 本物のエンジンの道筋：コストが2つ（手札を2枚捨てる、魔法を1枚捨てる）の効果で、1つ目に魔法2枚を選ぶと、2つ目を
     * 払えなくなるので、エンジンは「その組み合わせでは、残りのコストを払えない。選び直してください。」と知らせて、同じ
     * 問い合わせを出し直す。お知らせは盤面の上端に浮かせていたので、低い画面では、上まで伸びた欄に隠れて、選んだものが
     * 黙って消えたように見えた。いまは欄の中（見出しのすぐ下、「選択 0 / 2」の上）に出て、その問い合わせに答えるまで残る。
     */
    private fun noticeInPrompt(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val s = c.state
        val me = s.players[0]
        val payer = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "二重の代償", kind = CardKind.MONSTER, level = 4, atk = 1500, def = 1500,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(
                            costs = listOf(
                                DiscardCost(2),
                                DiscardCost(1, filters = listOf(com.cardforge.model.KindFilter(CardKind.SPELL)))
                            ),
                            actions = listOf(DrawAction(PlayerRef.SELF, 1))
                        )
                    )
                )
            )
        ).also { it.ownerIndex = 0; it.summonedOnTurn = 1 }
        me.monsterZones[0] = payer
        me.hand.clear()
        val spellA = cardOf(repo, "先読みの書")
        val spellB = cardOf(repo, "知識の巻物")
        me.hand.add(spellA)
        me.hand.add(spellB)
        listOf("アララギの巫女", "警告の妖精", "嘆きの巫子", "残響の巨神", "岩石の門番", "機械騎士ヴェル")
            .forEach { me.hand.add(cardOf(repo, it)) }
        val notice = "その組み合わせでは、残りのコストを払えない。選び直してください。"
        val question = "コスト：捨てる手札を2枚選択"
        val notes = mutableListOf<String>()

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(1800)
            check(ui { c.act { activateCard(payer, me) } }) { "$name: activation refused" }
            waitFor("the cost prompt") { c.pendingPrompt is DuelPrompt.CardSelection && exists("決定") }
            val first = c.pendingPrompt as DuelPrompt.CardSelection
            check(!exists(notice)) { "$name: the notice is there before anything was picked" }
            shot("0-cost-prompt")
            // 画面の候補を押して選ぶ：魔法2枚（どちらも単独なら払えるが、2枚とも捨てると、2つ目のコストの魔法が残らない）。
            val tiles = candidateTiles(name)
            for (spell in listOf(spellA, spellB)) {
                val tile = tiles[first.candidates.indexOfFirst { it === spell }]
                tapAt(tile.cx, tile.cy)
            }
            check(exists("選択 2 / 2")) { "$name: the two spells were not picked" }
            tapNow("決定")
            waitFor("the prompt again") { c.pendingPrompt.let { it is DuelPrompt.CardSelection && it !== first } && exists("決定") }
            check(exists(notice)) { "$name: no notice after the rejected pick" }
            // お知らせは欄の中：見出しより下、「選択 0 / 2」より上。盤面の上端に浮かせたままだと、欄の見出しの高さに重なる。
            val box = node(notice).fetchSemanticsNode()
            val title = node(question).fetchSemanticsNode()
            val count = node("選択 0 / 2").fetchSemanticsNode()
            notes += "asked again: notice y=${topOf(box).toInt()}..${bottomOf(box).toInt()} dp, " +
                "title ends at ${bottomOf(title).toInt()}, pick count starts at ${topOf(count).toInt()}; " +
                "cut=${nodesAround(notice).any { notice in it.texts() && it.isCut() }}; toasts left in the controller=${c.toasts.size}"
            shot("1-asked-again")
            val inside = topOf(box) >= bottomOf(title) - 1f && bottomOf(box) <= topOf(count) + 1f
            // 同じ問い合わせが出ている間は、消えない（2.8秒で消えると、読む前に無くなり、下の候補が動く）。
            advance(3600)
            val stays = exists(notice)
            notes += "3.6 s later: notice still shown=$stays; toasts left in the controller=${c.toasts.size}"
            shot("2-later")
            // 欄をたたんで開き直しても、残っている。
            tapDesc("盤面を見る")
            advance(300)
            shot("3-folded")
            tapDesc("欄を開く")
            advance(300)
            val afterFold = exists(notice)
            // 「やめる」と、問い合わせと一緒にお知らせも消える。そのあとの「発動をやめた。」は、欄が無いので盤面の上に出る。
            tapNow("やめる")
            advance(600)
            notes += "after やめる: old notice shown=${exists(notice)}; 「発動をやめた。」 shown=${exists("発動をやめた。")}; prompt=${c.pendingPrompt != null}"
            shot("4-cancelled")
            val gone = !exists(notice)
            val told = exists("発動をやめた。")
            note(name, notes)
            check(inside) { "$name: the notice is not inside the prompt panel (${notes.first()})" }
            check(stays) { "$name: the notice left while its prompt was still open" }
            check(afterFold) { "$name: the notice was lost when the panel was folded" }
            check(gone) { "$name: the notice outlived its prompt" }
            check(told) { "$name: the notice after the cancel is not on screen" }
            check(c.toasts.none { it.text == notice }) { "$name: the shown notice is still queued: ${c.toasts}" }
            println("$name ok")
        }
        note(name, notes)
    }

    /**
     * RY-4・RY-5：名前の長さの上限（8文字）の2人で、2人対戦（受け渡しあり）を始める。
     * - 端末を渡す覆い：2人のライフが、どちらも出ている（横に並べていたときは、2人目のライフが画面の外へ切れた）。
     * - 盤面の欄：2人の名前が、どちらも最後まで出ている（「もう…」「なが…」と切れていた）。
     * - ターンの帯：「〇〇のターン」が最後まで出ている（「もうひとりの名前の…」と切れていた）。
     * - ライフが5桁（12000）になっても、盤面の欄の名前は最後まで出ている。
     */
    private fun longNames(name: String, size: Size) {
        val repo = freshRepository()
        val deck = repo.library.decks.first()
        val a = "ながいなまえの人"
        val b = "もうひとりの名前"
        val c = DuelController(repo.library, com.cardforge.ui.DuelConfig(deck.id, deck.id, a, b, false, firstPlayer = 0))
        val settings = com.cardforge.data.AppSettings(confirmEndTurn = false, hotseatHandover = true)
        val notes = mutableListOf<String>()
        val problems = mutableListOf<String>()

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = settings) }) {
            /** 覆い：ライフが2人ぶん出ていて、ライフや名前の行が切れていない。 */
            fun cover(step: String) {
                val nodes = nodesAround("に端末を渡してください")
                val lifeLines = nodes.filter { n -> n.texts().any { it.contains("LP 8000") } }
                val cut = lifeLines.filter { it.isCut() }.map { it.texts().joinToString("｜") }
                notes += "$step: life lines=${lifeLines.map { it.texts().joinToString("｜") }} cut=$cut"
                if (lifeLines.sumOf { n -> n.texts().count { it.contains("LP 8000") } } != 2) problems += "$step: not two life values on the cover"
                if (cut.isNotEmpty()) problems += "$step: cut on the cover: $cut"
            }
            /** 盤面の欄：2人の名前が、切れずに出ている。 */
            fun board(step: String) {
                val named = nodesAround("ターン終了").filter { n -> n.texts().any { it == a || it == b } }
                val cut = named.filter { it.isCut() }.flatMap { it.texts() }
                val lines = named.associate { it.texts().first() to (it.textLayout()?.lineCount ?: 0) }
                notes += "$step: names in the panels=${named.flatMap { it.texts() }} lines=$lines cut=$cut"
                if (named.flatMap { it.texts() }.toSet() != setOf(a, b)) problems += "$step: a name is missing from the panels"
                if (cut.isNotEmpty()) problems += "$step: cut in a player panel: $cut"
            }
            advance(1500)
            shot("0-cover")
            cover("first cover")
            takePhone()
            advance(900)
            shot("1-board")
            board("1P's board")
            tapNow("ターン終了")
            // 相手のターンの帯は、覆いの前に流れる。真ん中あたりのコマで見る。
            var t = 0
            var seen = false
            while (t < 2000 && !coverUp()) {
                advance(48)
                t += 48
                if (!seen && t >= 380 && exists("TURN 2")) {
                    seen = true
                    shot("2-banner")
                    val banner = nodesAround("TURN 2").filter { n -> n.texts().any { it == "${b}のターン" } }
                    val cut = banner.filter { it.isCut() }.flatMap { it.texts() }
                    notes += "banner at $t ms: ${banner.size} texts say 「${b}のターン」, cut=$cut"
                    if (cut.isNotEmpty()) problems += "the turn banner is cut: $cut"
                }
            }
            if (!seen) problems += "the turn banner was not caught"
            waitFor("the cover for the second player") { coverUp() }
            shot("3-cover-2")
            cover("second cover")
            takePhone()
            advance(1200)
            shot("4-board-2")
            board("2P's board")
            // ライフが5桁になると、名前の場所はさらに狭い。それでも最後まで出る（3行まで使う）。
            ui { c.state.players.forEach { it.life = 12000 } }
            advance(1200)
            shot("5-five-digit-life")
            board("five-digit life")
            note(name, notes + problems.map { "PROBLEM: $it" })
            check(problems.isEmpty()) { "$name: ${problems.joinToString("; ")}" }
            println("$name ok")
        }
        note(name, notes + problems.map { "PROBLEM: $it" })
    }

    /**
     * RY-6：手札のモンスターの欄で、召喚とセットのボタンを出しても、読む所（できない理由・効果の文）が4行ぶん残る。
     * ふつうのカード（召喚とセット）と、名前が2行になる長い名前でリリースが要るカードの2つを開く。
     * 召喚とセットは横に並び、文言は1行に収まる。
     */
    private fun cardRoom(name: String, size: Size) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val me = c.state.players[0]
        val longName = "深淵より来たる終焉の機械竜騎士アルマゲドン改"
        val heavy = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = longName, kind = CardKind.MONSTER, level = 8, atk = 3200, def = 2800,
                effect = EffectText(
                    clauses = listOf(
                        EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 2)), limits = listOf(UsageLimit())),
                        EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, 800)))
                    )
                )
            )
        ).also { it.ownerIndex = 0 }
        me.hand.clear()
        me.hand.add(heavy)
        listOf("アララギの巫女", "先読みの書", "宵の帰還", "警告の妖精", "嘆きの巫子", "知識の巻物")
            .forEach { me.hand.add(cardOf(repo, it)) }
        val notes = mutableListOf<String>()
        val problems = mutableListOf<String>()
        // 欄の本文（補足の文字）の、1行の高さ（dp）。
        val line = 20f * size.font
        // 読む所に残したい行数。
        val wanted = 4f

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            fun room(step: String, tribute: Boolean) {
                val nodes = nodesAround("自分の手札")
                val view = nodes.filter { it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange) }
                    .maxByOrNull { it.size.height } ?: error("$name: no scrolling part in the card panel")
                val picture = nodes.first { "カードを大きく見る" in it.spoken() }
                // 送れる所の高さから、いちばん上のカードの絵の段を引いた残りが、文を読む所。
                val reading = (view.size.height - picture.size.height) / density - 8f
                val buttons = nodes.filter { n ->
                    n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Button &&
                        n.texts().any { it.contains("召喚する") || it.contains("セット") }
                }
                val rows = buttons.map { topOf(it).toInt() }.distinct().size
                val wrapped = buttons.filter { (it.textLayout()?.lineCount ?: 1) > 1 || it.isCut() }.flatMap { it.texts() }
                notes += "$step: reading area ${reading.toInt()} dp = ${"%.1f".format(reading / line)} lines; " +
                    "buttons=${buttons.flatMap { it.texts() }} on $rows row(s); wrapped or cut=$wrapped; " +
                    "tribute note=${nodes.flatMap { it.texts() }.filter { it.contains("リリース") }}"
                if (reading < wanted * line) problems += "$step: only ${"%.1f".format(reading / line)} lines to read"
                if (buttons.size != 2 || rows != 1) problems += "$step: summon and set are not side by side"
                if (wrapped.isNotEmpty()) problems += "$step: a button label does not fit on one line: $wrapped"
                if (tribute && nodes.flatMap { it.texts() }.none { it.contains("リリース") && it.contains("2体") }) {
                    problems += "$step: the number of tributes is not on the panel"
                }
            }
            advance(1800)
            tapHandCard(name, "アララギの巫女")
            advance(500)
            check(exists("通常召喚する") && exists("自分の手札")) { "$name: no card panel" }
            shot("0-hand-monster")
            room("plain monster", tribute = false)
            back()
            tapHandCard(name, longName)
            advance(500)
            check(exists("通常召喚する") && exists("自分の手札")) { "$name: no card panel for the tribute monster" }
            shot("1-tribute-monster")
            room("long name, two tributes", tribute = true)
            // セットのボタンは、本当にセットする（文言を短くしても、押した結果は同じ）。
            back()
            tapHandCard(name, "アララギの巫女")
            advance(500)
            val setButton = nodesAround("自分の手札").first { n ->
                n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Button &&
                    n.texts().any { it.contains("セット") }
            }
            tapAt((setButton.positionInWindow.x + setButton.size.width / 2f) / density, (topOf(setButton) + bottomOf(setButton)) / 2f)
            settle(c)
            val set = me.monsterZones.filterNotNull().firstOrNull { it.card.name == "アララギの巫女" }
            notes += "set button pressed: on the field=${set != null} face-down=${set?.faceDown}"
            shot("2-after-set")
            if (set?.faceDown != true) problems += "the set button did not set the monster face-down"
            note(name, notes + problems.map { "PROBLEM: $it" })
            check(problems.isEmpty()) { "$name: ${problems.joinToString("; ")}" }
            println("$name ok")
        }
        note(name, notes + problems.map { "PROBLEM: $it" })
    }

    /**
     * RY-2：決着の音と振動は1度だけ。「盤面を見る」→「結果に戻る」を3回くり返しても、ログを開いて閉じても、鳴り直さない
     * （前は、戻るたびに敗北の音が鳴った）。戻ったとき、出てくる動きも最初からやり直さない（すぐに押せる）。
     */
    private fun resultOnce(name: String) {
        val repo = freshRepository()
        val c = stagedDuel(repo, versusAi = true)
        val notes = mutableListOf<String>()
        sceneAt(name, 400, 860, 1f, content = { Recorded(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
            advance(1800)
            android.media.SfxLog.reset()
            fun resultSounds() = android.media.SfxLog.snapshot().filter { it.contains("VICTORY") || it.contains("DEFEAT") }
            fun resultHaptics() = android.media.SfxLog.snapshot().filter { it.contains("haptic REJECT") || it.contains("haptic CONFIRM") }
            ui { c.concede(0) }
            advance(3000)
            check(exists("敗北")) { "$name: no result" }
            notes += "after the result appeared: ${resultSounds()}"
            shot("0-result")
            repeat(3) { round ->
                tapNow("盤面を見る")
                advance(800)
                check(exists("結果に戻る")) { "$name: no peek bar" }
                tapNow("結果に戻る")
                advance(100)
                if (round == 0) shot("1-back-after-100ms")
                advance(2300)
                notes += "after peek+back #${round + 1}: ${resultSounds().size} result sounds, ${resultHaptics().size} haptics"
            }
            tapNow("ログを見る")
            advance(800)
            tapNow("閉じる")
            advance(800)
            notes += "after the log sheet: ${resultSounds().size} result sounds"
            notes += "all asks: ${android.media.SfxLog.snapshot()}"
            note(name, notes)
            check(resultSounds().size == 1) { "$name: the result sound was asked ${resultSounds().size} times: ${resultSounds()}" }
            check(resultHaptics().size == 1) { "$name: the result haptic was asked ${resultHaptics().size} times" }
            println("$name ok")
        }
        note(name, notes)
    }

    /**
     * RY-3：2人で1台。1P に出たお知らせ（魔法・罠ゾーンに空きが無い）を 1P が見て、消える前にターンを終える。
     * 覆いが出た時点で、見せ終えたお知らせは片付く：1P が次に端末を受け取ったとき（2ターン後）に、同じお知らせが
     * また出ることは無い（前は、消すための時計が覆いで止まり、お知らせが残って蒸し返された）。
     * まだ見ていない人あてのお知らせ（2P あて）は、これまでどおり、その人が受け取るまで待つ。
     */
    private fun passedNotice(name: String) {
        val repo = freshRepository()
        val deck = repo.library.decks.first()
        val c = DuelController(repo.library, com.cardforge.ui.DuelConfig(deck.id, deck.id, "1P", "2P", false, firstPlayer = 0))
        val s = c.state
        val p1 = s.players[0]
        // 1P の魔法・罠ゾーンを埋めておく：手札の魔法を発動しようとすると、エンジンが「空きが無い」と知らせる。
        // 埋めておく罠には効果を持たせない（応答の窓が開いて、端末が行き来しないように）。
        for (i in 0..4) {
            p1.spellTrapZones[i] = CardInstance(newId(), CardDef(id = newId(), name = "埋め札$i", kind = CardKind.TRAP))
                .also { it.ownerIndex = 0; it.faceDown = true; it.setOnTurn = 1 }
        }
        val spell = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "出せない魔法", kind = CardKind.SPELL,
                effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
            )
        ).also { it.ownerIndex = 0 }
        p1.hand.add(0, spell)
        val settings = com.cardforge.data.AppSettings(confirmEndTurn = false, hotseatHandover = true)
        val notes = mutableListOf<String>()
        val refused = "空きが無い"
        val waiting = "2Pだけへのお知らせ"

        sceneAt(name, 400, 860, 1f, content = { DuelTable(c, repo.library.master, {}, {}, settings = settings) }) {
            advance(1500)
            takePhone()
            advance(900)
            val accepted = ui { c.act { activateCard(spell, p1) } }
            advance(300)
            notes += "1P's refused action: accepted=$accepted toasts=${c.toasts.map { it.text to it.playerIndex }} on screen=${exists(refused)}"
            check(exists(refused)) { "$name: the engine's notice is not on screen: ${c.toasts}" }
            shot("0-notice-for-1p")
            // 2P あてのお知らせ：1P が持っている間は出ない。
            ui { c.toast(waiting, 1) }
            advance(100)
            check(!exists(waiting)) { "$name: a notice for 2P is shown to 1P" }
            tapNow("ターン終了")
            waitFor("the cover for 2P") { coverUp() }
            notes += "cover for 2P: toasts still stored=${c.toasts.map { it.text }}"
            val keptForOne = c.toasts.any { it.text.contains(refused) }
            takePhone()
            advance(300)
            val shownToTwo = exists(waiting)
            notes += "2P holds: 1P's old notice on screen=${exists(refused)}; the notice that waited for 2P on screen=$shownToTwo"
            shot("1-2p-holds")
            // 2P はすぐにターンを終える。途中の問い合わせは断る。
            var guard = 0
            while (!(coverUp() && c.waitingFor == 0) && guard++ < 300) {
                if (!coverUp() && c.holder == 1 && !c.busy && c.pendingPrompt == null && s.turnPlayerIndex == 1 && exists("ターン終了")) {
                    tapNow("ターン終了")
                }
                advance(100)
                when {
                    coverUp() && c.waitingFor == 1 -> takePhone()
                    coverUp() -> Unit
                    exists("発動しない") -> declineResponse()
                    exists("いいえ") -> tapNow("いいえ")
                    exists("進む") -> tapNow("進む")
                    else -> (c.pendingPrompt as? DuelPrompt.CardSelection)?.let { p ->
                        if (c.holder == p.playerIndex && p.min > 0) ui { c.resolveSelection(p.candidates.take(p.min), p) }
                    }
                }
            }
            check(coverUp() && c.waitingFor == 0) {
                "$name: the phone does not come back to 1P: turn=${s.turn} holder=${c.holder} waiting=${c.waitingFor} prompt=${c.pendingPrompt?.message}"
            }
            notes += "cover back to 1P at turn ${s.turn}: toasts stored=${c.toasts.map { it.text }}"
            takePhone()
            advance(400)
            val again = exists(refused)
            notes += "1P holds again (turn ${s.turn}): the old notice on screen=$again"
            shot("2-1p-holds-again")
            note(name, notes)
            check(!keptForOne) { "$name: the notice 1P had seen was kept when the phone was passed" }
            check(shownToTwo) { "$name: the notice that waited for 2P was not shown to 2P" }
            check(!again) { "$name: 1P's old notice came back a turn later" }
            println("$name ok")
        }
        note(name, notes)
    }
}
