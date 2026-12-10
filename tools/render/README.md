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
gradle render                          # 全部（数分）
```

- 既定ではこのリポジトリ自身（`tools/render` の2つ上）のソースを描く。別のチェックアウトを描くときは
  `-PappRoot=/path/to/checkout` を付ける。
- 画面は 400×860dp・密度2（PNG は 800×1720px）。座標を指すときは **dp**（PNG の画素の半分）。
  大きさ・文字の拡大率・キーボードの高さを変えるときは `sceneAt(name, wDp, hDp, fontScale, imeDp, ...)` を使う。
- システムの Gradle（8.x）と JDK 21 を使う。初回はコンパイルで1分ほど。失敗に 429 が出たら Maven Central の
  一時的な制限なので、20秒待って再実行する。
- 場面は分野ごとのファイルに分けてある: `Scenes.kt`（基本）、`DsScenes.kt`（大きさ・文字の拡大率の組み合わせ）、
  `ComponentScenes.kt`、`ShellScenes.kt`、`SoundScenes.kt`、`DuelScenes.kt`、`EditorScenes.kt`、`LibraryScenes.kt`。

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
  実際のエンジンを通すなら、カードをタップして出るダイアログのボタンを `tap("通常召喚する")` のように押す。
- デュエル盤面のおおよその位置（dp）: 列の中心 x = 44 / 122 / 200 / 278 / 356。
  行の中心 y = 相手の魔法罠 228、相手モンスター 344、中央の帯 427、自分モンスター 510、自分の魔法罠 626、手札 805。
- 文字入力は `type("文字", intoNodeWithText = "ラベル")`。
- `tap(text)` は、ぴったり同じ文言の要素を優先し、無ければ「含む」要素を選ぶ。下端に固定されたボタンは
  `tapNow(text)`（スクロールせずにその場で押す）。
- `swipe` の直後は、見た目が止まっても1秒ほど慣性スクロールが続き、その間のタップは「スクロールを止める」
  だけになる。なぞった後に一覧の行を押すときは `advance(1200)` を挟む。
- `performScrollTo()` は使わない（時間を手で進める設定だと戻ってこない）。`tap` が代わりにスクロールする。

## アプリ側が新しい android.* API を使ったら

ハーネスのコンパイルが `Unresolved reference` で落ちるので、`androidstubs/` に同じパッケージ・同じ名前の
最小の置き換えを足す（中身は空でよい）。アプリのコードをハーネスのために変えない。

## 本物の Android ビルドでの確認

ハーネスは Compose Desktop なので、Android 固有の部分（音・振動・画像の取り込み・マニフェスト）は確かめられない。
コンパイルとユニットテストは本物のビルドで確認する:

```bash
ANDROID_HOME=/opt/android-sdk ./gradlew :app:compileDebugKotlin -q --console=plain
ANDROID_HOME=/opt/android-sdk ./gradlew :app:testDebugUnitTest -q --console=plain
```
