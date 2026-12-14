package render

import androidx.activity.compose.BackPresses
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import com.cardforge.data.DuelNames
import com.cardforge.data.LastSetup
import com.cardforge.data.MasterKind
import com.cardforge.data.canDuelWith
import com.cardforge.data.masterUsage
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.Deck
import com.cardforge.model.newId
import com.cardforge.ui.DeckEditScreen
import com.cardforge.ui.DuelConfig
import com.cardforge.ui.DuelScreen
import com.cardforge.ui.DuelSetupScreen
import com.cardforge.ui.MasterDataScreen
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream

/** ホーム・カード一覧・デッキ・デュエル準備・属性などの場面。書き方は Scenes.kt と README を参照。 */
object LibraryScenes {
    fun all(): Map<String, () -> Unit> = linkedMapOf(
        // 属性・種族などの名前の重なり（lib-18）: まったく同じ名前は入力欄の下で止まり、
        // 全角・半角や大文字・小文字だけ違う名前は「保存」を押しても足されない（ダイアログは開いたまま）。
        "lib-master-names" to { masterNames() },
        // デッキ編集の下書き（DeckDraftSaver）: 画面を作り直しても（アプリが裏で終了されて戻ったときと同じ）、
        // 保存していない編集が残る。保存はしていないので、ライブラリは変わらない。
        "lib-deck-draft" to { deckDraft() },
        // デッキ編集の「戻る」（lib-04）: 変えていなければそのまま戻る。変えていれば確かめる
        // （編集を続ける／保存せずに戻る／保存して戻る）。端末の「戻る」も左上の矢印も同じ。
        "lib-deck-back" to { deckBack() },
        // デュエルの設定（lib-09 / lib-21）: 前回の設定から始まり、始めると覚える。消されたデッキ・使えなくなった
        // デッキは使える最初のデッキに戻る。2人で交代するときの名前は「1P」「2P」。
        "lib-setup-last" to { setupLast() },
        // デッキ編集を開くと、もう無いカードとトークン（一覧に出ず、ほかに外す手段が無い）を外す。保存すると直る。
        "lib-deck-repair" to { deckRepair() },
        // デッキ編集で1枚減らして同じカードを1枚増やしただけ（中身は元どおり、並びだけが変わる）なら、
        // 「戻る」で確かめずにそのまま戻る（r-data-05）。ほかのカードを増やしたら確かめる（対照）。
        "lib-deck-noop" to { deckNoop() },
        // 同じ名前のカードを2種類作り、合わせて4枚入れたデッキ（ID で数えていた頃は使えた）をデッキ編集で開く。
        // 3枚までに直って開き（開いただけでは保存しない）、保存するとデュエルに使える。＋ は同名カードを合わせて数える。
        "lib-deck-same-name" to { deckSameName() },
        // カード一覧で検索の文字と「魔法」の絞り込みを入れ、カードを開いて戻る（アプリの画面の重なりを通す）。
        // 文字も絞り込みも残っていること（以前は remember なので、戻ると消えていた）。
        "lib-filters-kept" to { filtersKept() },
        // レビュー b4 F9: 使えるデッキが無いデュエルの設定。デッキがあるのに使えないときは、デッキごとに理由を出す
        // （以前は40枚のデッキがあっても「20枚以上のデッキを作成してください」）。2つの大きさで撮る。
        "lib-setup-unusable" to { setupUnusable() },
        // 「デュエル開始」がいつも押せること（lib-01 / R2-1）: 4つの大きさ × AI・2人で、ボタンの全体が画面にあり、
        // 指で押すと始まる。中身はいちばん下まで送れる。
        "lib-setup-start" to { setupStart() },
        // デッキを選ぶシート（使えないデッキは理由つきで並び、選べない）と、2人で交代するときの名前。
        "lib-setup-pick" to { setupPick() },
        // ホームから遊び方と設定を開く（上のバーのボタンと、下の2つの箱）。前回のデュエル・使えるデッキが無いときの文。
        "lib-home" to { homeEntries() }
    )

    /** 日本語が「?」にならないよう、UTF-8 で書き出す。 */
    private val out = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")

    /** 画面を作り直す（保存状態を取り、いったん消してから、その状態で作り直す）。ShellScenes の同名の道具と同じ。 */
    private class Recreator {
        var alive by mutableStateOf(true)
        var registry by mutableStateOf(SaveableStateRegistry(restoredValues = null, canBeSaved = { true }))

        fun recreate(scene: Scene) {
            val saved = registry.performSave()
            alive = false
            scene.advance(32)
            registry = SaveableStateRegistry(restoredValues = saved, canBeSaved = { true })
            alive = true
            scene.advance(64)
        }
    }

    @Composable
    private fun Recreatable(recreator: Recreator, content: @Composable () -> Unit) {
        if (recreator.alive) {
            CompositionLocalProvider(LocalSaveableStateRegistry provides recreator.registry) { content() }
        }
    }

    private fun deckDraft() {
        val repo = freshRepository()
        val deck = repo.library.decks.first()
        val recreator = Recreator()
        scene("lib-deck-draft", { Recreatable(recreator) { DeckEditScreen(repo, deck.id, {}) } }) {
            shot("0")
            val before = dumpTexts().firstOrNull { it.contains(" / 60枚") }
            tapDesc("1枚減らす", 0); advance(200)
            tapDesc("1枚減らす", 0); advance(200)
            val edited = dumpTexts().firstOrNull { it.contains(" / 60枚") }
            shot("1-edited")
            recreator.recreate(this)
            val restored = dumpTexts().firstOrNull { it.contains(" / 60枚") }
            shot("2-after-recreate")
            out.println("CHECK lib-deck-draft before=$before edited=$edited restored=$restored kept: ${edited == restored && edited != before}")
            out.println("CHECK lib-deck-draft library unchanged (not saved): ${repo.library.decks.first() == deck}")
        }
    }

    private fun deckBack() {
        val sizes = listOf("400" to Triple(400, 860, 1f), "360fs13" to Triple(360, 640, 1.3f))
        for ((tag, size) in sizes) {
            val (w, h, fs) = size
            fun countText(s: Scene) = s.dumpTexts().firstOrNull { it.contains(" / 60枚") }

            // 1) 何も変えていなければ、確かめずにそのまま戻る。端末の「戻る」はこの画面では受けず、
            //    アプリの画面の重なり（AppRoot）がそのまま1つ戻す。矢印は onBack をすぐ呼ぶ。
            run {
                val repo = freshRepository()
                val deck = repo.library.decks.first()
                var backs = 0
                sceneAt("lib-deck-back-$tag-a", w, h, fs, content = { DeckEditScreen(repo, deck.id) { backs++ } }) {
                    val taken = BackPresses.press(); advance(300)
                    out.println("CHECK $tag unchanged: device Back is left to the app (not taken here), no question: ${!taken && !exists("保存していない変更があります")}")
                    tapDesc("戻る"); advance(300)
                    out.println("CHECK $tag unchanged: arrow leaves at once: ${backs == 1 && !exists("保存していない変更があります")}")
                }
            }

            // 2) 2枚減らして端末の「戻る」→ 確かめる → 編集を続ける（そのまま）→ もう一度「戻る」→ 保存せずに戻る。
            run {
                val repo = freshRepository()
                val deck = repo.library.decks.first()
                var backs = 0
                sceneAt("lib-deck-back-$tag-b", w, h, fs, content = { DeckEditScreen(repo, deck.id) { backs++ } }) {
                    tapDesc("1枚減らす", 0); advance(200)
                    tapDesc("1枚減らす", 0); advance(200)
                    val edited = countText(this)
                    BackPresses.press(); advance(300)
                    shot("1-asked")
                    out.println("CHECK $tag edited ($edited): device Back asks: ${exists("保存していない変更があります") && backs == 0}")
                    tapNow("編集を続ける"); advance(300)
                    out.println("CHECK $tag keep editing: dialog closed, edits kept: ${!exists("保存していない変更があります") && countText(this) == edited && backs == 0}")
                    BackPresses.press(); advance(300)
                    tapNow("保存せずに戻る"); advance(300)
                    out.println("CHECK $tag discard: left once, library unchanged: ${backs == 1 && repo.library.decks.first() == deck}")
                }
            }

            // 3) 2枚減らして左上の矢印 → 確かめる → 保存して戻る（ライブラリが 58 枚になる）。
            run {
                val repo = freshRepository()
                val deck = repo.library.decks.first()
                var backs = 0
                sceneAt("lib-deck-back-$tag-c", w, h, fs, content = { DeckEditScreen(repo, deck.id) { backs++ } }) {
                    tapDesc("1枚減らす", 0); advance(200)
                    tapDesc("1枚減らす", 0); advance(200)
                    tapDesc("戻る"); advance(300)
                    out.println("CHECK $tag arrow asks too: ${exists("保存していない変更があります") && backs == 0}")
                    tapNow("保存して戻る"); advance(300)
                    val saved = repo.library.decks.first()
                    out.println("CHECK $tag save and leave: left once, saved ${saved.size} cards: ${backs == 1 && saved.size == deck.size - 2}")
                }
            }

            // 4) 新しいデッキ: 開いてすぐ戻るなら何も聞かず、何も保存しない。
            run {
                val repo = freshRepository()
                var backs = 0
                sceneAt("lib-deck-back-$tag-d", w, h, fs, content = { DeckEditScreen(repo, null) { backs++ } }) {
                    val taken = BackPresses.press(); advance(300)
                    tapDesc("戻る"); advance(300)
                    out.println("CHECK $tag new deck untouched: no question, leaves at once, nothing saved: " +
                        "${!taken && backs == 1 && !exists("保存していない変更があります") && repo.library.decks.size == 1}")
                }
            }
        }
    }

    private fun setupLast() {
        val sizes = listOf("400" to Triple(400, 860, 1f), "360fs13" to Triple(360, 640, 1.3f))
        for ((tag, size) in sizes) {
            val (w, h, fs) = size
            val repo = freshRepository()
            val starter = repo.library.decks.first()
            val second = starter.copy(id = newId(), name = "二つ目")
            repo.upsertDeck(second)
            // 前回: 2人で交代・先攻ランダム・プレイヤー1は「二つ目」、プレイヤー2はスターター。
            repo.updateSettings {
                it.copy(lastSetup = LastSetup(versusAi = false, firstPlayer = null, deckAId = second.id, deckBId = starter.id))
            }
            var started: DuelConfig? = null
            sceneAt("lib-setup-last-$tag", w, h, fs, content = { DuelSetupScreen(repo, {}, { started = it }) }) {
                shot("0-prefilled")
                // デッキの欄は名前だけを出し、枚数と内訳は下の行に出る。2人で交代するときの呼び名は「1P」「2P」。
                val texts = dumpTexts()
                out.println("CHECK $tag prefilled decks: ${texts.indexOf("二つ目") in 0 until texts.indexOf("スターターデッキ")} hot-seat labels: ${exists("1Pのデッキ") && exists("2Pのデッキ")}")
                // 「デュエル開始」は下のバーに固定してあるので、どちらの大きさでも押せる（以前は 360x640・文字1.3倍で潰れていた。lib-01）。
                tapNow("デュエル開始"); advance(300)
                val c = started
                out.println("CHECK $tag started: names=${c?.playerAName}/${c?.playerBName} decks ok=${c?.deckAId == second.id && c?.deckBId == starter.id} first=${c?.firstPlayer} versusAi=${c?.versusAi}")
                out.println("CHECK $tag remembered: ${repo.settings.lastSetup}")
            }
            // 2人で交代のデュエル画面: 名前の欄と頭文字の丸で、2人を見分けられるか（以前は2人とも「プレイヤー」「プ」）。
            val (nameA, nameB) = DuelNames.resolve(versusAi = false)
            val config = DuelConfig(starter.id, starter.id, nameA, nameB, versusAi = false, firstPlayer = 0)
            sceneAt("lib-setup-last-$tag-duel", w, h, fs, content = { DuelScreen(repo, config) {} }) {
                advance(1500)
                shot("0")
            }

            // 前回のデッキが消された／使えなくなった（トークン入り）: 使える最初のデッキから始まる。
            val repo2 = freshRepository()
            val starter2 = repo2.library.decks.first()
            val token = CardDef(id = newId(), name = "羊トークン", kind = CardKind.MONSTER, isToken = true)
            repo2.upsertCard(token)
            val broken = starter2.copy(id = newId(), name = "トークン入り", cardIds = starter2.cardIds.drop(1) + token.id)
            repo2.upsertDeck(broken)
            repo2.updateSettings { it.copy(lastSetup = LastSetup(deckAId = broken.id, deckBId = "deleted-deck")) }
            sceneAt("lib-setup-last-$tag-fallback", w, h, fs, content = { DuelSetupScreen(repo2, {}, {}) }) {
                shot("0")
                out.println("CHECK $tag fallback: starter chosen for both: ${dumpTexts().count { it == "スターターデッキ" } == 2} broken deck not chosen: ${!exists("トークン入り")}")
            }
        }
    }

    /**
     * 「デュエル開始」がいつも押せること（lib-01 / R2-1）。よくある大きさと文字の拡大率で、ボタンの全体が画面の中にあるのを
     * 確かめ、指でその場所を押して、デュエルが始まるのを見る。欄の多い「2人で交代」（名前の欄が増える）でも同じ。
     * 中身はいちばん下まで送れて、バーに隠れない。
     */
    private fun setupStart() {
        val sizes = listOf(
            Quad("360", 360, 640, 1f), Quad("360fs13", 360, 640, 1.3f),
            Quad("393x780", 393, 780, 1f), Quad("400fs13", 400, 860, 1.3f)
        )
        for ((tag, w, h, fs) in sizes) {
            for (hotseat in listOf(false, true)) {
                val repo = freshRepository()
                if (hotseat) repo.updateSettings { it.copy(lastSetup = LastSetup(versusAi = false)) }
                var started: DuelConfig? = null
                val name = "lib-setup-start-$tag-${if (hotseat) "2p" else "ai"}"
                sceneAt(name, w, h, fs, content = { DuelSetupScreen(repo, {}, { started = it }) }) {
                    shot("0")
                    val button = node("デュエル開始").fetchSemanticsNode()
                    val top = button.positionInWindow.y / density
                    val height = button.size.height / density
                    val width = button.size.width / density
                    val whole = top >= 0f && top + height <= hDp + 0.5f && height >= 48f
                    // いちばん下まで送る。最後の行（ルールへの入口）が、下のバーより上に全部見えること。
                    swipe(wDp / 2f, hDp * 0.6f, wDp / 2f, hDp * 0.1f); advance(1200)
                    swipe(wDp / 2f, hDp * 0.6f, wDp / 2f, hDp * 0.1f); advance(1200)
                    shot("1-end")
                    val last = node("ルールを確かめる").fetchSemanticsNode()
                    val lastBottom = (last.positionInWindow.y + last.size.height) / density
                    val lastSeen = last.boundsInWindow.height >= last.size.height - 1f && lastBottom <= top + 0.5f
                    // 指で押す（意味づけの「押す」ではなく、画面のその場所に触る）。
                    tapAt(button.positionInWindow.x / density + width / 2f, top + height / 2f); advance(300)
                    out.println(
                        "CHECK $name button ${"%.0f".format(width)}x${"%.0f".format(height)}dp at y=${"%.0f".format(top)} of $hDp: whole on screen: $whole " +
                            "content end above the bar: $lastSeen started by touch: ${started != null}" +
                            (started?.let { " (${it.playerAName} vs ${it.playerBName})" } ?: "")
                    )
                }
            }
        }
    }

    /**
     * デュエルの準備でデッキを選ぶ（lib-09）。一覧には使えないデッキも理由つきで並び、押しても選ばれない。
     * 使えるデッキを選ぶと欄に入り、その内容で始まる。2人で交代するときは名前を入れられ、先攻の選択肢もその名前になる。
     */
    private fun setupPick() {
        for ((tag, w, h, fs) in listOf(Quad("360", 360, 640, 1f), Quad("400fs13", 400, 860, 1.3f), Quad("360fs13", 360, 640, 1.3f))) {
            val repo = freshRepository()
            val starter = repo.library.decks.first()
            val second = starter.copy(id = newId(), name = "二つ目のデッキ")
            repo.upsertDeck(second)
            repo.upsertDeck(Deck(id = newId(), name = "作りかけ", cardIds = starter.cardIds.take(12)))
            var started: DuelConfig? = null
            sceneAt("lib-setup-pick-$tag", w, h, fs, content = { DuelSetupScreen(repo, {}, { started = it }) }) {
                tap("2人で交代"); advance(300)
                type("たろう", intoNodeWithText = "1人目の名前"); advance(200)
                shot("0-names")
                out.println("CHECK lib-setup-pick-$tag typed name is offered for the first turn and labels the deck: ${exists("たろうのデッキ") && dumpTexts().count { it == "たろう" } >= 1}")
                tap("2Pのデッキ"); advance(600)
                shot("1-sheet")
                val texts = dumpTexts().joinToString("\n")
                out.println("CHECK lib-setup-pick-$tag unusable deck listed with its reason: ${texts.contains("あと8枚でデュエルに使えます") && texts.contains("選べません")}")
                tapNow("作りかけ"); advance(400)
                out.println("CHECK lib-setup-pick-$tag tapping the unusable deck does nothing: ${exists("デッキを選ぶ")}")
                tapNow("二つ目のデッキ"); advance(700)
                shot("2-picked")
                out.println("CHECK lib-setup-pick-$tag sheet closed, deck in the field: ${!exists("デッキを選ぶ") && exists("二つ目のデッキ")}")
                tapNow("デュエル開始"); advance(300)
                val c = started
                out.println("CHECK lib-setup-pick-$tag started: ${c?.playerAName} vs ${c?.playerBName}, second deck for 2P: ${c?.deckBId == second.id && c?.deckAId == starter.id}, names kept: ${repo.settings.lastSetup?.nameA == "たろう"}")
            }
        }
    }

    /**
     * ホームから遊び方と設定に行ける（どちらも作ってあったが、どの画面からも開けなかった）。上のバーのボタンと、
     * いちばん下の2つの箱の、どちらからでも開く。アプリの土台（AppRoot）を通して確かめる。
     */
    private fun homeEntries() {
        for ((tag, w, h, fs) in listOf(Quad("360", 360, 640, 1f), Quad("400fs13", 400, 860, 1.3f), Quad("360fs13", 360, 640, 1.3f))) {
            val repo = freshRepository()
            sceneAt("lib-home-$tag", w, h, fs, content = { com.cardforge.ui.AppRoot(repo) }) {
                shot("0")
                // 上のバーの「遊び方」。
                tapDesc("遊び方"); advance(700)
                shot("1-help")
                val help = exists("効果の書き方") && !exists("デュエルを始める")
                tapDesc("戻る"); advance(700)
                // 上のバーの「設定」。
                tapDesc("設定"); advance(800)
                shot("2-settings")
                val settings = exists("サウンドテスト") || exists("効果音")
                swipe(wDp / 2f, hDp * 0.35f, wDp / 2f, hDp * 0.98f, ms = 200); advance(800)
                val closed = !exists("効果音")
                out.println("CHECK lib-home-$tag top bar: guide opens: $help settings open: $settings and close: $closed")
                // いちばん下の箱（文字で読める入口）。
                swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.1f); advance(1200)
                swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.1f); advance(1200)
                shot("3-bottom")
                tapNow("ルールと画面の見方"); advance(700)
                val helpFromTile = exists("効果の書き方") && !exists("デュエルを始める")
                tapDesc("戻る"); advance(700)
                tapNow("音・振動・演出の速さ"); advance(800)
                val settingsFromTile = exists("効果音")
                shot("4-settings-from-tile")
                out.println("CHECK lib-home-$tag tiles: guide opens: $helpFromTile settings open: $settingsFromTile")
            }
        }
        // 前回のデュエルの設定があるとき、使えるデッキが無いとき、カードもデッキも無いとき。
        run {
            val repo = freshRepository()
            val starter = repo.library.decks.first()
            repo.updateSettings { it.copy(lastSetup = LastSetup(versusAi = true, deckAId = starter.id, deckBId = starter.id)) }
            sceneAt("lib-home-last", 360, 640, 1f, content = { com.cardforge.ui.AppRoot(repo) }) {
                shot("0")
                out.println("CHECK lib-home-last names the last duel: ${exists("前回：「スターターデッキ」で AI")}")
            }
        }
        run {
            val repo = freshRepository()
            repo.library.decks.forEach { repo.deleteDeck(it.id) }
            sceneAt("lib-home-nodeck", 360, 640, 1.3f, content = { com.cardforge.ui.AppRoot(repo) }) {
                shot("0")
                out.println("CHECK lib-home-nodeck says what to do next: ${exists("デュエルに使えるデッキがまだありません")}")
            }
        }
    }

    private fun deckNoop() {
        for ((tag, w, h, fs) in listOf(Quad("400", 400, 860, 1f), Quad("360fs13", 360, 640, 1.3f))) {
            run {
                val repo = freshRepository()
                val deck = repo.library.decks.first()
                var backs = 0
                sceneAt("lib-deck-noop-$tag-a", w, h, fs, content = { DeckEditScreen(repo, deck.id) { backs++ } }) {
                    val before = dumpTexts().firstOrNull { it.contains(" / 60枚") }
                    tapDesc("1枚減らす", 0); advance(200)
                    tapDesc("1枚増やす", 0); advance(200)
                    val after = dumpTexts().firstOrNull { it.contains(" / 60枚") }
                    val taken = BackPresses.press(); advance(300)
                    shot("after-back")
                    out.println("CHECK $tag minus then plus ($before → $after): device Back is not taken, no question: " +
                        "${!taken && !exists("保存していない変更があります")}")
                    tapDesc("戻る"); advance(300)
                    out.println("CHECK $tag minus then plus: arrow leaves at once, library unchanged: " +
                        "${backs == 1 && !exists("保存していない変更があります") && repo.library.decks.first() == deck}")
                }
            }
            // 対照: 1枚減らして、別のカードを1枚増やすと、中身が変わったので確かめる。
            run {
                val repo = freshRepository()
                val deck = repo.library.decks.first()
                var backs = 0
                sceneAt("lib-deck-noop-$tag-b", w, h, fs, content = { DeckEditScreen(repo, deck.id) { backs++ } }) {
                    tapDesc("1枚減らす", 0); advance(200)
                    tapDesc("1枚増やす", 1); advance(200)
                    BackPresses.press(); advance(300)
                    shot("asked")
                    out.println("CHECK $tag minus one card, plus another: device Back asks: ${exists("保存していない変更があります") && backs == 0}")
                }
            }
        }
    }

    private data class Quad(val tag: String, val w: Int, val h: Int, val fs: Float)

    private fun deckRepair() {
        val repo = freshRepository()
        val starter = repo.library.decks.first()
        val token = CardDef(id = newId(), name = "羊トークン", kind = CardKind.MONSTER, isToken = true)
        repo.upsertCard(token)
        val broken = starter.copy(cardIds = starter.cardIds.drop(2) + token.id + "deleted-card")
        repo.upsertDeck(broken)
        var backs = 0
        scene("lib-deck-repair", { DeckEditScreen(repo, broken.id) { backs++ } }) {
            shot("0")
            val count = dumpTexts().firstOrNull { it.contains(" / 60枚") }
            out.println("CHECK lib-deck-repair count shows the playable cards only: $count (listed ${broken.cardIds.size})")
            val taken = BackPresses.press(); advance(300)
            out.println("CHECK lib-deck-repair opening alone is not an unsaved change: ${!taken && !exists("保存していない変更があります")}")
            tapDesc("保存"); advance(300)
            val saved = repo.library.decks.first { it.id == broken.id }
            out.println("CHECK lib-deck-repair saved: ${saved.cardIds == starter.cardIds.drop(2)} usable again: ${repo.library.canDuelWith(saved)} backs=$backs")
        }
    }

    private fun deckSameName() {
        val repo = freshRepository()
        val scroll = repo.library.cards.first { it.name == "知識の巻物" }
        val twin = scroll.copy(id = newId())
        repo.upsertCard(twin)
        val others = repo.library.cards.filter { it.name != "知識の巻物" && !it.isToken }.map { it.id }
        val deck = Deck(id = newId(), name = "双子", cardIds = others + listOf(scroll.id, twin.id, scroll.id, twin.id))
        repo.upsertDeck(deck)
        out.println("CHECK lib-deck-same-name usable before opening: ${repo.library.canDuelWith(deck)} (expect false)")
        var backs = 0
        scene("lib-deck-same-name", { DeckEditScreen(repo, deck.id) { backs++ } }) {
            shot("0")
            val count = dumpTexts().firstOrNull { it.contains(" / 60枚") }
            out.println("CHECK lib-deck-same-name opens with three of the name: $count (listed ${deck.cardIds.size})")
            val taken = BackPresses.press(); advance(300)
            out.println("CHECK lib-deck-same-name opening alone is not an unsaved change: ${!taken && !exists("保存していない変更があります")}")
            tapDesc("保存"); advance(300)
            val saved = repo.library.decks.first { it.id == deck.id }
            val named = saved.cardIds.count { it == scroll.id || it == twin.id }
            out.println("CHECK lib-deck-same-name saved with 3 of the name: ${named == 3} usable now: ${repo.library.canDuelWith(saved)} backs=$backs")
        }
    }

    private fun setupUnusable() {
        for ((tag, size) in listOf("400" to Triple(400, 860, 1f), "360fs13" to Triple(360, 640, 1.3f))) {
            val repo = freshRepository()
            val scroll = repo.library.cards.first { it.name == "知識の巻物" }
            val twin = scroll.copy(id = newId())
            repo.upsertCard(twin)
            val others = repo.library.cards.filter { it.name != "知識の巻物" && !it.isToken }.map { it.id }
            repo.library.decks.forEach { repo.deleteDeck(it.id) }
            repo.upsertDeck(Deck(id = newId(), name = "双子", cardIds = others + listOf(scroll.id, twin.id, scroll.id, twin.id)))
            repo.upsertDeck(Deck(id = newId(), name = "作りかけ", cardIds = others.take(10)))
            val (w, h, fs) = size
            var opened = 0
            sceneAt("lib-setup-unusable-$tag", w, h, fs, content = { DuelSetupScreen(repo, {}, {}, onOpenDecks = { opened++ }) }) {
                advance(300)
                shot("0")
                val texts = dumpTexts().joinToString("\n")
                tap("デッキの一覧を開く"); advance(200)
                out.println("CHECK lib-setup-unusable-$tag offers the way to the decks: ${opened == 1} no start button: ${!exists("デュエル開始")}")
                out.println("CHECK lib-setup-unusable-$tag names the deck and why: ${texts.contains("「双子」：デュエルに使えません（「知識の巻物」が4枚）")}")
                out.println("CHECK lib-setup-unusable-$tag no longer asks for a 20-card deck: ${!texts.contains("20枚以上のデッキを作成してください")}")
            }
        }
    }

    private fun filtersKept() {
        val repo = freshRepository()
        scene("lib-filters-kept", { com.cardforge.ui.AppRoot(repo) }) {
            tap("カードを作る"); advance(400)
            type("アララギ", intoNodeWithText = "カード名で検索"); advance(300)
            tap("魔法"); advance(300)
            shot("0-filtered")
            val before = dumpTexts().filter { t -> repo.library.cards.any { it.name == t } }
            tap(before.first()); advance(600)
            shot("1-editor")
            tapDesc("戻る"); advance(600)
            shot("2-back")
            val after = dumpTexts().filter { t -> repo.library.cards.any { it.name == t } }
            out.println("CHECK lib-filters-kept search text kept: ${exists("アララギ")} same cards listed: ${before == after} ($before)")
            out.println("CHECK lib-filters-kept only spells listed: ${after.all { n -> repo.library.cards.first { it.name == n }.kind == CardKind.SPELL }}")
        }
    }

    private fun masterNames() {
        for ((tag, size) in listOf("400" to Triple(400, 860, 1f), "360fs13" to Triple(360, 640, 1.3f))) {
            val repo = freshRepository()
            repo.addMasterEntry(MasterKind.ATTRIBUTE, "Light")
            val (w, h, fs) = size
            sceneAt("lib-master-names-$tag", w, h, fs, content = { MasterDataScreen(repo, {}) }) {
                shot("0")
                tapDesc("属性を追加"); advance(300)
                type("闇", intoNodeWithText = "名前"); advance(200)
                shot("1-exact-duplicate")
                out.println("CHECK $tag exact duplicate shown: ${exists("同じ名前がすでにあります")}")
                tapNow("保存"); advance(300)
                out.println("CHECK $tag exact duplicate not added: ${repo.library.master.attributes.count { it.name == "闇" } == 1}")
                tapNow("キャンセル"); advance(300)

                tapDesc("属性を追加"); advance(300)
                type("ＬＩＧＨＴ", intoNodeWithText = "名前"); advance(200)
                tapNow("保存"); advance(300)
                shot("2-width-duplicate-stays-open")
                out.println("CHECK $tag width duplicate not added: ${repo.library.master.attributes.none { it.name == "ＬＩＧＨＴ" }}")
                out.println("CHECK $tag dialog still open: ${exists("属性を追加")}")
                tapNow("キャンセル"); advance(300)

                tapDesc("属性を追加"); advance(300)
                type("雷", intoNodeWithText = "名前"); advance(200)
                tapNow("保存"); advance(300)
                shot("3-new-name-added")
                out.println("CHECK $tag new name added: ${repo.library.master.attributes.any { it.name == "雷" }} dialog closed: ${!exists("属性を追加")}")
                out.println("USAGE $tag " + repo.library.masterUsage(MasterKind.ATTRIBUTE).joinToString { "${it.entry.name}=${it.label}" })
            }
        }
    }
}
