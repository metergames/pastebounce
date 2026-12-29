// Installs an older version of the PC app, lets it find a newer one, and checks that it updates itself and that a
// paired phone still gets in. A release that can't do this could never be repaired by a later update.
//
// Only for GitHub's Windows machines: it pretends to be github.com and installs PasteBounce for the current user.
// Usage: node try-update.mjs <old exe> <folder with the new pastebounce-windows.exe and its update.txt>
import { execFile, execFileSync, spawn } from 'node:child_process'
import { createHash, createHmac, randomBytes } from 'node:crypto'
import fs from 'node:fs'
import https from 'node:https'
import tls from 'node:tls'
import { promisify } from 'node:util'

if (!process.env.GITHUB_ACTIONS || process.platform !== 'win32') throw new Error('Run this on GitHub only.')
const [oldExe, shop] = process.argv.slice(2)
const version = fs.readFileSync(`${shop}/update.txt`, 'utf8').split('\n')[0]
const port = 45820
const installed = `${process.env.LOCALAPPDATA}\\Programs\\PasteBounce\\PasteBounce.exe`
const dir = `${process.env.APPDATA}\\PasteBounce`
const log = `${dir}\\log.txt`

const powershell = script => execFileSync('pwsh', ['-NoProfile', '-Command', script], { encoding: 'utf8' }).trim()
const pause = ms => new Promise(done => setTimeout(done, ms))
const versionOf = exe => powershell(`(Get-Item '${exe}' -ErrorAction SilentlyContinue).VersionInfo.FileVersion`)
const running = () => powershell(`(Get-Process PasteBounce -ErrorAction SilentlyContinue).Id -join ' '`)

// ---- github.com, but here ----

const address = '/metergames/pastebounce/releases/latest/download/'
powershell(`
  $made = New-SelfSignedCertificate -DnsName github.com -CertStoreLocation Cert:\\LocalMachine\\My -NotAfter (Get-Date).AddDays(1)
  $word = ConvertTo-SecureString 'only-here' -AsPlainText -Force
  Export-PfxCertificate -Cert $made -FilePath github.pfx -Password $word
  Import-PfxCertificate -FilePath github.pfx -CertStoreLocation Cert:\\LocalMachine\\Root -Password $word
  Add-Content C:\\Windows\\System32\\drivers\\etc\\hosts "\`r\`n127.0.0.1 github.com"
  ipconfig /flushdns`)
https.createServer({ pfx: fs.readFileSync('github.pfx'), passphrase: 'only-here' }, (request, response) => {
  console.log(`  asked for ${request.url}`)
  const file = request.url.startsWith(address) ? `${shop}/${request.url.slice(address.length)}` : ''
  response.writeHead(fs.existsSync(file) ? 200 : 404)
  response.end(fs.existsSync(file) ? fs.readFileSync(file) : '')
}).listen(443)

// ---- A phone ----

const phoneId = randomBytes(16)

/** Connects with the pairing code, the way PcClient.kt does. The format is described in Protocol.cs. */
async function connect() {
  const code = /^code=(.*)$/m.exec(fs.readFileSync(`${dir}\\settings.ini`, 'utf8'))[1].replace(/[^A-Z0-9]/g, '')
  const socket = tls.connect({ host: '127.0.0.1', port, rejectUnauthorized: false })
  const phone = { closed: false }
  let buffer = Buffer.alloc(0)
  let wake = () => {}
  socket.on('data', data => { buffer = Buffer.concat([buffer, data]); wake() })
  socket.on('error', () => {})
  socket.on('close', () => { phone.closed = true; wake() })
  const read = async count => {
    const until = Date.now() + 10_000
    while (buffer.length < count) {
      if (phone.closed || Date.now() > until) throw new Error('The PC app hung up or said nothing.')
      await new Promise(done => { wake = done; setTimeout(done, 1000) })
    }
    const bytes = buffer.subarray(0, count)
    buffer = buffer.subarray(count)
    return bytes
  }
  const greeting = await read(22)
  if (greeting.subarray(0, 4).toString() !== 'PBNC') throw new Error('Something else is listening.')
  const certificate = createHash('sha256').update(socket.getPeerCertificate().raw).digest()
  const mac = (role, ...parts) => createHmac('sha256', code).update(Buffer.concat([Buffer.from(role), certificate, ...parts])).digest()
  const nonce = randomBytes(16)
  // Claims to speak every version. It only uses what has been there since version 3, so it can talk to any PC app.
  socket.write(Buffer.concat([Buffer.from([255, 3]), nonce, mac('client', greeting.subarray(6), nonce)]))
  if ((await read(1))[0] !== 1) throw new Error('The pairing code was refused.')
  if (!(await read(32)).equals(mac('server', nonce, greeting.subarray(6)))) throw new Error('The PC app could not prove that it knows the code.')
  await read((await read(2)).readUInt16BE())
  socket.write(Buffer.concat([phoneId, Buffer.from([0, 5]), Buffer.from('Phone'), Buffer.from([2])])) // And ask for the list.
  const revision = (await read(12)).subarray(0, 8)
  phone.wait = () => socket.write(Buffer.concat([Buffer.from([5]), revision])) // Stay connected, like "Receive automatically".
  phone.hangUp = () => socket.destroy()
  return phone
}

// ---- The test ----

fs.mkdirSync(dir, { recursive: true })
fs.writeFileSync(`${dir}\\settings.ini`, `port=${port}\r\nsetup=1\r\nfirewall=${port}|${installed}\r\n`) // No questions on screen.
spawn(oldExe, ['--startup'], { detached: true, stdio: 'ignore' }).unref()
await pause(8000)
const before = versionOf(installed)
const oldId = running()
console.log(`Installed ${before}, waiting for it to become ${version}.`)
if (!before || before.startsWith(version)) throw new Error('The older version was not installed.')
const phone = await connect()
phone.wait()

const until = Date.now() + 5 * 60_000
while (!versionOf(installed).startsWith(version) || running() === oldId) {
  if (Date.now() > until) throw new Error('It did not update itself.')
  await pause(3000)
}
await pause(5000)
const after = running()
console.log(`Now ${versionOf(installed)} is installed.`)
if (!/^\d+$/.test(after)) throw new Error(`One copy should be running, not "${after}".`)
if (!phone.closed) throw new Error('The phone still thinks that it is connected to the old version.')
const again = await connect()
again.hangUp()
console.log('The same phone got in again with the same pairing code.')

// Not the Sync kind: this program also has to answer as github.com.
const answer = (await promisify(execFile)(installed, ['--check-for-update'])).stdout.trim()
if (answer !== 'latest') throw new Error(`The next check said "${answer}".`)
const complaints = fs.existsSync(log) ? fs.readFileSync(log, 'utf8').trim() : ''
console.log(`Log: ${complaints || 'empty'}`)
if (/Port|install|Update/i.test(complaints)) throw new Error('Something went wrong on the way.')
execFileSync(installed, ['--quit'])
console.log('It updated itself.')
process.exit(0)
