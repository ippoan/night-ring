// 携帯の名乗り (mDNS) を自分で聞く。Windows の adb は、VPN や仮想のネットワークがある PC で取りこぼすことがある。
// 一時的なポートから「直接答えて」と頼むので、答えはファイアウォールに止められない

const KINDS = ['connect', 'pairing']

/** _adb-tls-connect と _adb-tls-pairing の 2 つを、1 通で尋ねる。 */
export function question() {
  const bytes = [0, 0, 0, 0, 0, KINDS.length, 0, 0, 0, 0, 0, 0]
  for (const kind of KINDS) {
    for (const label of [`_adb-tls-${kind}`, '_tcp', 'local']) bytes.push(label.length, ...new TextEncoder().encode(label))
    bytes.push(0, 0, 12, 0x80, 1)
  }
  return Uint8Array.from(bytes)
}

/** 答えから、名乗った名前・種類・ポートを読む。こわれた答えは捨てる。 */
export function parseAnswer(bytes) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  const name = (at) => {
    const labels = []
    let end = null
    for (let hops = 0; hops < 64; hops++) {
      const size = view.getUint8(at)
      if (size >= 0xc0) {
        end ??= at + 2
        at = view.getUint16(at) & 0x3fff
      } else if (size === 0) {
        return { labels, end: end ?? at + 1 }
      } else {
        labels.push(new TextDecoder().decode(bytes.subarray(at + 1, at + 1 + size)))
        at += 1 + size
      }
    }
    throw new RangeError('名前が長すぎる')
  }
  const found = []
  try {
    let at = 12
    for (let i = view.getUint16(4); i > 0; i--) at = name(at).end + 4
    for (let i = view.getUint16(6) + view.getUint16(8) + view.getUint16(10); i > 0; i--) {
      const { labels, end } = name(at)
      const size = view.getUint16(end + 8)
      const kind = KINDS.find((k) => labels.at(-3) === `_adb-tls-${k}`)
      if (view.getUint16(end) === 33 && kind && labels.length === 4) {
        found.push({ name: labels[0], pairing: kind === 'pairing', port: view.getUint16(end + 14) })
      }
      at = end + 10 + size
    }
  } catch (e) {
    if (!(e instanceof RangeError)) throw e
  }
  return found
}

/** Windows に付いている PowerShell で、全部のネットワークへ尋ねる。二重引用符は使わない (引数で渡すため)。 */
export const script = (ms, port = 5353) => `
$q=[Convert]::FromBase64String('${btoa(String.fromCharCode(...question()))}')
$to=[Net.IPEndPoint]::new([Net.IPAddress]::Parse('224.0.0.251'),${port})
$all=@()
foreach($i in [Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()){
 if([string]$i.OperationalStatus -ne 'Up' -or [string]$i.NetworkInterfaceType -eq 'Loopback'){continue}
 foreach($a in $i.GetIPProperties().UnicastAddresses){
  if([string]$a.Address.AddressFamily -ne 'InterNetwork'){continue}
  try{
   $u=[Net.Sockets.UdpClient]::new([Net.IPEndPoint]::new($a.Address,0))
   $u.Client.SetSocketOption([Net.Sockets.SocketOptionLevel]::IP,[Net.Sockets.SocketOptionName]::MulticastInterface,[BitConverter]::ToInt32($a.Address.GetAddressBytes(),0))
   [void]$u.Send($q,$q.Length,$to)
   $all+=$u
   'if '+$a.Address
  }catch{}
 }
}
$w=[Diagnostics.Stopwatch]::StartNew()
$again=$true
while($w.ElapsedMilliseconds -lt ${ms}){
 if($again -and $w.ElapsedMilliseconds -gt ${Math.round(ms / 2)}){$again=$false; foreach($u in $all){try{[void]$u.Send($q,$q.Length,$to)}catch{}}}
 foreach($u in $all){ while($u.Available -gt 0){ try{ $f=[Net.IPEndPoint]::new([Net.IPAddress]::Any,0); $d=$u.Receive([ref]$f); 'rx '+$f.Address+' '+[Convert]::ToBase64String($d) }catch{break} } }
 Start-Sleep -Milliseconds 40
}`

/** @return services は adb.js の parseServices と同じ形、own はこの PC のアドレス */
export function parseScript(out) {
  const services = []
  const own = []
  for (const line of out.split(/\r?\n/)) {
    const [kind, ip, data] = line.trim().split(' ')
    if (kind === 'if') own.push(ip)
    if (kind !== 'rx' || !/^\d{1,3}(\.\d{1,3}){3}$/.test(ip)) continue
    for (const s of parseAnswer(Uint8Array.from(atob(data), (c) => c.charCodeAt(0)))) {
      if (!services.some((x) => x.name === s.name && x.pairing === s.pairing)) {
        services.push({ name: s.name, pairing: s.pairing, address: `${ip}:${s.port}` })
      }
    }
  }
  return { services, own }
}

const POWERSHELL = 'C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe'

export async function ask(run, ms = 1_200) {
  return parseScript(await run(POWERSHELL, ['-NoProfile', '-NonInteractive', '-Command', script(ms)], 20_000))
}
