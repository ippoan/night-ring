//! adb の在りかを探し、時間を区切って呼ぶ。

use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

use crate::protocol::{self, Call, Device, Service};

const EXE: &str = if cfg!(windows) { "adb.exe" } else { "adb" };
const ZIP_URL: &str = "https://dl.google.com/android/repository/platform-tools-latest-windows.zip";

pub struct Adb(pub PathBuf);

/// host と同じフォルダ (install で入れたもの) より、既にある SDK を優先する。
/// 版の違う adb が混ざると、互いにサーバーを止め合って接続が切れるため。
pub fn find() -> Option<Adb> {
    let var = |k: &str| std::env::var_os(k).map(PathBuf::from);
    let mut dirs: Vec<PathBuf> = Vec::new();
    for k in ["ANDROID_HOME", "ANDROID_SDK_ROOT"] {
        dirs.extend(var(k).map(|d| d.join("platform-tools")));
    }
    dirs.extend(var("LOCALAPPDATA").map(|d| d.join("Android").join("Sdk").join("platform-tools")));
    dirs.extend(var("PATH").iter().flat_map(|p| std::env::split_paths(p).collect::<Vec<_>>()));
    dirs.extend(own_dir().map(|d| d.join("platform-tools")));
    dirs.into_iter().map(|d| d.join(EXE)).find(|p| p.is_absolute() && p.is_file()).map(Adb)
}

fn own_dir() -> Option<PathBuf> {
    std::env::current_exe().ok()?.parent().map(Path::to_path_buf)
}

/// 黒い窓を出さない。
#[cfg(windows)]
fn quiet(cmd: &mut Command) -> &mut Command {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    cmd.creation_flags(CREATE_NO_WINDOW)
}
#[cfg(not(windows))]
fn quiet(cmd: &mut Command) -> &mut Command {
    cmd
}

/// 出力をまとめて返す。時間切れなら止める。
fn run(program: &Path, args: &[&str], timeout: Duration) -> Result<String, String> {
    let name = program.file_name().unwrap_or_default().to_string_lossy().into_owned();
    let mut child = quiet(&mut Command::new(program))
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| format!("{name} を起動できません: {e}"))?;
    let (tx, rx) = mpsc::channel();
    let pipes: [Option<Box<dyn std::io::Read + Send>>; 2] =
        [child.stdout.take().map(|p| Box::new(p) as _), child.stderr.take().map(|p| Box::new(p) as _)];
    for mut pipe in pipes.into_iter().flatten() {
        let tx = tx.clone();
        thread::spawn(move || {
            let mut s = Vec::new();
            let _ = pipe.read_to_end(&mut s);
            let _ = tx.send(String::from_utf8_lossy(&s).into_owned());
        });
    }
    drop(tx);
    let end = Instant::now() + timeout;
    let mut out = String::new();
    while let Ok(s) = rx.recv_timeout(end.saturating_duration_since(Instant::now())) {
        out.push_str(&s);
    }
    loop {
        match child.try_wait() {
            Ok(Some(_)) => return Ok(out),
            Ok(None) if Instant::now() < end => thread::sleep(Duration::from_millis(20)),
            _ => {
                let _ = child.kill();
                let _ = child.wait();
                return Err(format!("{name} {} が時間内に終わりません", args.first().unwrap_or(&"")));
            }
        }
    }
}

impl Adb {
    fn call(&self, args: &[&str], secs: u64) -> Result<String, String> {
        run(&self.0, args, Duration::from_secs(secs))
    }

    /// adb のサーバーは host が終わった後も残す。
    /// - 出力を受け取ると、残ったサーバーがパイプを握って終わりを待ち続けるので、捨てる
    /// - Chrome は host をジョブに入れ、終わると中身ごと止める。Windows ではジョブの外で起こす
    pub fn start_server(&self) -> Result<(), String> {
        let command = |breakaway: bool| {
            let mut c = Command::new(&self.0);
            c.arg("start-server").stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
            #[cfg(windows)]
            {
                use std::os::windows::process::CommandExt;
                const CREATE_NO_WINDOW: u32 = 0x0800_0000;
                const CREATE_BREAKAWAY_FROM_JOB: u32 = 0x0100_0000;
                c.creation_flags(CREATE_NO_WINDOW | if breakaway { CREATE_BREAKAWAY_FROM_JOB } else { 0 });
            }
            #[cfg(not(windows))]
            let _ = breakaway;
            c
        };
        // ジョブが外へ出るのを許さないときは、中で起こす
        let mut child = command(true)
            .spawn()
            .or_else(|_| command(false).spawn())
            .map_err(|e| format!("adb を起動できません: {e}"))?;
        let end = Instant::now() + Duration::from_secs(15);
        loop {
            match child.try_wait() {
                Ok(Some(s)) if s.success() => return Ok(()),
                Ok(Some(_)) => return Err("adb のサーバーを起動できません".into()),
                Ok(None) if Instant::now() < end => thread::sleep(Duration::from_millis(50)),
                _ => return Err("adb のサーバーが時間内に起動しません".into()),
            }
        }
    }

    pub fn devices(&self) -> Result<Vec<Device>, String> {
        let mut devices = protocol::parse_devices(&self.call(&["devices", "-l"], 10)?);
        for d in devices.iter_mut().filter(|d| d.state == "device") {
            let id = self.call(&["-s", &d.serial, "shell", "getprop", "ro.serialno"], 5)?;
            d.id = Some(id.trim().to_string()).filter(|s| !s.is_empty());
        }
        Ok(devices)
    }

    /// 今つながっている携帯でなければ断る。serial は拡張から来る値なので、そのまま引数にしない。
    fn check(&self, serial: &str) -> Result<(), String> {
        let devices = protocol::parse_devices(&self.call(&["devices", "-l"], 10)?);
        if devices.iter().any(|d| d.serial == serial && d.state == "device") {
            Ok(())
        } else {
            Err("この携帯はつながっていません。もう一度つないでください".into())
        }
    }

    pub fn calls(&self, serial: &str) -> Result<Vec<Call>, String> {
        self.check(serial)?;
        let query = "content query --uri 'content://call_log/calls?limit=100' \
                     --projection number:type:date:duration:name --sort 'date DESC'";
        let out = self.call(&["-s", serial, "shell", query], 15)?;
        if out.contains("Exception") && !out.starts_with("Row: ") {
            return Err("着信履歴を読めません。携帯のロックを一度解除してください".into());
        }
        Ok(protocol::parse_calls(&out))
    }

    /// `number` は protocol::dialable を通ったものだけが来る。
    pub fn dial(&self, serial: &str, number: &str) -> Result<(), String> {
        self.check(serial)?;
        let command = format!("am start -a android.intent.action.CALL -d tel:{number}");
        let out = self.call(&["-s", serial, "shell", &command], 15)?;
        if protocol::started(&out) {
            Ok(())
        } else {
            Err("発信できませんでした。携帯の画面を確かめてください".into())
        }
    }

    /// サーバーを起こした直後は見つかるまで数秒かかるので、見つかるまで待つ。
    pub fn discover(&self, pairing: bool, wait: Duration) -> Result<Vec<Service>, String> {
        let end = Instant::now() + wait;
        loop {
            let mut found = protocol::parse_services(&self.call(&["mdns", "services"], 10)?);
            found.retain(|s| s.pairing == pairing);
            if !found.is_empty() || Instant::now() >= end {
                return Ok(found);
            }
            thread::sleep(Duration::from_millis(400));
        }
    }

    pub fn connect(&self, address: &str) -> Result<bool, String> {
        Ok(protocol::connected(&self.call(&["connect", address], 12)?))
    }

    pub fn disconnect(&self, address: &str) {
        let _ = self.call(&["disconnect", address], 5);
    }

    pub fn pair(&self, address: &str, code: &str) -> Result<bool, String> {
        Ok(protocol::paired(&self.call(&["pair", address, code], 20)?))
    }
}

/// Windows 10 以降に付いている curl と tar で、host の隣に入れる。
pub fn install() -> Result<(), String> {
    if !cfg!(windows) {
        return Err("adb の導入は Windows だけです".into());
    }
    let dir = own_dir().ok_or("host の場所が分かりません")?;
    let system = std::env::var_os("SystemRoot").map(PathBuf::from).ok_or("SystemRoot がありません")?.join("System32");
    let zip = dir.join("platform-tools.zip");
    let (zip_s, dir_s) = (zip.to_string_lossy().into_owned(), dir.to_string_lossy().into_owned());
    let result = run(
        &system.join("curl.exe"),
        &["--fail", "--silent", "--show-error", "--proto", "=https", "--output", &zip_s, ZIP_URL],
        Duration::from_secs(180),
    )
    .and_then(|_| run(&system.join("tar.exe"), &["-xf", &zip_s, "-C", &dir_s], Duration::from_secs(60)));
    let _ = std::fs::remove_file(&zip);
    let out = result?;
    if dir.join("platform-tools").join(EXE).is_file() {
        Ok(())
    } else {
        Err(format!("adb を入れられませんでした。{}", out.trim()))
    }
}
