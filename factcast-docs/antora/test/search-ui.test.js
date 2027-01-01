'use strict'
const assert = require('node:assert/strict')
const fs = require('node:fs')
const http = require('node:http')
const path = require('node:path')
const { test } = require('node:test')
const { spawn } = require('node:child_process')
const { once } = require('node:events')
const { runInNewContext } = require('node:vm')

test('shared UI provides page version links, grouped search and image lightboxes', { timeout: 60000 }, async () => {
  const root = path.resolve('target/site')
  const lunr = require(path.join(root, '_/js/vendor/lunr.js'))
  let searchData
  runInNewContext(fs.readFileSync(path.join(root, 'search-index.js'), 'utf8'), {
    lunr, antoraSearch: { initSearch: (_, data) => { searchData = data } },
  })
  const versions = Object.values(searchData.store.componentVersions).map(({ version }) => version)
    .sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))
  const latest = versions[0]
  const oldest = versions.at(-1)
  // Historical tags retain their original navigation and page titles.
  const exists = (version, file) => fs.existsSync(path.join(root, 'docs', version, file))
  const documents = Object.values(searchData.store.documents)
  function page(version, title, legacy) {
    const prefix = '/docs/' + version + '/'
    const doc = documents.find(item => item.url.startsWith(prefix) && item.title === title)
    return doc ? doc.url.slice(prefix.length) : legacy
  }
  const home = version => exists(version, 'About/index.html') ? 'About/index.html' : 'index.html'
  assert.ok(fs.readFileSync(path.join(root, 'index.html'), 'utf8').includes(`docs/${latest}/${home(latest)}`))
  const propertiesPage = (version, directory = 'Setup') => page(version,
    directory === 'Setup' ? 'Server properties' : 'UI properties', directory + '/properties.html')
  // Compare search results to the rendered page trail, including after a sidebar reorganization.
  function pageTitle(version, file) {
    const html = fs.readFileSync(path.join(root, 'docs', version, decodeURIComponent(file)), 'utf8')
    const crumbs = html.match(/<nav class="breadcrumbs"[^>]*>([\s\S]*?)<\/nav>/)[1]
    const parents = [...crumbs.matchAll(/<li>(.*?)<\/li>/g)].slice(1, -1).map(match => match[1].replace(/<[^>]+>/g, ''))
    const title = html.match(/<h1 class="page">([^<]+)<\/h1>/)[1]
    return [...parents, title].join(' / ').replaceAll('&amp;', '&')
  }
  const propertiesTitle = (version, directory) => pageTitle(version, propertiesPage(version, directory))
  const expectedMatches = lunr.Index.load(searchData.index).search('factcast').map(({ ref }) =>
    searchData.store.documents[ref.split('-')[0]])
  const imagePost = Object.values(searchData.store.documents).find((doc) =>
    doc.url.startsWith('/blog/posts/') && fs.readFileSync(path.join(root, doc.url), 'utf8').includes('class="imageblock"'))
  assert.ok(imagePost, 'a published blog post should contain an image for the lightbox check')
  const imagePage = path.join(root, imagePost.url)
  const imageSource = fs.readFileSync(imagePage, 'utf8').match(/class="imageblock"[\s\S]*?<img[^>]+src="([^"]+)"/)[1]
  const missing = []
  const server = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://localhost')
    url.pathname = url.pathname.replace(/^\/preview(?=\/)/, '')
    let file = path.resolve(root, '.' + decodeURIComponent(url.pathname))
    if (!file.startsWith(root + path.sep) && file !== root) { res.writeHead(403).end(); return }
    if (fs.existsSync(file) && fs.statSync(file).isDirectory()) file = path.join(file, 'index.html')
    if (!fs.existsSync(file)) {
      if (url.pathname !== '/favicon.ico') missing.push(url.pathname)
      res.writeHead(404).end(); return
    }
    const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.jpg': 'image/jpeg', '.png': 'image/png', '.svg': 'image/svg+xml' }
    res.setHeader('Content-Type', types[path.extname(file)] || 'application/octet-stream')
    if (file === imagePage) {
      // Exercise linked and opted-out images without changing any authored article.
      const fixtures = `<div class="imageblock"><a href="../index.html"><img id="linked-image" src="${imageSource}"></a></div>` +
        `<div class="imageblock no-lightbox"><img id="opted-out-image" src="${imageSource}"></div>`
      res.end(fs.readFileSync(file, 'utf8').replace('</article>', fixtures + '</article>'))
      return
    }
    fs.createReadStream(file).pipe(res)
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  const base = `http://127.0.0.1:${server.address().port}/preview`
  fs.mkdirSync('/tmp/agents', { recursive: true })
  const profile = fs.mkdtempSync('/tmp/agents/factcast-search-chromium-')
  const chrome = spawn(process.env.CHROMIUM_BIN || 'chromium', [
    '--headless=new', '--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage',
    '--no-first-run', '--no-default-browser-check', '--remote-debugging-port=0',
    `--user-data-dir=${profile}`, 'about:blank',
  ], { stdio: ['ignore', 'ignore', 'pipe'] })
  let socket
  try {
    const endpoint = await new Promise((resolve, reject) => {
      let output = ''
      const timeout = setTimeout(() => reject(new Error('Chromium did not start: ' + output.slice(-1000))), 15000)
      chrome.once('error', (error) => { clearTimeout(timeout); reject(error) })
      chrome.stderr.on('data', (data) => {
        output += data.toString()
        const match = output.match(/DevTools listening on (ws:\/\/\S+)/)
        if (match) { clearTimeout(timeout); resolve(match[1]) }
      })
      chrome.on('exit', (code) => { clearTimeout(timeout); reject(new Error('Chromium exited: ' + code + ': ' + output.slice(-1000))) })
    })
    socket = new WebSocket(endpoint)
    await once(socket, 'open')
    let nextId = 0
    const pending = new Map()
    socket.addEventListener('message', ({ data }) => {
      const message = JSON.parse(data)
      const callback = pending.get(message.id)
      if (!callback) return
      pending.delete(message.id)
      message.error ? callback.reject(new Error(JSON.stringify(message.error))) : callback.resolve(message.result)
    })
    function call(method, params = {}, sessionId) {
      return new Promise((resolve, reject) => {
        const id = ++nextId
        pending.set(id, { resolve, reject })
        socket.send(JSON.stringify({ id, method, params, sessionId }))
      })
    }
    const { targetId } = await call('Target.createTarget', { url: 'about:blank' })
    const { sessionId } = await call('Target.attachToTarget', { targetId, flatten: true })
    const pageCall = (method, params) => call(method, params, sessionId)
    await pageCall('Page.enable')
    await pageCall('Runtime.enable')
    async function evaluate(expression) {
      const value = await pageCall('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true })
      if (value.exceptionDetails) throw new Error(JSON.stringify(value.exceptionDetails))
      return value.result.value
    }
    async function waitFor(expression) {
      const deadline = Date.now() + 15000
      while (Date.now() < deadline) {
        if (await evaluate(expression)) return
        await new Promise((resolve) => setTimeout(resolve, 100))
      }
      throw new Error('Timed out: ' + expression + '; page: ' + await evaluate('location.href'))
    }
    async function screenshot(name) {
      const { data } = await pageCall('Page.captureScreenshot', { format: 'png' })
      fs.writeFileSync('/tmp/agents/' + name, Buffer.from(data, 'base64'))
    }
    const exceptions = []
    socket.addEventListener('message', ({ data }) => {
      const message = JSON.parse(data)
      if (message.method === 'Runtime.exceptionThrown') exceptions.push(message.params)
    })
    async function openPage(width, mobile, pathname) {
      await pageCall('Emulation.setDeviceMetricsOverride', { width, height: 900, deviceScaleFactor: 1, mobile })
      await pageCall('Page.navigate', { url: base + pathname })
      await waitFor("document.readyState === 'complete' && document.querySelector('#search-input')?.disabled === false")
    }
    async function openSearch(width, mobile, pathname = `/docs/${oldest}/${home(oldest)}`) {
      await openPage(width, mobile, pathname)
      if (width < 1024) await evaluate("document.querySelector('.navbar-burger').click()")
      await evaluate("document.querySelector('#search-input').focus()")
    }
    async function assertPageVersions() {
      await openPage(1440, false, `/docs/${latest}/${propertiesPage(latest)}`)
      const sidebar = '.nav-panel-explore .component.is-current .versions'
      const links = selector => evaluate(`Array.from(document.querySelectorAll('${selector} a'), a => [a.textContent, a.pathname])`)
      assert.equal(await evaluate(`document.querySelector('${sidebar} .is-current a').textContent`), latest)
      if (versions.length === 1) return

      assert.deepEqual(await links(sidebar), await links('.page-versions .version-menu'))
      await evaluate("document.querySelector('.nav-panel-explore .context').click()")
      await evaluate(`document.querySelector('${sidebar} li:last-child a').click()`)
      const previous = propertiesPage(oldest) === propertiesPage(latest) ? propertiesPage(oldest) : home(oldest)
      await waitFor(`document.readyState === 'complete' && location.pathname === '/preview/docs/${oldest}/${previous}'`)
      assert.equal(await evaluate(`document.querySelector('${sidebar} .is-current a').textContent`), oldest)
      assert.equal(await evaluate(`document.querySelector('${sidebar} .is-latest a').textContent`), latest)
      assert.deepEqual(await links(sidebar), await links('.page-versions .version-menu'))

      // This page was introduced after the earliest release. Antora supplies its overview fallback.
      await openPage(390, true, `/docs/${latest}/${page(latest, 'Fact Exclusion', 'Concept/excluding-facts.html')}`)
      assert.deepEqual(await links(sidebar), await links('.page-versions .version-menu'))
      assert.equal(await evaluate(`document.querySelector('${sidebar} li:last-child.is-missing a').pathname`),
        `/preview/docs/${oldest}/index.html`)
    }
    async function searchFor(query) {
      await pageCall('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape' })
      await waitFor("document.querySelectorAll('.search-result-item').length === 0 && document.querySelector('#search-input').value === ''")
      await pageCall('Input.insertText', { text: query })
      await waitFor("document.querySelectorAll('.search-result-item').length > 0")
    }
    const groups = () => evaluate(`Array.from(document.querySelectorAll('.search-result-group')).map(group => ({
      kind: group.dataset.searchGroup,
      title: group.querySelector('h2').textContent,
      urls: Array.from(group.querySelectorAll('.search-result-document-title a')).map(a => new URL(a.href).pathname),
      rect: group.getBoundingClientRect().toJSON(),
    }))`)
    async function assertPropertyBreadcrumbs(version) {
      await searchFor('properties')
      const results = await evaluate(`Array.from(document.querySelectorAll('.search-result-item')).map(result => ({
        title: result.querySelector('.search-result-document-title a')?.textContent,
        pageUrl: result.querySelector('.search-result-document-title a')?.href,
        hitUrl: result.querySelector('.search-result-document-hit > a, .search-sections a')?.href,
        highlighted: result.querySelector('.search-result-document-hit .search-result-highlight')?.textContent,
        snippet: result.querySelector('.search-result-document-hit')?.textContent,
        sections: Array.from(result.querySelectorAll('.search-sections a'), a => a.hash),
      }))`)
      assert.equal(new Set(results.map(result => result.pageUrl)).size, results.length)
      for (const result of results) {
        assert.ok(result.pageUrl, 'page title must be a link')
        assert.equal(new URL(result.pageUrl).pathname, new URL(result.hitUrl).pathname)
        assert.equal(new URL(result.pageUrl).hash, '')
        if (result.pageUrl.includes('/preview/docs/')) assert.ok(result.pageUrl.includes('/docs/' + version + '/'))
      }
      for (const directory of ['Setup', 'UI']) {
        const result = results.find(result => new URL(result.hitUrl).pathname === `/preview/docs/${version}/${propertiesPage(version, directory)}`)
        assert.equal(result?.title, propertiesTitle(version, directory))
        assert.doesNotMatch(result.snippet, /Property Description|^Properties/)
        if (directory === 'Setup') assert.ok(result.sections.includes('#_schema_registry'))
      }
      if (page(version, 'gRPC client properties')) {
        for (const title of ['gRPC client properties', 'Factus snapshot properties']) {
          const file = page(version, title)
          const result = results.find(item => new URL(item.pageUrl).pathname === `/preview/docs/${version}/${file}`)
          assert.equal(result?.title, pageTitle(version, file))
        }
      }
      const basicAuthTitle = pageTitle(version, page(version, 'Basic authentication') || page(version, 'gRPC Basic Auth'))
      const basicAuth = results.find(result => result.title === basicAuthTitle)
      assert.match(basicAuth.highlighted, /propert(y|ies)/i)
      assert.equal(await evaluate("document.querySelectorAll('.search-result-document-path').length"), 0)
    }
    async function assertVersionSwitch(version) {
      const toggle = '#search-all-versions'
      if (versions.length === 1) {
        assert.equal(await evaluate(`document.querySelector('${toggle}')`), null)
        return
      }
      await evaluate(`document.querySelector('${toggle}').click()`)
      const pages = await evaluate(`Array.from(document.querySelectorAll('[data-search-group=docs] .search-result-item'), item => ({
        title: item.querySelector('.search-result-document-title a').textContent,
        url: item.querySelector('.search-result-document-title a').pathname,
        versions: Array.from(item.querySelectorAll('.search-versions a'), a => [a.textContent, a.pathname]),
      }))`)
      for (const directory of ['UI', 'Setup']) {
        const matches = pages.filter(item => item.title === propertiesTitle(version, directory))
        assert.equal(matches.length, 1)
        assert.equal(matches[0].url, `/preview/docs/${version}/${propertiesPage(version, directory)}`)
        assert.deepEqual(matches[0].versions, versions.map(v => [v, `/preview/docs/${v}/${propertiesPage(v, directory)}`]))
      }
      assert.equal(await evaluate('document.documentElement.scrollWidth <= innerWidth'), true)
      await screenshot('factcast-all-versions-' + version + '.png')
      if (versions.length > 4) {
        await evaluate("document.querySelector('.search-more summary').click()")
        assert.equal(await evaluate("document.querySelector('.search-more a').offsetWidth > 0"), true)
      }
      await evaluate(`document.querySelector('${toggle}').click()`)
      assert.equal(await evaluate("document.querySelectorAll('.search-versions').length"), 0)
      await evaluate("document.querySelector('#search-input').focus()")
    }
    await assertPageVersions()
    await openSearch(1440, false)
    await searchFor('factcast')
    const desktop = await groups()
    assert.deepEqual(desktop.map(group => group.kind), ['docs', 'blog'])
    assert.deepEqual(desktop.map(group => group.title), ['Documentation', 'Blog'])
    assert.ok(desktop[0].rect.x < desktop[1].rect.x)
    assert.equal(desktop[0].rect.y, desktop[1].rect.y)
    assert.ok(desktop[0].urls.length > 0 && desktop[0].urls.every(url => url.startsWith('/preview/docs/')))
    assert.ok(desktop[1].urls.length > 0 && desktop[1].urls.every(url => url.startsWith('/preview/blog/')))
    for (const group of desktop) {
      const prefix = group.kind === 'blog' ? '/blog/' : `/docs/${oldest}/`
      const expected = expectedMatches.filter(doc => doc.url.startsWith(prefix)).map(doc => '/preview' + doc.url)
      assert.deepEqual(group.urls, [...new Set(expected)], `${group.kind}: pages retain relevance order`)
    }
    assert.equal(await evaluate("document.querySelectorAll('.search-result-group .search-result-highlight').length > 0"), true)
    await evaluate("document.querySelector('.search-result-group a').focus()")
    assert.equal(await evaluate("document.activeElement.matches('.search-result-group a')"), true)
    await evaluate("document.querySelector('#search-input').focus()")
    assert.equal(await evaluate("document.querySelectorAll('.search-result-component-header').length"), 0)
    const bounds = await evaluate("document.querySelector('.search-result-dropdown-menu').getBoundingClientRect().toJSON()")
    assert.ok(bounds.width > 900 && bounds.left >= 0 && bounds.right <= 1440)
    await screenshot('factcast-search-columns-desktop.png')
    await assertPropertyBreadcrumbs(oldest)
    assert.ok(await evaluate("document.querySelector('.search-result-dropdown-menu').offsetWidth < 900"))
    await screenshot('factcast-search-paths-desktop.png')
    await assertVersionSwitch(oldest)
    await searchFor('grpc')
    const grpc = await evaluate(`Array.from(document.querySelectorAll('.search-result-item'))
      .filter(item => item.querySelector('.search-result-document-title a').textContent === ${JSON.stringify(propertiesTitle(oldest, 'Setup'))})
      .map(item => Array.from(item.querySelectorAll('.search-sections a'), a => a.hash))`)
    assert.equal(grpc.length, 1)
    assert.ok(grpc[0].includes('#_grpc') && grpc[0].includes('#_grpc_server'))
    await searchFor('offload')
    assert.equal(await evaluate("Boolean(document.querySelector('.search-result-document-hit .search-result-highlight'))"), true)
    await searchFor('roperti')
    assert.ok((await groups())[0].urls.includes(`/preview/docs/${oldest}/${propertiesPage(oldest)}`))
    await searchFor('keyword:blog')
    assert.deepEqual((await groups()).map(group => group.kind), ['blog'])
    await searchFor('zzzznotafactcasttermzzzz')
    assert.deepEqual(await groups(), [])
    assert.match(await evaluate("document.querySelector('.search-result-dataset').textContent"), /No results found/)
    if (versions.length > 1) {
      // The queueing metrics appeared after the earliest release. Recover from an empty local search.
      await searchFor('queueing')
      assert.deepEqual(await groups(), [])
      await evaluate("document.querySelector('#search-all-versions').click()")
      const matches = await groups()
      assert.equal(matches[0].kind, 'docs')
      assert.ok(matches[0].urls.includes(`/preview/docs/${latest}/${page(latest, 'Server metrics', 'Ops/metrics.html')}`))
      const available = await evaluate("Array.from(document.querySelectorAll('.search-versions a'), a => a.textContent)")
      assert.ok(available.includes(latest) && !available.includes(oldest))
    }
    await openSearch(390, true, imagePost.url)
    await searchFor('factcast')
    const mobile = await groups()
    assert.deepEqual(mobile.map(group => group.kind), ['docs', 'blog'])
    assert.equal(mobile[0].rect.x, mobile[1].rect.x)
    assert.ok(mobile[1].rect.y >= mobile[0].rect.bottom)
    assert.equal(await evaluate('document.documentElement.scrollWidth <= innerWidth'), true)
    await screenshot('factcast-search-columns-mobile.png')
    await assertPropertyBreadcrumbs(latest)
    await assertVersionSwitch(latest)
    assert.equal(await evaluate('document.documentElement.scrollWidth <= innerWidth'), true)
    await screenshot('factcast-search-paths-mobile.png')
    await searchFor('factcast')
    await evaluate("document.querySelector('[data-search-group=blog] a').click()")
    await waitFor("document.readyState === 'complete' && location.pathname.startsWith('/preview/blog/')")
    for (const [width, mobile, url] of [
      [1440, false, base + imagePost.url],
      [390, true, base + imagePost.url],
      [1440, false, new URL('file://' + imagePage).href],
    ]) {
      await pageCall('Emulation.setDeviceMetricsOverride', { width, height: 900, deviceScaleFactor: 1, mobile })
      await pageCall('Page.navigate', { url })
      await waitFor("document.readyState === 'complete'")
      assert.ok(await evaluate("document.querySelector('.doc .imageblock img').closest('a.image-lightbox')"), 'article image should open a lightbox')
      if (!url.startsWith('file:')) {
        assert.equal(await evaluate("document.getElementById('linked-image').closest('a').getAttribute('href')"), '../index.html')
        assert.equal(await evaluate("document.getElementById('linked-image').closest('a').classList.contains('image-lightbox')"), false)
        assert.equal(await evaluate("document.getElementById('opted-out-image').closest('a')"), null)
      }
      const position = await evaluate(`(() => {
        const trigger = document.querySelector('a.image-lightbox')
        trigger.scrollIntoView({ block: 'center', behavior: 'instant' })
        trigger.focus({ preventScroll: true })
        return { x: scrollX, y: scrollY }
      })()`)
      for (const closeWith of ['escape', 'button']) {
        await evaluate("document.querySelector('a.image-lightbox').click()")
        await waitFor("document.querySelector('#glightbox-body .gslide-image img')?.naturalWidth > 0 && document.querySelector('#glightbox-body .gclose') === document.activeElement")
        await waitFor("!document.querySelector('#glightbox-body .gzoomIn, #glightbox-body .gfadeIn')")
        assert.equal(await evaluate('location.href'), url)
        const dimensions = await evaluate("document.querySelector('#glightbox-body .gslide-image img').getBoundingClientRect().toJSON()")
        assert.ok(dimensions.width > 0 && dimensions.left >= -1 && dimensions.right <= width + 1)
        assert.ok(dimensions.top >= -1 && dimensions.bottom <= 901)
        await pageCall('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Tab', code: 'Tab', windowsVirtualKeyCode: 9 })
        assert.equal(await evaluate("Boolean(document.activeElement.closest('#glightbox-body'))"), true)
        if (closeWith === 'escape') {
          await screenshot(`factcast-lightbox-${url.startsWith('file:') ? 'file' : mobile ? 'mobile' : 'desktop'}.png`)
          await pageCall('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 })
        } else {
          await evaluate("document.querySelector('#glightbox-body .gclose').click()")
        }
        await waitFor("!document.getElementById('glightbox-body')")
        assert.equal(await evaluate("document.activeElement === document.querySelector('a.image-lightbox')"), true)
        assert.equal(await evaluate('location.href'), url)
        const scrollY = await evaluate('scrollY')
        assert.ok(Math.abs(scrollY - position.y) <= 1, `${closeWith}: retain reading position ${position.y}, got ${scrollY}`)
      }
    }
    // The final lightbox check leaves us on a local blog file. Follow a search result
    // from there to verify that both the site root and the section anchor resolve.
    await evaluate("document.querySelector('#search-input').focus()")
    await searchFor('properties')
    await evaluate(`document.querySelector('.search-sections a[href$="/${propertiesPage(latest)}#_schema_registry"]').click()`)
    await waitFor("document.readyState === 'complete' && location.hash === '#_schema_registry' && !!document.querySelector(':target')")
    assert.equal(await evaluate('location.pathname'), path.join(root, 'docs', latest, propertiesPage(latest)))
    assert.deepEqual(exceptions, [])
    assert.deepEqual(missing, [])
  } finally {
    socket?.close()
    if (chrome.pid && chrome.exitCode === null) {
      const exited = once(chrome, 'exit')
      chrome.kill('SIGTERM')
      await exited
    }
    fs.rmSync(profile, { recursive: true, force: true })
    server.closeAllConnections()
    server.close()
  }
})
