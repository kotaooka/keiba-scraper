# Claude 向けの作業規則

<!-- common-rules:begin kotaooka/kotaooka.github.io の rules/common.md から tools/sync_rules.py で同期する。この区画は直接直さない -->
## 共通の規則
- 返答は日本語。コード内コメントは書かない。
- 頼まれていない機能・画面要素・変更は足さない。範囲外の変更が必要なら、先に理由を添えて確認する。
- 作業中に依頼の範囲外の問題・改善点を見つけたら、直さずに Issue に起票して報告する。ラベルはリポジトリにあるもの（不具合・改善など）から選ぶ。`.github/ISSUE_TEMPLATE/` があれば、本文はその欄（現象・期待する動き・根拠・完了の条件など）に沿って書く。
- テストを通すために期待値・許容差を緩めたり、テストを消したり飛ばしたりしない。合わないときは原因を調べ、直せなければ報告する。
- Issue の「完了の条件」を満たしたことを確かめてから閉じる。満たせない点が残れば、Issue にコメントで書いて開いたままにする。
- コミットの作者・コミッタは `kotaooka <115392256+kotaooka@users.noreply.github.com>`。コミット前にこのリポジトリで次を実行する。
  ```
  git config user.name "kotaooka"
  git config user.email "115392256+kotaooka@users.noreply.github.com"
  ```
- Issue を直すコミットには `Fixes #番号` を付ける。1 つのコミットに複数の Issue の修正を混ぜない。
<!-- common-rules:end -->

## 作業の前に
- 使い方は `README.md`、ファイル構成・テスト・Android 版のビルドと配布は `docs/development.md` にある。挙動を変えたら README も同じコミットで直す。

## push する前に（CI と同じ確認。すべて通るまで push しない）
```
pip install -r requirements.txt
cd tests && npm install --no-audit --no-fund && npx playwright install chromium && cd ..
python tests/test_parity.py
python tests/test_config.py
python tools/sync_prompt.py --check
node tests/ui_smoke.js
```

## .bat の取り扱い
- 改行は CRLF（`.gitattributes` でチェックアウト時に CRLF にする）、文字コードは BOM なし UTF-8 のまま保つ。編集後に `grep -c $'\r$'` の行数がファイルの行数と一致するか確かめる。
- 動作環境は Windows 11。PowerShell からの実行とエクスプローラーからのダブルクリックの両方で動くようにする。
- クラウドのセッションでは実行できないので、動作確認が必要な変更は「何をどう確かめてほしいか」を最後に書いて渡す。
