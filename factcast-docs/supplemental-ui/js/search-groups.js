'use strict'

;(() => {
  const { siteRootPath, version } = document.currentScript.dataset
  const input = document.getElementById('search-input')
  const dropdown = element('div', 'search-result-dropdown-menu')
  input.after(dropdown)

  // Keep the property shortcuts and their version links together across the layout change.
  const referencePaths = new Map([
    ['UI properties', 'UI/properties.html'],
    ['Server properties', 'Setup/properties.html'],
  ])
  const references = new Map([
    ['UI/properties.html', {
      description: 'Configure Vaadin production mode and report storage for the FactCast UI.',
    }],
    ['Setup/properties.html', {
      description: 'Configure the FactCast server, schema registry, snapshots and gRPC connections.',
      shortcuts: ['Schema Registry', 'Snapshots', 'gRPC', 'Security'],
    }],
  ])

  function element(tag, className, text) {
    const node = document.createElement(tag)
    node.className = className
    if (text) node.textContent = text
    return node
  }

  function link(doc, text, hash) {
    const anchor = element('a', '', text)
    anchor.href = siteRootPath + doc.url
    if (hash) anchor.hash = hash
    return anchor
  }

  // The selected release's navigation can group pages independently of their source directories.
  const breadcrumbs = new Map()
  for (const anchor of document.querySelectorAll('.nav-menu a.nav-link')) {
    if (breadcrumbs.has(anchor.href)) continue
    const parents = []
    let item = anchor.closest('.nav-item')
    while ((item = item.parentElement.closest('.nav-item'))) {
      const label = item.querySelector(':scope > .nav-link, :scope > .nav-text')
      if (label) parents.unshift(label.textContent.trim())
    }
    breadcrumbs.set(anchor.href, parents.length ? parents.join(' / ') + ' / ' : '')
  }

  // Other releases and blog articles may have no entry in the current sidebar.
  function breadcrumb(path, title) {
    const segments = path.split('/')
    const filename = segments.pop()
    const parents = segments.map(segment => {
      try { return decodeURIComponent(segment) } catch { return segment }
    })
    if (filename === 'index.html' && parents.at(-1)?.toLowerCase() === title.toLowerCase()) parents.pop()
    return parents.length ? parents.join(' / ') + ' / ' : ''
  }

  function search(lunr, index, query, include) {
    // Preserve Lunr's field queries and try prefix, then substring, only within the chosen scope.
    for (const mode of ['exact', 'prefix', 'substring']) {
      const hits = index.query(parsed => {
        new lunr.QueryParser(query, parsed).parse()
        if (mode === 'exact') return
        for (const clause of parsed.clauses) {
          if (clause.presence === lunr.Query.presence.PROHIBITED) continue
          clause.term = (mode === 'substring' ? '*' : '') + clause.term + '*'
          clause.usePipeline = false
        }
      }).filter(include)
      if (hits.length) return hits
    }
    return []
  }

  function groupHits(hits, documents) {
    const docs = new Map()
    const blog = new Map()
    for (const { ref, matchData } of hits) {
      const [id, sectionId] = ref.split('-')
      const doc = documents[id]
      const isBlog = doc.url.startsWith('/blog/')
      const pages = isBlog ? blog : docs
      const prefix = isBlog ? '/blog/' : '/docs/' + doc.version + '/'
      const relative = doc.url.slice(prefix.length)
      const path = isBlog ? relative : referencePaths.get(doc.title) ?? relative
      // The first hit determines page rank. Only merge sections within the same release.
      if (!pages.has(path)) pages.set(path, new Map())
      const releases = pages.get(path)
      if (!releases.has(doc.version)) releases.set(doc.version, { doc, relative, sections: [], metadata: {} })
      const match = releases.get(doc.version)
      if (sectionId) {
        const section = doc.titles.find(title => String(title.id) === sectionId)
        if (section?.hash) match.sections.push(section)
      } else {
        match.metadata = matchData.metadata
      }
    }
    return { docs, blog }
  }

  function introduction(text) {
    const sentence = text.match(/^.{1,155}?[.!?](?=\s|$)/)
    if (sentence) return sentence[0]
    return text.length <= 155 ? text : text.slice(0, 155).replace(/\s+\S*$/, '') + '…'
  }

  function highlight(node, text, terms, excerpt = false) {
    // Match the index's tokens rather than looking for literal stems such as "properti".
    const matches = []
    if (terms.length) {
      for (const token of window.lunr.tokenizer(text)) {
        const [start, length] = token.metadata.position
        if (excerpt && matches.length && start > matches[0].end + 95) break
        const word = window.lunr.trimmer(token).toString()
        if (!terms.includes(word) && !terms.includes(window.lunr.stemmer(token).toString())) continue
        matches.push({ start, end: start + length })
      }
    }
    if (!matches.length) {
      node.append(excerpt ? introduction(text) : text)
      return
    }

    const first = matches[0]
    let start = 0
    let end = text.length
    if (excerpt) {
      if (first.start > 70) start = text.lastIndexOf(' ', first.start - 70) + 1
      const boundary = text.indexOf(' ', first.end + 95)
      if (boundary !== -1) end = boundary
    }
    if (start) node.append('…')
    for (const match of matches) {
      if (match.start >= end) break
      node.append(text.slice(start, match.start), element('span', 'search-result-highlight', text.slice(match.start, match.end)))
      start = match.end
    }
    node.append(text.slice(start, end) + (end < text.length ? '…' : ''))
  }

  function sectionLinks(doc, path, sections, titleMatch) {
    if (sections.length) return sections
    if (!titleMatch || doc.titles.length < 2) return []
    const headings = doc.titles.filter(section => section.hash && section.text !== doc.title)
    const shortcuts = references.get(path)?.shortcuts
    return shortcuts ? headings.filter(section => shortcuts.includes(section.text)) : headings.slice(0, 4)
  }

  function versionLinks(releases, matching) {
    const row = element('div', 'search-versions', 'Available in')
    for (const v of matching.slice(0, 4)) row.append(link(releases.get(v).doc, v))
    if (matching.length > 4) {
      const more = element('details', 'search-more')
      const summary = element('summary', '', '+' + (matching.length - 4))
      summary.setAttribute('aria-label', 'More matching versions')
      more.append(summary)
      for (const v of matching.slice(4)) more.append(link(releases.get(v).doc, v))
      row.append(more)
    }
    return row
  }

  function renderPage(path, releases, versions, current, showVersions) {
    const matching = versions.filter(v => releases.has(v))
    const { doc, relative, sections, metadata } = releases.get(current) || releases.get(matching[0])
    const terms = field => Object.keys(metadata).filter(term => metadata[term][field])
    const title = element('div', 'search-result-document-title')
    const pageLink = link(doc)
    pageLink.textContent = breadcrumbs.get(pageLink.href) ?? breadcrumb(relative, doc.title)
    const titleTerms = terms('title')
    highlight(pageLink, doc.title, titleTerms)
    title.append(pageLink)

    const result = element('div', 'search-result-item')
    result.append(title)
    const bodyTerms = terms('text')
    if (titleTerms.length || bodyTerms.length || !sections.length) {
      const hit = element('div', 'search-result-document-hit')
      const snippet = link(doc)
      if (titleTerms.length && references.has(path)) snippet.textContent = references.get(path).description
      else highlight(snippet, doc.text, titleTerms.length ? [] : bodyTerms, true)
      hit.append(snippet)
      result.append(hit)
    }
    const links = sectionLinks(doc, path, sections, titleTerms.length)
    if (links.length) {
      const shortcuts = element('div', 'search-sections')
      for (const section of links) shortcuts.append(link(doc, section.text, section.hash))
      result.append(shortcuts)
    }
    if (showVersions) result.append(versionLinks(releases, matching))
    return result
  }

  function initSearch(lunr, { index, store }) {
    const searchIndex = lunr.Index.load(index)
    const versions = Object.values(store.componentVersions).map(component => component.version)
      .sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))
    // Antora attaches the current blog to the newest stable release.
    const current = version || versions[0]
    const filter = element('label', 'search-scope')
    const all = document.createElement('input')
    all.type = 'checkbox'
    all.id = 'search-all-versions'
    filter.append(all, 'All versions')

    function group(kind, title, pages, showScope) {
      const section = element('section', 'search-result-group')
      section.dataset.searchGroup = kind
      section.setAttribute('aria-label', title)
      const header = element('div', 'search-group-header')
      header.append(element('h2', '', title))
      if (showScope && versions.length > 1) {
        if (kind === 'docs' && !all.checked) header.append(element('span', 'search-version', current))
        header.append(filter)
      }
      section.append(header)
      for (const [path, releases] of pages) {
        section.append(renderPage(path, releases, versions, current, kind === 'docs' && all.checked))
      }
      return section
    }

    function render() {
      const query = input.value.trim()
      dropdown.replaceChildren()
      if (!query) return
      let hits
      try {
        hits = search(lunr, searchIndex, query, ({ ref }) => {
          const doc = store.documents[ref.split('-')[0]]
          return all.checked || doc.version === current || doc.url.startsWith('/blog/')
        })
      } catch (error) {
        if (error instanceof lunr.QueryParseError) return
        throw error
      }
      const { docs, blog } = groupHits(hits, store.documents)
      const dataset = element('div', 'search-result-dataset search-result-columns')
      if (docs.size) dataset.append(group('docs', 'Documentation', docs, true))
      if (blog.size) dataset.append(group('blog', 'Blog', blog, !docs.size))
      if (!hits.length) {
        const empty = element('div', 'search-result-item search-empty')
        const scope = versions.length > 1 && !all.checked ? ' in ' + current : ''
        empty.append('No results found' + scope + ' for “' + query + '”')
        if (versions.length > 1) empty.append(filter)
        dataset.append(empty)
      }
      dropdown.append(dataset)
    }

    let timer
    function close() {
      clearTimeout(timer)
      dropdown.replaceChildren()
    }
    input.addEventListener('click', () => {
      if (!dropdown.hasChildNodes() && input.value) render()
    })
    input.addEventListener('input', () => {
      clearTimeout(timer)
      timer = setTimeout(render, 100)
    })
    all.addEventListener('change', () => {
      clearTimeout(timer)
      render()
      all.focus()
    })
    input.parentElement.addEventListener('keydown', event => {
      if (event.key !== 'Escape') return
      close()
      input.value = ''
      input.focus()
    })
    document.addEventListener('click', event => {
      if (!input.parentElement.contains(event.target)) close()
    })
    input.disabled = false
    input.dispatchEvent(new CustomEvent('loadedindex'))
  }

  window.antoraSearch = { initSearch }
})()
