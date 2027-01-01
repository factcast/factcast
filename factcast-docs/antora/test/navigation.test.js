'use strict'

const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { test } = require('node:test')
const { synchronize } = require('../../sync-nav')

test('documentation paths and page inventory match the sidebar', () => {
  synchronize(path.resolve(__dirname, '../..'))
})

function fixture(t, nav) {
  fs.mkdirSync('/tmp/agents', { recursive: true })
  const docs = fs.mkdtempSync('/tmp/agents/factcast-test-nav-')
  t.after(() => fs.rmSync(docs, { recursive: true, force: true }))
  const root = path.join(docs, 'src/main/asciidoc/modules/ROOT')
  const file = name => path.join(root, name)
  const read = name => fs.readFileSync(file(name), 'utf8')
  function write(name, content) {
    fs.mkdirSync(path.dirname(file(name)), { recursive: true })
    fs.writeFileSync(file(name), content)
  }
  write('nav.adoc', nav)
  write('index.adoc', 'xref:ROOT:old/topic.adoc#start[Start]')
  write('pages/About/imprint.adoc', 'Imprint')
  write('pages/About/thanks.adoc', 'Thanks')
  fs.symlinkSync('../index.adoc', file('pages/index.adoc'))
  write('pages/old/index.adoc', 'Parent')
  write('pages/old/topic.adoc', 'Topic')
  return { docs, file, read, write, apply: () => synchronize(docs, true, docs) }
}

test('preview is read-only, apply moves nested pages and rewrites references exactly once', t => {
  const nav = '// Sidebar\n* xref:old/index.adoc[New]\n** xref:old/topic.adoc[First topic]\n*** xref:other.adoc[Child]\n'
  const { docs, read, write, file, apply } = fixture(t, nav)
  write('pages/other.adoc', 'xref:ROOT:old/topic.adoc[Parent]')
  write('pages/old/topic.adoc', 'xref:./index.adoc[New]\n<img src="../_images/icon.svg">')
  write('partials/example.adoc', 'xref:old/topic.adoc[Topic]')
  write('../blog/pages/post.adoc', 'xref:docs:ROOT:other.adoc#id[] xref:other.adoc[]')
  assert.throws(() => synchronize(docs), /old\/topic.adoc -> new\/first-topic\/index.adoc/)
  assert.equal(read('nav.adoc'), nav)
  assert.ok(fs.existsSync(file('pages/old/topic.adoc')))
  apply()
  assert.equal(read('nav.adoc'), '// Sidebar\n* xref:new/index.adoc[New]\n** xref:new/first-topic/index.adoc[First topic]\n*** xref:new/first-topic/child.adoc[Child]\n')
  assert.equal(read('pages/new/index.adoc'), 'Parent')
  assert.equal(read('pages/new/first-topic/index.adoc'), 'xref:../index.adoc[New]\n<img src="../../_images/icon.svg">')
  assert.equal(read('pages/new/first-topic/child.adoc'), 'xref:ROOT:new/first-topic/index.adoc[Parent]')
  assert.equal(read('partials/example.adoc'), 'xref:new/first-topic/index.adoc[Topic]')
  assert.equal(read('../blog/pages/post.adoc'), 'xref:docs:ROOT:new/first-topic/child.adoc#id[] xref:other.adoc[]')
  assert.equal(read('index.adoc'), 'xref:ROOT:new/first-topic/index.adoc#start[Start]')
  assert.ok(fs.lstatSync(file('pages/index.adoc')).isSymbolicLink())
  assert.ok(!fs.existsSync(file('pages/old')))
  assert.equal(synchronize(docs), 3)
})

test('swapping paths preserves both pages and their original link destinations', t => {
  const { read, write, apply } = fixture(t,
    '* xref:old/index.adoc[Old]\n** xref:old/topic.adoc[Other]\n** xref:old/other.adoc[Topic]\n')
  write('pages/old/other.adoc', 'Other')
  write('pages/old/topic.adoc', 'Topic xref:ROOT:old/other.adoc[]')
  apply()
  assert.equal(read('pages/old/topic.adoc'), 'Other')
  assert.equal(read('pages/old/other.adoc'), 'Topic xref:ROOT:old/topic.adoc[]')
  assert.equal(read('index.adoc'), 'xref:ROOT:old/other.adoc#start[Start]')
})

test('missing targets and orphans are listed together and block all writes', t => {
  const nav = '* xref:old/index.adoc[New]\n** xref:missing.adoc[Topic]\n'
  const { apply, read, write } = fixture(t, nav)
  write('pages/forgotten.adoc', 'Keep me')
  assert.throws(apply, error => {
    assert.match(error.message, /nav.adoc:2 Missing page: missing.adoc/)
    assert.match(error.message, /Orphan page: old\/topic.adoc/)
    assert.match(error.message, /Orphan page: forgotten.adoc/)
    return true
  })
  assert.equal(read('nav.adoc'), nav)
  assert.equal(read('pages/forgotten.adoc'), 'Keep me')
  assert.equal(read('pages/old/topic.adoc'), 'Topic')
})

test('invalid nesting, ambiguous moves and unsafe targets fail before writing', t => {
  const { apply, read, write } = fixture(t, '')
  for (const [line, reason] of [
    ['** unrecognized', /Invalid entry/],
    ['*** xref:old/topic.adoc[Child]', /Invalid label or nesting/],
    ['** xref:old/index.adoc[Other]', /Duplicate page/],
    ['** xref:old/topic.adoc[Index]', /Conflicting destination/],
    ['** xref:../index.adoc[Home]', /Missing page/],
    ['** xref:index.adoc[Home]', /Reserved page/],
  ]) {
    write('nav.adoc', '* xref:old/index.adoc[Old]\n' + line)
    assert.throws(apply, reason)
    assert.equal(read('pages/old/index.adoc'), 'Parent')
    assert.equal(read('pages/old/topic.adoc'), 'Topic')
  }
})

test('the landing page and footer pages are required even though they have no sidebar entry', t => {
  const { docs, file } = fixture(t, '* xref:old/index.adoc[Old]\n** xref:old/topic.adoc[Topic]\n')
  assert.equal(synchronize(docs), 2)
  fs.renameSync(file('pages/About/thanks.adoc'), file('pages/About/contributors.adoc'))
  assert.throws(() => synchronize(docs), /Missing landing or footer page: About\/thanks.adoc/)
  fs.renameSync(file('index.adoc'), file('renamed.adoc'))
  assert.throws(() => synchronize(docs), /broken symlink: .*pages\/index.adoc/)
})

test('a failed move restores existing files, including the navigation and incoming links', t => {
  const nav = '* xref:old/index.adoc[New]\n** xref:old/topic.adoc[Topic]\n'
  const { apply, file, read } = fixture(t, nav)
  const unlink = fs.unlinkSync
  t.mock.method(fs, 'unlinkSync', name => {
    if (name === file('pages/old/topic.adoc')) throw new Error('Simulated failure')
    unlink(name)
  })
  assert.throws(apply, /Simulated failure/)
  assert.equal(read('nav.adoc'), nav)
  assert.equal(read('index.adoc'), 'xref:ROOT:old/topic.adoc#start[Start]')
  assert.equal(read('pages/old/index.adoc'), 'Parent')
  assert.equal(read('pages/old/topic.adoc'), 'Topic')
  assert.ok(!fs.existsSync(file('pages/new/topic.adoc')))
})
