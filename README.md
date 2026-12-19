# SynDroid

UTAU音源で歌わせる Android アプリ。ピアノロールにノートを置いて
ひらがな歌詞を入れると歌います。音源がなくても内蔵フォルマント
ボイスで鳴ります。

**English summary:** SynDroid is an Android singing-synthesis app that
sings with UTAU voicebanks. Place notes on the piano roll, enter hiragana
lyrics, and it sings. It includes two built-in engines — LiSyn (Fave,
default) and TSURU (WORLD-style) — plus `.sde` engine files, UST
import/export, and a Singer Maker (beta) that records your own voicebank
with the microphone. Fully offline, no ads, no tracking. UI in Japanese
and English.

- パッケージ: `jp.kurowa.syndroid` / Android 5.0 (API 21) 以上
- ネイティブコードなし（CPUユニバーサル）、APK 約390KB
- 権限: マイク（`RECORD_AUDIO`）のみ。シンガーメーカーβの録音時に
  だけ要求され、それ以外の機能は権限なしで使えます。
  詳しくは [PRIVACY.md](PRIVACY.md)

## インストール

1. [Releases](../../releases) から最新の `syndroid.apk` をダウンロード
2. APKを開いてインストール（「提供元不明のアプリ」の許可が必要な
   場合があります）
3. 起動して「新規プロジェクト」からシンガーを選んで開始。
   音源は「ファイル → 音源ZIP読み込み」から UTAU 音源の ZIP を
   読み込めます

## 主な機能

### エンジン

内蔵エンジンは2つあり、デフォルトは **LiSyn (Fave)** です。
「ツール → エンジン選択」またはスタート画面の設定で切り替えられます。

- **LiSyn (Fave)（デフォルト）**: 高速軽量エンジン。
  frq / YIN ピッチ解析 → OLA 伸縮 → FFT フォルマントフィルタ →
  振幅補正 → ピークコンプレッサ
- **TSURU (WORLD)**: WORLD 方式の純Java実装。
  F0推定 → スペクトル包絡推定 → 非周期性指標 →
  倍音＋ノイズのボコーダ合成

エンジンは `.sde` ファイルで追加・書き出しできます
（形式は [SDE_FORMAT.md](SDE_FORMAT.md)。サンプルは `python3 make-samples.py` で `samples/` に生成できます）。
対応フラグ: `g B O T S b H t P w s`、`G`、`N`、`Mo Mt MG ME`、
velocity / modulation / intensity / formantScale。

### 音源

- UTAU 音源 ZIP 読み込み。単独音・連続音、音階別サブフォルダの
  複数 `oto.ini` 統合、`character.txt` / `character.yaml`、
  `prefix.map` 対応
- ZIP内のファイル名が Shift_JIS の音源（UTF-8フラグなし）にも対応
- 遅延読み込み方式で、大容量・多数サンプルの音源でも
  メモリ不足で落ちません
- 読み込んだ音源はシンガーライブラリに保存され、プロジェクトごとに
  シンガーを選択・切替できます
- 連続音優先 / 単独音優先 / 連続音のみ / 単独音のみ の切替

### 編集

- ピアノロール（ノート配置・ドラッグ移動・右端ハンドルでリサイズ、
  重なり禁止の単旋律、再生ヘッド、ピアノ鍵盤、Undo/Redo、
  2本指ピンチズーム: 横=時間軸・縦=音程軸、中心固定）
- ツール: ノート / 選択（矩形選択・一括移動・削除・コピペ）/
  ピッチペン / 消しゴム
- ピッチベンド・ビブラート・ポルタメントの編集と、
  ノート上への実効ピッチカーブ表示
- ノートプロパティ（歌詞・音程・長さ・フラグ・強さ・
  モジュレーション・子音速度・エンベロープ調整）
- 歌詞一括変更、歌詞変換モード（Normal / a→あ ローマ字変換）、
  ダブルタップで歌詞選択（音源エイリアス候補＋検索）
- 移調（全ノート／選択範囲、±半音）、スナップ設定
  （1/4・1/8・1/16・なし）、曲情報表示（ノート数・小節・秒）
- 日本語 / English 切り替え
- OpenUtau風UI（デフォルト）: トラックヘッダー（M/S・音量）＋
  パート帯、ピンク鍵盤、右ノートプロパティパネル、表現レーン切替
  （DYN/PITD/VEL）。Androidネイティブ部品構成で、テーマは
  OpenUtau風 / ダーク / 従来（紫）/ システム追従から選択
- 「おまかせ」自動調整（おまかせ2020風）: 単独音変換・母音結合・
  を→お・ピッチ点・子音速度・語尾ノート・ビブラート等を一括適用
- 編集ツール多数: 全選択/選択反転、分割/結合、クオンタイズ、
  ヒューマナイズ、レガート/スタッカート、時間反転、音程ミラー、
  オクターブ上下、スケールスナップ、小節コピー/削除/挿入、
  歌詞検索置換/一括クリア/母音変換、休符挿入
- 再生/音: メトロノーム、再生速度0.5〜1.5x、ループ範囲、
  カウントイン、書き出しフェード、WAV正規化、リバーブ、エコー、
  コーラス、EQ、パン、マスターボリューム、息継ぎマーカー

### プロジェクト

- 保存形式 `.sdp`（[SDP_FORMAT.md](SDP_FORMAT.md)）、
  UST / MIDI 読み込み／書き出し、WAV 書き出し、プロジェクト複製
- プロジェクト統計、自動バックアップ世代保存、
  テンプレート保存/読み込み、キーボードショートカット
- 最近使ったプロジェクト、リリースノート表示
- 自動保存と復元（未保存のまま閉じてもスタート画面から復元可能）

### シンガーメーカーβ

マイクで1音ずつ録音して自分のUTAU音源を作れます。
下書きは自動保存され、途中で閉じても再開でき、録れた分だけでも
完成できます。波形から `oto.ini` を自動生成し、完成したシンガーは
そのままプロジェクトで使えます（ZIP書き出しも可能）。

## 音源の権利について

SynDroid には音源は同梱されていません（内蔵ボイスはコードで生成する
フォルマント合成音です）。読み込む音源や、作成した曲の公開・配布に
ついては、各音源の利用規約に従ってください。

## ビルド

必要なもの: JDK 17、Android SDK（platforms;android-34、
build-tools;34.0.0）。Gradle は使いません。

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
./build.sh        # syndroid.apk を生成
./test.sh         # デスクトップJVMテスト
python3 make-samples.py   # サンプル .sde 再生成
```

署名は環境変数で指定できます。未指定の場合はデバッグ署名になります。

```bash
KEYSTORE=/path/to/release.keystore KEYSTORE_PASS=... \
KEY_ALIAS=syndroid KEY_PASS=... ./build.sh
```

## ライセンス

[MIT License](LICENSE) © 2026 Muter

## クレジット

- LiSyn / Fave: [delta-kimigatame/tsuru](https://github.com/delta-kimigatame/tsuru)
  （MIT License）の Fave エンジンの移植
- TSURU: delta-kimigatame/tsuru（MIT License）の標準エンジン構成に
  基づく WORLD 方式の純Java実装（WORLD: Masanori Morise）
- UTAU は飴屋／菖蒲氏のソフトウェアです。SynDroid は非公式の
  互換アプリであり、UTAU 公式とは関係ありません
