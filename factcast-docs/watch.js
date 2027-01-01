'use strict'

const fs = require('node:fs')
const http = require('node:http')
const path = require('node:path')
const { execFile } = require('node:child_process')
const { parseArgs, promisify } = require('node:util')

const run = promisify(execFile)
const host = '127.0.0.1'
const types = {
  '.html': 'text/html; charset=utf-8', '.css': 'text/css', '.js': 'text/javascript',
  '.xml': 'application/xml', '.json': 'application/json', '.txt': 'text/plain',
  '.svg': 'image/svg+xml', '.png': 'image/png', '.jpg': 'image/jpeg', '.ico': 'image/x-icon',
  '.woff': 'font/woff', '.woff2': 'font/woff2', '.pdf': 'application/pdf',
}

function* files(dir) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const file = path.join(dir, entry.name)
    if (entry.isDirectory()) yield* files(file)
    else if (entry.isFile() || entry.isSymbolicLink()) yield file
  }
}

// Poll input metadata so editor renames and edits to linked Java sources are visible too.
function inputs(docs) {
  const sources = ['pom.xml', 'antora-playbook.yml', 'sync-nav.js'].map(name => path.join(docs, name))
  for (const dir of ['src/main/asciidoc', 'supplemental-ui', 'antora/extensions']) {
    sources.push(...files(path.join(docs, dir)))
  }
  return sources.sort().map(file => {
    const stat = fs.statSync(file, { throwIfNoEntry: false })
    return [file, stat?.ino, stat?.size, stat?.mtimeMs].join(':')
  }).join('\n')
}

function readSite(output) {
  const site = new Map()
  for (const file of files(output)) {
    if (!fs.lstatSync(file).isFile()) continue
    const url = '/' + path.relative(output, file).split(path.sep).join('/')
    site.set(url, fs.readFileSync(file))
  }
  if (!site.has('/index.html') || !site.has('/docs/latest/index.html')) {
    throw new Error('Antora did not generate the documentation landing page.')
  }
  return site
}

async function buildSite(ref, signal) {
  const options = { cwd: __dirname, signal }
  // Show navigation diagnostics immediately, without moving any files.
  await run(process.execPath, ['sync-nav.js', '--check'], options)
  fs.mkdirSync('/tmp/agents', { recursive: true })
  const output = fs.mkdtempSync('/tmp/agents/factcast-preview-')
  try {
    const args = ['-Dantora.output=' + output]
    if (ref) args.push('-Dantora.additionalOptions=attribute=petclinic-ref=' + ref)
    await run('mvn-lite', [...args, 'antora'], options)
    return readSite(output)
  } finally {
    fs.rmSync(output, { recursive: true, force: true })
  }
}

// Injected into local HTML responses only. Polling also recovers after a watcher restart.
function liveReload(version) {
  const key = 'factcast-scroll:' + location.href
  const saved = sessionStorage.getItem(key)
  if (saved) {
    sessionStorage.removeItem(key)
    window.addEventListener('load', async () => {
      await document.fonts.ready
      window.scrollTo(...JSON.parse(saved))
    })
  }
  const notice = document.createElement('div')
  notice.setAttribute('role', 'status')
  notice.style.cssText = 'position:fixed;bottom:0;left:0;right:0;z-index:9999;background:#862a21;color:white;padding:10px;text-align:center'
  async function check() {
    try {
      const response = await fetch('/__preview', { cache: 'no-store' })
      const state = await response.json()
      if (state.version && state.version !== version) {
        sessionStorage.setItem(key, JSON.stringify([window.scrollX, window.scrollY]))
        location.reload()
        return
      }
      if (state.failed) {
        notice.textContent = 'Build failed. See the watch.js terminal for details.'
        document.body.append(notice)
      } else notice.remove()
    } catch {
      // The local server may be restarting.
    }
    setTimeout(check, 1000)
  }
  check()
}

function createPreview({ docs = __dirname, build = buildSite, ref, interval = 400 } = {}) {
  const controller = new AbortController()
  let site = new Map()
  let version = 0
  let failed = false
  let building = false
  let pending = true
  let previous
  let timer

  async function rebuild() {
    building = true
    pending = false
    console.log('Building documentation…')
    try {
      site = await build(ref, controller.signal)
      version = Date.now()
      failed = false
      console.log('Preview ready at http://' + host + ':' + server.address().port + '/docs/latest/index.html')
    } catch (error) {
      failed = true
      if (!controller.signal.aborted) {
        console.error('Build failed. Waiting for changes.', error.stderr || error.stdout || error.message)
      }
    } finally {
      building = false
    }
  }

  function poll() {
    try {
      const current = inputs(docs)
      if (current !== previous) {
        previous = current
        pending = true
      } else if (pending && !building) {
        // Wait for one quiet interval. Edits during a build queue one subsequent rebuild.
        rebuild()
      }
    } catch (error) {
      if (!failed) console.error(error.message)
      failed = true
      pending = true
    }
  }

  const server = http.createServer((req, res) => {
    res.setHeader('Cache-Control', 'no-store')
    res.setHeader('X-Content-Type-Options', 'nosniff')
    const port = server.address().port
    if (![host + ':' + port, 'localhost:' + port].includes(req.headers.host)) return res.writeHead(403).end()
    if (!['GET', 'HEAD'].includes(req.method)) return res.writeHead(405).end()
    let url
    try {
      url = decodeURIComponent(req.url.split('?')[0])
    } catch {
      return res.writeHead(400).end()
    }
    if (url === '/__preview') {
      res.setHeader('Content-Type', 'application/json')
      return res.end(JSON.stringify({ version, failed }))
    }
    if (url.endsWith('/')) url += 'index.html'
    let content = site.get(url)
    if (!content && !version && url.endsWith('.html')) {
      content = '<!doctype html><title>FactCast preview</title><body>Waiting for the first successful build…</body>'
    }
    if (!content) return res.writeHead(404).end('Page not found')
    res.setHeader('Content-Type', types[path.extname(url)] || 'application/octet-stream')
    if (url.endsWith('.html')) {
      const script = '<script>(' + liveReload.toString() + ')(' + version + ')</script>'
      content = content.toString().replace('</body>', () => script + '</body>')
    }
    res.end(content)
  })

  server.once('listening', () => {
    poll()
    timer = setInterval(poll, interval)
  })
  server.once('close', () => {
    clearInterval(timer)
    controller.abort()
  })
  return server
}

module.exports = { createPreview, readSite }

if (require.main === module) {
  const { values } = parseArgs({ options: {
    port: { type: 'string', default: '8765' },
    'petclinic-ref': { type: 'string' },
  } })
  const server = createPreview({ ref: values['petclinic-ref'] })
  server.on('error', error => {
    console.error(error.message)
    process.exitCode = 1
  })
  server.listen(Number(values.port), host)
  for (const signal of ['SIGINT', 'SIGTERM']) process.once(signal, () => server.close())
}
