# floorgit を CardForge で使う

floorgit 0.3.1（AI に段ごとに書かせ、テストは見せずに裏で照合し、通った段だけ commit する CLI）を
このリポジトリで動かすための一式です。

| ファイル | 役目 |
|---|---|
| `../../.floorgit.toml` | 設定。テスト（`app/src/test/**`）・ビルド結果・この `tools/floorgit/` を AI から隠す |
| `card_junit.py` | `:app:testDebugUnitTest` を走らせ、結果を1本の JUnit XML にまとめる（`--compile` でコンパイルだけ） |
| `setup.sh` | Android SDK・floorgit を入れ、依存を取得して `floorgit doctor` まで行う |
| `floorgit-0.3.1-py3-none-any.whl` | floorgit 本体（MIT） |

## クラウド環境での準備

環境のネットワークで `dl.google.com` と `downloads.gradle.org` を許可しておく
（個人用の環境「card-android」に入れてあります。Default 環境にも追加済み）。

```bash
bash tools/floorgit/setup.sh     # 2回目以降は数十秒
```

`doctor: OK` と `tests: 251 read via JUnit XML; 0 failing at HEAD` のように出れば準備完了です。
Windows の PC では `pip install tools\floorgit\floorgit-0.3.1-py3-none-any.whl` のあと `floorgit doctor`
（ANDROID_HOME か local.properties があれば card_junit.py はそのまま動きます）。

## 使い方

### Claude Code モード（API キー不要）

```bash
floorgit cc install    # .claude/ にサブエージェント3つ・skill・フックを書く（git からは除外される）
```

書いたあと **新しい Claude Code の会話（クラウドなら新しいセッション）** を開き、
「floorgit の skill でこのタスクをやって: （タスク文、R1: … R2: … と番号を振る）」と頼みます。
エージェントとフックは会話の開始時に読み込まれるため、install した会話のままでは効きません。

### API モード

```bash
export ANTHROPIC_API_KEY=...     # 鍵はファイルに書かない
floorgit plan @TASK.md
floorgit run
floorgit report
```

### 課金なしの空回し（手順の確認）

```bash
floorgit plan @TASK.md --fake fake_script.json
floorgit run --fake fake_script.json
```

## 注意

- floorgit は `.floorgit/wt/` の別 worktree と `floorgit/<名前>` ブランチで作業し、手元の作業ツリーは触りません。push もしません。
- 段ごとの検査は全ユニットテスト（約250件、1回 10〜70 秒）です。テストが増えて遅くなったら `final_test` と絞り込みを検討してください。
- テストを書く段は作れません（テストは AI から隠れているため）。受け入れテストは先に人が書き、`--base` の枝に置きます。
