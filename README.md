<img src="assets/icon.svg" width="64" height="64" alt="">

# Quest Quill

FTB Quests のクエストと、GuideME のガイドブック（AE2 や Modern Industrialization などの説明書）を、ゲームの中でそのまま翻訳する Minecraft Mod です。
翻訳には PFN の **PLaMo 3 Translate** をこの PC の中で動かして使います。文章が外部のサービスに送られることはありません。

*Translates FTB Quests and GuideME guides in game with PLaMo 3 Translate running locally. Nothing leaves your PC.*

## できること

- クエストブックで **G**: 開いているクエストを翻訳します。もう一度押すと原文に戻ります。
- **Shift+G**: 選んでいる章をまとめて翻訳します。翻訳中にもう一度押すと止まります。
- **Ctrl+G**: 開いているクエストを訳し直します。
- GuideME のガイドでも同じキーが使えます。**G** で開いているページ、**Shift+G** でガイド全体を翻訳し、**Ctrl+G** で訳し直します。左の目次も翻訳されます。
- 一度訳した文は保存され、次からはすぐに表示されます。ほかのモッドパックとも共有されます。
- パック同梱の訳があればそちらを優先します。自分で直した訳（上書き訳）はさらに優先されます。
- ゲームは英語のまま、クエストやガイドだけ日本語で読むこともできます。
- 訳文の中のアイテム名は「自動・オン・オフ」から選べます。オンなら正式な日本語名（Furnace → かまど）、オフなら原文どおり（Furnace）。自動はゲームの言語が原文と同じならオフ、違えばオンです。どれでも翻訳後に Mod が名前を入れ直すので、誤訳されません。
- Mod 名（Applied Energistics 2 など）は既定で原文のまま残します。設定で翻訳させることもできます。
- 日本語や中国語の文は、行の途中で空白に関係なく折り返します。英語の名前（Iron Ingot など）は途中で切らず、「。」や「、」が行の頭に来ないようにします。
- PLaMo 3 Translate が対応する 53 言語に翻訳できます。
- 翻訳エンジン（llama.cpp）とモデルは、初回に同意を取ってから自動でダウンロードします。翻訳していないときは止まり、VRAM を空けます。

## 動作環境

- Minecraft 1.21.1 / NeoForge 21.1 以上
- FTB Quests 2101.1 以上、GuideME 21.1 のどちらか、または両方（どちらも任意）
- モデル: 0.8B / 2B（既定）/ 8B から選択。2B で VRAM 約 1.9 GB
- GPU なしでも動きますが、遅くなります

## 状態

開発中です（Phase 0〜5 完了）。設計と計測結果は [docs/DESIGN.md](docs/DESIGN.md) と [docs/PHASE0.md](docs/PHASE0.md) にあります。

| フェーズ | 内容 | 状態 |
|---|---|---|
| 0 | モデル・速度・品質の計測 | 完了 |
| 1 | 翻訳の中心部分（書式タグの保持、キャッシュ、用語集） | 完了 |
| 2 | NeoForge 1.21.1 版、G キー | 完了 |
| 3 | 翻訳エンジンの自動ダウンロードと起動 | 完了 |
| 4 | アイテム名の用語集、章ごとの翻訳、訳し直し、上書き訳、全言語対応 | 完了 |
| 5 | GuideME のガイドブックの翻訳 | 完了 |
| 6 | パック作者向けの訳の書き出し、ほかのバージョンへの移植 | 未着手 |

## ビルド

JDK 21 が必要です。

```
gradlew build      # Windows
./gradlew build    # Linux / macOS
```

できた Mod は `neoforge-1.21.1/build/libs/` に出力されます。

## ライセンス

Mod のコードは [MIT License](LICENSE) です。モッドパックへの同梱も自由です。

Mod は llama.cpp（MIT License）とモデルを、プレイヤーの同意を得てからダウンロードします。jar には含みません。

PLaMo 3 Translate のモデルには [PLaMo Community License](https://plamo.preferredai.jp/info/plamo-community-license-en) が適用されます（Mod はダウンロード前に同意を求めます）。
