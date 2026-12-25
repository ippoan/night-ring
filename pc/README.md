# スマホにつなぐ (adb) — PC の道具

Chrome 拡張のアイコンを押すと、ワイヤレスデバッグが ON の携帯を探して `adb connect` する。
ポート番号は ON になるたびに変わるので、毎回探し直す。Windows 10 以降。

## 入れ方

管理者権限は要らない。

1. [Releases](https://github.com/ippoan/night-ring/releases) の `pc-v…` から `adb-connect.msi` を落として開く (署名していないので警告が出る。「詳細情報」→「実行」)
2. `chrome://extensions` で「デベロッパー モード」を ON にし、最後の画面で開くフォルダを「パッケージ化されていない拡張機能を読み込む」で選ぶ
3. 拡張の ID が `ngcpjgdnebmlmcpjmmnllojflfgafpec` であることを確かめ、ツールバーにピン留めする
4. 初めての携帯は、拡張の小窓の「ペア設定する」に携帯の 6 桁のコードを入れる (PC ごとに 1 回)

PC に adb が無ければ、小窓のボタンで Google の公式から入れられる。既に Android Studio などの adb があれば、それを使う。

## 発信係に頼む (Artifact のアプリ)

Pixel の着信履歴から番号を押すと、発信係の携帯が発信する。Chrome 拡張とは別の、Claude の Artifact として配るアプリ (`desktop/`)。

- <https://claude.ai/artifact/Phmgu2e8TR8bRupjXG9vb9> を Windows の Claude デスクトップアプリで開き、「アプリとして入れる」を押す (持ち主だけが開ける)
- PC につなぐのは Pixel だけ。発信係の登録は、Pixel の夜間着信アプリで済ませておく
- PC は adb で Pixel の夜間着信アプリ (`DialReceiver`) に頼み、アプリが発信係に頼む。登録コードは PC に置かない
- 直したら、`desktop/` の 4 ファイルと `extension/view.js` を同じ Artifact に出し直す

## 着信履歴から発信する (2 台とも PC につなぐ)

2 台つなぐと、小窓に「着信履歴から発信」が出る。一方の着信履歴を読み、番号を押して確認すると、もう一方の携帯がそのまま発信する。

- 履歴は小窓に出すだけで、どこにも保存しない。覚えるのは、どちらの携帯を選んだかだけ
- Android 9 などの古い携帯は、発信する側にだけ使える (adb に着信履歴を読む権限がない)。無線でのペア設定も Android 11 からなので、USB でつなぐ
- 非通知と、`*` や `#` を含む番号には発信できない (転送設定などの操作になるため)
- SIM が 2 枚の携帯では、携帯の画面で SIM を選ぶことがある

## 作り

| 場所 | 役割 |
|---|---|
| `extension/` | 小窓。依頼 1 件ごとに host を起こす |
| `desktop/` | Artifact のアプリ。`adb.js` が adb を呼び、画面の整形は `extension/view.js` を使う |
| `host/` | native messaging の `adb-connect-host` (Rust)。`protocol.rs` が検査と読み取り (テストの対象)、`adb.rs` が adb を呼ぶ |
| `installer/` | per-user の MSI。`%LOCALAPPDATA%\adb-connect` に入る |

版を上げるときは `host/Cargo.toml` と `extension/manifest.json` を揃える。main に入ると Release (`pc-v<版>`) が出る。
