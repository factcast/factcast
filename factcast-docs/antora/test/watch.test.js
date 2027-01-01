'use strict'

const assert = require('node:assert/strict')
const fs = require('node:fs')
const { once } = require('node:events')
const { test } = require('node:test')
const { setTimeout: delay } = require('node:timers/promises')
const { createPreview, readSite } = require('../../watch')

async function waitFor(condition) {
  const deadline = Date.now() + 5000
  while (Date.now() < deadline) {
    if (await condition()) return
    await delay(20)
  }
  assert.fail('Timed out waiting for the preview')
}

test('preview keeps the last successful site and queues edits made during a build', async t => {
  fs.mkdirSync('/tmp/agents', { recursive: true })
  const docs = fs.mkdtempSync('/tmp/agents/factcast-watch-test-')
  t.after(() => fs.rmSync(docs, { recursive: true, force: true }))
  const output = docs + '/output'
  const source = docs + '/src/main/asciidoc/nav.adoc'
  const page = output + '/docs/latest/index.html'
  for (const dir of ['src/main/asciidoc', 'supplemental-ui', 'antora/extensions', 'output/docs/latest']) {
    fs.mkdirSync(docs + '/' + dir, { recursive: true })
  }
  fs.writeFileSync(output + '/index.html', '<body>Home</body>')
  fs.writeFileSync(source, 'original')
  const gate = Promise.withResolvers()
  const builds = []
  async function build() {
    const text = fs.readFileSync(source, 'utf8')
    builds.push(text)
    if (text === 'invalid') {
      await gate.promise
      throw new Error('Invalid navigation')
    }
    fs.writeFileSync(page, '<body>' + text + '</body>')
    return readSite(output)
  }
  const server = createPreview({ docs, build, interval: 20 })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  t.after(() => server.close())
  const base = 'http://127.0.0.1:' + server.address().port
  const status = async () => (await fetch(base + '/__preview')).json()
  const html = async () => (await fetch(base + '/docs/latest/')).text()
  await waitFor(async () => (await status()).version)
  const initial = await status()
  assert.match(await html(), /original<script>.*liveReload/)
  assert.equal(fs.readFileSync(page, 'utf8'), '<body>original</body>')
  assert.equal((await fetch(base + '/src/main/asciidoc/nav.adoc')).status, 404)

  fs.writeFileSync(source, 'invalid')
  await waitFor(() => builds.length === 2)
  fs.writeFileSync(source, 'corrected')
  await delay(120)
  assert.equal(builds.length, 2)
  assert.match(await html(), /original/)
  gate.resolve()
  await waitFor(async () => (await status()).version !== initial.version)
  assert.deepEqual(builds, ['original', 'invalid', 'corrected'])
  assert.equal((await status()).failed, false)
  assert.match(await html(), /corrected/)

  fs.writeFileSync(source, 'invalid')
  await waitFor(async () => (await status()).failed)
  assert.match(await html(), /corrected/)
})
