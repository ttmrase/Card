@file:OptIn(ExperimentalTestApi::class)

package render

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performSemanticsAction
import com.cardforge.ui.*

/** design-system 監査用の場面。 */
object DsScenes {
    private data class Variant(val key: String, val w: Int, val h: Int, val fs: Float)

    private val variants = listOf(
        Variant("fs13", 400, 860, 1.3f),
        Variant("fs20", 400, 860, 2.0f),
        Variant("small", 360, 640, 1.0f),
        Variant("smallfs13", 360, 640, 1.3f),
        Variant("tablet", 800, 1280, 1.0f),
        Variant("land", 860, 400, 1.0f)
    )

    /** 縦に送れる所のうち、いちばん長いものに、まだ下の続きがあるか。 */
    private fun Scene.formHasMore(): Boolean {
        val test = Scene::class.java.getDeclaredField("test").apply { isAccessible = true }.get(this) as DesktopComposeUiTest
        return test.onAllNodes(SemanticsMatcher("scrolls") { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) })
            .fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.VerticalScrollAxisRange] }
            .maxByOrNull { it.maxValue() }
            ?.let { it.value() < it.maxValue() } ?: false
    }

    fun all(): Map<String, () -> Unit> {
        val m = linkedMapOf<String, () -> Unit>()
        for (v in variants) {
            m["ds-${v.key}-home"] = {
                val repo = freshRepository()
                sceneAt("ds-${v.key}-home", v.w, v.h, v.fs, content = { HomeScreen(repo.library, {}, {}, {}, {}) }) {
                    shot("0")
                    swipe(v.w / 2f, v.h * 0.8f, v.w / 2f, v.h * 0.2f); shot("1")
                }
            }
            m["ds-${v.key}-cards"] = {
                val repo = freshRepository()
                sceneAt("ds-${v.key}-cards", v.w, v.h, v.fs, content = { CardListScreen(repo, {}, {}, {}) }) { shot("0") }
            }
            m["ds-${v.key}-edit"] = {
                val repo = freshRepository()
                val id = repo.library.cards.first { it.name == "アララギの守護竜" }.id
                sceneAt("ds-${v.key}-edit", v.w, v.h, v.fs, content = { CardEditScreen(repo, id, {}) }) {
                    // なぞり始めは、下のバーより上（バーの上から始めると、何も送られない）。横長の画面では、残りの真ん中から。
                    var last = shot("0").readBytes()
                    for (n in 1..3) {
                        val more = formHasMore()
                        swipe(v.w / 2f, v.h * 0.7f, v.w / 2f, v.h * 0.12f)
                        val next = shot("$n").readBytes()
                        // まだ続きがあったのに同じ絵なら、送れていない。同じ絵を何枚も見比べても、下の半分は見張れない。
                        check(!more || !next.contentEquals(last)) { "ds-${v.key}-edit: 送っても画面が変わらない（$n）" }
                        last = next
                    }
                }
            }
            m["ds-${v.key}-deckedit"] = {
                val repo = freshRepository()
                val id = repo.library.decks.first().id
                sceneAt("ds-${v.key}-deckedit", v.w, v.h, v.fs, content = { DeckEditScreen(repo, id, {}) }) { shot("0") }
            }
            m["ds-${v.key}-setup"] = {
                val repo = freshRepository()
                sceneAt("ds-${v.key}-setup", v.w, v.h, v.fs, content = { DuelSetupScreen(repo, {}, {}) }) { shot("0") }
            }
            m["ds-${v.key}-master"] = {
                val repo = freshRepository()
                sceneAt("ds-${v.key}-master", v.w, v.h, v.fs, content = { MasterDataScreen(repo, {}) }) { shot("0") }
            }
            m["ds-${v.key}-duel"] = {
                val repo = freshRepository()
                val c = stagedDuel(repo)
                sceneAt("ds-${v.key}-duel", v.w, v.h, v.fs, content = { DuelTable(c, repo.library.master, {}, {}) }) {
                    advance(200)
                    shot("0")
                }
            }
        }
        // タッチ領域と名前の監査（標準の大きさ）
        m["ds-targets"] = {
            run {
                val repo = freshRepository()
                sceneAt("ds-targets-home", content = { HomeScreen(repo.library, {}, {}, {}, {}) }) { dumpClickables() }
            }
            run {
                val repo = freshRepository()
                sceneAt("ds-targets-cards", content = { CardListScreen(repo, {}, {}, {}) }) { dumpClickables() }
            }
            run {
                val repo = freshRepository()
                val id = repo.library.cards.first { it.name == "アララギの守護竜" }.id
                sceneAt("ds-targets-edit", content = { CardEditScreen(repo, id, {}) }) {
                    dumpClickables("top")
                    swipe(200f, 760f, 200f, 120f); dumpClickables("p1")
                    swipe(200f, 760f, 200f, 120f); dumpClickables("p2")
                    swipe(200f, 760f, 200f, 120f); dumpClickables("p3")
                    swipe(200f, 760f, 200f, 120f); dumpClickables("p4")
                }
            }
            run {
                val repo = freshRepository()
                val id = repo.library.decks.first().id
                sceneAt("ds-targets-deckedit", content = { DeckEditScreen(repo, id, {}) }) { dumpClickables() }
            }
            run {
                val repo = freshRepository()
                sceneAt("ds-targets-decks", content = { DeckListScreen(repo, {}, {}, {}) }) { dumpClickables() }
            }
            run {
                val repo = freshRepository()
                sceneAt("ds-targets-setup", content = { DuelSetupScreen(repo, {}, {}) }) { dumpClickables() }
            }
            run {
                val repo = freshRepository()
                sceneAt("ds-targets-master", content = { MasterDataScreen(repo, {}) }) { dumpClickables() }
            }
            run {
                val repo = freshRepository()
                val c = stagedDuel(repo)
                sceneAt("ds-targets-duel", content = { DuelTable(c, repo.library.master, {}, {}) }) {
                    advance(200)
                    dumpClickables()
                    tapAt(120f, 510f); advance(300)
                    dumpClickables("action-dialog")
                }
            }
        }

        // ---- ダイアログ・メニューの見た目 ----
        m["ds-dialogs"] = {
            run {
                val repo = freshRepository()
                sceneAt("ds-dlg-cards", content = { CardListScreen(repo, {}, {}, {}) }) {
                    // 削除・書き出しは、行と上のバーの「その他」のメニューの中にある。
                    tapDesc("の操作", 0); advance(300); tapNow("削除する"); advance(300); shot("0-confirm-delete")
                    tapNow("キャンセル"); advance(200)
                    longPress(repo.library.cards.last().name); advance(600); shot("1-preview")
                    tapNow("閉じる"); advance(600)
                    tapDesc("取り込み・書き出し"); advance(300); tapNow("ファイルに書き出す"); advance(300); shot("2-export")
                }
            }
            run {
                val repo = freshRepository()
                val id = repo.library.cards.first { it.name == "アララギの守護竜" }.id
                sceneAt("ds-dlg-edit", content = { CardEditScreen(repo, id, {}) }) {
                    // レベルは − ＋ で選ぶ欄になった。一覧から選ぶ欄は、属性（下から出る一覧）。
                    tap("属性"); advance(600); shot("0-dropdown-level")
                }
            }
            run {
                val repo = freshRepository()
                val id = repo.library.cards.first { it.name == "アララギの守護竜" }.id
                sceneAt("ds-dlg-edit2", content = { CardEditScreen(repo, id, {}) }) {
                    tapDesc("属性を追加・編集"); advance(300); shot("0-master-manage")
                }
            }
            run {
                val repo = freshRepository()
                val id = repo.library.cards.first { it.name == "アララギの守護竜" }.id
                sceneAt("ds-dlg-edit3", content = { CardEditScreen(repo, id, {}) }) {
                    type("X", "カード名"); advance(100)
                    tapDesc("戻る"); advance(300); shot("0-leave-confirm")
                }
            }
            run {
                val repo = freshRepository()
                sceneAt("ds-dlg-master", content = { MasterDataScreen(repo, {}) }) {
                    shot("0")
                    println(dumpTexts().take(40))
                }
            }
            run {
                val repo = freshRepository()
                val c = stagedDuel(repo)
                sceneAt("ds-dlg-duel", content = { DuelTable(c, repo.library.master, {}, {}) }) {
                    advance(200)
                    tapDesc("デュエルログ"); advance(300); shot("0-log")
                    tap("閉じる"); advance(200)
                    tapDesc("デュエルを終了"); advance(300); shot("1-surrender")
                    tap("キャンセル"); advance(200)
                    tap("墓地", 1); advance(300); shot("2-grave-empty")
                    tap("閉じる"); advance(200)
                    longPressAt(120f, 510f); advance(300); shot("3-detail")
                }
            }
        }
        // ---- 小さい画面・大きい文字でのダイアログ ----
        for ((key, w, h, fs) in listOf(Variant("small", 360, 640, 1f), Variant("fs13", 400, 860, 1.3f), Variant("fs20", 400, 860, 2f), Variant("land", 860, 400, 1f))) {
            m["ds-$key-dialogs"] = {
                run {
                    val repo = freshRepository()
                    val id = repo.library.cards.first { it.name == "アララギの守護竜" }.id
                    sceneAt("ds-$key-dlg-effect", w, h, fs, content = { CardEditScreen(repo, id, {}) }) {
                        // 効果の欄は「効果」のタブの中。横長の画面では、下のバーの上をなぞっても送れないので、
                        // 追加のチップは押す操作を直接呼ぶ。
                        tapNow("効果"); advance(300)
                        node("効果の文を追加").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                        advance(300); shot("0")
                    }
                }
                run {
                    val repo = freshRepository()
                    val c = stagedDuel(repo)
                    sceneAt("ds-$key-dlg-duel", w, h, fs, content = { DuelTable(c, repo.library.master, {}, {}) }) {
                        advance(200)
                        tapAt(w * 0.3f, h * 0.593f); advance(300); shot("0-action")
                        if (exists("カードの詳細を見る")) { tap("カードの詳細を見る"); advance(300); shot("1-detail") }
                    }
                }
                run {
                    val repo = freshRepository()
                    sceneAt("ds-$key-dlg-cards", w, h, fs, content = { CardListScreen(repo, {}, {}, {}) }) {
                        tapDesc("の操作", 0); advance(300); tapNow("削除する"); advance(300); shot("0-confirm")
                    }
                }
            }
        }
        // ---- キーボードが出ているとき（ウィンドウが縮む想定） ----
        m["ds-ime"] = {
            run {
                val repo = freshRepository()
                sceneAt("ds-ime-cards", imeDp = 300, content = { CardListScreen(repo, {}, {}, {}) }) { shot("0") }
            }
            run {
                val repo = freshRepository()
                val id = repo.library.decks.first().id
                sceneAt("ds-ime-deckedit", imeDp = 300, content = { DeckEditScreen(repo, id, {}) }) { shot("0") }
            }
            run {
                val repo = freshRepository()
                val id = repo.library.decks.first().id
                sceneAt("ds-ime-deckedit-small", 360, 640, 1f, imeDp = 280, content = { DeckEditScreen(repo, id, {}) }) { shot("0") }
            }
            run {
                val repo = freshRepository()
                sceneAt("ds-ime-cards-small", 360, 640, 1f, imeDp = 280, content = { CardListScreen(repo, {}, {}, {}) }) { shot("0") }
            }
        }
        // ---- 画面の行き来で状態が残るか ----
        m["ds-nav"] = {
            val repo = freshRepository()
            sceneAt("ds-nav", content = { AppRoot(repo) }) {
                tap("カードを作る"); advance(300)
                tap("魔法", 0); advance(200)
                swipe(200f, 700f, 200f, 300f)
                shot("0-list-filtered-scrolled")
                tap("巡りの祈り"); advance(300)
                shot("1-edit")
                tapDesc("戻る"); advance(300)
                shot("2-back-to-list")
            }
        }

        // ---- よくある実機の大きさ（システムバーを引いた表示領域）----
        m["ds-mid"] = {
            for ((key, w, h, fs) in listOf(
                Variant("360x740", 360, 740, 1f), Variant("360x740fs115", 360, 740, 1.15f),
                Variant("393x780", 393, 780, 1f), Variant("393x780fs115", 393, 780, 1.15f),
                Variant("412x840fs115", 412, 840, 1.15f)
            )) {
                run {
                    val repo = freshRepository()
                    sceneAt("ds-mid-$key-setup", w, h, fs, content = { DuelSetupScreen(repo, {}, {}) }) { shot("0") }
                }
                run {
                    val repo = freshRepository()
                    val c = stagedDuel(repo)
                    sceneAt("ds-mid-$key-duel", w, h, fs, content = { DuelTable(c, repo.library.master, {}, {}) }) { advance(200); shot("0") }
                }
                run {
                    val repo = freshRepository()
                    sceneAt("ds-mid-$key-cards", w, h, fs, content = { CardListScreen(repo, {}, {}, {}) }) { shot("0") }
                }
            }
        }
        // ---- 画素密度 3 の端末での線の太さ ----
        m["ds-density"] = {
            for (d in listOf(2f, 3f, 3.5f)) {
                val repo = freshRepository()
                val c = stagedDuel(repo)
                c.state.phase = com.cardforge.model.Phase.BATTLE
                sceneAt("ds-density-${d}", density = d, content = { DuelTable(c, repo.library.master, {}, {}) }) { advance(600); shot("0") }
            }
        }
        // ---- 空の状態 ----
        m["ds-empty"] = {
            run {
                val repo = freshRepository()
                repo.library.cards.map { it.id }.forEach { repo.deleteCard(it) }
                sceneAt("ds-empty-cards", content = { CardListScreen(repo, {}, {}, {}) }) { shot("0") }
            }
            run {
                val repo = freshRepository()
                repo.library.decks.map { it.id }.forEach { repo.deleteDeck(it) }
                sceneAt("ds-empty-decks", content = { DeckListScreen(repo, {}, {}, {}) }) { shot("0") }
            }
            run {
                val repo = freshRepository()
                repo.library.decks.map { it.id }.forEach { repo.deleteDeck(it) }
                sceneAt("ds-empty-setup", content = { DuelSetupScreen(repo, {}, {}) }) { shot("0") }
            }
            run {
                val repo = freshRepository()
                repo.library.cards.map { it.id }.forEach { repo.deleteCard(it) }
                sceneAt("ds-empty-home", content = { HomeScreen(repo.library, {}, {}, {}, {}) }) { shot("0") }
            }
        }
        return m
    }
}
