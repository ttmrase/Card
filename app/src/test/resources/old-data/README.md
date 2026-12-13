# 以前の版が書いたファイル（OldDataLoadTest が読む）

各フォルダーは、そのコミットのコードそのもので作ったファイル（b10-validation-2、2026-12-13）。

| フォルダー | コミット | そのころ |
|---|---|---|
| `f45d860` | Merge review fixes for chips, buttons and NumberField | バックエンドの作業より前（UI の第1段） |
| `a143743` | Keep two harness scenes past the end-turn confirmation | バックエンドの第2段のあと |
| `4b5c6ed` | Let the response scene pass the questions a destroyed monster's effect now raises | バックエンドの第3段のあと |

中身：`library.json`・`settings.json`（アプリが保存したもの）、`export-all.json`（全部の書き出し）、`export-deck.json`
（「風のデッキ」の書き出し）、`texts.json`（そのコードの自動生成の文、カード ID ごと）。

作り方：`git archive <コミット> | tar -x -C <作業用フォルダー>` で取り出し、`OldDataWriterTest.kt.txt` を
`app/src/test/java/com/cardforge/data/OldDataWriterTest.kt` として置いて、
`OLD_DATA_OUT=<出力先> ./gradlew :app:testDebugUnitTest --tests 'com.cardforge.data.OldDataWriterTest'` を回した。
スターターのライブラリ（ID は毎回違う）に、編集画面でできる変更を加えて保存し、書き出している。

## 編集画面が保存したとおりのファイル（b11、レビュー b5 F9）

上の3つは、手直しした文を `textOverride` に直接書いていた（指紋 `textOverrideBasis` が無い）。`a143743` と `4b5c6ed` の編集画面は
`withTextOverride` で書き、指紋が付く。そのほか、絵の付いたカード、前回の対戦の設定のデッキ ID、その版の決まりでは組めた
「同じ名前を3枚ずつ」のデッキ、さらに前の版の書き方（`continuous`、効果・カード全体の `summonLocks`、`oncePerTurn`、`timing`、
効果の処理としての召喚制限）も入っていなかったので、別のフォルダーに作った。

| フォルダー | コミット |
|---|---|
| `a143743-editor` | `a143743` |
| `4b5c6ed-editor` | `4b5c6ed` |

中身：`library.json`・`settings.json`・`export-all.json`（絵が1枚入る）・`export-deck.json`（「双子のデッキ」）、`texts.json`
（その版がファイルを読み直したときの自動生成の文。旧データの書き方は読み替えたあと）、`verdicts.json`（その版で、手直しした文の
カード・古くなった文のカード・「双子のデッキ」の問題）。

作り方：上と同じく `git archive <コミット>` で取り出したフォルダーに `OldEditorWriterTest.kt.txt` を
`app/src/test/java/com/cardforge/data/OldEditorWriterTest.kt` として置き、
`OLD_DATA_OUT=<出力先> ./gradlew :app:testDebugUnitTest --tests 'com.cardforge.data.OldEditorWriterTest'` を回して、
`<出力先>/out/` の6つを写した。絵の場所（`imagePath` と書き出しの `images` の鍵）は、そのとき作業用フォルダーに置いた絵の
場所のまま（端末なら `files/images/…` の場所になる）。
