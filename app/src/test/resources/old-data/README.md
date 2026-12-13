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
