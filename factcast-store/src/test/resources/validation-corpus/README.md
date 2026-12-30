# Validation Corpus

Representative fact schemas, laid out like a schema registry source folder
(`<ns>/<type>/<version>/schema.json` and `examples/*.json`). `invalid-examples/*.json` hold facts
that must fail validation.

Used by `EveritComparisonTest` (every validation strategy must agree with everit) and by
`JsonSchemaEngineBenchmark`. Both can also run against a real registry source folder, see the
Javadoc of those classes.
