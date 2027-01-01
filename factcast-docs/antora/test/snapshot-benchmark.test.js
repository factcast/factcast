'use strict'

const assert = require('node:assert/strict')
const { readFileSync } = require('node:fs')
const path = require('node:path')
const { test } = require('node:test')
const { render } = require('../extensions/snapshot-benchmark')

const attachment = name => readFileSync(path.resolve(__dirname,
  '../../src/main/asciidoc/modules/ROOT/attachments/snapshot-serializers.' + name), 'utf8')
const csv = attachment('csv')
const rows = csv.trim().split(/\r?\n/).slice(1)

test('published times are medians of the corresponding JMH iteration means', () => {
  const scores = new Map()
  for (const { benchmark, params, primaryMetric } of JSON.parse(attachment('json'))) {
    assert.equal(primaryMetric.scoreUnit, 'us/op')
    const values = primaryMetric.rawData.flat().sort((a, b) => a - b)
    assert.equal(values.length, 5)
    scores.set([params.serializer, params.entries, params.pattern, benchmark.split('.').pop()].join('/'), values[2])
  }
  assert.equal(scores.size, rows.length * 2)
  for (const row of rows) {
    const [format, entries, pattern, , write, read] = row.split(',')
    for (const [operation, time] of [['serialize', write], ['deserialize', read]]) {
      const key = [format, entries, pattern, operation].join('/')
      assert.ok(Math.abs(scores.get(key) - Number(time)) <= 0.00000051, key)
    }
  }
})

test('chart contains all six workloads and rejects incomplete or duplicate data', () => {
  const html = render(csv)
  assert.equal(html.match(/<table /g).length, 3)
  assert.equal(html.match(/<th scope="row">/g).length, 27)
  assert.equal(html.match(/class="bar"/g).length, 162)
  for (const table of html.split('<table ').slice(1)) {
    const widths = Array.from(table.matchAll(/--width:([\d.]+)%/g), match => Number(match[1]))
    assert.equal(widths.length, 54)
    for (let metric = 0; metric < 3; metric++) {
      const bars = widths.filter((_, index) => Math.floor(index / 2) % 3 === metric)
      assert.equal(Math.max(...bars), 100)
      assert.ok(Math.min(...bars) > 0)
    }
  }
  assert.throws(() => render(csv.trim().slice(0, csv.trim().lastIndexOf('\n'))), /Missing snapshot measurement/)
  assert.throws(() => render(csv.trim() + '\n' + rows[0]), /duplicate snapshot measurement/)
  assert.throws(() => render(csv.replace(rows[0], rows[0].replace(/[^,]+$/, 'NaN'))), /Invalid/)
})
