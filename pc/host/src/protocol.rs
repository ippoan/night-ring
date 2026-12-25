//! OS にも adb にも触らない部分: native messaging の枠 (4 バイトの長さ + UTF-8 JSON)、依頼の検査、adb の出力の読み取り。

use std::io::{self, Read, Write};

use serde::{Deserialize, Serialize};

/// 拡張から来るのは小さな依頼 1 通だけ
const MAX_IN: usize = 64 * 1024;

#[derive(Debug, PartialEq, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Request {
    /// 見つけた携帯すべてに adb connect する
    Connect,
    /// 携帯の画面に出ている 6 桁のコードでペア設定し、続けてつなぐ
    Pair { code: String },
    /// Google の公式から platform-tools を入れる
    InstallAdb,
    /// 着信履歴を読む
    Calls { serial: String },
    /// 発信する
    Dial { serial: String, number: String },
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Device {
    pub serial: String,
    /// device / offline / unauthorized など adb の表記のまま
    pub state: String,
    pub model: Option<String>,
    /// 本体の番号。無線では serial (IP:ポート) が毎回変わるので、同じ携帯だと分かるようにする
    pub id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Call {
    /// 非通知などで番号が無ければ None
    pub number: Option<String>,
    pub name: Option<String>,
    pub kind: &'static str,
    /// 1970 年からのミリ秒
    pub date: u64,
    pub duration: u64,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Service {
    pub name: String,
    pub pairing: bool,
    pub address: String,
}

#[derive(Debug, PartialEq, Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Reply {
    /// `found` は無線で見つけた携帯の数、`problems` はつなげなかった理由
    Devices {
        version: &'static str,
        adb: String,
        devices: Vec<Device>,
        found: usize,
        problems: Vec<String>,
    },
    NoAdb {
        version: &'static str,
    },
    Calls {
        version: &'static str,
        calls: Vec<Call>,
    },
    Dialed {
        version: &'static str,
    },
    Error {
        version: &'static str,
        message: String,
    },
}

/// 1 通読む。何も来ずに閉じられたら None。
pub fn read(r: &mut impl Read) -> io::Result<Option<Vec<u8>>> {
    let mut len = [0u8; 4];
    match r.read_exact(&mut len) {
        Ok(()) => {}
        Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => return Ok(None),
        Err(e) => return Err(e),
    }
    let len = u32::from_ne_bytes(len) as usize;
    if len > MAX_IN {
        return Err(io::Error::new(io::ErrorKind::InvalidData, format!("長すぎる依頼 ({len})")));
    }
    let mut body = vec![0; len];
    r.read_exact(&mut body)?;
    Ok(Some(body))
}

pub fn write(w: &mut impl Write, reply: &Reply) -> io::Result<()> {
    let body = serde_json::to_vec(reply)?;
    w.write_all(&(body.len() as u32).to_ne_bytes())?;
    w.write_all(&body)?;
    w.flush()
}

pub fn parse_request(body: &[u8]) -> Result<Request, String> {
    let req: Request = serde_json::from_slice(body).map_err(|e| format!("読めない依頼です: {e}"))?;
    match &req {
        // コードは adb の引数になるので、数字 6 桁以外は通さない
        Request::Pair { code } if code.len() != 6 || !code.bytes().all(|b| b.is_ascii_digit()) => {
            Err("ペア設定コードは 6 桁の数字です".into())
        }
        Request::Dial { number, .. } if !dialable(number) => Err("この番号には発信できません".into()),
        _ => Ok(req),
    }
}

/// 番号は携帯のシェルに渡るので、数字と先頭の + だけを通す。
/// * と # は転送設定などの操作 (USSD / MMI) になるので通さない。
pub fn dialable(number: &str) -> bool {
    let digits = number.strip_prefix('+').unwrap_or(number);
    (3..=20).contains(&digits.len()) && digits.bytes().all(|b| b.is_ascii_digit())
}

/// `content query --projection number:type:date:duration:name`。発信 (2) は除く。
/// 名前には何でも入りうるので最後に置き、残り全部を名前とみなす。
pub fn parse_calls(out: &str) -> Vec<Call> {
    out.lines().filter_map(parse_call).collect()
}

/// 着信履歴を読めなかった理由。Android 9 などの古い版は、adb に着信履歴を読む権限がない (発信はできる)。
pub fn calls_error(out: &str) -> Option<&'static str> {
    if out.starts_with("Row: ") {
        None
    } else if out.contains("Permission Denial") || out.contains("SecurityException") {
        Some("この携帯の Android は古く、着信履歴を読めません。「発信する」側に選んでください")
    } else if out.contains("Exception") || out.contains("Error while accessing provider") {
        Some("着信履歴を読めません。携帯のロックを一度解除してください")
    } else {
        None
    }
}

fn parse_call(line: &str) -> Option<Call> {
    let (_, row) = line.strip_prefix("Row: ")?.split_once(' ')?;
    let (number, rest) = row.strip_prefix("number=")?.split_once(", type=")?;
    let (kind, rest) = rest.split_once(", date=")?;
    let (date, rest) = rest.split_once(", duration=")?;
    let (duration, name) = rest.split_once(", name=")?;
    let kind = match kind {
        "1" => "answered",
        "2" => return None,
        "3" => "missed",
        "4" => "voicemail",
        "5" => "rejected",
        "6" => "blocked",
        "7" => "answered_elsewhere",
        _ => "other",
    };
    let text = |s: &str| Some(s.trim().to_string()).filter(|s| !s.is_empty() && s != "NULL");
    Some(Call {
        // 昔の端末は非通知を -1 などの負の数で記録する
        number: text(number).filter(|n| !n.starts_with('-')),
        name: text(name),
        kind,
        date: date.parse().ok()?,
        duration: duration.parse().unwrap_or(0),
    })
}

/// `am start` の出力。失敗しても終了コードが 0 のことがあるので文面で見る。
pub fn started(out: &str) -> bool {
    out.contains("Starting: Intent") && !out.contains("Error") && !out.contains("Exception")
}

/// `adb devices -l`
pub fn parse_devices(out: &str) -> Vec<Device> {
    out.lines()
        .filter(|l| !l.starts_with("List of devices") && !l.starts_with('*'))
        .filter_map(|l| {
            let mut words = l.split_whitespace();
            let serial = words.next()?.to_string();
            let state = words.next()?.to_string();
            let model = words.find_map(|w| w.strip_prefix("model:")).map(|m| m.replace('_', " "));
            Some(Device { serial, state, model, id: None })
        })
        .collect()
}

/// `adb mdns services`。同じ携帯が IPv4 と IPv6 などで複数出ることがあるので、名前ごとに 1 つにする。
pub fn parse_services(out: &str) -> Vec<Service> {
    let mut found: Vec<Service> = Vec::new();
    for line in out.lines() {
        let words: Vec<&str> = line.split_whitespace().collect();
        let [name, kind, address] = words[..] else { continue };
        let pairing = if kind.starts_with("_adb-tls-pairing._tcp") {
            true
        } else if kind.starts_with("_adb-tls-connect._tcp") {
            false
        } else {
            continue;
        };
        if !valid_address(address) || found.iter().any(|s| s.name == name && s.pairing == pairing) {
            continue;
        }
        found.push(Service { name: name.into(), pairing, address: address.into() });
    }
    found
}

/// LAN の誰でも名乗れる値なので、adb の引数にする前に IP:ポート の形だけを通す。
fn valid_address(s: &str) -> bool {
    s.parse::<std::net::SocketAddr>().is_ok_and(|a| a.port() != 0)
}

/// `adb connect` の出力。失敗しても終了コードは 0 なので文面で見る。
pub fn connected(out: &str) -> bool {
    out.contains("connected to ")
}

/// `adb pair` の出力。
pub fn paired(out: &str) -> bool {
    out.contains("Successfully paired")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn 枠を読み書きする() {
        let mut buf = Vec::new();
        write(&mut buf, &Reply::NoAdb { version: "1" }).unwrap();
        let body = read(&mut buf.as_slice()).unwrap().unwrap();
        assert_eq!(body, br#"{"type":"no_adb","version":"1"}"#);
        assert_eq!(read(&mut [].as_slice()).unwrap(), None);
        assert!(read(&mut u32::MAX.to_ne_bytes().as_slice()).is_err());
    }

    #[test]
    fn 依頼を検査する() {
        assert_eq!(parse_request(br#"{"type":"connect"}"#), Ok(Request::Connect));
        assert_eq!(parse_request(br#"{"type":"install_adb"}"#), Ok(Request::InstallAdb));
        assert_eq!(parse_request(br#"{"type":"pair","code":"012345"}"#), Ok(Request::Pair { code: "012345".into() }));
        for code in ["", "12345", "1234567", "12345a", "１２３４５６", "-s abc"] {
            let body = serde_json::json!({ "type": "pair", "code": code }).to_string();
            assert!(parse_request(body.as_bytes()).is_err(), "{code}");
        }
        assert!(parse_request(b"{}").is_err());
        assert!(parse_request(br#"{"type":"shell"}"#).is_err());
    }

    #[test]
    fn 携帯の一覧を読む() {
        let out = "* daemon started successfully\nList of devices attached\n\
            192.168.11.49:42479    device product:lynx model:Pixel_7a device:lynx transport_id:5\n\
            36201JEHN12676\tunauthorized usb:7-1 transport_id:4\n\n";
        assert_eq!(
            parse_devices(out),
            [
                Device {
                    serial: "192.168.11.49:42479".into(),
                    state: "device".into(),
                    model: Some("Pixel 7a".into()),
                    id: None
                },
                Device { serial: "36201JEHN12676".into(), state: "unauthorized".into(), model: None, id: None },
            ]
        );
        assert_eq!(parse_devices("List of devices attached\n\n"), []);
    }

    #[test]
    fn 無線の携帯を読む() {
        let out = "List of discovered mdns services\n\
            adb-A-x\t_adb-tls-connect._tcp\t192.168.11.49:42479\n\
            adb-A-x\t_adb-tls-connect._tcp.\t[fe80::1]:42479\n\
            adb-A-x\t_adb-tls-pairing._tcp\t192.168.11.49:39001\n\
            other\t_adb._tcp\t192.168.11.50:5555\n\
            bad\t_adb-tls-connect._tcp\t-s:1\n\
            zero\t_adb-tls-connect._tcp\t192.168.11.51:0\n";
        let found = parse_services(out);
        assert_eq!(found.len(), 2);
        assert_eq!((found[0].pairing, found[0].address.as_str()), (false, "192.168.11.49:42479"));
        assert_eq!((found[1].pairing, found[1].address.as_str()), (true, "192.168.11.49:39001"));
    }

    #[test]
    fn 発信できる番号() {
        for n in ["0312345678", "+81312345678", "110"] {
            assert!(dialable(n), "{n}");
        }
        for n in
            ["", "+", "12", "*21*09012345678#", "0312345678;reboot", "03 1234", "$(x)", "０３１２３４", "0+312345678"]
        {
            assert!(!dialable(n), "{n}");
            let body = serde_json::json!({ "type": "dial", "serial": "x", "number": n }).to_string();
            assert!(parse_request(body.as_bytes()).is_err(), "{n}");
        }
    }

    #[test]
    fn 着信履歴を読む() {
        let out = "Row: 0 number=0312345678, type=3, date=1798168727342, duration=0, name=\r\n\
            Row: 1 number=0312345678, type=2, date=1798168671559, duration=0, name=発信は出さない\n\
            Row: 2 number=09000000000, type=1, date=1798018415746, duration=1648, name=山田, name=x, 太郎\n\
            Row: 3 number=, type=5, date=1798018415000, duration=0, name=NULL\n\
            Row: 4 number=-1, type=9, date=1798018414000, duration=0, name=NULL\n\
            名前の途中の改行\nRow: 5 こわれた行\n";
        let calls = parse_calls(out);
        assert_eq!(calls.iter().map(|c| c.kind).collect::<Vec<_>>(), ["missed", "answered", "rejected", "other"]);
        assert_eq!((calls[0].number.as_deref(), calls[0].name.as_deref()), (Some("0312345678"), None));
        assert_eq!((calls[1].name.as_deref(), calls[1].duration), (Some("山田, name=x, 太郎"), 1648));
        assert_eq!((&calls[2].number, &calls[2].name, &calls[3].number), (&None, &None, &None));
        assert_eq!(parse_calls("No result found.\n"), []);
    }

    #[test]
    fn 履歴を読めない理由() {
        let denied =
            "Error while accessing provider:call_log\njava.lang.SecurityException: Permission Denial: opening provider";
        assert!(calls_error(denied).unwrap().contains("発信する"));
        assert!(calls_error("Error while accessing provider:call_log\njava.lang.IllegalStateException")
            .unwrap()
            .contains("ロック"));
        assert_eq!(calls_error("No result found.\n"), None);
        assert_eq!(calls_error("Row: 0 number=1, name=Permission Denial"), None);
    }

    #[test]
    fn 結果の文面を読む() {
        assert!(started("Starting: Intent { act=android.intent.action.CALL dat=tel:xxxxxxxxxx }\n"));
        assert!(!started("Starting: Intent { }\nError: Activity not started\n"));
        assert!(!started("java.lang.SecurityException: Permission Denial\n"));
        assert!(connected("connected to 192.168.11.49:42479\n"));
        assert!(connected("already connected to 192.168.11.49:42479\n"));
        assert!(!connected("failed to connect to 192.168.11.49:42479\n"));
        assert!(paired("Successfully paired to 192.168.11.49:39001 [guid=adb-A-x]\n"));
        assert!(!paired("Failed: Wrong password or connection was dropped.\n"));
    }
}
