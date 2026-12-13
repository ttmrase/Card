package render

import com.cardforge.game.CardInstance
import com.cardforge.game.PromptPurpose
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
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
            put("duel-response${size.suffix}") { responsePrompts("duel-response${size.suffix}", size) }
            put("duel-hidden${size.suffix}") { hiddenCards("duel-hidden${size.suffix}", size) }
            put("duel-endturn${size.suffix}") { endTurnConfirm("duel-endturn${size.suffix}", size) }
            put("duel-empty-window${size.suffix}") { emptyWindow("duel-empty-window${size.suffix}", size) }
        }
        // 戻る（デスクトップでは Esc）の扱い。見た目ではなく振る舞いの確認なので、大きさは1つだけ。
        put("duel-back") { backPresses("duel-back", sizes.first()) }
        // エンジンが出す合図（セット・反転・無効・命中・手札に加える）と、その音の順番。振る舞いの確認なので1つだけ。
        put("duel-signals") { engineSignals("duel-signals", sizes.first()) }
        // CPU の1ターンを、演出の速さ3段階で通す（止まらないこと・おおよその長さ）。振る舞いの確認なので1つだけ。
        put("duel-cpu-pace") { cpuPace("duel-cpu-pace") }
        // 2つのコストで同じカードを見せたあと「直前に扱ったカード」から選ぶ（レビュー b4 第4回 F4-11：一覧に同じカードが
        // 2度並び、画面が落ちていた）。振る舞いの確認なので1つだけ。
        put("duel-reveal-twice") { revealTwiceSelect("duel-reveal-twice", sizes.first()) }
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
            if (size.suffix.isEmpty()) {
                // 盤面の位置は 400x860 のときだけ分かっている（README）。相手モンスターの列 y=344。
                tapAt(278f, 344f)
                advance(400)
                val leaked = secretNames.filter { exists(it) }
                notes += "tap on the CPU's face-down monster: names on screen=$leaked"
                shot("0-tap-face-down")
                check(leaked.isEmpty()) { "face-down card opened: $leaked" }
                tapAt(122f, 344f)
                advance(500)
                shot("1-tap-face-up")
                notes += "tap on a face-up monster: live ATK 2400 shown=${exists("2400")}"
                check(exists("2400")) { "face-up preview did not open with the live ATK" }
                pressBack()
            }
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

    /** 端末の「戻る」（デスクトップでは Esc）。開いている詳細を閉じる。 */
    @OptIn(ExperimentalTestApi::class)
    private fun Scene.pressBack() {
        node("閉じる").performKeyInput { pressKey(Key.Escape) }
        advance(400)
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
     * 問い合わせのダイアログで「戻る」を押す（デスクトップの Esc）。外側を押しても何も答えない。
     * やめられる選択は「やめる」、選ばなくてよい応答は「発動しない」、はい／いいえは「いいえ」になる。
     */
    @OptIn(ExperimentalTestApi::class)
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

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            fun back(onText: String) {
                node(onText).performKeyInput { pressKey(Key.Escape) }
                advance(300)
            }
            advance(300)

            // --- やめられるコストの選択：戻る＝やめる ---
            ui { c.act { activateCard(spell, me) } }
            advance(300)
            val cost = c.pendingPrompt as? DuelPrompt.CardSelection
            check(cost != null && cost.cancellable) { "コストの選択が出ていない" }
            tapAt(20f, 120f)
            check(c.pendingPrompt === cost) { "外側を押しただけで答えてしまった" }
            back("やめる")
            shot("0-cost-back")
            notes += "コストの選択で戻る: 残った問い合わせ=${c.pendingPrompt?.message} お知らせ=${c.toasts.map { it.text }}"
            check(c.pendingPrompt == null && me.hand.any { it === spell }) { "戻るで、やめにならなかった" }
            advance(2600)

            // --- 選ばなくてよい応答：戻る＝発動しない ---
            ui { c.act { normalSummon(scout, me, asSet = false) } }
            advance(900)
            val response = c.pendingPrompt as? DuelPrompt.CardSelection
            check(response != null && response.info.purpose == PromptPurpose.RESPONSE) { "応答の問い合わせが出ていない" }
            tapAt(20f, 120f)
            check(c.pendingPrompt === response) { "外側を押しただけで答えてしまった" }
            back("発動しない")
            advance(600)
            notes += "応答で戻る: 罠は伏せたまま=${trap.faceDown} 次の問い合わせ=${c.pendingPrompt?.message}"
            check(trap.faceDown) { "戻るで応答してしまった" }

            // --- はい／いいえ：外側では答えず、戻る＝いいえ ---
            val confirm = c.pendingPrompt as? DuelPrompt.Confirm
            check(confirm != null && confirm.info.purpose == PromptPurpose.OPTIONAL_TRIGGER) { "誘発効果の確認が出ていない" }
            val handBefore = me.hand.size
            tapAt(20f, 120f)
            shot("1-confirm-after-outside-tap")
            check(c.pendingPrompt === confirm) { "外側を押しただけで「いいえ」と答えてしまった" }
            back("いいえ")
            advance(600)
            notes += "確認で戻る: 残った問い合わせ=${c.pendingPrompt?.message} 手札 $handBefore → ${me.hand.size}"
            check(c.pendingPrompt == null && me.hand.size == handBefore) { "戻るで「いいえ」にならなかった" }
            shot("2-done")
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

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            advance(300)

            // --- 召喚 → 相手への応答の問い合わせ → 自分の「〜できる」効果の確認 ---
            ui { c.act { normalSummon(scout, me, asSet = false) } }
            advance(900)
            val response = c.pendingPrompt as? DuelPrompt.CardSelection
            check(response != null && response.info.purpose == PromptPurpose.RESPONSE) { "召喚への応答の問い合わせが出ていない" }
            val t = response.info.trigger
            notes += "応答の問い合わせ: 相手=${s.players[response.playerIndex].name} 文面=${response.message}"
            notes += "  データ: 種類=${t?.kind} した人=${t?.playerIndex} カード=${t?.card?.card?.name} 対象=${t?.target?.card?.name} 要約=${t?.summary}"
            shot("0-response-to-summon")
            declineResponse()
            advance(900)

            val confirm = c.pendingPrompt as? DuelPrompt.Confirm
            check(confirm != null && confirm.info.purpose == PromptPurpose.OPTIONAL_TRIGGER) { "誘発効果の確認が出ていない" }
            notes += "確認: ${confirm.message} / 効果の文=${confirm.info.optionTexts} / きっかけ=${confirm.info.trigger?.summary}"
            check(exists("ドローする")) { "確認に効果の文が出ていない" }
            shot("1-optional-trigger")
            tap("いいえ")
            advance(900)
            check(!c.busy) { "召喚の処理が終わっていない" }

            // --- 攻撃 → 応答の問い合わせ →「このターンは応答しない」 ---
            ui { s.phase = Phase.BATTLE }
            val attacker = me.monsterZones[1]!!
            val defender = foe.monsterZones[1]!!
            advance(2600)
            ui { c.act { declareAttack(attacker, defender) } }
            advance(900)
            val onAttack = c.pendingPrompt as? DuelPrompt.CardSelection
            check(onAttack != null && onAttack.info.purpose == PromptPurpose.RESPONSE) { "攻撃への応答の問い合わせが出ていない" }
            val a = onAttack.info.trigger
            notes += "攻撃への応答: 種類=${a?.kind} 攻撃するカード=${a?.card?.card?.name} 攻撃されるカード=${a?.target?.card?.name} 直接攻撃=${a?.directAttack}"
            check(a?.target === defender) { "攻撃されるモンスターが伝わっていない" }
            shot("2-response-to-attack")

            check(ui { c.declineResponsesThisTurn(onAttack) }) { "「このターンは応答しない」を受け付けない" }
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
        c.handoverEnabled = true
        // 選べるものの無い窓は「厳しい窓」のときだけ出る（決定 D3）。
        c.hotseatStrictWindows = true

        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}) }) {
            check(ui { c.confirmHandover() }) { "$name: 始めの受け渡しが無い" }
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
            check(ui { c.confirmHandover() }) { "$name: 受け渡しを受け付けない" }
            advance(600)
            shot("0-empty-response-window")
            check(ui { c.resolveSelection(emptyList(), window) }) { "$name: 「発動しない」を受け付けない" }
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
            ui { c.act { activateCard(twoFaced, me) } }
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
            ui { c.act { activateCard(either, me) } }
            advance(900)
            val branch = c.pendingPrompt as? DuelPrompt.Options
            check(branch != null && !branch.cancellable) { "場合分けの選択が出ていない" }
            notes += "問い合わせ: ${branch.message} / 対象=${branch.subject?.card?.name} / やめられる=${branch.cancellable}"
            branch.options.forEachIndexed { i, label -> notes += "  $label → ${branch.textOf(i)}" }
            check(!exists("やめる")) { "やめられない選択に「やめる」が出ている" }
            shot("2-choose-one")

            // 閉じようとしても、勝手に1つ目が選ばれない。
            check(!ui { c.cancelPrompt(branch) } && c.pendingPrompt === branch) { "閉じる操作で問い合わせが消えた" }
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
            ui { c.act { activateCard(spell, me) } }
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
            ui { c.act { normalSummon(big, me, asSet = false) } }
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
        // ここで見るのは2回押しの扱い。「ターン終了」の前の確認は切っておく（確認は duel-endturn で見る）。
        val noConfirm = com.cardforge.data.AppSettings(confirmEndTurn = false)
        sceneAt(name, size.w, size.h, size.font, content = { DuelTable(c, repo.library.master, {}, {}, settings = noConfirm) }) {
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

    /**
     * CPU の1ターンの長さを、設定の「演出の速さ」3段階で計る（AiPacing と DuelFx.caughtUp）。
     * デッキは毎回シャッフルされるので、CPU の手は回ごとに違う。長さはおおよその目安。
     */
    private fun cpuPace(name: String) {
        val notes = mutableListOf<String>()
        for (speed in com.cardforge.data.FxSpeed.entries) {
            val repo = freshRepository()
            val c = stagedDuel(repo, versusAi = true)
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
                            exists("いいえ") -> tap("いいえ")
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

    /**
     * 応答の問い合わせの「発動しない」を押す。
     * 見出しの文にも「発動しない」が入っているので、文字で探すと見出しのほうが先に当たる。
     * ボタンは後ろにあるので、見出しに入っているときは2つ目を押す。
     */
    private fun Scene.declineResponse() {
        val inTitle = exists("発動しない場合は")
        tap("発動しない", if (inTitle) 1 else 0)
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
                    exists("いいえ") -> tap("いいえ")
                }
            }
        }
        advance(1500)
    }
}
