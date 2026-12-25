<img src="assets/icon.svg" width="64" height="64" alt="Quest Quill">

# Quest Quill

FTB Quests のクエストと、GuideME のガイドブック（Applied Energistics 2 や Modern Industrialization などの説明書）を、ゲーム内でそのまま翻訳する Minecraft Mod です。
翻訳には PFN の **PLaMo 3 Translate** をローカル環境（自分の PC 上）で動かして使うため、文章が外部のサービスに送信されることはありません。

*Client-side Minecraft mod that translates FTB Quests and GuideME guides in-game using PLaMo 3 Translate locally. The text never leaves your PC.*

## 使い方

[Releases](https://github.com/KusunokiHuuka/quest-quill/releases) から、お使いの環境に合う jar ファイルをダウンロードし、`mods` フォルダに入れてください。

| Minecraft / Mod ローダー | jar ファイル |
|---|---|
| 1.21.1 / NeoForge | `questquill-neoforge-1.21.1-<版>.jar` |
| 1.20.1 / Forge | `questquill-forge-1.20.1-<版>.jar` |

クライアント専用の Mod です。マルチプレイでも自分のクライアントに入れるだけで使えます（サーバーへの導入は不要）。

クエスト画面または GuideME のガイド画面で、以下のキーを押して操作します（キー割り当ては Minecraft の設定から変更できます）。

| キー | FTB Quests | GuideME ガイド |
|---|---|---|
| **G** | 開いているクエストを翻訳 / 原文に戻す | 開いているページと目次を翻訳 / 原文に戻す |
| **Shift+G** | 選択中の章をまとめて翻訳（再押下で中止）。翻訳済みの章で押すと、残りの章もまとめて翻訳できます | ガイド全体をまとめて翻訳（再押下で中止） |
| **Ctrl+G** *(macOS は Cmd+G)* | 開いているクエストを訳し直す | 開いているページを訳し直す |

初回に翻訳を実行すると確認画面が表示され、同意すると翻訳エンジン（`llama.cpp`）とモデルが自動でダウンロードされます。

## 主な特徴

- **完全ローカル動作**: 外部 API や API キーは不要です。翻訳していないときは一定時間（既定 5 分）でエンジンを自動停止し、VRAM を解放します。
- **訳文の保存**: 一度訳した文は保存され、次からは即座に表示されます。モデルを切り替えても前の訳は表示されたままで、G や Shift+G で翻訳すると新しいモデルの訳に置き換わります。保存先は Mod パックのフォルダ内のため、パックを削除するとキャッシュも同時に削除されます。
- **遊びながら待てる**: 章やガイド全体の翻訳、モデルのダウンロードは画面を閉じても続きます。進み具合をゲーム画面の左上に表示し、終わると通知します（設定で非表示にできます）。
- **翻訳の優先順位**: パック同梱の公式訳がある場合はそちらを優先します。自分で直した訳（上書き訳）はさらに優先されます。
- **ゲーム言語と独立した翻訳**: Minecraft 本体は英語のまま、クエストやガイドだけ日本語で読むこともできます。
- **アイテム名・Mod 名の保護**: アイテム名は「自動・オン・オフ」から選べます（オンで正式な翻訳名、オフで原文のまま。自動はゲーム言語が原文と同じならオフ、違えばオン）。翻訳後に Mod が名前を差し戻すため誤訳されません。Mod 名も既定で原文のまま保持します（設定で翻訳可）。
- **自然な改行補正**: 日本語・中国語の文で、英語のアイテム名が途中で割れたり、句読点（「。」「、」など）が行頭に来たりするのを防ぎます。
- **53 言語・文体対応**: PLaMo 3 Translate が対応する 53 言語に翻訳できます。日本語では文体（です・ます / だ・である）も切り替えられます。

## 動作環境

- **Minecraft / Mod ローダー**: Minecraft 1.21.1 / NeoForge 21.1 以上、または Minecraft 1.20.1 / Forge 47.1 以上
- **対象 Mod**（どちらか片方でも両方でも可、どちらも任意）:
  - 1.21.1: FTB Quests 2101.1.13 以上、GuideME 21.1.1 以上（21.1 系）
  - 1.20.1: FTB Quests 2001.4 以上、GuideME 20.1.3 以上（20.1 系）
- **1.20.1 のクエストについて**: クエストの文章を言語ファイルに置くパック（Project Infinity など）では、パックの訳がある行はそのまま表示し、ない行だけを機械翻訳します。FTB Quests 2001 系は原文の言語を記録しないため、原文は英語として扱います
- **自動ダウンロード対応 OS**: Windows（x64 / ARM64）、Linux（x64 / ARM64）、macOS（Apple Silicon）
- **モデルと容量目安**: `0.8B`（約 0.6 GB）/ `2B`（約 1.8 GB・既定）/ `8B`（約 5.3 GB）から選択。既定の `2B` で VRAM 約 1.9 GB を使用します
- **GPU**: Vulkan / CUDA（NVIDIA）/ Metal に対応。GPU なし（CPU のみ）でも動作しますが、翻訳に時間がかかります
- **外部サーバー連携**: 設定を外部モード（`EXTERNAL`）に切り替えると、自前で起動した `llama-server` や LM Studio などの OpenAI 互換サーバーも利用できます

## 設定とデータの保存先

- **設定変更**: ゲーム内の **Mods → Quest Quill → Config**、または `config/questquill-client.toml` から変更できます。
- **新しい版の通知**: 新しい版が出ると、ゲームを起動するたびに 1 回、チャット欄に英語でお知らせします。設定の「新しい版の通知」で非表示にできます。新しい版の確認は、NeoForge / Forge の機能が起動時に GitHub のファイルを読み込んで行います（翻訳する文章などは送りません）。確認そのものを止めるには、`config/fml.toml` の `versionCheck` を `false` にしてください（ほかの Mod の確認も止まります）。
- **上書き訳**: `config/questquill/overrides/<言語コード>.snbt`（例: `ja_jp.snbt`）に FTB Quests の言語ファイルと同じ書式で記述すると、公式訳・機械翻訳より優先して表示されます。1.20.1 では、クエストの ID を `config/ftbquests/quests/chapters/*.snbt` で確認してください（書き方はフォルダ内の README に記載）。
- **訳文・モデル・エンジンの保存先**: 各インスタンスフォルダ内の `questquill/`（例: `Instances\パック名\questquill\`）です。Mod パックを削除すればすべて消え、PC のほかの場所にはファイルが残りません（モデルはパックごとにダウンロードします）。
  - NeoForge 版の v0.1.1 までは共通フォルダ（Windows では `%LOCALAPPDATA%\questquill`）に保存していました。v0.2.0 以降を初めて起動したインスタンスにモデルとエンジンを移行し、旧フォルダと旧キャッシュは自動で削除します。
- **翻訳キャッシュの削除**: 設定画面のトップにある「翻訳キャッシュ」の **すべて削除** ボタンから、そのパックの訳文だけを削除できます（モデルは残ります）。

## ビルド

JDK 21 と JDK 17（Forge 1.20.1 版のビルド用）が必要です。

```bash
.\gradlew build    # Windows (PowerShell)
./gradlew build    # Linux / macOS
```

ビルドされた jar ファイルは `neoforge-1.21.1/build/libs/`（NeoForge 1.21.1 版）と `forge-1.20.1/build/libs/`（Forge 1.20.1 版）に出力されます。

## 開発状況

開発中です（Phase 0〜6 完了）。設計の詳細は [docs/DESIGN.md](docs/DESIGN.md)、ベンチマーク結果は [docs/PHASE0.md](docs/PHASE0.md) にまとめています。

| フェーズ | 内容 | 状態 |
|---|---|---|
| 0 | モデル・速度・品質の計測 | 完了 |
| 1 | 翻訳の中心部分（書式タグの保持、キャッシュ、用語集） | 完了 |
| 2 | NeoForge 1.21.1 版、G キーでの翻訳 | 完了 |
| 3 | 翻訳エンジンの自動ダウンロードと起動 | 完了 |
| 4 | アイテム名の用語集、章ごとの翻訳、訳し直し、上書き訳、全言語対応 | 完了 |
| 5 | GuideME のガイドブックの翻訳 | 完了 |
| 6 | Forge 1.20.1 への移植 | 完了 |

## ライセンス

Mod 本体のコードは [MIT License](LICENSE) です。Mod パックへの同梱も自由です。

本 Mod は `llama.cpp`（MIT License）および翻訳モデルを jar に同梱せず、プレイヤーの同意を得たうえで初回にダウンロードします。

PLaMo 3 Translate のモデルには [PLaMo Community License](https://plamo.preferredai.jp/info/plamo-community-license-en) が適用されます（ダウンロード前にゲーム内で同意を求めます）。
