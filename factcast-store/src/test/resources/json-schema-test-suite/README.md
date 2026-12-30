# JSON Schema Test Suite (draft-04, draft-06, draft-07)

Copied from https://github.com/json-schema-org/JSON-Schema-Test-Suite at commit 361620ecf18b71883f8522cb4c7e95e3e0adcdce
(MIT licence, see LICENSE). `refRemote.json` is left out because it needs a local HTTP server. Some other schemas that
refer to external documents are ignored by `OfficialTestSuite`.

Used by `EveritComparisonTest` to verify that every validation strategy gives the same results as
everit-json-schema, whether or not these are the ones the suite expects.
