# CardForge 描画ハーネス（画面を PNG に撮る・操作する）

Android の画面（Jetpack Compose）を、エミュレータ無しで Compose Desktop 上に描いて PNG にします。
アプリの UI コード（`app/src/main/java/com/cardforge/**`、MainActivity を除く）をそのままコンパイルし、
`android.*` の API は `src/main/kotlin/androidstubs/` の最小の置き換えで補っています。

## 使い方

```bash
cd tools/render
gradle render -Pshots=home,cards 2>&1 | grep -E "^e:|shot:|strip:|FAILED|BUILD"
# → build/run/shots/<場面>-<ラベル>.png
gradle render -Pshots=list            # 場面の名前の一覧
gradle render                          # 全部（304 場面。この機械では2時間を超える。下の「全部を流す」）
```

- 既定ではこのリポジトリ自身（`tools/render` の2つ上）のソースを描く。別のチェックアウトを描くときは
  `-PappRoot=/path/to/checkout` を付ける。
- 画面は 400×860dp・密度2（PNG は 800×1720px）。座標を指すときは **dp**（PNG の画素の半分）。
  大きさ・文字の拡大率・キーボードの高さを変えるときは `sceneAt(name, wDp, hDp, fontScale, imeDp, ...)` を使う。
- システムの Gradle（8.x）と JDK 21 を使う。初回はコンパイルで1分ほど。失敗に 429 が出たら Maven Central の
  一時的な制限なので、20秒待って再実行する。
- ほかの Gradle が共有の Kotlin のコンパイルのデーモンを使い切っている（「GC overhead limit exceeded」など）ときは、
  `-Pkotlin.daemon.jvmargs=-Xmx2304m` を付けると、この組み立てだけ別のデーモンで動く。
- 場面は分野ごとのファイルに分けてある: `Scenes.kt`（基本）、`DsScenes.kt`（大きさ・文字の拡大率の組み合わせ）、
  `ComponentScenes.kt`、`ShellScenes.kt`、`SoundScenes.kt`、`DuelScenes.kt`、`EditorScenes.kt`、`LibraryScenes.kt`、
  `TrainScenes.kt`（「CPUを鍛える」・設定の「CPU の読み」・デュエルの準備の1行）。
- 失敗した場面は `scene <名前> FAILED: …` と出して、その時点の画面を `<名前>-error.png` に撮り、次の場面へ進む。
  確かめの行（`CHECK … true/false`、`PASS`、`n / n PASS`）を出す場面もある。標準出力は UTF-8（日本語の理由が読める）。
- **ただし、確かめを数えて最後にまとめて判定する場面（`editor-checks`・`editor-dialog-values`・`lib-*` の `conclude` など）は、
  外れると `AssertionError` を投げ、そこで実行全体が止まる。** `scene(…) { }` の外で投げた例外（`check` など）も同じで、
  `Main.kt` は受け止めない。一覧のそれより後ろの場面は、何も言わずに流れない。ログの終わり（最後に `out:` の行があるか、
  例外で終わっていないか）を必ず見る。
- 描画ハーネスでは、スターターのカードと最初のデッキの ID をいつも同じ値にする（`Harness.kt` の `freshRepository`）。イラストの無い
  カードの絵は ID で決まるので、同じコードを2回撮ると同じ絵になり、前と後を画素で比べられる。
- **ソースを変えたあと、1つの作業ツリーで2つの `gradle render` を同時に始めない。** あとの組み立てが、先の実行の読み込み中のクラスを
  消して、`NoClassDefFoundError` で落ちる。同時に流すのは、組み立てが済んだあと（下の「全部を流す」）。

### 大きさ

多くの場面は、いくつかの大きさで撮る。ファイル名の印は、ファイルによって次のとおり。

| 印 | 大きさ | 使うファイル |
| --- | --- | --- |
| なし・`400` | 400×860dp・文字 1.0 倍 | どこでも |
| `360` | 360×640dp・文字 1.0 倍 | `ComponentScenes.kt`（カードの絵と部品）・`EditorScenes.kt`・`LibraryScenes.kt` |
| `360fs13` | 360×640dp・文字 1.3 倍 | 同上 |
| `400fs13` | 400×860dp・文字 1.3 倍 | 同上 |
| `-s10` / `-s13` / `-l13` | 360×640・1.0 倍 / 360×640・1.3 倍 / 400×860・1.3 倍 | `DuelScenes.kt`（`-small` は 360×640・1.3 倍） |
| `400x860-1.0` / `360x640-1.3` | 名前のとおり | `ShellScenes.kt`・`TrainScenes.kt` |
| `ds-<印>-…` | `fs13`・`fs20`（400×860・1.3 倍 / 2.0 倍）、`small`・`smallfs13`（360×640・1.0 倍 / 1.3 倍）、`tablet`（800×1280）、`land`（860×400）、`mid-…`（360×740・393×780・412×840 など）、`density-…`（密度 2・3・3.5） | `DsScenes.kt` |

`LibraryScenes.kt` の `lib-setup-start` は、ほかに 393×780dp（`393x780`）でも撮る。狭くて文字の大きい 360×640・1.3 倍で、
押すものが画面の外へ出ていないかを見るのが、どの大きさの組み合わせでもいちばんきつい。

### 全部を流す

全部を1回で流すと、この機械では2時間を超える。`-Pshots=list` の一覧をいくつかに分けて、`gradle render -Pshots=…` を同時に
流している（266 場面のときは3つ、291 場面のときは7つ。いまは 304 場面）。分け方の例（266 場面のときの3つ）：

1. 基本の場面（`home`・`cards` など）、`ds-*`、`components-*`、`card-art-*`、`shell-*`、`snd-*`
2. デュエルの操作の場面 `duel-*`（`duel-fx-*` を除く）
3. `edit-*`・`editor-*`・`effects-*`・`lib-*`・`fx-*`・`duel-fx-*`

上の `AssertionError` のため、外れたときに止まる場面が混ざる組では、1つが止まると、その組の残りが流れない。

`-Pshots=list` の出力のうち場面の名前の行を、1行に1つずつ、組の数だけのファイルに分け、それぞれを次のように流す
（組み立てを先に1度済ませてから）。

```bash
gradle render -Pshots="$(paste -sd, part1.txt)" -q --console=plain > part1.log 2>&1
```

終わったら、ログに `FAILED` が無いこと、`KNOWN-FAIL` が 0 であることを見る。いちばん長いのは、画面のボタンを押すだけで
デュエルを最後まで遊ぶ `duel-full-cpu`・`duel-full-2p`・`duel-full-2p-strict`（1つで数分から20分ほど。シャッフルしだいで、
ターン数も長さも変わる）。

### 数を出す場面

- `duel-cpu-pace`：いつも同じ手札とデッキ（`stack`）にした CPU の1ターンを、演出の速さの3段階で流し、「ターン終了」を押してから
  自分の番になるまでの時間（場面の時計。50ms 刻み、問い合わせには 200ms 後に答える）を出す。3つとも同じターンなので、比べられる。
  前は速さごとにデッキを切り直していて、3つの数は別々のターンだった。
- `duel-cpu-turn`：同じターンを 16ms 刻みで流し、演出の時刻表（`duel-cpu-turn-notes.txt`）と、演出が何も出ていない時間を出す。
  16ms ごとに、中央の帯のフェイズの名前が、前のフェイズの演出がまだ流れているうちに変わっていないかも調べる（変わっていたら失敗）。
- `duel-fx-heavy`：重い瞬間（4枚が同時に砕ける、大ダメージで盤面が揺れる など）の、1コマあたりの組み立て直しの回数と、確保したメモリ。
- どれもパソコン上の数で、機械の混み具合で変わる。スマホの速さではない。

### 見比べ用・見張り用の場面（仕上げの作業で増えたもの）

- `duel-fx-close-moves`・`-leave`・`-battle`・`-life`・`-bands`（400×860）、`duel-fx-close-numbers-s13`：いつも同じ盤面での演出の
  コマ送り。前と後を画素で比べるためのもの。`-moves`・`-leave`・`-life`・`-bands` には、最速で 16ms 刻みの `…-fastest` もある。
- `duel-rest`・`-s10`・`-s13`・`-l13`：いつも同じ盤面（両方の手札 0〜13枚、お知らせ3つ、字幕3つ、5桁・6桁の LP、空の除外ゾーン）。
- `duel-panel-enter`（欄が出てくるコマ送り）、`duel-panel-swap`（欄が別の欄に替わるどのコマでも盤面が透けないことを、画素で確かめる）、
  `duel-prompt-tiles-s10`・`-s13`・`-l13`（長い名前のカードがあるときの候補の並び）、`duel-notice-panel-s13`（欄の上のお知らせ）。
- `editor-states`（写真、25文字の名前、999999、すべての設定を埋めたカード、切り抜きの画面など。絵だけ）、`editor-motion`
  （読みかたの案内を閉じる・「詳しい指定」を開くコマ送り）、`editor-typing`（キーボードを出して、打っている欄とバーの攻撃力・守備力が
  見えること）。
- `lib-undo-room`（「元に戻す」のお知らせの下で、一覧の最後の行を送って見られること。長い名前の保存した効果も）、`card-art-signs`
  （魔法・罠の紋章、図形、種族の紋章を全部、大きくと小さく）。

### 「CPUを鍛える」の場面（`train-*`）

- `train-idle`（まだ鍛えていない・本物の画面）、`train-running`（鍛えている間。覚えているところと確かめているところ）、
  `train-finished`（強くなった・はっきりした差は出なかった・弱くなった）、`train-stopped`（確かめの途中で裏へ回って止まった・何も覚えなかった・
  確かめ中の新しい CPU・アプリごと止められたあと）、`train-refusal`（使えるデッキが無い・記録が壊れている）、`train-settings`
  （設定の「CPU の読み」）、`train-setup`（デュエルの準備の1行）、`train-home-help`（ホームの入口と、遊び方の「CPU と対戦する」）。
  鍛えている間・終わったあとの絵は、作った進み具合と作った記録を、画面と同じ読み替え（`trainScreenModel`）に通して組む。
- `train-states`：作った状態 25 通り（判定ごと・CPU が2つあるとき・使わなくなったとき・カードを直したあと・書けない端末 など）を、
  背の高い画面に1つずつ全部入れて撮る。言葉と並びを読むためのもの。
- `train-scroll`・`train-press`・`train-help-over`：本物の画面を、すぐ終わる作った対戦で動かす（`fakeHolder`。1つの大きさにつき 30 秒ほど）。
  `-scroll` は、頁の下で時間を選んで始めても、始めたとき・終わったとき・止めたとき・アプリごと止められたあとに、いちばん上の箱が
  画面にあること（360×640・1.0 倍 / 1.3 倍、393×780）。`-press` は、二度押し、終わった直後の押し、確かめの途中の「止める」、鍛えた CPU を
  使わなくなった回、空きの無い端末のスイッチ。`-help-over` は、鍛えたまま遊び方を開いて戻ること。
- `train-flow` だけは本当に鍛える（スターターのデッキで、1つの大きさにつき 10 秒ほど）：始める → 「戻る」で聞かれる → 裏へ回ると止まる
  （`ui { AppHidden.fire() }`）→ 続き → 止める → 止めて戻る → 消す。鍛えている間だけ `keepScreenOn` が入ることも見る。
  鍛える回は画面の外の糸で動くので、本当の時間を待ちながらコマを進める（`TrainScenes.kt` の `waitFor`）。
- 落とし穴：`exists("5分")` は「15分」にも当たる（`exists` は「含む」で探す）。ぴったりの文字で確かめるときは
  `dumpTexts().none { it == "5分" }`。画面の外にある要素の `touchBoundsInRoot` は 0 になるので、押せる場所の大きさは、
  その要素を画面に入れてから測る。

## 場面の書き方（`src/main/kotlin/render/*Scenes.kt`）

```kotlin
"my-scene" to {
    val repo = freshRepository()                       // 初期データ入り（カード20枚・デッキ1つ）
    scene("my-scene", { CardListScreen(repo, {}, {}, {}) }) {
        shot("0")                                      // いまの画面を撮る → my-scene-0.png
        tap("アララギの巫女")                            // その文字を含む要素をタップ（画面外なら自動でスクロール）
        advance(300)                                   // 300ms 進める（時間は自動では進まない）
        shot("1")
        tapAt(120f, 510f)                              // dp の座標をタップ（文字の無いカードなど）
        longPress("岩石の門番"); longPressAt(x, y)
        swipe(200f, 700f, 200f, 200f)                  // なぞる（上へなぞると下へスクロール）
        if (exists("決定")) tap("決定")
        println(dumpTexts())                           // 見えている文字の一覧（タップ先を探すのに使う）
        strip(scale = 0.36f, cropTopDp = 60, cropHeightDp = 560)   // 撮ったコマを横に並べた1枚（演出の確認）
    }
},
```

- `tap(text, index)` は部分一致。同じ文言が複数あるときは `index` で選ぶ。
- ダイアログ・ドロップダウン・ボトムシートも同じ画面に描かれ、同じようにタップできる。
- アイコンだけのボタンは `tapDesc("説明")`（contentDescription の部分一致）。
- `dumpClickables("ラベル")` は、押せる要素の大きさ（dp）の一覧を `clickables-*.txt` に書き出す（48dp 未満を見つける用）。
- デュエルは `stagedDuel(repo)` で盤面にカードを並べた `DuelController` が作れる。`c.state` を直接いじって
  `s.signal(BoardSignalKind.ATTACK, ...)` を積めば演出だけを再生できる（既存の `fx-*` の場面を参照）。
  攻撃の演出は ATTACK（宣言）のあとに STRIKE（当たり）を積まないと、斬撃も当たる音も出ない。
- 実際のエンジンを通すなら、画面のボタンを押す。デュエルの操作はダイアログではなく、盤面の下側（手札のすぐ上）に重なる欄で、
  カードを押すとカードの欄が開き、そのボタンを `tapNow("通常召喚する")` のように押す。問い合わせも同じ場所の欄に出る。
- 盤面のカードは、名前の文字で押す（`tapNow("アララギの守護竜")`）。文字の無い裏向きのカードと、重なった手札のカード（真ん中は
  右隣の下にある）は、`DuelScenes.kt` の `faceDownSlots`・`cardSpots`・`tapHandCard`（いまの画面の押せる要素の一覧から場所を探す）
  を写して使う。欄の下に隠れた盤面のカードは押せないので、欄の中の行や候補は `tapLast(名前)`（同じ文言のいちばん後ろ）で押す。
  候補を並んだ場所で押すのは `candidateTiles`（同じ名前のカードが2枚あっても、どちらに当たるかがシャッフルで変わらない）。
- 盤面の位置は、決め打ちの座標より上の探し方を使う。参考に、400×860dp・文字 1.0 倍の `stagedDuel` の盤面での
  カードの中心（dp）：列 x = 44 / 122 / 200 / 278 / 356、行 y = 相手の魔法罠 210、相手モンスター 332、中央の帯のボタン 420、
  自分モンスター 507、自分の魔法罠 629、手札 803 前後。大きさと文字の拡大率が変わると、どれも変わる。
- 2人対戦の `DuelTable` を、既定の `AppSettings()` のまま置くと、受け渡しの覆い（`hotseatHandover` の既定は入）の後ろから始まる。
  覆いが要らない場面は `settings = AppSettings(hotseatHandover = false)` を渡すか、先に「受け取りました」を押す。
- 「ターン終了」を押す場面は、攻撃できるモンスターが残っていると確認（「ターンを終了しますか？」）が出て、ターンが終わらない
  （`confirmEndTurn` の既定は入）。`settings = AppSettings(confirmEndTurn = false)` を渡すか、「終了する」を押す。
- 端末の「戻る」は `BackPresses.press()`（`androidstubs/ActivityCompose.kt`）。後から登録された受け手が先に受ける。
- 文字入力は `type("文字", intoNodeWithText = "ラベル")`。
- `tap(text)` は、ぴったり同じ文言の要素を優先し、無ければ「含む」要素を選ぶ。下端に固定されたボタンは
  `tapNow(text)`（スクロールせずにその場で押す）。
- `swipe` の直後は、見た目が止まっても1秒ほど慣性スクロールが続き、その間のタップは「スクロールを止める」
  だけになる。なぞった後に一覧の行を押すときは `advance(1200)` を挟む。
- 要素が画面の中にあるかを `boundsInWindow` で見るときは、元の高さ（`size.height`）とも比べる。`boundsInWindow` は
  見えている部分だけに切り詰められるので、半分画面の外にある行でも「下端が画面の高さ以下」になる。シート・遅延リストの
  行を押す手順は `SoundScenes.kt` の `onScreen`・`settled`・`tapRow`（出てくるまで送り、止まるのを待って押す）を写して使える。
- `dumpTexts()` は、遅延でない `verticalScroll` の列なら、画面の外の文字も全部返す。ページがスクロールしたかは文字の一覧では
  分からないので、`ShellScenes.kt` の `scrollOf(anchor)`（意味づけの `VerticalScrollAxisRange` の位置と終わり）で比べる。
  なぞってスクロールさせるのは `dragAt`（本物のドラッグ）。
- `performScrollTo()` は使わない（時間を手で進める設定だと戻ってこない）。`tap` が代わりにスクロールする。
- 画面にまったく出ていない（切り詰められて見える部分が無い）要素に `performClick()` すると、窓の左上の角が押される。
  外側を押すと閉じるシートでは、シートが閉じてしまう。遅延リストは窓の少し外の行も組んでいるので、シートの中の一覧の行は、
  `EditorScenes.kt` の `tapInList`（一覧の窓の中に全体が見えている要素だけを押し、無ければ送って探す）を写して使う。
- 画面の下に背の高いバーがある画面（カード編集）では、高さの 80〜85% からなぞると、バーの上から始まって何も送られない。
  `ds-*-edit` は 70% からなぞり、まだ下があるのに送られなければ失敗にする。
- 遅延リストは、同じ鍵が同じコマで組まれたときだけ例外を出す。全部の行で確かめたいときは、全部の行が1度に入る背の高い窓で開く
  （`LibraryScenes.kt` の `tall`）。

### 端末の機能の置き換え（`androidstubs/`）

- **ファイルを選ぶ画面**：`android.content.FakeFiles`。`FakeFiles.nextOpen = bytes` で次の「ファイルを開く」がそのファイルを返し、
  `FakeFiles.acceptCreate = true` で「保存先を選ぶ」が書ける先を返す（書かれた中身は `FakeFiles.written`）。場面の初めに
  `FakeFiles.reset()`。何も用意しなければ、前と同じく何も返らない。
- **共有**：`android.content.FakeShare.texts` に、共有に渡された文が入る。`FakeShare.fail = true` で、共有先を開けなかったことにする。
- **クリップボード**：置き換えは無い。場面が `LocalClipboardManager` を自分で渡す（`EditorScenes.kt` の `FakeClipboard`・`WithClipboard`）。
- **`DialogProperties(…, decorFitsSystemWindows = …)`**：Android だけにある引数を、同じ名前・同じパッケージの関数
  （`androidstubs/DialogProperties.kt`）で受けて捨てる。

### 描くときの落とし穴（アプリのコード）

- Compose 1.7 では、`drawWithContent` の中の `graphicsLayer.record { }` の中で、外側の描画の道具の `dp.toPx()` を呼ぶと、
  密度を尋ね続けて止まらなくなる（`StackOverflowError`。その演出を通るどの場面も落ちる）。録る中身に飾りを足すときは、
  子の `Modifier.drawWithContent` で描く（`ui/DuelFxEffects.kt` の `ShatterFx` の注）。
- `DrawScope` の中では、`center` は描く場所の真ん中を指す。`with(scope) { … }` で描くクラスが自分の `center` を持っていると、
  黙ってそちらが隠れる（カードの絵の輪が、図形の中心から少し下にずれていた）。
- `Modifier.animateContentSize` は中身を切る。押したときの明るさを中身より外まで出すなら、先に枠を広げておく（`EffectEditorParts.kt` の `Fold`）。
  `FlowRow` の中のチップに `Modifier.weight` を付けると、チップが押しつぶされる。
- 演出の線の太さ・丸み・粒・揺れは、ハーネスの密度2で決めた px の値を、描くときに `DrawScope.at2x(px)` で今の画面に直す。
  密度2のハーネスだけで見ていると、密度3の端末で3分の1細くなっていても気付かない（`ds-density` で密度 2・3・3.5 を並べて見る）。

## デュエルを動かす場面：コントローラとエンジンは `ui { }` の中から

場面のスクリプト（`scene(...) { … }` の中）は**テストのスレッド**で動く。画面（コンポーズ）は **UI スレッド**
（AWT-EventQueue）で動く。デュエルのコントローラ・エンジン・盤面の状態に触るときは、`Scene.ui { … }`（Harness.kt）で
UI スレッドに渡す。`ui` は中の処理を UI スレッドで動かし、その値を返す。

```kotlin
scene("duel-my-case", { DuelTable(c, repo.library.master, {}, {}) }) {
    advance(1800)
    check(ui { c.act { activateCard(card, me) } }) { "activation refused" }   // 入口は ui の中
    advance(600)                                                              // 進める・撮る・押すのは外
    val pick = c.pendingPrompt as DuelPrompt.CardSelection                    // フィールドを読むだけなら外でよい
    ui { c.resolveSelection(listOf(pick.candidates.first()), pick) }
    advance(600)
    shot("after")
}
```

- **`ui { }` を通すもの**：`DuelController` の入口（`act`、`resolveSelection`・`resolveConfirm`・`resolveOption`、
  `cancelPrompt`、`declineResponsesThisTurn`、`startAiTurn`、`concede`、`confirmHandover` など）、エンジンへの問い合わせ
  （`activatableCards`・`isActivatable`・`activationRefusal`・`atkOf` など。問い合わせも中で「もしも」の盤面を作る）、
  盤面の状態の書き換え（`c.state` のカードを動かす、`s.signal(...)` を積む）。画面のボタンを `tap` で押すのは、もともと
  UI スレッドを通るので、そのままでよい。
- **`ui { }` の中で呼ばないもの**：`advance`・`shot`・`tap` など、画面の処理が落ち着くのを待つ操作（UI スレッドの上から、
  UI スレッドを待つことになる）。`ui` の中は短く（入口を1つ呼ぶ・値を1つ読む）して、進めるのは外で。
- `c.pendingPrompt`・`c.busy`・`c.revision` を読むだけなら、外（テストのスレッド）でよい。
- 入口は、前の操作をまだ描き終えていない画面からの操作を断って `false` を返すことがある。`DuelScenes.kt` の
  `actWhenReady` のように、`advance(100)` を挟んでやり直す。

**なぜ**：画面の置き場のコルーチンのディスパッチャ（Compose Desktop の `FlushCoroutineDispatcher`）は、ほかのスレッドから
渡された処理を、その場で（呼んだスレッドで、自分のロックを持ったまま）動かす。そのため、スクリプトがテストのスレッドで
`c.act { … }` を呼ぶと、エンジンがテストのスレッドで、UI スレッドの描画と同時に動いていた。エンジンの「もしも」の盤面
（`GameEngine.whatIf`、入れ子のスナップショット）はスナップショットの見張りのロックを待ち、それを持つ UI スレッドは
ディスパッチャのロックを待つ。互いに待って、場面が止まったまま動かなくなる。レビュー b5 の RC-2 で見つかった
（場面 `duel-response` が最初の1枚を撮る前に止まった。負荷のある機械で85回中5回。jstack で、テストのスレッドが
`whatIf` で、AWT-EventQueue が `FlushCoroutineDispatcher.performRun` で、互いのロックを待つ「Java-level deadlock」を確かめた）。
直したのはコミット `b8932a0`（`Scene.ui` を足し、`DuelScenes.kt` の30か所をそれで通した）。
実機（Android）では、画面の操作はどれも UI スレッドから呼ばれるので、アプリには関係しない。ハーネスだけの決まり。

- `Scenes.kt` の `fx-*` や `ComponentScenes.kt` には、テストのスレッドから状態を書き換える（`s.signal(...)`、`c.state` の
  カードを置く）場面が残っている。エンジンを動かさないので止まりはしないが、書き換えと次のコマのどちらが先かが決まらない。
  新しい場面では書き換えも `ui { }` に入れる（いつも同じ順になり、同じ絵が撮れる）。

## アプリ側が新しい android.* API を使ったら

ハーネスのコンパイルが `Unresolved reference` で落ちるので、`androidstubs/` に同じパッケージ・同じ名前の
最小の置き換えを足す（中身は空でよい）。アプリのコードをハーネスのために変えない。

## 本物の Android ビルドでの確認

ハーネスは Compose Desktop なので、Android 固有の部分（音・振動・画像の取り込み・マニフェスト）は確かめられない。
共有の画面・クリップボード・ファイルを選ぶ画面も、上の置き換えで答えているだけ。音と振動は、頼んだものを `SfxLog` に書き出して
数える（鳴ったか・震えたかは分からない）。キーボードは、窓の高さを縮めて似せている（`sceneAt(…, imeDp = …)`）。
コンパイルとユニットテストは本物のビルドで確認する:

```bash
ANDROID_HOME=/opt/android-sdk ./gradlew :app:compileDebugKotlin -q --console=plain
ANDROID_HOME=/opt/android-sdk ./gradlew :app:testDebugUnitTest -q --console=plain
```
