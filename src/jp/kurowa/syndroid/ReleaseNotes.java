package jp.kurowa.syndroid;

import java.util.ArrayList;
import java.util.List;

/**
 * リリースノート（変更履歴）データ。Android依存なし、テスト対象。
 * 新しいバージョンが先頭。アプリのバージョン定数もここで一元管理する。
 */
public class ReleaseNotes {
    public static final int VERSION_CODE = 44;
    public static final String VERSION_NAME = "2.4.1";

    public static class Entry {
        public final String version;
        public final String ja;
        public final String en;
        Entry(String version, String ja, String en) {
            this.version = version; this.ja = ja; this.en = en;
        }
        public String body(boolean english) { return english ? en : ja; }
    }

    public static List<Entry> all() {
        List<Entry> list = new ArrayList<Entry>();
        list.add(new Entry("2.4.1",
            "・AI Pitchのモデルを差し替えました: ルール生成カーブの蒸留ではなく、VOICEVOX歌唱教師（波音リツ）のピッチカーブを教師データとして学習した小型モデルになりました。前後2ノートの文脈と歌詞の母音も見て推論します。プリセットと強さは出力のスケーリングです。通信なしで、生成カーブは手描きピッチとして編集でき、Undoで戻せます（VOICEVOX:波音リツ）",
            "\u2022 Replaced the AI Pitch model: instead of distilling rule-generated curves, it is now a small model trained on VOICEVOX singing-teacher (Namine Ritsu) pitch curves as teacher data. It uses the surrounding two notes and the lyric vowel as context. Presets and strength scale the output. Fully offline; the curve stays editable and undoable (VOICEVOX:Namine Ritsu)"));
        list.add(new Entry("2.4.0",
            "・ノートの歌詞をノートの上ではなく中に入れて表示するようにしました（短いノートでは文字が自動で縮みます）\n・Gemini作曲（対話式）を追加: その他タブの「AI」から、指示を送るとGeminiがメロディ＋歌詞を作ってピアノロールに置きます。会話は引き継がれるので「もっと明るく」等の続き指示もできます。全体置き換え/末尾追加を選べて、Undoで戻せます。指示文と現在のノートはSynSpaceサーバー経由でGeminiへ送られます（APIキーはサーバー側にあり、アプリにはありません。サーバー未設定・回数制限のときは理由を表示します）\n・AI Pitch（オフライン）を追加: 端末内の小型学習モデルで、切ない/元気/かわいい/ロボットのプリセットと強さ調整で、しゃくり・ビブラート・フォール等のピッチカーブを自動で付けます。通信なしで、生成カーブは手描きピッチとして編集でき、Undoで戻せます。モデルはルール生成の表現カーブを教師データとして学習したもので、実歌唱データで学習したものではありません",
            "\u2022 Lyrics are now drawn inside notes instead of above them (text shrinks automatically on short notes)\n\u2022 Added Gemini Compose (chat): from AI in the More tab, describe what you want and Gemini composes a melody with lyrics into the piano roll. The conversation continues, so follow-ups like \"brighter\" work. Replace all or append, and undo to revert. Your instruction and current notes are sent via the SynSpace server to Gemini (the API key lives on the server, not in the app; if the server is not configured or rate-limited, the reason is shown)\n\u2022 Added AI Pitch (offline): a small on-device learned model adds pitch curves (scoops, vibrato, falls) with Sad/Energetic/Cute/Robot presets and strength control. No network needed; the curve stays editable and undoable. The model was trained on rule-generated expressive curves as teacher data, not on real singing data"));
        list.add(new Entry("2.3.0",
            "・新エンジン FSynEngine を追加: 速さ優先（解析結果キャッシュ＋軽量合成）で、フォルマント保持により音質も確保します。ツールメニューのエンジン選択や聴き比べから使えます\n・プロジェクトファイルの拡張子を .sdp から .sdpj に変更しました（Googleスライドとの被り回避）。旧 .sdp ファイルもそのまま読み込めます\n・SynSpace: 作者名が空欄でも投稿できるようになりました（anonymous表示）。一覧画面の「投稿」ボタンからも投稿できます。投稿曲に使っている歌声（音源名）が表示されます。管理ログイン（パスワード）で投稿の削除ができる管理モードを追加しました\n・再生ヘッドの動きをなめらかにしました（フレーム補間＋自動追従スクロールもなめらか）。再生中はヘッドが通過しているノートが赤く光ります。PCではCtrl+ホイールで時間軸、Alt+ホイールで音程軸をカーソル中心にズームできます",
            "\u2022 Added the new FSynEngine: speed-first (analysis cache + lightweight synthesis) with formant preservation for quality. Pick it in the Tools engine menu or engine comparison\n\u2022 Project files now use .sdpj instead of .sdp (to avoid clashing with Google Slides). Old .sdp files still open\n\u2022 SynSpace: you can now post with an empty author name (shown as anonymous), post from the Post button on the list screen, and see which voicebank each song uses. Added an admin mode (password login) to delete posts\n\u2022 Smoother playhead motion (per-frame interpolation and smooth auto-follow scrolling). The note under the playhead now glows red while playing. On PC, Ctrl+wheel zooms time and Alt+wheel zooms pitch around the cursor"));
        list.add(new Entry("2.2.2",
            "・SynSpaceのセキュリティ・安定性修正: サーバー応答の上限（曲数・タイトル長・異常値）を追加し、細工された応答で固まったり落ちたりしないようにしました。リダイレクトは追わず、WAV再生はメモリに載せずファイルへ保存します（キャッシュは直近1曲のみ）\n・サーバーURLのスキーム省略時はhttpsとして扱い、平文httpの手動設定は同一PC内アドレス以外を拒否します。同一PC内アドレス（平文http）で接続中・投稿するときは画面に表示します。いいね応答が読めない場合の二重いいねも防止しました",
            "\u2022 SynSpace security and stability fixes: caps on server responses (song count, title length, out-of-range values) so crafted responses cannot freeze or crash the app. Redirects are no longer followed, and WAV playback streams to a file instead of memory (cache keeps only the latest song)\n\u2022 A server URL without a scheme is treated as https, and manually setting plain http is rejected except for the same-PC address. When connected or about to post via the same-PC plain-http address, the app now says so on screen. Double-likes from unreadable like responses are also prevented"));
        list.add(new Entry("2.2.1",
            "・SynSpaceの接続修正: 同一PC内のWaydroid等でデフォルトサーバー（Funnelのhttps）に届かない環境では、到達できない場合に限り同一PC内向けアドレス（http://192.168.240.1:8940）へ自動で切り替えるようにしました（一覧・再生・プロジェクト・いいね・投稿すべて。投稿は送信開始前の接続失敗のときだけ切り替え、二重投稿しません）。一度つながった候補は次回から優先します。サーバーURLを手動設定している場合はそのURLだけを使い、切り替えません。平文httpの許可は上記アドレスのみです",
            "\u2022 Fixed SynSpace connectivity: in environments where the default server (Funnel https) cannot be reached, such as Waydroid on the same PC, the app now automatically falls back to the same-PC address (http://192.168.240.1:8940) only when the default is unreachable (list, playback, project, like and post; posting only falls back on connection failure before sending, so it never double-posts). The candidate that worked is preferred next time. If you set a server URL manually, only that URL is used. Plain http is allowed only for that address"));
        list.add(new Entry("2.2.0",
            "・SynSpaceを追加: 作った歌を公開できる広場です。スタート画面の「SynSpace」からみんなの投稿を聞けます（一覧・再生/停止・いいね・プロジェクト(.sdp)を開く）。投稿はエディターの「その他」タブの「SynSpaceに投稿」から、タイトル・作者名を入れてWAV（と任意で.sdp）を送れます（進捗表示・キャンセル可）\n・SynSpaceのサーバーURLは設定で変更できます（デフォルトは開発者のサーバー）。投稿するとタイトル・作者名・WAV（と付けた場合は.sdp）がそのサーバーへ送られます。いいね済みは端末に記録して二重いいねを防ぎます",
            "\u2022 Added SynSpace, a place to share your songs. Open SynSpace from the home screen to listen to everyone's posts (list, play/stop, like, and open the project .sdp). Post from Post to SynSpace in the editor's More tab with a title and author name; the WAV (and optionally the .sdp) is uploaded with progress and cancel\n\u2022 The SynSpace server URL can be changed in Settings (default: the developer's server). Posting sends the title, author name and WAV (plus the .sdp if included) to that server. Likes are remembered on your device to prevent double-liking"));
        list.add(new Entry("2.1.1",
            "・セキュリティ・安定性の修正: OTAアップデートはGitHub配下のURLからのみAPKをダウンロードし、サイズ上限と署名（同一パッケージ・同一署名）の事前検証を追加。共有プロバイダが共有フォルダ外のファイルを渡さないよう厳格化\n・不正・巨大ファイル対策: ZIP展開（.sdp/.sde/音源/ENUNU入れ子ZIP）、プロジェクトJSON、pickle（.pth）、ファイル読み込みに上限と境界チェックを追加し、壊れたファイルで落ちたりメモリを食い潰したりしないようにした。シンガーIDによるパス走査も防止\n・ハーモニー生成・エンジン聴き比べのレンダリング中に編集すると変更が消えることがある競合を修正（スナップショットで合成）",
            "\u2022 Security and stability fixes: OTA updates now only download APKs from GitHub URLs, with a download size cap and pre-install verification that the APK has the same package and signature. The share provider can no longer hand out files outside the share folder\n\u2022 Hardening against malformed or oversized files: size caps and bounds checks for ZIP extraction (.sdp/.sde/voicebanks/nested ENUNU ZIPs), project JSON, pickle (.pth) parsing, and file loading, so broken files cannot crash the app or exhaust memory. Path traversal via singer IDs is also blocked\n\u2022 Fixed a race where editing during harmony generation or engine comparison rendering could lose changes (rendering now uses a snapshot)"));
        list.add(new Entry("2.1.0",
            "・OTAアップデート機能を追加: 起動時（1日1回まで、設定でOFF可）と、設定／その他タブの「アップデートを確認」ボタンでGitHub Releasesの最新版を確認し、新版があればリリースノートを表示してAPKをダウンロード→そのままインストールできます（進捗表示・キャンセル可）。「不明なアプリのインストール許可」が必要な場合は設定画面へ案内します\n・通信はアップデート確認（GitHub API）とAPKダウンロードのみで、個人情報は送信しません。歌唱・編集・LineUnU等の既存機能は従来どおりオフラインで動きます",
            "\u2022 Added OTA updates: SynDroid checks GitHub Releases for a new version at startup (once a day, can be turned off in Settings) and from the Check for Updates button in Settings / the More tab. If a new version exists, it shows the release notes and can download the APK and install it in place (with progress and cancel). If the install-unknown-apps permission is needed, it guides you to Settings\n\u2022 Network use is limited to the update check (GitHub API) and the APK download; no personal information is sent. Singing, editing, LineUnU and all existing features still work fully offline"));
        list.add(new Entry("2.0.2",
            "・スタート画面の姉妹アプリ「Shiftroid」紹介カードを常時表示にしました。閉じる（×）ボタンと設定の表示切替を無くし、以前非表示にしていた場合も表示されます",
            "\u2022 The Shiftroid sister-app card on the home screen is now always shown. The close (\u00d7) button and the Settings toggle were removed, and the card reappears even if it was hidden before"));
        list.add(new Entry("2.0.1",
            "・スタート画面（ホーム画面）に姉妹アプリ「Shiftroid」の紹介カードを追加: VocalShifter風ピッチ編集アプリ（TD-PSOLA合成）の紹介で、タップするとGitHubページを開きます。×ボタンで閉じられ、設定の「姉妹アプリの紹介」から再表示できます",
            "\u2022 Added a sister-app card for Shiftroid on the home screen: a VocalShifter-style pitch editor (TD-PSOLA). Tap it to open the GitHub page, close it with the \u00d7 button, and re-enable it anytime from Settings (Sister app card)"));
        list.add(new Entry("2.0.0",
            "・SynDroid v2.0.0（Stable・正式版）になりました。v1.2.1以降に追加してきた機能を正式版としてまとめました\n・編集: おまかせ自動調整、編集支援50機能（MIDI入出力・分割/結合・クオンタイズ・ヒューマナイズ・スケールスナップ・小節操作・歌詞検索置換等）、ハーモニー自動生成、アルペジオ、リズムパターン、フレーズ色分け、歌詞変換（漢字→ひらがな・英語→カタカナ近似）、ブレス提案、語尾プリセット、ピッチ開始/終了パターン各5種\n・UI: 独自フラットUI、下部タブ「ノート編集/その他」、ノートプロパティのダイアログ、「最初へ/最後へ」ボタン、チュートリアル・サンプル曲・ヘルプ/FAQ、片手操作モード、アクセントカラー\n・音: 伴奏トラック読み込み、簡易ミキサー、マスタリング、ステム書き出し、メトロノーム・カウントイン、FX（リバーブ/エコー/コーラス/EQ/パン等）\n・プロジェクト: USTX読み込み、プロジェクト一覧、自動バックアップ世代管理、作者/ジャンル/コメント、WAV/プロジェクト共有\n・安定性: クラッシュ時に編集内容を自動保存して復元案内、自動保存、エラーはトーストで通知、画面リサイズで編集が消えない\n・LineUnU（ENUNU対応）はベータ機能として提供します: ENUNU音源を選んだときだけスマホ単体推論で歌います。音質は本家と異なる場合があり、推論は重く数秒のフレーズで数十秒かかることがあります。対応音源・モデル構成にも制限があります。通常のUTAU音源と内蔵ボイスはデフォルトエンジンLiSyn (Fave) で安定して使えます",
            "\u2022 SynDroid v2.0.0 is now a stable release, consolidating everything added since v1.2.1\n\u2022 Editing: Omakase auto-tune, 50 editing features (MIDI import/export, split/join, quantize, humanize, scale snap, bar operations, lyric find-replace, etc.), auto harmony, arpeggio, rhythm patterns, phrase coloring, lyric conversion (kanji to hiragana, English to katakana approximation), breath suggestions, ending presets, five pitch start/end patterns each\n\u2022 UI: original flat UI, bottom tabs (Note Edit / More), note properties dialog, Start/End buttons, tutorial, sample song, Help/FAQ, one-hand mode, accent colors\n\u2022 Audio: accompaniment track loading, simple mixer, mastering, stem export, metronome/count-in, FX (reverb/echo/chorus/EQ/pan etc.)\n\u2022 Projects: USTX import, project list, auto-backup generations, author/genre/comment, WAV/project sharing\n\u2022 Stability: crash guard autosaves edits with restore guidance, autosave, error toasts, edits survive window resizing\n\u2022 LineUnU (ENUNU support) ships as a beta feature: it sings by on-device inference only when an ENUNU voicebank is selected. Quality may differ from the original, inference is heavy (tens of seconds for a few seconds of singing), and only some voicebank/model layouts are supported. UTAU voicebanks and the built-in voice run stably on the default LiSyn (Fave) engine"));
        list.add(new Entry("1.4.0-beta.7",
            "・ENUNU（LineUnU）再生時のメモリ不足（OOM）を修正: 大きい重みをhalf-floatで保持し、モデルはストリーミングで読み込んでZIP全体や全エントリをメモリに載せないようにした。使わないvocoderモデルは読み込まず、conv転置キャッシュも小さい重みだけに制限。アプリのlargeHeapも有効化。メモリ不足時は対処法付きのトーストを表示\n・LineUnUの音質改善: ボコーダでF0・スペクトル包絡・有声ゲイン・非周期性をフレーム間で滑らかに補間し、5msごとの境界ノイズと過剰な高域の明るさを低減。エネルギー（mgc c0）から振幅の抑揚も反映し、ソフトクリップで歪みを回避。diffusionは10ステップに増加",
            "\u2022 Fixed out-of-memory errors during ENUNU (LineUnU) playback: large weights are kept in half-float, models are streamed instead of holding the whole ZIP and every entry in memory, the unused vocoder model is no longer loaded, and the conv-transpose cache only keeps small weights. largeHeap is enabled, and out-of-memory errors now show guidance in a toast\n\u2022 Better LineUnU sound: the vocoder smoothly interpolates F0, spectral envelope, voicing gain and aperiodicity between frames, reducing 5 ms boundary noise and excessive brightness. Loudness dynamics from mgc c0 are reflected, soft clipping avoids distortion, and diffusion now uses 10 steps"));
        list.add(new Entry("1.4.0-beta.6",
            "・LineUnUがSimpleEnunu形式音源（config.yaml＋*_model.pth＋qst.hed＋scaler .npy、ONNXなし）に対応: PyTorch .pthをコード実行なしで安全に読み（pickleはテンソル抽出のみ許可リスト方式）、duration→timelag→acoustic（lf0/mgc/bap diffusion/vuv）を純Javaでスマホ単体推論。kana2phonemes.tableの音素化と質問セット言語特徴量、scaler正規化に対応\n・制限（ベータ）: vocoder（uSFGAN）は未使用でWORLD簡易ボコーダ代替、diffusionは高速化のため6ステップ間引き、スタイルは標準固定、言語特徴量の一部（位置系・subphone）は近似のため発音・音質は本家SimpleEnunuと異なる場合あり。推論は重く、数秒のフレーズで数十秒かかることがある。未対応構成は理由をトースト表示。既存ONNX経路はそのまま",
            "\u2022 LineUnU now supports SimpleEnunu voicebanks (config.yaml + *_model.pth + qst.hed + scaler .npy, no ONNX needed): PyTorch .pth files are parsed safely without code execution (allowlist pickle reader extracting tensors only), and duration/timelag/acoustic (lf0, mgc/bap diffusion, vuv) run in pure Java on-device. Includes kana2phonemes phonemization, question-set linguistic features and scaler normalization\n\u2022 Beta limitations: the uSFGAN vocoder is not used (simple WORLD vocoder instead), diffusion is reduced to 6 steps for speed, style is fixed to standard, and some linguistic features (position/subphone) are approximations, so pronunciation and quality may differ from SimpleEnunu. Inference is heavy and a few seconds of singing can take tens of seconds. Unsupported layouts show the reason in a toast. The existing ONNX path is unchanged"));
        list.add(new Entry("1.4.0-beta.5",
            "・ENUNUモデル発見を再帰探索に強化: スタイル別サブフォルダ（5styles等）・任意の深さ・大文字の.ONNX・ZIPの中のZIPに入ったモデルも見つける。enuconfig.yamlのモデルパス参照（バックスラッシュ区切り）も解決し、複数スタイルでは最初のスタイルを使い、uSFGAN等のvocoderモデルをacousticと誤認しない。モデルが見つからない場合は探索したフォルダと拡張子の内訳をエラーに表示",
            "\u2022 Stronger ENUNU model discovery: recursive search covers per-style subfolders (e.g. 5styles), any depth, uppercase .ONNX, and models inside nested ZIPs. Model paths referenced from enuconfig.yaml (including backslash separators) are resolved, the first style is used when several exist, and vocoder models such as uSFGAN are no longer mistaken for the acoustic model. When no model is found, the error shows which folders and file extensions were searched"));
        list.add(new Entry("1.4.0-beta.4",
            "・ENUNUシンガーにしても内蔵ボイスに切り替わってしまう不具合を修正: LineUnUの読み込みやシンガー解決に失敗しても内蔵ボイスへ落とさず、選択中のシンガーを保持して理由をトーストで知らせる。MIDI/UST/USTX読み込みでも現在のシンガー（ENUNU含む）を維持。シンガーが使えない状態での再生・書き出しは内蔵ボイスで誤魔化さずエラー表示。シンガー試聴もENUNU音源はLineUnUで推論\n・エラー通知を強化: 読み込み・書き出し・再生・推論・共有・録音などの失敗はステータス行だけでなくトーストでも表示（同じエラーは4秒間再表示しない抑制付き）",
            "\u2022 Fixed ENUNU singers silently switching back to the built-in voice: if LineUnU loading or singer resolution fails, the selected singer is kept and the reason is shown in a toast instead of falling back. Importing MIDI/UST/USTX also keeps the current singer (including ENUNU). Playback/export with an unavailable singer now reports an error instead of using the built-in voice. Singer preview uses LineUnU inference for ENUNU voicebanks\n\u2022 Stronger error reporting: failures in loading, export, playback, inference, sharing and recording now show a toast as well as the status line (identical errors are suppressed for 4 seconds)"));
        list.add(new Entry("1.4.0-beta.3",
            "・ENUNU音源ZIPの読み込み修正: サブフォルダ内の enuconfig.yaml / config.yaml / modelフォルダ内のONNXモデル、character.yamlのenunu指定、.onnxだけの構成でもENUNUとして認識するよう判定を広げ、空のoto.iniがあってもUTAU経路に落ちないようにした（「oto.iniにエイリアスがありません」で失敗していた問題）。失敗時の案内文も改善",
            "\u2022 Fixed ENUNU voicebank ZIP import: detection now covers enuconfig.yaml / config.yaml in subfolders, ONNX models under model/, enunu entries in character.yaml, and ONNX-only packages, and ENUNU detection wins over an empty oto.ini (previously failed with 'no aliases in oto.ini'). Clearer error guidance too"));
        list.add(new Entry("1.4.0-beta.2",
            "・編集支援: ハーモニー自動生成（3度/5度上下等、再生・書き出しにミックス／複製プロジェクトへ適用）、アルペジオ生成、リズムパターン（8分/16分分割・シャッフル・三連符スナップ）、フレーズ検出と色分け、歌詞変換（漢字→ひらがな内蔵辞書・英語→カタカナ近似・カタカナ→ひらがな）、ブレス位置自動提案、語尾処理プリセット\n・再生・音: 伴奏トラック読み込み（WAV/MP3、音量・オフセット調整、再生/書き出しにミックス）、簡易ミキサー（ボーカル/伴奏/ガイド/メトロノーム/ハーモニー）、マスタリング（コンプレッサー/リミッター/ディエッサー簡易）、ステム書き出し（ボーカルのみ/伴奏のみ）、スペクトラム/波形表示\n・音源・エンジン: シンガーライブラリ強化（検索・お気に入り・使用履歴・容量表示・削除・音源ごとの推奨フラグ保存）、LineUnU強化（双方向GRU/LSTM/RNN・Resize対応、推論キャッシュ、進捗表示）、エンジン比較試聴（LiSyn/TSURU）\n・プロジェクト: プロジェクト一覧（ミニピアノロール・更新日時・複製/削除）、自動バックアップ世代管理（復元/共有/削除）、USTX読み込み、プロジェクト情報（作者/ジャンル/コメント）\n・UI・その他: 片手操作モード、アクセントカラー選択、ダークテーマ調整、ノート長さプリセット、スワイプでタブ切替、ホーム画面ショートカット（新規/サンプル曲）、練習モード（速度を徐々に上げる区間リピート）、音程トレーニング（マイク音程表示）、詳細統計（音域・フレーズ・制作時間等）",
            "\u2022 Editing: auto harmony (thirds/fifths etc., mixed into playback/export or applied to a duplicated project), arpeggio generation, rhythm patterns (8th/16th split, shuffle, triplet snap), phrase detection and coloring, lyric conversion (kanji to hiragana with a built-in dictionary, English to katakana approximation, katakana to hiragana), breath position suggestions, ending presets\n\u2022 Playback/audio: accompaniment track loading (WAV/MP3, volume/offset, mixed into playback/export), simple mixer (vocal/accompaniment/guide/metronome/harmony), mastering (compressor/limiter/simple de-esser), stem export (vocal only/accompaniment only), spectrum/waveform view\n\u2022 Singers/engines: stronger singer library (search, favorites, usage history, size, delete, per-singer recommended flags), LineUnU improvements (bidirectional GRU/LSTM/RNN, Resize, inference cache, progress), engine comparison listening (LiSyn/TSURU)\n\u2022 Projects: project list (mini piano roll, updated date, duplicate/delete), auto-backup generation management (restore/share/delete), USTX import, project info (author/genre/comment)\n\u2022 UI/other: one-hand mode, accent color selection, dark theme polish, note length presets, swipe tab switching, home-screen shortcuts (new/sample song), practice mode (section repeat with gradually increasing speed), pitch training (microphone pitch display), detailed statistics (range, phrases, editing time)"));
        list.add(new Entry("1.4.0-beta.1",
            "・一般ユーザー向けベータ版: 初回チュートリアル（5画面・スキップ可）、サンプル曲、ヘルプ/FAQ、クラッシュ時に編集内容を自動保存して復元案内、文字サイズ設定\n・LineUnU: ENUNU音源形式（enuconfig.yaml＋ONNXモデル）に対応するスマホ単体推論エンジン。PCやサーバー不要・通信なし。純Java ONNX推論（MatMul/Gemm/GRU/LSTM/Conv等）＋歌詞→音素→duration→acoustic→ボコーダ合成。未対応モデル構成はエラー表示（ベータ: 実ENUNU音源での発音品質は未検証）\n・機能追加: コード進行ガイド、コードに沿うメロディ自動生成、かなクイック入力、歌詞フレーズ挿入、タップテンポ、拍子追加（6/8等）、ノート色分け（音階/長さ）＋小節色帯、WAV/プロジェクト共有、ガイド録音（再生に重ねる）、シンガー試聴、設定の書き出し/読み込み",
            "\u2022 Public beta: first-run tutorial (5 screens, skippable), sample song, Help/FAQ, crash guard that autosaves edits, text size setting\n\u2022 LineUnU: on-device inference engine for ENUNU voicebanks (enuconfig.yaml + ONNX models). No PC/server/network. Pure-Java ONNX runtime (MatMul/Gemm/GRU/LSTM/Conv etc.) with lyric-to-phoneme, duration, acoustic and vocoder stages. Unsupported layouts show an error (beta: quality with real ENUNU voicebanks unverified)\n\u2022 New: chord progression guide, melody generation over chords, kana quick input, lyric phrases, tap tempo, more time signatures (6/8 etc.), note coloring by pitch/length + bar bands, WAV/project sharing, guide recording mixed into playback, singer preview, settings export/import"));
        list.add(new Entry("1.3.7",
            "・編集メニューの「神機能（編集）」を「その他機能」に改名し、メニューの一番下へ移動（中身はそのまま）\n・UIをMaterialデザインからSynDroid独自デザインに変更: 生成り基調＋青アクセント、フラットな角丸8dpボタンにはっきりした枠線、影・ピル型を廃止。押下/選択/再生状態が一目で分かり、ボタンは48dp以上で位置が跳ねない。画面サイズ・回転・文字拡大でも崩れにくい安定レイアウトに（テーマ切替は色替えとして維持）",
            "\u2022 Renamed the Edit menu's God Features submenu to More Tools and moved it to the bottom of the menu (contents unchanged)\n\u2022 New original SynDroid UI instead of Material design: warm off-white base with blue accent, flat 8dp-radius buttons with clear borders, no shadows or pill shapes. Pressed/selected/playing states are obvious, buttons are at least 48dp and do not jump around, and the layout stays stable across window sizes, rotation and font scaling (themes remain as color variants)"));
        list.add(new Entry("1.3.6",
            "・上部バーに「最初へ」「最後へ」ボタンを追加: 再生ボタンの両側から曲頭／最後のノートの終わりへワンタップで移動（ロールも追従スクロール、再生中でもシーク可）。キーボードのHome/Endキーにも対応\n・ノートプロパティはタブからダイアログ方式に戻した: 下部タブは「ノート編集 / その他」の2つになり、プロパティはノート長押し・編集行やレーンの「プロパティ」ボタンからダイアログで開く（基本＋詳細折りたたみ＋ピッチパターンはそのまま、閉じると変更を反映しUndo可能）",
            "\u2022 Added Start/End buttons beside Play in the top bar: jump to the beginning or to the end of the last note in one tap (the roll scrolls along; works while playing). Home/End keys also supported\n\u2022 Note Properties is a dialog again instead of a tab: bottom tabs are now Note Edit / More, and properties open as a dialog from a long-press on a note or the Properties buttons (basics, folded advanced section and pitch patterns unchanged; changes apply on close and can be undone)"));
        list.add(new Entry("1.3.5",
            "・UIを整理して簡単操作に: 編集画面は大きな再生ボタン・BPM・ループ・元に戻す/やり直しと4つのツールだけに絞り、メニューは「≡メニュー」1つに統合。拍子・メトロノーム・再生速度・先頭へとトラック（M/S・音量）は「その他」タブへ移設し、シンガー名だけ小さく表示\n・その他タブをカテゴリ分け（編集ツール／再生設定／シンガー・トラック／書き出し・保存／表示／設定・ヘルプ）し、おまかせを一番目立つ大きなボタンに。ボタンは最小48dpで大きく読みやすく\n・ノートプロパティは基本（歌詞・音程・強さ）を上に、詳細（微分音・子音速度・モジュレーション・ポルタメント・ビブラート）は折りたたみに\n・空プロジェクト時は「タップしてノートを置く→再生」の簡単ガイドをロール上に表示\n・ピッチパターン追加: ノートプロパティタブに開始5種（下からしゃくり上げ／上から落とし込み／深いしゃくり／軽いしゃくり／沈んでから上がる）と終了5種（下へフォール／上へ跳ね上げ／深いフォール／軽いフォール／上がってから落とす）を名前付きボタンで用意。選択中（複数選択含む）／全ノートへワンタップ適用、開始と終了は組み合わせ可能、Undo1回で戻せる",
            "• Simpler UI: the edit screen now shows only a big Play button, BPM, loop, undo/redo and the four tools; menus are unified into one \u2261 Menu button. Time signature, metronome, playback speed, go-to-start and the track row (M/S, volume) moved to the More tab, with just the singer name shown small\n• More tab is categorized (Edit Tools / Playback / Singer & Track / Export & Save / Display / Settings & Help) with Omakase as a big prominent button; buttons are at least 48dp\n• Note Properties puts basics (lyric, pitch, dynamics) first and folds advanced items (detune, velocity, modulation, portamento, vibrato)\n• Empty projects show a quick guide over the roll: tap to place notes, then press Play\n• Pitch patterns: five start patterns (Scoop up / Drop in / Deep scoop / Light scoop / Dip then rise) and five end patterns (Fall down / Jump up / Deep fall / Light fall / Rise then fall) as named buttons in the Note Properties tab. One-tap apply to selected (including multi-selection) or all notes; start and end combine; one Undo step"));
        list.add(new Entry("1.3.4",
            "・音が出ない不具合を修正: ステレオ再生用AudioTrackのバッファ最小値をモノラル構成で取得していたため、環境（Waydroid等）で未初期化のまま無音になっていた。ステレオ構成で取得し十分なバッファを確保、初期化/書き込み失敗時はモノラル静的再生へ自動フォールバック。保存済み設定に異常な0/NaNがあってもデフォルトへ戻すガード追加\n・パート機能を削除し、下部タブ「ノート編集 / ノートプロパティ / その他」を追加。プロパティは右ドロワーから下部タブ画面へ、その他タブにツール・書き出し・表示/設定の入口を集約（上部バーは共通、タブ切替で編集状態は保持）",
            "• Fixed silent playback: the stereo AudioTrack buffer minimum was queried for mono, leaving the track uninitialized (silent) on some environments such as Waydroid. Now queried for stereo with a larger buffer, with automatic fallback to mono static playback if initialization/writes fail. Guard against abnormal zero/NaN saved settings\n• Removed the parts feature; added bottom tabs Note Edit / Note Properties / More. Properties moved from the right drawer to a bottom-tab screen; More collects tools, export and display/settings entries (shared top bar, edit state kept across tabs)"));
        list.add(new Entry("1.3.3",
            "・画面サイズ変更（ウィンドウリサイズ・回転）で編集中の変更が破棄される不具合を修正: Activityを再生成しない設定にし、万一再生成されてもプロジェクト・選択・スクロール/ズーム・再生ヘッド等を復元。シンガーメーカー/スタート画面も同様\n・パート画面とピアノロールの境界にドラッグハンドル（≡）を追加: 上下ドラッグでパート画面の高さを変更（ダブルタップで標準に戻る、設定は保存）。大きくするとピッチ概形も表示。表現レーン境界にも同様のハンドル",
            "• Fixed edits being discarded on window resize/rotation: activities no longer recreate on configuration changes, and project/selection/scroll/zoom/playhead are restored even if recreated. Singer Maker and start page too\n• Drag handle (≡) between the parts view and piano roll: drag to resize the parts view (double-tap resets, height is saved); taller view shows a pitch outline. Same handle for the expression lane"));
        list.add(new Entry("1.3.2",
            "・UI整理: 横画面でピアノロールが主役になるレイアウトに（上部1段統合、トラック＋パート帯を薄く統合、ツールは右側の浮遊縦ボタン列）\n・右プロパティパネルはデフォルト閉じのオーバーレイドロワーに、下部編集行はノート選択時のみ表示、ステータスは1行に\n・表現レーンは高さを抑えて折りたたみ可能に\n・ピアノロールの最小行高を保証（横画面で潰れない）\n・生成り（ベージュ基調＋青ノート）テーマを追加、歌詞ラベルをノート上に読みやすく表示",
            "• UI cleanup: the piano roll now dominates in landscape (single top bar, slim track+parts strip, floating vertical tool buttons on the right)\n• Property panel is now a closed-by-default overlay drawer; the bottom edit row appears only when a note is selected; one-line status\n• Shorter, collapsible expression lane\n• Minimum piano-roll row height so it never crushes in landscape\n• New beige theme with blue notes; lyric labels drawn readably above notes"));
        list.add(new Entry("1.3.1",
            "・UI修正: 右ノートプロパティパネルの入力欄・スライダーが見えるように（枠・背景・ヒント表示、未選択時も項目が分かる見た目、幅280dp・行間を詰めて密度アップ）\n・下部の歌詞/フラグ入力欄の重なりを修正\n・Undo/Redoボタンを文字ラベル表示に（記号が表示されない環境対策）\n・パート帯に小節番号と空状態の案内を表示\n・左鍵盤の音名ラベルとベンドレーン目盛りの切れを修正、全体の行間・ボタン高さを調整",
            "• UI fixes: note-property panel inputs/sliders are now visible (borders, backgrounds, hints, readable unselected state, 280dp width, tighter rows)\n• Fixed overlapping lyric/flags fields in the bottom bar\n• Undo/Redo buttons now use text labels (glyphs were missing on some devices)\n• Parts strip shows bar numbers and an empty-state hint\n• Fixed clipped keyboard note names and bend-lane scale labels; tightened spacing overall"));
        list.add(new Entry("1.3",
            "・OpenUtau風UI（デフォルト）: トラックヘッダー（M/S・音量）＋パート帯、ピンク鍵盤、右ノートプロパティパネル、表現レーン切替（DYN/PITD/VEL）。Androidネイティブ部品構成。設定のテーマで従来UI（紫）・ダーク・システム追従にも切替可\n・おまかせ自動調整: ツールメニュー「おまかせ…」。単独音変換・母音結合・を→お・母音音量・ピッチ点・子音速度130・語尾ノート・ビブラート等をカテゴリ別に設定して一括適用（Undo 1回分、Reset付き）\n・新機能50個: [ファイル] MIDI書き出し/読み込み、プロジェクト複製 [編集] 全選択・選択反転・ノート分割/結合・クオンタイズ・ヒューマナイズ・レガート・スタッカート・時間反転・音程ミラー・オクターブ上下・スケールスナップ・小節コピー/削除・空小節挿入 [歌詞] 検索置換・一括クリア・母音変換・休符挿入 [再生/音] ループ範囲・カウントイン・書き出しフェード・WAV正規化・リバーブ・エコー・コーラス・EQ・パン・マスターボリューム・全体gフラグ・息継ぎマーカー、メトロノーム・再生速度0.5〜1.5x [表示] テーマ・ノート色・小節番号/音名表示切替・歌詞文字サイズ・横画面固定・画面常時点灯・ズームリセット・全体フィット・再生ヘッド中央固定 [プロジェクト] 統計・自動バックアップ世代・テンプレート保存/読み込み・キーボードショートカット",
            "• OpenUtau-style UI (default): track header (M/S, volume) + parts strip, pink keyboard, right note-property panel, expression lanes (DYN/PITD/VEL), built from native Android widgets. Legacy purple / dark / follow-system themes in Settings\n• Omakase auto-tune: CV conversion, vowel smoothing, wo->o, per-vowel volume, pitch points, velocity 130, ending notes, vibrato and more, applied at once (one Undo step, with Reset)\n• 50 new features: MIDI export/import, duplicate project, select all/invert, split/join, quantize, humanize, legato, staccato, reverse time, pitch mirror, octave up/down, scale snap, copy/delete/insert bar, lyric find-replace/clear/vowel-only, insert rest, loop range, count-in, export fade, normalize, reverb, echo, chorus, EQ, pan, master volume, global g flag, breath markers, metronome, playback speed, themes, note colors, bar-number/note-name toggles, lyric text size, landscape lock, keep screen on, zoom reset, fit all, center playhead, statistics, backup generations, templates, keyboard shortcuts"));
        list.add(new Entry("1.2.1",
            "・連続音（VCV）で前の母音が二重に聞こえる不具合を修正: クロスフェードをUTAU標準のオーバーラップ点〜先行発声点にし、それより前の前母音部は鳴らさないようにした（単独音の接続も同様に自然化）",
            "• Fixed doubled previous vowel with VCV voicebanks: the crossfade now runs from the overlap point to the preutterance point (UTAU standard) and the previous-vowel head before it is silent"));
        list.add(new Entry("1.2",
            "・ピアノロールのピンチズーム対応: 2本指で横に広げると時間軸、縦に広げると音程軸を拡大縮小（ピンチ中心は固定）。ベンドレーン上でも横ズーム可能\n"
            + "・アプリアイコンをスタート画面のロゴ（白い音符＋ピンクの波形）に変更\n"
            + "・自動保存と復元: 編集中に自動保存し、スタート画面から「前回の編集を復元」できる\n"
            + "・移調: 編集メニューから±半音で全ノート／選択範囲を移調（音域外は中止）\n"
            + "・スナップ設定: 配置／移動／リサイズのグリッドを 1/4・1/8・1/16・なし から選択\n"
            + "・曲情報表示: ノート数・小節数・秒数をエディター下部に表示",
            "• Pinch zoom in the piano roll: spread two fingers horizontally "
            + "for time, vertically for pitch (focus stays fixed). "
            + "Horizontal zoom also works on the bend lane\n"
            + "• New app icon matching the start-screen logo (white note + pink wave)\n"
            + "• Autosave & restore: edits are saved automatically and can be "
            + "restored from the start screen\n"
            + "• Transpose all notes or the selection by semitones (Edit menu)\n"
            + "• Snap setting: 1/4, 1/8, 1/16 or off for placing/moving/resizing\n"
            + "• Song info: note count, bars and seconds shown in the editor"));
        list.add(new Entry("1.1-pre",
            "・アプリアイコンをスタート画面のロゴ（白い音符＋ピンクの波形）に変更\n"
            + "・自動保存と復元: 編集中に自動保存し、スタート画面から「前回の編集を復元」できる\n"
            + "・移調: 編集メニューから±半音で全ノート／選択範囲を移調（音域外は中止）\n"
            + "・スナップ設定: 配置／移動／リサイズのグリッドを 1/4・1/8・1/16・なし から選択\n"
            + "・曲情報表示: ノート数・小節数・秒数をエディター下部に表示",
            "• New app icon matching the start-screen logo (white note + pink wave)\n"
            + "• Autosave & restore: edits are saved automatically and can be "
            + "restored from the start screen\n"
            + "• Transpose all notes or the selection by semitones (Edit menu)\n"
            + "• Snap setting: 1/4, 1/8, 1/16 or off for placing/moving/resizing\n"
            + "• Song info: note count, bars and seconds shown in the editor"));
        list.add(new Entry("1.0",
            "・初版リリース\n"
            + "・UTAU音源ZIP（単独音／連続音、Shift_JISファイル名・大容量音源対応）で歌うピアノロール\n"
            + "・内蔵エンジン LiSyn (Fave) と TSURU (WORLD)、.sdeエンジンファイル対応（デフォルトはFave）\n"
            + "・音源なしでも鳴る内蔵フォルマントボイス\n"
            + "・ピッチベンド／ビブラート／ポルタメントと、ノート上の実効ピッチカーブ表示\n"
            + "・選択／ピッチペン／消しゴムツール、再生ヘッド、Undo/Redo\n"
            + "・歌詞一括変更、歌詞変換モード「Normal / a→あ」、ダブルタップで歌詞選択\n"
            + "・連続音／単独音の優先モード切替、ノートのエンベロープ調整\n"
            + "・プロジェクト保存形式 .sdp、UST読み込み・書き出し、最近使ったプロジェクト\n"
            + "・シンガーライブラリとシンガーメーカーβ（マイク録音で音源作成、oto.ini自動生成）\n"
            + "・日本語／English切替、レンダリング中の進捗ダイアログ",
            "• First release\n"
            + "• Piano roll singing with UTAU voicebanks (CV/VCV, Shift_JIS file names, large banks)\n"
            + "• Built-in LiSyn (Fave) and TSURU (WORLD) engines, .sde engine files (Fave is the default)\n"
            + "• Built-in formant voice when no voicebank is loaded\n"
            + "• Pitch bend / vibrato / portamento with the effective pitch curve drawn on notes\n"
            + "• Select / Pitch Pen / Eraser tools, playhead, Undo/Redo\n"
            + "• Bulk lyrics, lyric conversion modes (Normal / romaji to hiragana), double-tap lyric picker\n"
            + "• VCV/CV alias priority modes and note envelope editing\n"
            + "• .sdp project format, UST import/export, recent projects\n"
            + "• Singer library and Singer Maker β (record a voicebank, auto oto.ini)\n"
            + "• Japanese / English switching and a rendering progress dialog"));
        return list;
    }

    /** ダイアログ表示用テキスト（全バージョン分） */
    public static String text(boolean english) {
        StringBuilder sb = new StringBuilder();
        for (Entry e : all()) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append("v").append(e.version).append("\n").append(e.body(english));
        }
        return sb.toString();
    }
}
