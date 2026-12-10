package render

import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelTable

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
        }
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
