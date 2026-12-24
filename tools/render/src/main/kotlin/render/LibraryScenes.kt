@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package render

import androidx.activity.compose.BackPresses
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.performClick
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
        "lib-home" to { homeEntries() },
        // カード一覧: 検索（種族・ひらがな・効果の文）、種類とカテゴリの絞り込み、当てはまるものが無いとき、並び順。
        "lib-cards-search" to { cardsSearch() },
        // カード一覧: 消したあとの「元に戻す」。使っていないカードは聞かずに消え、デッキのカードは影響を見せてから消す。
        "lib-cards-undo" to { cardsUndo() },
        // カード一覧: 取り込みの下見 → 1枚ずつの扱い → 結果 → 元に戻す（ファイル選びは場面が用意する）。
        "lib-cards-import" to { cardsImport() },
        // カード一覧: 保存して戻ったカード・新しいカード・複製したカードまで送って、知らせる。
        "lib-cards-return" to { cardsReturn() },
        // デッキ編集: 新しいデッキを組む（足りない枚数・3枚まで・同名の別カードと合わせて3枚・内訳・入れたカードだけ・名前・保存）。
        // 60枚のデッキに入れようとしたとき。
        "lib-deck-build" to { deckBuild() },
        // デッキの一覧: 行の状態、使えない理由、対戦・書き出し・複製・削除と元に戻す、保存して戻ったときの知らせ。
        "lib-decks" to { deckList() },
        // 属性・種族・カテゴリ: タブ、使っているカードの数、消すと何が起きるか、元に戻す、名前を変える。
        "lib-master" to { masterUsageScene() },
        // カード一覧を絵で並べる（切り替え・押す・長押し・複製・絞り込み）。
        "lib-cards-grid" to { cardsGrid() },
        // カード一覧: 書き出す内容を選ぶシート → 書き出す。外したカードが自動で入るときの知らせ。
        "lib-cards-export" to { cardsExport() },
        // 一覧の画面の音と振動: 状態が変わる操作にだけ付くこと（デッキの ±・入れられない・保存・削除・元に戻す・デュエル開始）。
        "lib-sounds" to { librarySounds() },
        // カードが1枚も無いとき（作る・取り込む）、トークンだけがあるとき。
        "lib-cards-empty" to { cardsEmpty() },
        // レビュー RX-1: よその人のファイルの ID が、一覧の見出しの鍵と同じ文字（"#filters"・"#end" など）でも、
        // 取り込んだあと、どの一覧も開ける（鍵が重なって一覧が例外を投げ、開くたびにアプリが落ちていた）。
        "lib-hostile-ids" to { hostileIds() },
        // レビュー RX-2: 取り込みの下見に、まったく同じ文の知らせが2つあっても開ける
        // （同じ名前のデッキが2つあり、どちらにも、どこにも無いカードが入っているファイル）。
        "lib-import-same-notes" to { importSameNotes() },
        // 「元に戻す」が出ている間も、一覧のいちばん下の行を、知らせの上まで送れる（行・絵・属性の一覧・保存した効果）。
        "lib-undo-room" to { undoRoom() }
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
                sceneAt("lib-deck-back-$tag-a", w, h, fs, content = { DeckEditScreen(repo, deck.id, { backs++ }) }) {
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
                sceneAt("lib-deck-back-$tag-b", w, h, fs, content = { DeckEditScreen(repo, deck.id, { backs++ }) }) {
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
                sceneAt("lib-deck-back-$tag-c", w, h, fs, content = { DeckEditScreen(repo, deck.id, { backs++ }) }) {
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
                sceneAt("lib-deck-back-$tag-d", w, h, fs, content = { DeckEditScreen(repo, null, { backs++ }) }) {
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
                tapNow("音・振動・演出"); advance(800)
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

    /** カードの検索欄の案内の文（何も入っていない欄は、この文で探す）。 */
    private const val HINT = "名前・効果・種族で検索"

    /** よく使う3つの大きさ: 360x640、400x860・文字1.3倍、360x640・文字1.3倍。 */
    private val threeSizes = listOf(Quad("360", 360, 640, 1f), Quad("400fs13", 400, 860, 1.3f), Quad("360fs13", 360, 640, 1.3f))

    /** いま組まれている行のうち、カードの名前のもの（上から）。 */
    private fun Scene.cardNames(repo: com.cardforge.data.LibraryRepository): List<String> {
        val names = repo.library.cards.map { it.name }.toSet()
        return dumpTexts().filter { it in names }
    }

    /** 横に送れる行の中の文字を、画面の中に入れる（右に隠れていれば、行を左へなぞる）。 */
    private fun Scene.bringAcross(text: String) {
        repeat(6) {
            val n = node(text).fetchSemanticsNode()
            val cx = (n.positionInWindow.x + n.size.width / 2f) / density
            val cy = (n.positionInWindow.y + n.size.height / 2f) / density
            if (cx in 30f..(wDp - 30f)) return
            if (cx > wDp - 30f) swipe(wDp * 0.85f, cy, wDp * 0.35f, cy) else swipe(wDp * 0.35f, cy, wDp * 0.85f, cy)
            advance(1200)
        }
    }

    /**
     * 同じ文字が後ろの画面にもあるとき（一覧の行のタグと、シートの選択肢など）、いちばん手前の窓のものを押す。
     * シートやダイアログは後から組まれるので、当てはまる要素のうち最後のものがそれ。
     */
    private fun Scene.tapTop(text: String) {
        var count = 0
        while (runCatching { node(text, count).fetchSemanticsNode() }.isSuccess) count++
        node(text, count - 1).performClick()
        advance(150)
    }

    /** その文字の要素の全体が、画面の中に見えているか。 */
    private fun Scene.wholeOnScreen(text: String): Boolean {
        if (!exists(text)) return false
        val n = node(text).fetchSemanticsNode()
        return n.boundsInWindow.height >= n.size.height - 1f && n.boundsInWindow.width >= n.size.width - 1f && n.size.height > 0
    }

    /** 検索欄を空にしてから [text] を入れる。 */
    private fun Scene.search(text: String) {
        if (!exists(HINT)) { tapDesc("入力を消す"); advance(200) }
        if (text.isNotEmpty()) { type(text, intoNodeWithText = HINT); advance(300) }
    }

    /**
     * カード一覧の検索・絞り込み・並び順（lib-06 / lib-07 / lib-11）。種族の名前・ひらがな・効果の文でも見つかること、
     * 種類とカテゴリで絞れること、当てはまるものが無いときに解除できること、並び順が設定に残ること。
     */
    private fun cardsSearch() {
        for ((tag, w, h, fs) in threeSizes) {
            val repo = freshRepository()
            val all = repo.library.cards.filter { !it.isToken }
            sceneAt("lib-cards-search-$tag", w, h, fs, content = { com.cardforge.ui.CardListScreen(repo, {}, {}, {}) }) {
                shot("0")
                out.println("CHECK lib-cards-search-$tag starts newest first: ${cardNames(repo).firstOrNull() == all.last().name} count line: ${exists("${all.size}枚")}")

                search("ドラゴン")
                shot("1-by-race")
                val dragons = all.filter { c -> repo.library.master.races.firstOrNull { it.id == c.raceId }?.name?.contains("ドラゴン") == true }
                out.println("CHECK lib-cards-search-$tag finds by race name: ${dragons.isNotEmpty() && cardNames(repo).containsAll(dragons.map { it.name })} (${cardNames(repo)})")

                search("あららぎ")
                val araragi = all.filter { it.name.contains("アララギ") }.map { it.name }
                out.println("CHECK lib-cards-search-$tag hiragana finds katakana names: ${cardNames(repo).let { it.isNotEmpty() && araragi.containsAll(it) } && exists("${araragi.size}枚 / 全${all.size}枚")}")

                search("ドロー")
                shot("2-by-effect-text")
                val byText = cardNames(repo)
                out.println("CHECK lib-cards-search-$tag finds by effect text: ${byText.isNotEmpty() && byText.none { it.contains("ドロー") }} ($byText)")

                search("")
                tap("魔法"); advance(300)
                val spells = all.count { it.kind == CardKind.SPELL }
                out.println("CHECK lib-cards-search-$tag kind chip: ${exists("${spells}枚 / 全${all.size}枚")} only spells: ${cardNames(repo).all { n -> all.first { it.name == n }.kind == CardKind.SPELL }}")
                bringAcross("カテゴリ ▾")
                tap("カテゴリ ▾"); advance(600)
                shot("3-category-sheet")
                tapTop("「アララギ」"); advance(700)
                shot("4-spell-and-category")
                val both = all.filter { c -> c.kind == CardKind.SPELL && repo.library.master.categories.first { it.name == "アララギ" }.id in c.categoryIds }
                out.println("CHECK lib-cards-search-$tag category from the sheet: ${exists("${both.size}枚 / 全${all.size}枚")} chip shows it: ${exists("「アララギ」 ▾")}")

                search("ぜったいにないなまえ")
                shot("5-nothing")
                out.println("CHECK lib-cards-search-$tag nothing found says so: ${exists("当てはまるカードがありません")}")
                tap("絞り込みを解除"); advance(400)
                out.println("CHECK lib-cards-search-$tag cleared: ${exists("${all.size}枚") && !exists("/ 全") && exists(HINT)}")

                tap("新しい順"); advance(600)
                shot("6-sort-sheet")
                tapNow("レベル"); advance(700)
                shot("7-by-level")
                val top = all.filter { it.kind == CardKind.MONSTER }.maxByOrNull { it.level }!!
                out.println("CHECK lib-cards-search-$tag sort stored: ${repo.settings.cardSort} first row is the highest level: ${cardNames(repo).firstOrNull() == top.name}")

                bringAcross("トークン")
                tap("トークン"); advance(400)
                shot("8-tokens")
                out.println("CHECK lib-cards-search-$tag token mode with no tokens explains: ${exists("トークンがまだありません")}")
            }
        }
    }

    /**
     * 消したあとの「元に戻す」（lib-10 / C16）。どこにも使っていないカードは聞かずに消え、知らせから戻せる。
     * デッキに入っているカードは、何が起きるかを見せてから消し、戻すとデッキも元の枚数に戻る。知らせが時間で消えたら、もう戻せない。
     */
    private fun cardsUndo() {
        for ((tag, w, h, fs) in threeSizes) {
            val repo = freshRepository()
            val spare = CardDef(id = newId(), name = "試しの剣士", kind = CardKind.MONSTER, level = 3, atk = 1000, def = 1000)
            repo.upsertCard(spare)
            val start = repo.library
            sceneAt("lib-cards-undo-$tag", w, h, fs, content = { com.cardforge.ui.CardListScreen(repo, {}, {}, {}) }) {
                tapDesc("「試しの剣士」の操作"); advance(300)
                shot("0-row-menu")
                tapNow("削除する"); advance(400)
                shot("1-deleted")
                out.println("CHECK lib-cards-undo-$tag unused card: no question: ${!exists("カードを削除")} gone: ${repo.library.card(spare.id) == null} told: ${exists("カード「試しの剣士」を削除しました。")}")
                tapNow("元に戻す"); advance(500)
                shot("2-restored")
                out.println("CHECK lib-cards-undo-$tag undo: same library as before: ${repo.library == start} told: ${exists("元に戻しました。")}")

                // デッキに入っているカード。
                search("守護竜")
                tapDesc("「アララギの守護竜」の操作"); advance(300)
                tapNow("削除する"); advance(400)
                shot("3-asked")
                val dragon = start.cards.first { it.name == "アララギの守護竜" }
                val copies = start.decks.first().cardIds.count { it == dragon.id }
                out.println("CHECK lib-cards-undo-$tag card in a deck: asked with what happens: ${exists("カードを削除") && exists("${copies}枚（60→${60 - copies}枚）")}")
                tapNow("削除"); advance(500)
                shot("4-deleted")
                out.println("CHECK lib-cards-undo-$tag deleted: deck has ${repo.library.decks.first().size} cards, told: ${exists("デッキ1個から合わせて${copies}枚外しました")}")
                tapNow("元に戻す"); advance(500)
                out.println("CHECK lib-cards-undo-$tag undo brings the deck back: ${repo.library == start}")

                // 知らせが消えたら、もう戻せない（控えを捨てる）。
                search("")
                tapDesc("「試しの剣士」の操作"); advance(300)
                tapNow("削除する"); advance(400)
                val offered = repo.undoMessage != null
                advance(9000)
                shot("5-offer-over")
                out.println("CHECK lib-cards-undo-$tag offered once: while shown=$offered, after it went away undo kept=${repo.undoMessage != null} button gone=${!exists("元に戻す")}")
            }
        }
    }

    /**
     * 消した直後の知らせ（「元に戻す」）は一覧の上に重なる。その間に一覧をいちばん下まで送ると、最後の行が、知らせの
     * 下に隠れずに全部見えること。以前は、下の余白が丸いボタンの分しか無く、最後の行が知らせの下に残っていた。
     */
    private fun undoRoom() {
        val failures = mutableListOf<String>()
        var done = 0
        /** いちばん下まで送って、[last]（最後の行の「その他」）が、知らせ [message] より上にあるかを見る。 */
        fun Scene.endClears(scene: String, last: String, message: String) {
            repeat(4) { swipe(wDp / 2f, hDp * 0.6f, wDp / 2f, hDp * 0.2f, ms = 200) }
            advance(800)
            shot("end")
            val row = ui().onAllNodes(androidx.compose.ui.test.hasContentDescription(last)).fetchSemanticsNodes().first()
            val told = node(message).fetchSemanticsNode()
            done++
            verdict(scene, failures, "last row whole above the message", row.boundsInWindow.bottom <= told.boundsInWindow.top && row.boundsInWindow.height > 0f)
        }
        for ((tag, w, h, fs) in threeSizes) {
            for (grid in listOf(false, true)) {
                val repo = freshRepository()
                repo.library.cards.drop(8).forEach { repo.deleteCard(it.id) }
                repo.upsertCard(CardDef(id = newId(), name = "試しの剣士", kind = CardKind.MONSTER, level = 3, atk = 1000, def = 1000))
                repo.forgetUndo()
                val oldest = repo.library.cards.first().name
                if (grid) repo.updateSettings { it.copy(cardGrid = true) }
                val name = "lib-undo-room-$tag" + if (grid) "-grid" else ""
                sceneAt(name, w, h, fs, content = { com.cardforge.ui.CardListScreen(repo, {}, {}, {}) }) {
                    if (grid) {
                        longPress("試しの剣士"); advance(600)
                        bringAcross("削除する")
                        tapNow("削除する"); advance(600)
                        endClears(name, oldest, "カード「試しの剣士」を削除しました。")
                    } else {
                        tapDesc("「試しの剣士」の操作"); advance(300)
                        tapNow("削除する"); advance(400)
                        endClears(name, "「$oldest」の操作", "カード「試しの剣士」を削除しました。")
                    }
                }
            }
            val repo = freshRepository()
            val name = "lib-undo-room-$tag-master"
            sceneAt(name, w, h, fs, content = { com.cardforge.ui.MasterDataScreen(repo, {}) }) {
                val last = repo.library.master.attributes.last().name
                val unused = "炎"
                tapDesc("「$unused」の操作"); advance(300)
                tapNow("削除する"); advance(400)
                endClears(name, "「$last」の操作", "「$unused」")
            }
            // 長い名前の効果を消すと、知らせは4〜6行になる。いちばん下の行の「共有」「コピー」まで、その上へ送れること。
            val many = freshRepository()
            val effect = many.library.cards.first { it.effect?.isEmpty == false }.effect!!
            repeat(5) { many.saveEffectPreset("とこしえの園に咲く花の守り手たちの効果その$it（とても長い名前のもの）", effect) }
            many.forgetUndo()
            val long = "lib-undo-room-$tag-effects"
            sceneAt(long, w, h, fs, content = { com.cardforge.ui.SavedEffectsScreen(many, {}) }) {
                advance(300)
                val gone = many.library.effectPresets.first { exists(it.name) }.name
                tapDesc("「$gone」の操作"); advance(400)
                tapNow("削除する"); advance(500)
                repeat(4) { swipe(wDp / 2f, hDp * 0.5f, wDp / 2f, hDp * 0.2f, ms = 200) }
                advance(800)
                shot("end")
                val copy = ui().onAllNodes(androidx.compose.ui.test.hasText("コピー")).fetchSemanticsNodes().maxBy { it.positionInWindow.y }
                val told = node("を削除しました。").fetchSemanticsNode()
                done++
                verdict(long, failures, "last row whole above the message",
                    copy.positionInWindow.y + copy.size.height <= told.boundsInWindow.top && copy.boundsInWindow.height > 0f)
            }
        }
        conclude("lib-undo-room", failures, done, threeSizes.size * 4)
    }

    /**
     * 取り込み（lib-19）。本物の画面から: メニュー → ファイルを選ぶ（場面が中身を用意する）→ 下見 → 選ぶ → 結果 → 元に戻す。
     * 下見の間は何も書かれないこと、上書きで何が変わるかが出ること、「両方残す」「取り込まない」が効くこと、
     * 取り込まないカードの入ったデッキの知らせ、結果の文、「元に戻す」で取り込む前に戻ること。
     */
    private fun cardsImport() {
        for ((tag, w, h, fs) in threeSizes) {
            val repo = freshRepository()
            val file = repo.exportAll()
            // 手元を変える: 守護竜の攻撃力を変え（ファイルのカードは「上書きになる」）、門番を消す（ファイルのカードは「新しい」）。
            val dragon = repo.library.cards.first { it.name == "アララギの守護竜" }
            repo.upsertCard(dragon.copy(atk = dragon.atk + 300))
            val gate = repo.library.cards.first { it.name == "岩石の門番" }
            repo.deleteCard(gate.id)
            repo.forgetUndo()
            val before = repo.library
            android.content.FakeFiles.reset()
            android.content.FakeFiles.nextOpen = file.toByteArray()
            sceneAt("lib-cards-import-$tag", w, h, fs, content = { com.cardforge.ui.CardListScreen(repo, {}, {}, {}) }) {
                tapDesc("取り込み・書き出し"); advance(300)
                shot("0-menu")
                tapNow("ファイルから取り込む"); advance(900)
                shot("1-preview")
                val texts = dumpTexts().joinToString("\n")
                out.println("CHECK lib-cards-import-$tag preview: counts=${texts.contains("新しいカード1枚") && texts.contains("上書きになるカード1枚") && texts.contains("同じなので飛ばすカード18枚")} " +
                    "what changes=${texts.contains("攻撃力が${dragon.atk + 300}から${dragon.atk}に変わります")} nothing written=${repo.library === before}")
                out.println("CHECK lib-cards-import-$tag default outcome line: ${texts.contains("新しいカード1枚・上書きするカード1枚・上書きするデッキ1個を取り込みます。")}")

                reach("両方残す")
                tapNow("両方残す"); advance(300)
                out.println("CHECK lib-cards-import-$tag keep both: ${exists("別の名前で足すカード1枚")}")
                reach("岩石の門番")
                tapNow("岩石の門番"); advance(300)
                shot("2-new-card-skipped")
                out.println("CHECK lib-cards-import-$tag skipping the new card warns about the deck: ${exists("デッキ「スターターデッキ」の3枚は、取り込まないカードなので入りません。")}")
                tapNow("岩石の門番"); advance(300)
                out.println("CHECK lib-cards-import-$tag taken again, warning gone: ${!exists("取り込まないカードなので入りません")} still nothing written=${repo.library === before}")
                shot("3-chosen")

                tapNow("取り込む"); advance(600)
                Thread.sleep(400); advance(600)
                shot("4-result")
                val after = repo.library
                out.println("CHECK lib-cards-import-$tag result: ${exists("取り込みの結果") && exists("取り込みました：新しいカード1枚・別の名前で足したカード1枚・上書きしたデッキ1個。")}")
                out.println("CHECK lib-cards-import-$tag library: copy added=${after.cards.any { it.name == "アララギの守護竜（2）" && it.atk == dragon.atk }} " +
                    "mine kept=${after.card(dragon.id)?.atk == dragon.atk + 300} new card in=${after.card(gate.id) != null} deck=${after.decks.first().size}")
                tapNow("この取り込みを元に戻す"); advance(600)
                shot("5-undone")
                out.println("CHECK lib-cards-import-$tag undo: library as before the import: ${repo.library == before} told: ${exists("取り込みを元に戻しました。")}")
            }
        }
        // 読めないファイル: 理由を言い、何も変えない。
        run {
            val repo = freshRepository()
            val before = repo.library
            android.content.FakeFiles.reset()
            android.content.FakeFiles.nextOpen = "これは書き出しファイルではない".toByteArray()
            sceneAt("lib-cards-import-bad", 360, 640, 1.3f, content = { com.cardforge.ui.CardListScreen(repo, {}, {}, {}) }) {
                tapDesc("取り込み・書き出し"); advance(300)
                tapNow("ファイルから取り込む"); advance(600)
                shot("0")
                out.println("CHECK lib-cards-import-bad says why: ${exists("このファイルは読み込めませんでした。")} nothing changed: ${repo.library === before}")
                tapNow("閉じる"); advance(300)
                out.println("CHECK lib-cards-import-bad closes: ${!exists("取り込めませんでした")}")
            }
        }
    }

    /** シートやダイアログの中の一覧を、[text] の全体が見えるまで上へ送る。 */
    private fun Scene.reach(text: String) {
        repeat(12) {
            if (wholeOnScreen(text)) {
                val n = node(text).fetchSemanticsNode()
                // 下の固定の帯（これから起きること・ボタン）に隠れていないこと。
                if ((n.positionInWindow.y + n.size.height) / density < hDp - 190f) return
            }
            swipe(wDp / 2f, hDp * 0.62f, wDp / 2f, hDp * 0.38f, ms = 300)
            advance(1200)
        }
    }

    /**
     * 編集・新規作成・複製のあと、そのカードを見せる（lib-07 / C21）。カード編集の画面は通さず、一覧の側だけを確かめる:
     * 行を押して（編集を開いたことにして）、ライブラリを書き換え、画面を作り直す（編集から戻ったのと同じ）。
     */
    private fun cardsReturn() {
        for ((tag, w, h, fs) in threeSizes) {
            val repo = freshRepository()
            repo.updateSettings { it.copy(cardSort = com.cardforge.data.CardSort.OLDEST) }
            val recreator = Recreator()
            var opened: String? = null
            var creates = 0
            sceneAt("lib-cards-return-$tag", w, h, fs, content = {
                Recreatable(recreator) { com.cardforge.ui.CardListScreen(repo, {}, onEdit = { opened = it }, onCreate = { creates++ }) }
            }) {
                val first = cardNames(repo).first()
                tap(first); advance(300)
                val card = repo.library.cards.first { it.name == first }
                out.println("CHECK lib-cards-return-$tag row opens the editor: ${opened == card.id}")
                // 何も変えずに戻る。
                recreator.recreate(this); advance(600)
                out.println("CHECK lib-cards-return-$tag back without saving: nothing said: ${!exists("を保存しました")}")
                // 名前を変えて保存して戻る。
                tap(first); advance(300)
                repo.upsertCard(card.copy(name = "$first・改"))
                recreator.recreate(this); advance(600)
                shot("0-saved")
                out.println("CHECK lib-cards-return-$tag back after saving: told: ${exists("「$first・改」を保存しました。")}")
                advance(4000)

                // 新しいカード（古い順なので、いちばん下に入る）。作って戻ると、そこまで送られている。
                tapDesc("カードを作成"); advance(300)
                repo.upsertCard(CardDef(id = newId(), name = "できたての竜", kind = CardKind.MONSTER, level = 4, atk = 1500, def = 1200))
                recreator.recreate(this); advance(1500)
                shot("1-created")
                out.println("CHECK lib-cards-return-$tag new card: create called=${creates == 1} told=${exists("「できたての竜」を保存しました。")} row on screen=${wholeOnScreen("できたての竜")}")
                advance(4000)

                // 複製: 元のカードのすぐ下に「名前（2）」で入り、そこが見える。知らせの「開く」で編集へ。
                tapDesc("「できたての竜」の操作"); advance(300)
                tapNow("複製する"); advance(1500)
                Thread.sleep(200); advance(300)
                shot("2-duplicated")
                val copy = repo.library.cards.firstOrNull { it.name == "できたての竜（2）" }
                out.println("CHECK lib-cards-return-$tag duplicate: made=${copy != null} told=${exists("「できたての竜（2）」を作りました。")} row on screen=${wholeOnScreen("できたての竜（2）")}")
                tapNow("開く"); advance(300)
                out.println("CHECK lib-cards-return-$tag 「開く」 opens the copy: ${opened == copy?.id}")
                // 絵を押すと内容のシート。そこから編集へ。
                opened = null
                advance(6000)
                tapDesc("「できたての竜（2）」の内容を見る"); advance(700)
                shot("3-card-sheet")
                val sheet = exists("編集する") && exists("複製する")
                tapNow("編集する"); advance(700)
                out.println("CHECK lib-cards-return-$tag picture opens the card sheet: $sheet 「編集する」 opens the editor: ${opened == copy?.id}")
            }
        }
    }

    /** 場面の中の、部品を探す口。Scene.test は private なので、反射で取り出す（ComponentScenes と同じやり方）。 */
    private fun Scene.ui(): androidx.compose.ui.test.DesktopComposeUiTest =
        Scene::class.java.getDeclaredField("test").apply { isAccessible = true }.get(this)
            as androidx.compose.ui.test.DesktopComposeUiTest

    /**
     * デッキ編集のカードの行を、指で押す。上に固定された帯（枚数と検索欄）と下のバー（保存）のあいだに、行の全体が
     * 見えるところまで送ってから、行の真ん中（名前と要約のあたり）に触る。
     */
    private fun Scene.tapDeckRow(name: String) {
        repeat(8) {
            val row = node(name).fetchSemanticsNode()
            val top = row.positionInWindow.y / density
            val bottom = top + row.size.height / density
            val field = ui().onNode(androidx.compose.ui.test.hasContentDescription(HINT)).fetchSemanticsNode()
            val clearTop = (field.positionInWindow.y + field.size.height) / density
            val clearBottom = node("保存").fetchSemanticsNode().positionInWindow.y / density
            if (top >= clearTop && bottom <= clearBottom) {
                tapAt((row.positionInWindow.x + row.size.width * 0.45f) / density, (top + bottom) / 2f)
                advance(200)
                return
            }
            if (bottom > clearBottom) swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.55f, ms = 400)
            else swipe(wDp / 2f, hDp * 0.55f, wDp / 2f, hDp * 0.7f, ms = 400)
            advance(1200)
        }
        error("row never came clear: $name")
    }

    /** デッキ編集の、いまの枚数の文字（「58 / 60枚」）。 */
    private fun Scene.deckCount(): String? = dumpTexts().firstOrNull { it.contains(" / 60枚") }

    /**
     * デッキを組む（lib-03 / lib-08）。新しいデッキで: 足りない枚数の知らせ、行を押して入れる、3枚で止まって理由が出る、
     * 同じ名前の別のカードと合わせて3枚で止まって理由が出る、内訳、入れたカードだけ、名前を変える、保存。
     */
    private fun deckBuild() {
        for ((tag, w, h, fs) in threeSizes) {
            val repo = freshRepository()
            val scroll = repo.library.cards.first { it.name == "知識の巻物" }
            val twin = scroll.copy(id = newId())
            repo.upsertCard(twin)
            var backs = 0
            sceneAt("lib-deck-build-$tag", w, h, fs, content = { DeckEditScreen(repo, null, { backs++ }) }) {
                shot("0-new")
                val texts = dumpTexts().joinToString("\n")
                out.println("CHECK lib-deck-build-$tag new deck: count=${deckCount()} status=${texts.contains("あと20枚でデュエルに使えます")} " +
                    "hint=${texts.contains("行を押すと、そのカードが1枚入ります。")} a card row is on the first screen=${cardNames(repo).any { wholeOnScreen(it) }}")
                // 内訳と確かめを開くと、使えない理由の文が出る。
                tap("内訳と確かめ"); advance(600)
                shot("0b-check-open")
                out.println("CHECK lib-deck-build-$tag problem list when opened: ${exists("このままではデュエルに使えません") && exists("デュエルには20枚以上必要です（いま0枚。あと20枚入れてください）。")}")
                tap("内訳と確かめ"); advance(600)

                // 同じ名前のカードが2種類ある「知識の巻物」。新しい順なので、後から作った方（twin）が上。
                search("知識の巻物")
                swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.4f, ms = 400); advance(1200)
                tapDesc("1枚増やす", 0); advance(200)
                tapDesc("1枚増やす", 0); advance(200)
                tapDesc("1枚増やす", 1); advance(200)
                shot("1-three-of-a-name")
                out.println("CHECK lib-deck-build-$tag three of one name over two cards: count=${deckCount()} row says so=${exists("同名カード 計3枚")}")
                tapDesc("1枚増やす", 1); advance(300)
                shot("2-name-limit")
                out.println("CHECK lib-deck-build-$tag fourth of the name is refused with the reason: ${deckCount() == "3 / 60枚" && exists("同名カードは3枚までです（「知識の巻物」という名前の別のカードと合わせて3枚入っています）。")}")

                // ふつうの3枚（行を押して入れる）。4回目は理由が出る。（前の知らせが行に重なっているので、消えるのを待つ。）
                advance(3500)
                search("守護竜")
                repeat(3) { tapDeckRow("アララギの守護竜") }
                out.println("CHECK lib-deck-build-$tag row tap adds: ${deckCount() == "6 / 60枚"}")
                tapDeckRow("アララギの守護竜"); advance(300)
                shot("3-copy-limit")
                out.println("CHECK lib-deck-build-$tag fourth copy is refused with the reason: ${deckCount() == "6 / 60枚" && exists("同じカードは3枚までです。")}")
                advance(3500)

                search("")
                // 入れたカードだけ。
                tap("入れたカードだけ"); advance(400)
                shot("4-only-in-deck")
                out.println("CHECK lib-deck-build-$tag only what is in the deck: ${exists("3枚 / 全21枚") && cardNames(repo).let { it.isNotEmpty() && setOf("知識の巻物", "アララギの守護竜").containsAll(it) }}")
                tap("入れたカードだけ"); advance(300)

                // 内訳を開く。
                swipe(wDp / 2f, hDp * 0.4f, wDp / 2f, hDp * 0.8f, ms = 400); advance(1200)
                tap("内訳と確かめ"); advance(600)
                shot("5-breakdown")
                out.println("CHECK lib-deck-build-$tag breakdown: ${exists("モンスターのレベル") && exists("★7　3枚") && exists("モンスターの属性")}")
                tap("内訳と確かめ"); advance(600)

                // 名前を変える。
                tapDesc("デッキ名を変える"); advance(400)
                type("竜と巻物", intoNodeWithText = "デッキ名"); advance(200)
                shot("6-rename")
                tapNow("決定"); advance(400)
                out.println("CHECK lib-deck-build-$tag renamed in the title: ${exists("竜と巻物") && !exists("デッキ名を変える")}")

                tapNow("保存"); advance(400)
                val saved = repo.library.decks.lastOrNull()
                out.println("CHECK lib-deck-build-$tag saved: name=${saved?.name} cards=${saved?.size} left the screen=${backs == 1}")
            }
        }
        // キーボードが出ているとき（縦が半分になる）。検索欄に入ると上の内訳が送り出され、当てはまった行が見える。
        run {
            val repo = freshRepository()
            val deck = repo.library.decks.first()
            sceneAt("lib-deck-ime", 360, 640, 1f, imeDp = 280, content = { DeckEditScreen(repo, deck.id, {}) }) {
                shot("0")
                type("守護竜", intoNodeWithText = HINT); advance(800)
                shot("1-searching")
                out.println("CHECK lib-deck-ime the found row is on screen above the save bar: ${wholeOnScreen("アララギの守護竜") && node("アララギの守護竜").fetchSemanticsNode().let { (it.positionInWindow.y + it.size.height) / density } <= node("保存").fetchSemanticsNode().positionInWindow.y / density}")
            }
        }
        // カードの内容のシートから枚数を変える。
        for ((tag, w, h, fs) in listOf(Quad("360", 360, 640, 1f), Quad("360fs13", 360, 640, 1.3f))) {
            val repo = freshRepository()
            val deck = repo.library.decks.first()
            val first = repo.library.cards.last().name
            sceneAt("lib-deck-sheet-$tag", w, h, fs, content = { DeckEditScreen(repo, deck.id, {}) }) {
                tapDesc("「$first」の内容を見る"); advance(700)
                shot("0-three")
                val full = exists("このデッキに 3枚")
                tapNow("1枚減らす"); advance(300)
                val two = exists("このデッキに 2枚")
                shot("1-two")
                tapNow("1枚入れる"); advance(300)
                out.println("CHECK lib-deck-sheet-$tag count from the card sheet: 3=$full → 2=$two → 3=${exists("このデッキに 3枚")} reason at the limit (the deck is full again): ${exists("デッキは60枚までです。")}")
            }
        }
        // 60枚のデッキには、もう入らない。押すと理由が出る。カードの内容のシートでも同じ。
        for ((tag, w, h, fs) in listOf(Quad("360", 360, 640, 1f), Quad("360fs13", 360, 640, 1.3f))) {
            val repo = freshRepository()
            repo.upsertCard(CardDef(id = newId(), name = "試しの剣士", kind = CardKind.MONSTER, level = 3, atk = 1000, def = 1000))
            val deck = repo.library.decks.first()
            sceneAt("lib-deck-full-$tag", w, h, fs, content = { DeckEditScreen(repo, deck.id, {}) }) {
                tapDeckRow("試しの剣士"); advance(300)
                shot("0-full")
                out.println("CHECK lib-deck-full-$tag full deck refuses with the reason: ${deckCount() == "60 / 60枚" && exists("デッキは60枚までです。")}")
                advance(3500)
                tapDesc("「試しの剣士」の内容を見る"); advance(700)
                shot("1-sheet")
                out.println("CHECK lib-deck-full-$tag the card sheet says why too: ${exists("このデッキに 0枚") && exists("デッキは60枚までです。")}")
            }
        }
    }

    /**
     * デッキの一覧（lib-17 / lib-10）。行に枚数・内訳・状態、使えないデッキは理由を短く。メニューから、使えない理由（確かめの部品）、
     * 複製、書き出し、対戦、削除と「元に戻す」。編集から保存して戻ると、保存したデッキと枚数を言う。
     */
    private fun deckList() {
        for ((tag, w, h, fs) in threeSizes) {
            val repo = freshRepository()
            val starter = repo.library.decks.first()
            val token = CardDef(id = newId(), name = "羊トークン", kind = CardKind.MONSTER, isToken = true)
            repo.upsertCard(token)
            repo.upsertDeck(Deck(id = newId(), name = "作りかけ", cardIds = starter.cardIds.take(10)))
            val broken = starter.copy(id = newId(), name = "こわれたデッキ", cardIds = starter.cardIds.drop(2) + token.id + "deleted-card")
            repo.upsertDeck(broken)
            val recreator = Recreator()
            var opened: String? = null
            var duels = 0
            android.content.FakeFiles.reset()
            android.content.FakeFiles.acceptCreate = true
            sceneAt("lib-decks-$tag", w, h, fs, content = {
                Recreatable(recreator) { com.cardforge.ui.DeckListScreen(repo, {}, onEdit = { opened = it }, onCreate = {}, onDuel = { duels++ }) }
            }) {
                shot("0")
                val texts = dumpTexts().joinToString("\n")
                out.println("CHECK lib-decks-$tag rows: usable=${texts.contains("デュエルで使えます")} short reasons=${texts.contains("あと10枚") && texts.contains("無いカード1枚") && texts.contains("トークン入り")}")

                tapDesc("「こわれたデッキ」の操作"); advance(300)
                shot("1-menu")
                tapNow("使えない理由を見る"); advance(700)
                shot("2-reasons")
                val reasons = dumpTexts().joinToString("\n")
                out.println("CHECK lib-decks-$tag reasons in full: ${reasons.contains("このままではデュエルに使えません") && reasons.contains("もう無いカードが1枚入っています") && reasons.contains("トークン「羊トークン」が入っています。")}")
                tapNow("閉じる"); advance(700)

                tapDesc("「スターターデッキ」の操作"); advance(300)
                tapNow("このデッキで対戦する"); advance(300)
                out.println("CHECK lib-decks-$tag duel with this deck: called=${duels == 1} deck remembered for the setup=${repo.settings.lastSetup?.deckAId == starter.id}")

                tapDesc("「スターターデッキ」の操作"); advance(300)
                tapNow("ファイルに書き出す"); advance(400)
                out.println("CHECK lib-decks-$tag export: written=${android.content.FakeFiles.written.size == 1 && android.content.FakeFiles.written[0].size > 1000} told=${exists("「スターターデッキ」を書き出しました。")}")
                advance(3500)

                tapDesc("「スターターデッキ」の操作"); advance(300)
                tapNow("複製する"); advance(1200)
                Thread.sleep(200); advance(300)
                shot("3-duplicated")
                out.println("CHECK lib-decks-$tag duplicate: ${repo.library.decks.any { it.name == "スターターデッキ（2）" && it.cardIds == starter.cardIds }} told=${exists("「スターターデッキ（2）」を作りました。")} row on screen=${wholeOnScreen("スターターデッキ（2）")}")
                advance(3500)

                val before = repo.library
                tapDesc("「スターターデッキ（2）」の操作"); advance(300)
                tapNow("削除する"); advance(400)
                shot("4-delete-asked")
                out.println("CHECK lib-decks-$tag a deck is always asked about: ${exists("デッキを削除") && exists("「スターターデッキ（2）」（60枚）を削除します。")}")
                tapNow("削除"); advance(500)
                shot("5-deleted")
                out.println("CHECK lib-decks-$tag deleted: ${repo.library.decks.none { it.name == "スターターデッキ（2）" }} told=${exists("デッキ「スターターデッキ（2）」を削除しました。")}")
                tapNow("元に戻す"); advance(500)
                out.println("CHECK lib-decks-$tag undo: ${repo.library == before}")
                advance(3500)

                // 行を押して編集へ行き、2枚減らして保存して戻ったことにする。
                swipe(wDp / 2f, hDp * 0.4f, wDp / 2f, hDp * 0.8f); advance(1200)
                tap("スターターデッキ"); advance(300)
                repo.upsertDeck(starter.copy(cardIds = starter.cardIds.drop(2)))
                recreator.recreate(this); advance(800)
                shot("6-back-after-save")
                out.println("CHECK lib-decks-$tag back after saving: opened=${opened == starter.id} told=${exists("「スターターデッキ」を保存しました（58枚）。デュエルで使えます。")}")
            }
        }
        // デッキが1つも無いとき。
        run {
            val repo = freshRepository()
            repo.library.decks.forEach { repo.deleteDeck(it.id) }
            var creates = 0
            sceneAt("lib-decks-empty", 360, 640, 1.3f, content = { com.cardforge.ui.DeckListScreen(repo, {}, {}, onCreate = { creates++ }) }) {
                shot("0")
                tap("デッキを作る"); advance(200)
                out.println("CHECK lib-decks-empty says what a deck is and offers to make one: ${exists("デッキがまだありません") && creates == 1}")
            }
        }
    }

    /**
     * カード一覧を絵で並べる（lib-05）。上のバーのボタンで切り替わり、設定に残る。絵を押すと編集、長押しで内容
     * （複製・削除はそこから）。絞り込み・並び順・保存して戻ったときの知らせは、行の一覧と同じ。
     */
    private fun cardsGrid() {
        for ((tag, w, h, fs) in threeSizes) {
            val repo = freshRepository()
            val recreator = Recreator()
            var opened: String? = null
            sceneAt("lib-cards-grid-$tag", w, h, fs, content = {
                Recreatable(recreator) { com.cardforge.ui.CardListScreen(repo, {}, onEdit = { opened = it }, onCreate = {}) }
            }) {
                tapDesc("絵で並べる"); advance(500)
                shot("0-grid")
                val first = repo.library.cards.last()
                val cell = node(first.name).fetchSemanticsNode()
                val perRow = (wDp / (cell.size.width / density)).toInt()
                out.println("CHECK lib-cards-grid-$tag grid on and remembered: ${repo.settings.cardGrid} cards per row: $perRow cell ${"%.0f".format(cell.size.width / density)}dp wide")
                tap(first.name); advance(300)
                out.println("CHECK lib-cards-grid-$tag tap opens the editor: ${opened == first.id}")
                longPress(first.name); advance(700)
                shot("1-preview")
                out.println("CHECK lib-cards-grid-$tag long press shows the card with copy and delete: ${exists("編集する") && exists("複製する") && exists("削除する")}")
                tapTop("複製する"); advance(1500)
                Thread.sleep(200); advance(300)
                shot("2-duplicated")
                out.println("CHECK lib-cards-grid-$tag duplicate from the sheet: ${repo.library.cards.any { it.name == first.name + "（2）" }} shown: ${wholeOnScreen(first.name + "（2）")}")
                advance(4000)
                // いちばん上へ戻してから（絞り込みのチップは一覧と一緒に流れる。カードの表にも「魔法」の文字がある）。
                repeat(3) { swipe(wDp / 2f, hDp * 0.4f, wDp / 2f, hDp * 0.9f, ms = 200); advance(1200) }
                tap("魔法"); advance(400)
                shot("3-spells")
                out.println("CHECK lib-cards-grid-$tag filter works in the grid: ${cardNames(repo).let { names -> names.isNotEmpty() && names.all { n -> repo.library.cards.first { it.name == n }.kind == CardKind.SPELL } }}")
                // 作り直しても（アプリが裏で終了されて戻っても）絵のまま。行に戻す。
                recreator.recreate(this); advance(400)
                tapDesc("行で並べる"); advance(500)
                shot("4-rows-again")
                out.println("CHECK lib-cards-grid-$tag back to rows: ${!repo.settings.cardGrid && exists("魔法カード")}")
            }
        }
    }

    /**
     * 書き出し（lib-19 / lib-20）。本物の画面から: メニュー → 選ぶシート → 書き出す（保存先は場面が用意する）。
     * 外したカードが、選んだデッキに入っていれば「自動で入ります」と出て、ファイルにも入ること。
     */
    private fun cardsExport() {
        for ((tag, w, h, fs) in threeSizes) {
            val repo = freshRepository()
            android.content.FakeFiles.reset()
            android.content.FakeFiles.acceptCreate = true
            sceneAt("lib-cards-export-$tag", w, h, fs, content = { com.cardforge.ui.CardListScreen(repo, {}, {}, {}) }) {
                tapDesc("取り込み・書き出し"); advance(300)
                tapNow("ファイルに書き出す"); advance(800)
                shot("0-sheet")
                out.println("CHECK lib-cards-export-$tag sheet: ${exists("書き出す内容を選ぶ") && exists("カード 20 / 20　デッキ 1 / 1")}")
                // 一覧のいちばん上のカード（シートの中の行）を外す。スターターデッキに入っているので、自動で入る。
                val first = repo.library.cards.first().name
                tapTop(first); advance(300)
                shot("1-one-unchecked")
                out.println("CHECK lib-cards-export-$tag unchecked card that a chosen deck needs: ${exists("カード 19 / 20　デッキ 1 / 1") && dumpTexts().any { it.startsWith("ほかに1枚が自動で入ります（「$first」：") }}")
                tapNow("書き出す"); advance(600)
                shot("2-written")
                val written = android.content.FakeFiles.written.singleOrNull()?.decodeToString().orEmpty()
                out.println("CHECK lib-cards-export-$tag file written with all 20 cards: ${repo.library.cards.all { written.contains("\"" + it.name + "\"") }} told: ${exists("カード20枚とデッキ1個を書き出しました。")}")
            }
        }
    }

    /** 頼まれた音と振動を、順に書き留めるだけの出力（本物の音は鳴らさない）。 */
    private class Heard : com.cardforge.ui.SoundOutput {
        val log = mutableListOf<String>()
        var clock = 0L
        override fun prepare() = Unit
        override fun play(sfx: com.cardforge.audio.Sfx, volume: Float, rate: Float, limited: Boolean): Boolean {
            log += sfx.name + if (rate != 1f) "@" + "%.2f".format(rate) else ""
            return true
        }
        override val preparing: Boolean = false

        /** ここまでに出たものを返して、空にする。 */
        fun take(): List<String> = log.toList().also { log.clear() }
    }

    /** [heard] に音と振動を書き留めるようにして [content] を置く。振動の間引きの時計は、画面のコマに合わせて進める。 */
    @Composable
    private fun Listening(repo: com.cardforge.data.LibraryRepository, heard: Heard, content: @Composable () -> Unit) {
        val feedback = androidx.compose.runtime.remember {
            com.cardforge.ui.Feedback(
                heard,
                { constant: Int -> heard.log += "haptic " + (android.view.HapticFeedbackConstants.NAMES[constant] ?: constant); Unit },
                { repo.settings },
                { heard.clock }
            )
        }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            while (true) androidx.compose.runtime.withFrameMillis { heard.clock = it }
        }
        CompositionLocalProvider(com.cardforge.ui.LocalFeedback provides feedback) { content() }
    }

    /**
     * 一覧の画面の音と振動（lib-23）。状態が変わる操作にだけ付く: デッキに入れる・外す（枚数で高さが変わる）、入れられないとき、
     * 保存、削除、元に戻す、複製、デュエル開始。画面を移るだけの操作や、絞り込みのチップ（振動だけ）には音を付けない。
     */
    private fun librarySounds() {
        val heardAll = mutableListOf<Pair<String, List<String>>>()
        fun Scene.step(heard: Heard, label: String, act: Scene.() -> Unit) {
            advance(300); heard.take()
            act()
            advance(300); Thread.sleep(150); advance(300)
            val got = heard.take()
            heardAll += label to got
            out.println("SFX lib-sounds $label: $got")
        }
        run {
            val repo = freshRepository()
            val heard = Heard()
            sceneAt("lib-sounds-deck", 360, 640, 1f, content = { Listening(repo, heard) { DeckEditScreen(repo, null, {}) } }) {
                step(heard, "deck +1") { tapDesc("1枚増やす", 0) }
                step(heard, "deck +2") { tapDesc("1枚増やす", 0) }
                step(heard, "deck +3") { tapDesc("1枚増やす", 0) }
                step(heard, "deck 4th refused") { tapDesc("1枚増やす", 0) }
                step(heard, "deck -1") { tapDesc("1枚減らす", 0) }
                step(heard, "filter chip") { tap("モンスター") }
                step(heard, "deck save") { tapNow("保存") }
            }
        }
        run {
            val repo = freshRepository()
            repo.upsertCard(CardDef(id = newId(), name = "試しの剣士", kind = CardKind.MONSTER, level = 3, atk = 1000, def = 1000))
            val heard = Heard()
            sceneAt("lib-sounds-cards", 360, 640, 1f, content = { Listening(repo, heard) { com.cardforge.ui.CardListScreen(repo, {}, {}, {}) } }) {
                step(heard, "card duplicate") { tapDesc("「試しの剣士」の操作"); advance(300); tapNow("複製する") }
                step(heard, "card delete at once") { tapDesc("「試しの剣士（2）」の操作"); advance(300); tapNow("削除する") }
                step(heard, "undo") { tapNow("元に戻す") }
                advance(4000)
                search("守護竜")
                step(heard, "card delete asked") { tapDesc("「アララギの守護竜」の操作"); advance(300); tapNow("削除する") }
                step(heard, "card delete confirmed") { tapNow("削除") }
                step(heard, "open a card (navigation)") { search(""); tap("試しの剣士") }
            }
        }
        run {
            val repo = freshRepository()
            val heard = Heard()
            sceneAt("lib-sounds-setup", 360, 640, 1f, content = { Listening(repo, heard) { DuelSetupScreen(repo, {}, {}) } }) {
                step(heard, "setup start") { tapNow("デュエル開始") }
            }
        }
        val got = heardAll.toMap()
        fun check(label: String, vararg wanted: String) =
            out.println("CHECK lib-sounds $label: ${got[label]?.sorted() == wanted.toList().sorted()} (${got[label]})")
        check("deck +1", "CARD_SELECT")
        check("deck +2", "CARD_SELECT@1.12")
        check("deck +3", "CARD_SELECT@1.24")
        check("deck 4th refused", "UI_ERROR", "haptic REJECT")
        check("deck -1", "CARD_SELECT@0.84")
        check("filter chip", "haptic CLOCK_TICK")
        check("deck save", "SAVE", "haptic CONFIRM")
        check("card duplicate", "SAVE", "haptic CONFIRM")
        check("card delete at once", "DELETE", "haptic LONG_PRESS")
        check("undo", "UI_CONFIRM")
        check("card delete asked")
        check("card delete confirmed", "DELETE", "haptic LONG_PRESS")
        check("open a card (navigation)")
        check("setup start", "DUEL_START", "haptic CONFIRM")
    }

    /**
     * カードが無いとき（lib-14）。次の一歩が2つ出る: 作る、ファイルから取り込む（そのまま下見が開く）。
     * トークンだけがあるときは、そう言う。
     */
    private fun cardsEmpty() {
        run {
            val full = freshRepository()
            val file = full.exportAll()
            val repo = freshRepository()
            repo.library.decks.forEach { repo.deleteDeck(it.id) }
            repo.library.cards.forEach { repo.deleteCard(it.id) }
            repo.forgetUndo()
            var creates = 0
            android.content.FakeFiles.reset()
            android.content.FakeFiles.nextOpen = file.toByteArray()
            sceneAt("lib-cards-empty", 360, 640, 1.3f, content = { com.cardforge.ui.CardListScreen(repo, {}, {}, onCreate = { creates++ }) }) {
                shot("0")
                tap("カードを作る"); advance(200)
                tap("ファイルから取り込む"); advance(900)
                shot("1-import-preview")
                out.println("CHECK lib-cards-empty offers both ways: create=${creates == 1} import preview opened=${exists("取り込む内容を選ぶ") && dumpTexts().any { it.contains("新しいカード20枚") }}")
                tapNow("取り込む"); advance(600)
                Thread.sleep(400); advance(600)
                tapNow("OK"); advance(400)
                shot("2-imported")
                out.println("CHECK lib-cards-empty imported into the empty library: cards=${repo.library.cards.size} decks=${repo.library.decks.size} list shown=${exists("20枚")}")
            }
        }
        run {
            val repo = freshRepository()
            repo.library.decks.forEach { repo.deleteDeck(it.id) }
            repo.library.cards.forEach { repo.deleteCard(it.id) }
            repo.upsertCard(CardDef(id = newId(), name = "羊トークン", kind = CardKind.MONSTER, isToken = true))
            sceneAt("lib-cards-tokens-only", 360, 640, 1f, content = { com.cardforge.ui.CardListScreen(repo, {}, {}, {}) }) {
                shot("0")
                out.println("CHECK lib-cards-tokens-only says that only tokens exist: ${exists("いまあるのはトークンだけです")}")
                tap("トークン"); advance(400)
                shot("1-tokens")
                out.println("CHECK lib-cards-tokens-only token mode lists it: ${exists("羊トークン") && exists("1枚")}")
            }
        }
    }

    private fun deckNoop() {
        for ((tag, w, h, fs) in listOf(Quad("400", 400, 860, 1f), Quad("360fs13", 360, 640, 1.3f))) {
            run {
                val repo = freshRepository()
                val deck = repo.library.decks.first()
                var backs = 0
                sceneAt("lib-deck-noop-$tag-a", w, h, fs, content = { DeckEditScreen(repo, deck.id, { backs++ }) }) {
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
                sceneAt("lib-deck-noop-$tag-b", w, h, fs, content = { DeckEditScreen(repo, deck.id, { backs++ }) }) {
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
        scene("lib-deck-repair", { DeckEditScreen(repo, broken.id, { backs++ }) }) {
            shot("0")
            val count = dumpTexts().firstOrNull { it.contains(" / 60枚") }
            out.println("CHECK lib-deck-repair count shows the playable cards only: $count (listed ${broken.cardIds.size})")
            val taken = BackPresses.press(); advance(300)
            out.println("CHECK lib-deck-repair opening alone is not an unsaved change: ${!taken && !exists("保存していない変更があります")}")
            tapNow("保存"); advance(300)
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
        scene("lib-deck-same-name", { DeckEditScreen(repo, deck.id, { backs++ }) }) {
            shot("0")
            val count = dumpTexts().firstOrNull { it.contains(" / 60枚") }
            out.println("CHECK lib-deck-same-name opens with three of the name: $count (listed ${deck.cardIds.size})")
            val taken = BackPresses.press(); advance(300)
            out.println("CHECK lib-deck-same-name opening alone is not an unsaved change: ${!taken && !exists("保存していない変更があります")}")
            tapNow("保存"); advance(300)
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
            type("アララギ", intoNodeWithText = HINT); advance(300)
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
        for ((tag, w, h, fs) in threeSizes + Quad("400", 400, 860, 1f)) {
            val repo = freshRepository()
            repo.addMasterEntry(MasterKind.ATTRIBUTE, "Light")
            sceneAt("lib-master-names-$tag", w, h, fs, content = { MasterDataScreen(repo, {}) }) {
                shot("0")
                // まったく同じ名前: 入力欄の下に理由が出て、「追加」は押せない。
                tapNow("属性を追加"); advance(400)
                type("闇", intoNodeWithText = "名前"); advance(200)
                shot("1-exact-duplicate")
                out.println("CHECK $tag exact duplicate: reason shown: ${exists("同じ名前の属性「闇」がすでにあります。")}")
                tapNow("追加"); advance(300)
                out.println("CHECK $tag exact duplicate not added: ${repo.library.master.attributes.count { it.name == "闇" } == 1} dialog still open: ${exists("名前")}")
                tapNow("キャンセル"); advance(300)

                // 全角・半角や大文字・小文字だけが違う名前: 以前は何も言わずに入力が閉じなかった。理由が出る。
                tapNow("属性を追加"); advance(400)
                type("ＬＩＧＨＴ", intoNodeWithText = "名前"); advance(200)
                shot("2-width-duplicate")
                out.println("CHECK $tag width / case duplicate: reason shown: ${exists("同じ名前の属性「Light」がすでにあります。全角と半角、大文字と小文字の違いは同じ名前として扱います。")}")
                tapNow("追加"); advance(300)
                out.println("CHECK $tag width duplicate not added: ${repo.library.master.attributes.none { it.name == "ＬＩＧＨＴ" }}")
                tapNow("キャンセル"); advance(300)

                tapNow("属性を追加"); advance(400)
                type("雷", intoNodeWithText = "名前"); advance(200)
                tapNow("追加"); advance(400)
                shot("3-new-name-added")
                out.println("CHECK $tag new name added: ${repo.library.master.attributes.any { it.name == "雷" }} dialog closed: ${!exists("キャンセル")}")
                out.println("USAGE $tag " + repo.library.masterUsage(MasterKind.ATTRIBUTE).joinToString { "${it.entry.name}=${it.label}" })
            }
        }
    }

    /**
     * 属性・種族・カテゴリの画面（lib-18）。タブで種類を切り替える。行に使っているカードの数。使っている項目を消すときは
     * 何が起きるかが出て、消したあとに戻せる。使っていない項目は聞かずに消える。名前を変えると、カードの側も変わる。
     */
    private fun masterUsageScene() {
        for ((tag, w, h, fs) in threeSizes) {
            val repo = freshRepository()
            repo.addMasterEntry(MasterKind.ATTRIBUTE, "雷")
            val start = repo.library
            val dark = start.master.attributes.first { it.name == "闇" }
            val darkCards = start.cards.count { it.attributeId == dark.id }
            sceneAt("lib-master-$tag", w, h, fs, content = { MasterDataScreen(repo, {}) }) {
                shot("0-attributes")
                val texts = dumpTexts()
                out.println("CHECK lib-master-$tag usage on the rows: in use=${texts.any { it.endsWith("枚で使用中") }} unused=${texts.contains("使っているカードはありません")}")

                // 使っている属性を消す: 何が起きるかが出る。
                tapDesc("「闇」の操作"); advance(300)
                shot("1-menu")
                tapNow("削除する"); advance(400)
                shot("2-delete-asked")
                out.println("CHECK lib-master-$tag in use: asked with what happens: ${exists("属性を削除") && dumpTexts().any { it.contains("${darkCards}枚のカードの属性が「なし」になります") }}")
                tapNow("削除"); advance(500)
                shot("3-deleted")
                out.println("CHECK lib-master-$tag deleted: gone=${repo.library.master.attributes.none { it.id == dark.id }} cards cleared=${repo.library.cards.none { it.attributeId == dark.id }} told=${dumpTexts().any { it.startsWith("属性「闇」を削除しました") }}")
                tapNow("元に戻す"); advance(500)
                out.println("CHECK lib-master-$tag undo: everything as before: ${repo.library == start}")
                advance(3500)

                // 使っていない属性は、聞かずに消える。
                reachRow("「雷」の操作")
                tapDesc("「雷」の操作"); advance(300)
                tapNow("削除する"); advance(400)
                out.println("CHECK lib-master-$tag unused: no question: ${!exists("属性を削除")} gone: ${repo.library.master.attributes.none { it.name == "雷" }} undo offered: ${exists("元に戻す")}")
                advance(9000)

                // 名前を変える（行を押す）。
                swipe(wDp / 2f, hDp * 0.4f, wDp / 2f, hDp * 0.8f); advance(1200)
                tap("闇"); advance(400)
                type("やみ", intoNodeWithText = "名前"); advance(200)
                shot("4-rename")
                tapNow("保存"); advance(400)
                out.println("CHECK lib-master-$tag rename: ${repo.library.master.attributes.any { it.id == dark.id && it.name == "やみ" }}")

                // ほかのタブ。
                tapNow("種族"); advance(400)
                shot("5-races")
                out.println("CHECK lib-master-$tag race tab: button follows=${exists("種族を追加")} rows=${dumpTexts().count { it.endsWith("族") } >= 3}")
                tapNow("カウンター"); advance(400)
                shot("6-counters")
                out.println("CHECK lib-master-$tag counter tab: ${exists("カウンターを追加")}")
            }
        }
    }

    /** 一覧を上へ送って、その説明（contentDescription）の要素を画面の中に入れる。 */
    private fun Scene.reachRow(description: String) {
        repeat(12) {
            val found = ui().onAllNodes(androidx.compose.ui.test.hasContentDescription(description)).fetchSemanticsNodes()
            val n = found.firstOrNull()
            if (n != null && n.boundsInWindow.height >= n.size.height - 1f &&
                (n.positionInWindow.y + n.size.height) / density < hDp - 100f
            ) return
            swipe(wDp / 2f, hDp * 0.7f, wDp / 2f, hDp * 0.45f, ms = 400); advance(1200)
        }
    }

    /** 場面の確かめを1行で出し、外れたものを [failures] に集める。 */
    private fun verdict(scene: String, failures: MutableList<String>, label: String, ok: Boolean) {
        out.println("CHECK $scene $label: $ok")
        if (!ok) failures += "$scene $label"
    }

    /** 場面の終わり。確かめの数が足りない（途中で止まった）・外れた確かめがあるなら、場面を失敗にする。 */
    private fun conclude(scene: String, failures: List<String>, done: Int, expected: Int) {
        val all = failures + listOfNotNull("$scene ran $done of $expected checks (a scene stopped early)".takeIf { done != expected })
        out.println("$scene: ${done - failures.count { it.startsWith("$scene ") }} / $expected PASS")
        if (all.isNotEmpty()) throw AssertionError("$scene FAILED (${all.size}):\n" + all.joinToString("\n"))
    }

    /** カードの書き出しファイルの形の文（[cards]・[decks]・[master] だけ）。 */
    private fun cardFile(master: com.cardforge.model.MasterData, cards: List<CardDef>, decks: List<Deck>): String =
        kotlinx.serialization.json.Json { encodeDefaults = true }.encodeToString(
            com.cardforge.data.CardExchange.serializer(),
            com.cardforge.data.CardExchange(master = master, cards = cards, decks = decks, images = emptyMap())
        )

    /**
     * 画面を、行が全部いちどに組まれる背の高い窓で開く。遅延リストが鍵の重なりで例外を投げるのは、同じ回に組まれた項目の
     * 間でだけなので、ふつうの大きさの窓では、重なる行がたまたま画面の外にあると通ってしまう。
     * 開くときに投げられた例外は、[failures] に書く（場面の外へ出すと、ほかの場面まで止まる）。
     */
    private fun tall(name: String, failures: MutableList<String>, content: @Composable () -> Unit, script: Scene.() -> Unit) {
        runCatching { sceneAt(name, 400, 2600, 1f, density = 1f, content = content, script = script) }
            .onFailure { failures += "$name could not be opened: ${it::class.simpleName}: ${it.message?.take(120)}" }
    }

    /**
     * 一覧が見出しなどに付けている鍵と同じ文字の ID を持つカード・デッキ・属性などを、ファイルから取り込む（RX-1）。
     * ID はファイルの値がそのまま手元に入る（同じファイルを何度取り込んでも増えないよう、ID で突き合わせるので、替えない）。
     * そのあと、カード一覧（行・絵）・書き出す内容を選ぶシート・デッキの一覧・デッキ編集・属性などの画面を開く。
     * 以前は、行の鍵が ID そのままだったので、見出しの鍵と重なって一覧が例外を投げた（アプリが落ち、library.json に
     * 残るので、開くたびに落ちた）。
     */
    private fun hostileIds() {
        val scene = "lib-hostile-ids"
        val failures = mutableListOf<String>()
        var done = 0
        fun check(label: String, ok: Boolean) { done++; verdict(scene, failures, label, ok) }
        // 一覧・シートの固定の項目の鍵（と、行の鍵の前置きを付けた形）。
        val keys = listOf(
            "#filters", "#result", "#tokens", "#empty", "#end", "#overview", "#bar", "#decks", "#cards",
            "#summary", "#same", "#master", "card-#end", "deck-#end"
        )
        val source = freshRepository()
        val base = source.library.cards
        // "#tokens" のカードはトークンにする（一覧の「トークン」の絞り込みで、トークンの説明の行と並ぶ）。
        val plain = base.first { it.kind == CardKind.MONSTER && it.effect == null }
        val theirs = keys.mapIndexed { i, key ->
            if (key == "#tokens") plain.copy(id = key, name = "よその人のトークン", isToken = true)
            else base[i % base.size].copy(id = key, name = "よその人のカード${i + 1}", isToken = false)
        }
        val playable = theirs.filter { !it.isToken }
        val decks = listOf(
            Deck("#end", "よその人のデッキ", playable.take(7).flatMap { card -> List(3) { card.id } }),
            Deck("deck-#end", "よその人のデッキその2", playable.takeLast(7).flatMap { card -> List(3) { card.id } })
        )
        val master = source.library.master.let { m ->
            m.copy(
                attributes = m.attributes + com.cardforge.model.NamedEntry("#failed", "虹"),
                races = m.races + com.cardforge.model.NamedEntry("#about", "よその種族"),
                categories = m.categories + com.cardforge.model.NamedEntry("#empty", "よその分類"),
                counters = m.counters + com.cardforge.model.NamedEntry("#filters", "よそのカウンター")
            )
        }
        val file = cardFile(master, theirs, decks)

        // 手元は空にしておく（取り込んだカードが全部、見出しと同じ画面に並ぶように）。属性などは残す。
        val repo = freshRepository()
        repo.library.decks.forEach { repo.deleteDeck(it.id) }
        repo.library.cards.forEach { repo.deleteCard(it.id) }
        repo.forgetUndo()
        val dir = System.getProperty("cardforge.files")
        android.content.FakeFiles.reset()
        android.content.FakeFiles.nextOpen = file.toByteArray()
        // ---- 本物の画面で取り込む（ふつうの大きさ）----
        sceneAt("$scene-import", 360, 640, 1.3f, content = { com.cardforge.ui.CardListScreen(repo, {}, {}, {}) }) {
            advance(300)
            tap("ファイルから取り込む"); advance(900)
            shot("0-preview")
            check("the preview opens and counts the cards", exists("取り込む内容を選ぶ") && dumpTexts().any { it.contains("新しいカード${keys.size}枚") })
            tapNow("取り込む"); advance(600)
            Thread.sleep(400); advance(600)
            shot("1-result")
            check("the ids arrive as they are in the file", keys.all { repo.library.card(it) != null } && repo.library.decks.map { it.id } == decks.map { it.id })
            tapNow("OK"); advance(600)
            shot("2-list")
            check("the card list is shown after the import", exists(HINT) && cardNames(repo).isNotEmpty())
        }
        // 書けたものが、次の起動で読むもの。
        kotlinx.coroutines.runBlocking { repo.awaitSaved() }
        val stored = java.io.File(dir, "library.json").readText()
        check("library.json holds the ids", stored.contains("\"#filters\"") && stored.contains("\"#end\""))
        System.setProperty("cardforge.files", dir)
        val reopened = com.cardforge.data.LibraryRepository(android.content.Context()).also { it.load() }
        check("the stored library loads again", reopened.loadProblem == null && reopened.library.card("#filters") != null)

        // ---- 次の起動のあと、どの一覧も開ける（行が全部いちどに組まれる窓で）----
        tall("$scene-cards", failures, { com.cardforge.ui.CardListScreen(reopened, {}, {}, {}) }) {
            advance(400)
            shot("0-rows")
            check("the card list shows every card at once", cardNames(reopened).toSet().size == playable.size)
            tapNow("トークン"); advance(500)
            shot("1-tokens")
            check("the token filter shows the token under its note", cardNames(reopened) == listOf("よその人のトークン") && exists("トークンはデッキに入れられません"))
            type("どこにも無い名前", intoNodeWithText = HINT); advance(400)
            check("a search without a match shows the empty state", exists("当てはまるトークンがありません"))
            tapNow("絞り込みを解除"); advance(500)
            // 絵で並べる（トークンの絞り込みは残っている: 説明の行とトークンが並ぶ）。
            tapDesc("絵で並べる"); advance(600)
            shot("2-grid-tokens")
            check("the picture grid opens on the token under its note",
                ui().onAllNodes(androidx.compose.ui.test.hasContentDescription("行で並べる")).fetchSemanticsNodes().isNotEmpty() &&
                    exists("トークンはデッキに入れられません") && dumpTexts().contains("1枚"))
            tapNow("すべて"); advance(500)
            shot("3-grid")
            check("the grid shows every card at once", dumpTexts().contains("${playable.size}枚") && !exists("トークンはデッキに入れられません"))
            tapDesc("取り込み・書き出し"); advance(300)
            tapNow("ファイルに書き出す"); advance(900)
            shot("4-export")
            check("the export sheet lists the decks and the cards", exists("書き出す内容を選ぶ") && exists("よその人のデッキその2") && exists("よその人のカード${keys.size}"))
        }
        tall("$scene-decks", failures, { com.cardforge.ui.DeckListScreen(reopened, {}, {}, {}) }) {
            advance(400)
            shot("0")
            check("the deck list shows both decks", exists("よその人のデッキ") && exists("よその人のデッキその2"))
        }
        tall("$scene-deck-edit", failures, { DeckEditScreen(reopened, "#end", {}) }) {
            advance(400)
            shot("0")
            check("the deck editor opens on the deck and shows every card at once", deckCount() == "21 / 60枚" && cardNames(reopened).toSet().size == playable.size)
            tapNow("入れたカードだけ"); advance(500)
            check("its filter chips work", cardNames(reopened).toSet().size == 7)
        }
        tall("$scene-master", failures, { MasterDataScreen(reopened, {}) }) {
            advance(400)
            shot("0-attributes")
            check("attributes: the entry from the file is listed", exists("虹"))
            tapNow("種族"); advance(500)
            shot("1-races")
            check("races: the entry from the file is listed", exists("よその種族"))
            tapNow("カテゴリ"); advance(500)
            shot("2-categories")
            check("categories: the entry from the file is listed", exists("よその分類"))
            tapNow("カウンター"); advance(500)
            shot("3-counters")
            check("counters: the entry from the file is listed", exists("よそのカウンター"))
        }
        // ふつうの大きさでの見た目（行の鍵を変えても、並びも絵も変わらない）。行の並べ方に戻して撮る。
        reopened.updateSettings { it.copy(cardGrid = false) }
        for ((tag, w, h, fs) in threeSizes) {
            sceneAt("$scene-look-$tag", w, h, fs, content = { com.cardforge.ui.CardListScreen(reopened, {}, {}, {}) }) {
                advance(400)
                shot("0")
            }
        }
        // 同じファイルをもう一度: ID で突き合わせるので、何も増えない。
        check("the same file again adds nothing (cards and decks are matched by id)", reopened.planImport(file).getOrThrow().changesNothing)
        conclude(scene, failures, done, expected = 19)
    }

    /**
     * 同じ名前のデッキが2つあり、どちらにも「ファイルにも手元にも無いカード」が1枚入っているファイル（RX-2）。
     * 下見の知らせは、デッキごとに1つ（デッキの名前と枚数の文）なので、まったく同じ文が2つ並ぶ。
     * 以前は、知らせの文そのものを一覧の鍵にしていたので、下見が出たとたんに例外を投げた。
     */
    private fun importSameNotes() {
        val scene = "lib-import-same-notes"
        val failures = mutableListOf<String>()
        var done = 0
        fun check(label: String, ok: Boolean) { done++; verdict(scene, failures, label, ok) }
        val note = "デッキ「大会用」の1枚は、ファイルにも手元にも無いカードなので入りません。"
        for ((tag, w, h, fs) in threeSizes) {
            val repo = freshRepository()
            val ids = repo.library.decks.first().cardIds
            val file = cardFile(
                repo.library.master, emptyList(),
                listOf(Deck(newId(), "大会用", ids + "gone-1"), Deck(newId(), "大会用", ids.reversed() + "gone-2"))
            )
            check("$tag the plan holds the same note twice", repo.planImport(file).getOrThrow().notes.count { it == note } == 2)
            android.content.FakeFiles.reset()
            android.content.FakeFiles.nextOpen = file.toByteArray()
            sceneAt("$scene-$tag", w, h, fs, content = { com.cardforge.ui.CardListScreen(repo, {}, {}, {}) }) {
                tapDesc("取り込み・書き出し"); advance(300)
                tapNow("ファイルから取り込む"); advance(900)
                shot("0-preview")
                check("$tag the preview opens", exists("取り込む内容を選ぶ") && dumpTexts().any { it.contains("新しいデッキ2個") })
                check("$tag both notes are shown", dumpTexts().count { it == note } == 2)
                tapNow("取り込む"); advance(600)
                Thread.sleep(400); advance(600)
                shot("1-result")
                check("$tag both decks arrive", repo.library.decks.count { it.name == "大会用" } == 2)
            }
        }
        conclude(scene, failures, done, expected = 4 * threeSizes.size)
    }
}
