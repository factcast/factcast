'use strict'

const formats = {
  json: ['Jackson JSON', 'None'],
  binary: ['Jackson binary', 'None'],
  'binary-lz4': ['Jackson binary', 'LZ4'],
  fory: ['Apache Fory', 'None'],
  'fory-lz4': ['Apache Fory', 'LZ4'],
  'fory-snappy': ['Apache Fory', 'Snappy'],
  fury: ['Apache Fury', 'None'],
  'fury-lz4': ['Apache Fury', 'LZ4'],
  'fury-snappy': ['Apache Fury', 'Snappy'],
}
const workloads = [
  { entries: 1, label: '1 entry', time: 'µs', size: 'B' },
  { entries: 32, label: '32 entries', time: 'µs', size: 'KiB' },
  { entries: 32768, label: '32,768 entries', time: 'ms', size: 'MiB' },
]
const units = { 'µs': 1, ms: 1000, B: 1, KiB: 1024, MiB: 1024 ** 2 }
const patterns = ['repetitive', 'random']
const number = new Intl.NumberFormat('en-US', { maximumSignificantDigits: 3 })

// Accept only the benchmark's numeric CSV schema. Missing measurements must never appear as zero.
function measurements(csv) {
  const [header, ...lines] = csv.trim().split(/\r?\n/)
  if (header !== 'serializer,entries,pattern,bytes,serialize_us,deserialize_us') {
    throw new Error('Unexpected snapshot benchmark header')
  }
  const records = new Map()
  for (const line of lines) {
    const [format, entries, pattern, ...fields] = line.split(',')
    const key = [format, entries, pattern].join('/')
    const values = fields.map(Number)
    if (!Object.hasOwn(formats, format) || !workloads.some(w => String(w.entries) === entries) || !patterns.includes(pattern) ||
        values.length !== 3 || !Number.isSafeInteger(values[0]) || !values.every(v => Number.isFinite(v) && v > 0) ||
        records.has(key)) {
      throw new Error('Invalid or duplicate snapshot measurement: ' + key)
    }
    const [bytes, write, read] = values
    records.set(key, { bytes, write, read })
  }
  return (format, entries, pattern) => {
    const key = [format, entries, pattern].join('/')
    if (!records.has(key)) throw new Error('Missing snapshot measurement: ' + key)
    return records.get(key)
  }
}

function table(lookup, { entries, label, time, size }) {
  const rows = Object.entries(formats).map(([format, [name, compression]]) => ({
    name, compression, samples: patterns.map(pattern => lookup(format, entries, pattern)),
  }))
  const metrics = [
    { field: 'write', title: 'Serialize', unit: time },
    { field: 'read', title: 'Deserialize', unit: time },
    { field: 'bytes', title: 'Size', unit: size },
  ]

  // Compare both payloads on one linear scale per column, always starting at zero.
  function column({ field, unit }) {
    const limit = Math.max(...rows.flatMap(row => row.samples.map(sample => sample[field])))
    const scale = units[unit]
    return samples => '<td>' + samples.map((sample, index) => {
      const value = sample[field]
      const width = (100 * value / limit).toFixed(4)
      return `<div class="measure ${patterns[index]}"><span class="sr-label">${patterns[index]} </span>` +
        `<span class="bar" aria-hidden="true" style="--width:${width}%"></span>${number.format(value / scale)}</div>`
    }).join('') + '</td>'
  }
  const columns = metrics.map(column)
  const headings = metrics.map(m => `<th scope="col">${m.title} <small>(${m.unit})</small></th>`).join('')
  const body = rows.map(row =>
    `<tr><th scope="row">${row.name} <small>${row.compression}</small></th>` +
    columns.map(render => render(row.samples)).join('') + '</tr>').join('\n')
  return `<table id="snapshot-results-${entries}"><caption>${label} per snapshot</caption>
<thead><tr><th scope="col">Serializer <small>Compression</small></th>${headings}</tr></thead>
<tbody>${body}</tbody></table>`
}

function render(csv) {
  const lookup = measurements(csv)
  const controls = workloads.map(({ entries: n, label }) =>
    `<input id="snapshot-size-${n}" name="snapshot-size" type="radio" aria-controls="snapshot-results-${n}"${n === 32 ? ' checked' : ''}>` +
    `<label for="snapshot-size-${n}">${label}</label>`).join('')
  return `<fieldset class="snapshot-benchmark">
<legend>Snapshot size</legend>
${controls}
<div class="key"><span class="repetitive">Repetitive</span><span class="random">Random</span></div>
${workloads.map(workload => table(lookup, workload)).join('\n')}
</fieldset>`
}

module.exports = {
  render,
  register() {
    this.once('contentClassified', ({ contentCatalog }) => {
      const marker = 'snapshot-benchmark::[]'
      for (const page of contentCatalog.getPages()) {
        if (!page.contents?.includes(marker)) continue
        // Every release renders its own measurements, never those of the builder checkout.
        const { component, version, module } = page.src
        const data = contentCatalog.getById({ component, version, module, family: 'attachment', relative: 'snapshot-serializers.csv' })
        if (!data) throw new Error('Missing snapshot-serializers.csv for ' + page.src.path)
        const block = '++++\n' + render(data.contents.toString()) + '\n++++'
        page.contents = Buffer.from(page.contents.toString().replace(marker, block))
      }
    })
  },
}
