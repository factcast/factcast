'use strict'

const fs = require('node:fs')
const path = require('node:path')
const posix = path.posix
const modules = 'src/main/asciidoc/modules'
const root = modules + '/ROOT'
const pages = root + '/pages'
const nav = root + '/nav.adoc'

// The site title, home icon and footer link to these pages outside the sidebar.
const standalone = new Set(['index.adoc', 'About/imprint.adoc', 'About/thanks.adoc'])

function readEntries(source, errors) {
  const entries = []
  const segments = []
  for (const [i, line] of source.split('\n').entries()) {
    const text = line.trim()
    if (!text || text.startsWith('//')) continue
    const location = 'nav.adoc:' + (i + 1)
    const match = /^(\*+)\s+xref:(?:ROOT:)?([^\[\]#:]+\.adoc)\[([^\]]+)\]$/.exec(text)
    if (!match) {
      errors.push(location + ' Invalid entry, expected * xref:path.adoc[Label] — ' + text)
      continue
    }
    const [, stars, from, label] = match
    const depth = stars.length
    const slug = label.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '')
    if (!slug || depth > segments.length + 1) errors.push(location + ' Invalid label or nesting — ' + text)
    segments.length = depth - 1
    segments.push(slug)
    entries.push({ location, depth, from, stem: segments.join('/') })
  }
  if (!entries.length) errors.push('nav.adoc has no page entries')
  return entries
}

function planMoves(source, files, errors) {
  const entries = readEntries(source, errors)
  const sources = new Map()
  const destinations = new Map()
  const moves = new Map()
  for (const [i, { location, depth, from, stem }] of entries.entries()) {
    const section = depth === 1 || entries[i + 1]?.depth > depth
    const to = stem + (section ? '/index.adoc' : '.adoc')
    if (!files.has(from)) errors.push(location + ' Missing page: ' + from)
    if (standalone.has(from) || standalone.has(to)) errors.push(location + ' Reserved page: ' + from + ' -> ' + to)
    if (sources.has(from)) errors.push(location + ' Duplicate page: ' + from + ' (also ' + sources.get(from) + ')')
    if (destinations.has(to)) errors.push(location + ' Conflicting destination: ' + to + ' (also ' + destinations.get(to) + ')')
    sources.set(from, location)
    destinations.set(to, location)
    if (from !== to) moves.set(from, to)
  }
  for (const file of standalone) {
    if (!files.has(file)) errors.push('Missing landing or footer page: ' + file)
  }
  for (const file of files) {
    if (!sources.has(file) && !standalone.has(file)) errors.push('Orphan page: ' + file + ' (add to nav.adoc)')
  }
  return { moves, count: entries.length }
}

function collectPages(docs, dir, errors) {
  const files = []
  function visit(folder) {
    for (const item of fs.readdirSync(path.join(docs, folder), { withFileTypes: true })) {
      const file = folder + '/' + item.name
      if (item.isDirectory()) visit(file)
      else if (item.isSymbolicLink()) {
        // Only the known landing-page link is allowed. Edit its source, never the symlink.
        if (file === pages + '/index.adoc' && fs.readlinkSync(path.join(docs, file)) === '../index.adoc' &&
          fs.lstatSync(path.join(docs, root, 'index.adoc'), { throwIfNoEntry: false })?.isFile()) {
          files.push('index.adoc')
        } else errors.push('Unexpected or broken symlink: ' + file)
      } else if (item.name.endsWith('.adoc') && item.isFile()) files.push(posix.relative(dir, file))
    }
  }
  const directory = path.join(docs, dir)
  if (fs.existsSync(directory)) {
    if (fs.realpathSync(directory) !== path.join(fs.realpathSync(docs), dir)) errors.push('Unexpected symlink: ' + dir)
    else visit(dir)
  }
  return files.sort()
}

function rewriteLinks(text, moves, from, to, inRoot) {
  // Resolve every link against the original tree, even when two pages exchange locations.
  const rewritten = text.replace(/\bxref:((?:docs:)?ROOT:|docs::)?([^:#\[\]\r\n]+?\.adoc)(?=[#\[])/g,
    (match, prefix, target) => {
      if (!prefix && !inRoot) return match
      if (!prefix && from && /^\.\.?\//.test(target)) {
        const old = posix.join(posix.dirname(from), target)
        const relative = posix.relative(posix.dirname(to), moves.get(old) || old)
        return 'xref:' + (relative.startsWith('../') ? relative : './' + relative)
      }
      return moves.has(target) ? 'xref:' + (prefix || '') + moves.get(target) : match
    })
  if (!from || from === to) return rewritten
  // Raw HTML logos bypass Antora's image resolver.
  const base = posix.relative(posix.dirname(to), '.')
  return rewritten.replace(/((?:src|href)=["'])(?:\.\.\/)*(?=_(?:images|attachments)\/)/g,
    (_, quote) => quote + (base ? base + '/' : ''))
}

function prepareChanges(docs, files, source, moves, errors) {
  const changes = []
  function edit(file, destination, transform) {
    const original = fs.readFileSync(path.join(docs, file), 'utf8')
    const content = transform(original)
    if (file !== destination || original !== content) changes.push({ file, destination, original, content })
  }
  const link = target => moves.get(target) || target
  edit(nav, nav, text => {
    if (text !== source) throw new Error('nav.adoc changed during planning. Retry the command.')
    return text.replace(/^([ \t]*\*+\s+xref:(?:ROOT:)?)([^\[\r\n]+)(?=\[)/gm,
      (_, prefix, target) => prefix + link(target))
  })
  for (const from of files) {
    const to = link(from)
    const file = pages + '/' + from
    const landing = from === 'index.adoc' && fs.lstatSync(path.join(docs, file)).isSymbolicLink()
    const sourceFile = landing ? root + '/index.adoc' : file
    edit(sourceFile, landing ? sourceFile : pages + '/' + to, text => rewriteLinks(text, moves, from, to, true))
  }
  for (const dir of [root + '/partials', modules + '/blog/pages', modules + '/blog/partials']) {
    for (const name of collectPages(docs, dir, errors)) {
      const file = dir + '/' + name
      edit(file, file, text => rewriteLinks(text, moves, null, null, dir.startsWith(root + '/')))
    }
  }
  if (fs.existsSync(path.join(docs, 'README.md'))) {
    edit('README.md', 'README.md', text => text.replace(/(ROOT\/pages\/|[\x60])([a-z0-9/-]+\.adoc)/g,
      (_, prefix, target) => prefix + link(target)))
  }
  return changes
}

function writeChanges(docs, changes, backupRoot) {
  const originals = new Map(changes.map(change => [change.file, change.original]))
  const destinations = new Set(changes.map(change => change.destination))
  const absolute = file => path.join(docs, file)
  for (const { file, destination, original } of changes) {
    if (!fs.lstatSync(absolute(file)).isFile() || !fs.readFileSync(absolute(file)).equals(Buffer.from(original))) {
      throw new Error('Source changed or is not valid UTF-8: ' + file)
    }
    if (!originals.has(destination) && fs.lstatSync(absolute(destination), { throwIfNoEntry: false })) {
      throw new Error('Refusing to overwrite ' + destination)
    }
  }

  fs.mkdirSync(backupRoot, { recursive: true })
  const backup = fs.mkdtempSync(path.join(backupRoot, 'factcast-nav-'))
  for (const file of originals.keys()) {
    const copy = path.join(backup, file)
    fs.mkdirSync(path.dirname(copy), { recursive: true })
    fs.copyFileSync(absolute(file), copy)
  }
  console.log('Original files saved in ' + backup)

  // Keep the original contents in memory for swaps. Remove old paths only after all writes succeed.
  const written = []
  try {
    for (const { destination, content } of changes) {
      fs.mkdirSync(path.dirname(absolute(destination)), { recursive: true })
      const fd = fs.openSync(absolute(destination), originals.has(destination) ? 'r+' : 'wx')
      written.push(destination)
      try {
        fs.ftruncateSync(fd)
        fs.writeFileSync(fd, content)
      } finally {
        fs.closeSync(fd)
      }
    }
    for (const file of originals.keys()) {
      if (!destinations.has(file)) fs.unlinkSync(absolute(file))
    }
    // Validate the resulting inventory before accepting a move.
    synchronize(docs)
  } catch (error) {
    for (const file of written) {
      if (!originals.has(file)) fs.unlinkSync(absolute(file))
    }
    for (const file of originals.keys()) fs.copyFileSync(path.join(backup, file), absolute(file))
    throw error
  }
  for (const file of originals.keys()) {
    if (destinations.has(file)) continue
    let dir = posix.dirname(file)
    while (dir !== pages && fs.existsSync(absolute(dir)) && !fs.readdirSync(absolute(dir)).length) {
      fs.rmdirSync(absolute(dir))
      dir = posix.dirname(dir)
    }
  }
}

function synchronize(docs, apply = false, backupRoot = '/tmp/agents') {
  const errors = []
  const source = fs.readFileSync(path.join(docs, nav), 'utf8')
  const files = collectPages(docs, pages, errors)
  const { moves, count } = planMoves(source, new Set(files), errors)
  if (errors.length) throw new Error(errors.join('\n'))
  if (!moves.size) return count
  const report = [...moves].map(([from, to]) => '  ' + from + ' -> ' + to).join('\n')
  if (!apply) throw new Error('Pending page moves:\n' + report + '\nRun node sync-nav.js --apply from factcast-docs.')
  const changes = prepareChanges(docs, files, source, moves, errors)
  if (errors.length) throw new Error(errors.join('\n'))
  console.log(report)
  writeChanges(docs, changes, backupRoot)
  return count
}

module.exports = {
  synchronize,
  register () {
    this.once('contextStarted', () => synchronize(__dirname))
  },
}

if (require.main === module) {
  const args = process.argv.slice(2)
  if (args.length > 1 || (args.length && !['--check', '--dry-run', '--apply'].includes(args[0]))) {
    console.error('Usage: node sync-nav.js [--check | --dry-run | --apply]')
    process.exitCode = 2
  } else {
    try {
      const count = synchronize(__dirname, args[0] === '--apply')
      console.log('Navigation consistent. ' + count + ' sidebar pages and ' + standalone.size + ' landing/footer pages.')
    } catch (error) {
      console.error(error.message)
      process.exitCode = 1
    }
  }
}
