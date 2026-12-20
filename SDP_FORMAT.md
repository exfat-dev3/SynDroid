# .sdpj プロジェクト形式（SynDroid Project）

v2.3.0から拡張子は `.sdpj`（旧 `.sdp` ファイルも同じ形式で読み込めます）。

SynDroid のプロジェクト保存形式。ZIP パッケージで、ルートに
`project.json`（必須）と `README.txt`（任意）が入ります。

## project.json

```json
{
  "formatVersion": 1,
  "name": "テスト曲",
  "bpm": 132,
  "beatsPerBar": 3,
  "singerId": "s123_456",
  "singerName": "クロワ",
  "engineId": "soft",
  "portamentoMs": 80,
  "aliasMode": "vcv-first",
  "notes": [
    {
      "beat": 0, "len": 1.5, "midi": 60,
      "lyric": "あ", "flags": "g-20",
      "intensity": 120, "modulation": null,
      "velocity": null, "portamentoMs": 0,
      "envelope": {"attackMs": 5, "decayMs": 0,
                   "sustainPct": 100, "releaseMs": 5},
      "bend": [[0, -50], [0.5, 100]],
      "vibrato": {"on": true, "depthCents": 40, "periodMs": 180,
                  "startPct": 30, "fadeInPct": 10, "fadeOutPct": 10}
    }
  ]
}
```

## フィールド

| フィールド | 型 | 説明 |
|---|---|---|
| formatVersion | number | 現在は `1` のみ |
| name | string | プロジェクト名 |
| bpm | number | テンポ |
| beatsPerBar | number | 拍子（3 または 4） |
| singerId | string | シンガーライブラリ内のID。内蔵ボイスは `"builtin"` |
| singerName | string | シンガー名（IDで見つからない場合の名前照合用） |
| engineId | string | エンジン（.sde）のID。内蔵は `"lisyn-builtin"` |
| portamentoMs | number | プロジェクト全体のポルタメント遷移時間（ms、0=OFF） |
| aliasMode | string | エイリアス解決モード。`vcv-first`（連続音優先）/ `cv-first`（単独音優先）/ `vcv-only`（連続音のみ）/ `cv-only`（単独音のみ）。省略時は `vcv-first` |
| notes | array | ノート一覧（開始拍順） |

### notes[] の各項目

| フィールド | 型 | 説明 |
|---|---|---|
| beat | number | 開始位置（拍） |
| len | number | 長さ（拍、最小0.25） |
| midi | number | 音程（MIDIノート番号、C4=60） |
| lyric | string | 歌詞（ひらがな） |
| flags | string | ノートフラグ（例 `g-20B70`） |
| intensity / modulation / velocity | number \| null | ノート単位の上書き。null=エンジン設定のまま |
| portamentoMs | number \| null | ノート単位のポルタメント時間。null=プロジェクト設定、0=OFF |
| envelope | object | ノートエンベロープ。`attackMs` / `decayMs` / `sustainPct` / `releaseMs`。省略時はデフォルト（5/0/100/5） |
| bend | array | ピッチベンド制御点 `[ratio, cents]` の配列。ratio はノート長に対する位置 0..1 |
| vibrato | object | `on` / `depthCents` / `periodMs` / `startPct` / `fadeInPct` / `fadeOutPct` |

## 開くときの挙動

- シンガーは `singerId` → `singerName` の順でライブラリから探し、
  見つからなければ内蔵ボイスで開いて通知します（音源自体は .sdpj に含まれません）。
- エンジンは `engineId` が読み込み済みエンジンにあればそれを選択します。
- 未対応の `formatVersion` は読み込みません。
