# プライバシーポリシー / Privacy Policy

SynDroid は、ユーザーの個人情報を収集しません（SynSpaceへ投稿した
曲のタイトル・作者名・音声は、投稿先サーバーで公開されます。下記参照）。

## マイク権限について

- マイク権限（`RECORD_AUDIO`）は、「シンガーメーカーβ」で自分の声を
  録音して音源を作る機能と、「ガイド録音」で再生に重ねる声を
  録音する機能のためだけに使います。
- 権限は録音を始めるときにだけ要求されます。録音機能を使わない場合、
  権限なしで全ての機能を利用できます。
- 録音した音声は端末内のアプリ専用ストレージにのみ保存されます。
  外部へ送信されることはありません。

## データの取り扱い

- ネットワーク通信は、OTAアップデート確認（GitHub Releases API:
  api.github.com）とAPKアセットのダウンロード、SynSpace
  （曲の投稿・一覧・再生・いいね）、およびGemini作曲です。
  Gemini作曲では、入力した指示文と現在のノート（位置・長さ・
  音程・歌詞）がSynSpaceサーバー経由でGoogleのGemini APIへ
  送られます。個人を特定する情報は送りません。AI Pitchは
  端末内モデルで動作し、通信しません。アップデート確認では
  個人情報は送信しません。自動確認は設定でOFFにできます。
  歌唱・編集・LineUnU等の機能はオフラインで動作します。
- SynSpaceの通信先は、デフォルトでは開発者のSynSpaceサーバー
  （`https://nmakadt-diginnos-pc.tail8adbc1.ts.net`、Tailscale Funnelで公開）です。設定でサーバーURLを変更した
  場合は、そのURLのサーバーが通信先になります。デフォルト使用時に
  Funnelのhttpsへ到達できない場合に限り、同一PC内のWaydroid等向け
  アドレス（`http://192.168.240.1:8940`、平文httpの許可はこの
  アドレスのみ）へ自動で切り替わります。曲を投稿すると、
  タイトル・作者名・使っている歌声（音源名）・WAV（と付けた
  場合はプロジェクト .sdpj）が
  そのサーバーへ送られ、公開されます。一覧・再生・いいねでは
  曲の取得といいねの送信だけを行います。いいね済みの記録は
  端末内にのみ保存されます。管理ログインを使った場合は、入力した
  管理パスワードがそのサーバーへ送られます（アプリには保存されません）。
- 解析ツール・広告・トラッキングは含まれていません。
- プロジェクト（.sdpj）、読み込んだ音源、作成した音源、設定はすべて
  端末内に保存されます。ユーザーがファイルとして書き出した場合にのみ、
  ユーザーの操作で端末外へ出ます。

---

SynDroid does not collect any personal information (songs you post
to SynSpace — title, author name and audio — are published on the
server you post to; see below).

- The microphone permission (`RECORD_AUDIO`) is used only for recording
  your own voice in Singer Maker β and the guide-recording feature, and is requested only when you start
  recording. Recordings are stored only in the app's private storage on
  your device and are never transmitted anywhere.
- Network use is limited to OTA update checks (GitHub Releases API:
  api.github.com), downloading the APK asset, SynSpace (posting,
  listing, playing and liking songs), and Gemini Compose. For Gemini
  Compose, your instruction text and current notes (position, length,
  pitch, lyric) are sent via the SynSpace server to Google's Gemini
  API. No personally identifying information is sent. AI Pitch runs
  with an on-device model and uses no network. Update checks send no personal
  information and can be turned off in Settings. Singing, editing,
  LineUnU and other features work fully offline.
- SynSpace talks to the developer's SynSpace server by default
  (`https://nmakadt-diginnos-pc.tail8adbc1.ts.net`, published via Tailscale Funnel). If you change the server URL in
  Settings, that server becomes the destination instead. With the
  default server, only when the Funnel https address cannot be
  reached, the app automatically falls back to the same-PC Waydroid
  address (`http://192.168.240.1:8940`; plain http is allowed only
  for that address). When you
  post a song, the title, author name, voicebank (singer) name
  and WAV (plus the project .sdpj
  if included) are sent to that server and published. Listing,
  playing and liking only fetch songs and send likes. Your liked-song
  record is stored only on your device. If you use admin login, the
  admin password you enter is sent to that server (it is not stored
  in the app).
- There is no analytics, advertising, or tracking.
- Projects, imported voicebanks, created voicebanks, and settings are all
  stored on your device. They leave the device only when you explicitly
  export them as files.
