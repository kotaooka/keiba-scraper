# Claude 向けの作業規則

## 作業の規則
- 作業の進め方・確かめ方・Issue・コミットの規則は app-dev-workflow スキルに従う。ここにはこのリポジトリ固有のことだけを書く。
- コミットの作者・コミッタは `kotaooka <115392256+kotaooka@users.noreply.github.com>`。コミット前にこのリポジトリで次を実行する。
  ```
  git config user.name "kotaooka"
  git config user.email "115392256+kotaooka@users.noreply.github.com"
  ```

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
