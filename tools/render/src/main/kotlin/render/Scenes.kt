package render

import com.cardforge.data.LibraryRepository
import com.cardforge.game.BoardSignalKind
import com.cardforge.game.CardInstance
import com.cardforge.model.CardKind
import com.cardforge.model.Phase
import com.cardforge.model.Position
import com.cardforge.model.newId
import com.cardforge.ui.*

/** 盤面にいくつかカードを並べたデュエル。 */
fun stagedDuel(repo: LibraryRepository, versusAi: Boolean = true): DuelController {
    val library = repo.library
    val deck = library.decks.first()
    val c = DuelController(library, DuelConfig(deck.id, deck.id, "あなた", "CPU", versusAi, firstPlayer = 0))
    val s = c.state
    val me = s.players[0]
    val cpu = s.players[1]
    fun inst(name: String) = CardInstance(newId(), library.cards.first { it.name == name })
    me.monsterZones[1] = inst("アララギの守護竜").also { it.atkMod = 500 }
    me.monsterZones[2] = inst("岩石の門番").also { it.position = Position.DEFENSE }
    me.monsterZones[3] = inst("機械騎士ヴェル").also { it.faceDown = true; it.position = Position.DEFENSE }
    me.spellTrapZones[0] = inst("崩落の罠").also { it.faceDown = true }
    me.spellTrapZones[2] = inst("アララギの旗印")
    cpu.monsterZones[1] = inst("機械騎士アルマ")
    cpu.monsterZones[3] = inst("不滅の守護者").also { it.faceDown = true; it.position = Position.DEFENSE }
    cpu.spellTrapZones[2] = inst("静寂の結界").also { it.faceDown = true }
    s.turn = 3
    s.phase = Phase.MAIN1
    s.signals.clear()
    return c
}

/**
 * 場面の一覧。名前 → 実行。
 *
 * 追加するときは、下の例にならって scene(名前, { 画面 }) { 操作と撮影 } を書く。
 * 操作: tap("文言") / tapAt(xDp, yDp) / longPress / swipe / advance(ms) / shot("ラベル") / strip()
 */
object Scenes {
    fun all(): Map<String, () -> Unit> = linkedMapOf(
        "home" to {
            val repo = freshRepository()
            scene("home", { HomeScreen(repo.library, {}, {}, {}, {}) }) { shot("0") }
        },
        "cards" to {
            val repo = freshRepository()
            scene("cards", { CardListScreen(repo, {}, {}, {}) }) {
                shot("0")
                swipe(200f, 700f, 200f, 200f)
                shot("1-scrolled")
            }
        },
        "edit-monster" to {
            val repo = freshRepository()
            val id = repo.library.cards.first { it.name == "アララギの守護竜" }.id
            // カード編集は「基本」「効果」「テキスト」の3つのタブ。タブごとに、上と、下へ送った所を撮る。
            scene("edit-monster", { CardEditScreen(repo, id, {}) }) {
                shot("0-top")
                swipe(200f, 700f, 200f, 200f)
                shot("1")
                tapNow("効果"); advance(300)
                shot("2")
                swipe(200f, 700f, 200f, 200f)
                shot("3")
                tapNow("テキスト"); advance(300)
                shot("4")
                swipe(200f, 700f, 200f, 200f)
                shot("5")
            }
        },
        "edit-new" to {
            val repo = freshRepository()
            scene("edit-new", { CardEditScreen(repo, null, {}) }) {
                shot("0-top")
                swipe(200f, 700f, 200f, 200f)
                shot("1")
                tapNow("効果"); advance(300)
                shot("2")
            }
        },
        "edit-dialogs" to {
            val repo = freshRepository()
            val id = repo.library.cards.first { it.name == "アララギの守護竜" }.id
            scene("edit-dialogs", { CardEditScreen(repo, id, {}) }) {
                tapNow("効果"); advance(300)
                // 足すときは、種類の一覧が先に開く。上がりきってから撮る。
                tap("効果の文を追加")
                advance(900)
                shot("0-action-dialog")
            }
        },
        "decks" to {
            val repo = freshRepository()
            scene("decks", { DeckListScreen(repo, {}, {}, {}) }) { shot("0") }
        },
        "deck-edit" to {
            val repo = freshRepository()
            val id = repo.library.decks.first().id
            scene("deck-edit", { DeckEditScreen(repo, id, {}) }) {
                shot("0")
                // 一覧は新しい順。いちばん上の行（最後に作られたカード）を長押しする。
                longPress(repo.library.cards.last().name)
                advance(600)
                shot("1-preview")
            }
        },
        "master" to {
            val repo = freshRepository()
            scene("master", { MasterDataScreen(repo, {}) }) { shot("0") }
        },
        "setup" to {
            val repo = freshRepository()
            scene("setup", { DuelSetupScreen(repo, {}, {}) }) { shot("0") }
        },
        "duel-board" to {
            val repo = freshRepository()
            val c = stagedDuel(repo)
            scene("duel-board", { DuelTable(c, repo.library.master, {}, {}) }) {
                advance(200)
                shot("0")
                // 自分のモンスター（守護竜）を押す → カードの欄（盤面の下側に重なる）
                advance(1600)
                tapNow("アララギの守護竜")
                advance(300)
                shot("1-action")
            }
        },
        "duel-start" to {
            val repo = freshRepository()
            val deck = repo.library.decks.first()
            val c = DuelController(repo.library, DuelConfig(deck.id, deck.id, "あなた", "CPU", true, firstPlayer = 0))
            scene("duel-start", { DuelTable(c, repo.library.master, {}, {}) }) {
                shot("0")
                advance(400); shot("1")
                advance(1200); shot("2")
                advance(600); shot("3")
                strip(scale = 0.3f)
            }
        },
        "fx-attack" to {
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("fx-attack", { DuelTable(c, repo.library.master, {}, {}) }) {
                advance(100)
                val dragon = s.players[0].monsterZones[1]!!
                val alma = s.players[1].monsterZones[1]!!
                s.phase = Phase.BATTLE
                dragon.hasAttacked = true
                s.players[1].monsterZones[1] = null
                s.players[1].graveyard.add(alma)
                s.players[1].life -= 1400
                s.signal(BoardSignalKind.ATTACK, "「アララギの守護竜」", card = dragon, playerIndex = 0, target = alma)
                // 当たった瞬間（エンジンは攻撃が当たると STRIKE を出す。当たる音と振動はこの合図に付く）。
                // エンジンと同じ順：当たった瞬間 → ダメージ → 破壊。
                s.signal(BoardSignalKind.STRIKE, "「アララギの守護竜」→「機械騎士アルマ」", card = dragon, playerIndex = 0, target = alma, amount = 1400)
                s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 1400, lifeBefore = 8000)
                s.signal(BoardSignalKind.DESTROYED, "「機械騎士アルマ」", card = alma, playerIndex = 1)
                for (t in listOf(60, 140, 130, 120, 170, 180, 200, 300)) { advance(t.toLong()); shot() }
                strip(scale = 0.36f, cropTopDp = 60, cropHeightDp = 560)
            }
        },
        "fx-activate" to {
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("fx-activate", { DuelTable(c, repo.library.master, {}, {}) }) {
                advance(100)
                val trap = s.players[1].spellTrapZones[2]!!
                trap.faceDown = false
                s.signal(BoardSignalKind.ACTIVATED, "「静寂の結界」", card = trap, playerIndex = 1)
                for (t in listOf(60, 120, 220, 300, 250, 150, 200)) { advance(t.toLong()); shot() }
                strip(scale = 0.36f, cropTopDp = 60, cropHeightDp = 560)
            }
        },
        "fx-summon" to {
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("fx-summon", { DuelTable(c, repo.library.master, {}, {}) }) {
                advance(100)
                val me = s.players[0]
                val card = me.hand.first { it.card.kind == CardKind.MONSTER }
                me.hand.remove(card)
                me.monsterZones[4] = card
                s.signal(BoardSignalKind.SUMMONED, "「${card.card.name}」", card = card, playerIndex = 0)
                for (t in listOf(80, 120, 120, 130, 150, 250, 150)) { advance(t.toLong()); shot() }
                strip(scale = 0.36f, cropTopDp = 380, cropHeightDp = 420)
            }
        },
        "fx-result" to {
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("fx-result", { DuelTable(c, repo.library.master, {}, {}) }) {
                advance(100)
                s.players[1].life = 0
                s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 2500, lifeBefore = 2500)
                s.finished = true
                s.winnerIndex = 0
                s.addLog("CPUのライフが0になった。勝者: あなた")
                for (t in listOf(300, 500, 700, 1100)) { advance(t.toLong()); shot() }
                strip(scale = 0.4f)
            }
        }
    )
}
