//! adb-connect-host: Chrome 拡張 (extension/) が依頼 1 件ごとに native messaging で起こす。
//!
//!   拡張 ──stdin──▶ connect | pair { code } | install_adb | calls { serial } | dial { serial, number }   (1 通だけ)
//!   拡張 ◀─stdout── devices { … } | no_adb | calls { … } | dialed | error { message }                    (1 通だけ)
//!
//! 着信履歴は読んで渡すだけで、ファイルにもログにも残さない。
//!
//! stdout には native messaging の枠以外を書かない (ログは stderr)。

mod adb;
mod protocol;

use std::io;
use std::process;
use std::time::Duration;

use adb::Adb;
use protocol::{Reply, Request};

const VERSION: &str = env!("CARGO_PKG_VERSION");

fn main() {
    let body = match protocol::read(&mut io::stdin().lock()) {
        Ok(Some(b)) => b,
        Ok(None) => return,
        Err(e) => {
            eprintln!("adb-connect-host: {e}");
            process::exit(1);
        }
    };
    let reply = protocol::parse_request(&body)
        .and_then(handle)
        .unwrap_or_else(|message| Reply::Error { version: VERSION, message });
    if let Err(e) = protocol::write(&mut io::stdout().lock(), &reply) {
        eprintln!("adb-connect-host: {e}");
        process::exit(1);
    }
}

fn handle(req: Request) -> Result<Reply, String> {
    if req == Request::InstallAdb && adb::find().is_none() {
        adb::install()?;
    }
    let Some(adb) = adb::find() else { return Ok(Reply::NoAdb { version: VERSION }) };
    adb.start_server()?;
    match &req {
        Request::Calls { serial } => Ok(Reply::Calls { version: VERSION, calls: adb.calls(serial)? }),
        Request::Dial { serial, number } => {
            adb.dial(serial, number)?;
            Ok(Reply::Dialed { version: VERSION })
        }
        Request::Pair { code } => {
            pair(&adb, code)?;
            connect(&adb)
        }
        Request::Connect | Request::InstallAdb => connect(&adb),
    }
}

fn pair(adb: &Adb, code: &str) -> Result<(), String> {
    let found = adb.discover(true, Duration::from_secs(8))?;
    // コードを知っている携帯だけが応じるので、複数見つかっても順に試してよい
    for s in &found {
        if adb.pair(&s.address, code)? {
            return Ok(());
        }
    }
    Err(if found.is_empty() {
        "ペア設定中の携帯が見つかりません。携帯でコードの画面を開いたままにし、PC と同じ Wi-Fi につないでください"
            .into()
    } else {
        "ペア設定できませんでした。携帯の画面に今出ているコードを入れてください".into()
    })
}

fn connect(adb: &Adb) -> Result<Reply, String> {
    // 眠っている携帯は名乗らないことがある。もうつながっているなら、長くは待たない
    let ready = adb.devices()?.iter().any(|d| d.state == "device");
    let found = adb.discover(false, if ready { Duration::from_millis(1500) } else { Duration::from_secs(6) })?;
    let mut problems = Vec::new();
    for s in &found {
        if !adb.connect(&s.address)? {
            problems.push(format!("{} につなげません。初めての PC なら、下のペア設定をしてください", s.address));
        }
    }
    let mut devices = adb.devices()?;
    // ポートは ON にするたびに変わり、前のポートの接続が offline で残る。使えないので片付ける
    let stale = |d: &protocol::Device| {
        d.state == "offline" && d.serial.contains(':') && !found.iter().any(|s| s.address == d.serial)
    };
    if devices.iter().any(stale) {
        devices.iter().filter(|d| stale(d)).for_each(|d| adb.disconnect(&d.serial));
        devices = adb.devices()?;
    }
    Ok(Reply::Devices { version: VERSION, adb: adb.0.display().to_string(), devices, found: found.len(), problems })
}
