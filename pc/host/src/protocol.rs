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
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Device {
    pub serial: String,
    /// device / offline / unauthorized など adb の表記のまま
    pub state: String,
    pub model: Option<String>,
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
    if let Request::Pair { code } = &req {
        // コードは adb の引数になるので、数字 6 桁以外は通さない
        if code.len() != 6 || !code.bytes().all(|b| b.is_ascii_digit()) {
            return Err("ペア設定コードは 6 桁の数字です".into());
        }
    }
    Ok(req)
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
            Some(Device { serial, state, model })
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
                Device { serial: "192.168.11.49:42479".into(), state: "device".into(), model: Some("Pixel 7a".into()) },
                Device { serial: "36201JEHN12676".into(), state: "unauthorized".into(), model: None },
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
    fn 結果の文面を読む() {
        assert!(connected("connected to 192.168.11.49:42479\n"));
        assert!(connected("already connected to 192.168.11.49:42479\n"));
        assert!(!connected("failed to connect to 192.168.11.49:42479\n"));
        assert!(paired("Successfully paired to 192.168.11.49:39001 [guid=adb-A-x]\n"));
        assert!(!paired("Failed: Wrong password or connection was dropped.\n"));
    }
}
