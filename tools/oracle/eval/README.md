# Go evaluator fixtures

Run `tools/oracle/eval/check` from the repository root. It tests the inventory
reader, builds the guest runner and runs the reviewed subset in both interpreters.
The pinned Go module contributes all 94 chunks, including the empty chunk after
the final separator in `json.star`. The reader verifies each source digest against
`tools/corpus/baseline.tsv` and uses the same one-based chunk IDs.

`inventory.tsv` records each fixture's required host modules and helpers, upstream
dialect options and expected Go error pattern from the inline `###` annotation.
A dash means the whole chunk should finish successfully. Failures caught by
`assert.fails` count as host requirements. The guest column gives the reviewed
outcome as `ok`, an exact quoted runtime diagnostic, or `skip` with a reason.
Both interpreters must report any expected error on the annotated line within
the chunk. Each skipped ID and reason appears in the check output.

The current subset covers 11 successes and 24 expected errors. The two small
assertion hosts support equality for the acyclic, matching operand types in
these fixtures and truth checks on booleans. They count every assertion and
require equal totals. They cannot run callbacks such as `assert.fails`.
The guest gets a fresh context and the Go interpreter gets a fresh thread for
each unmodified source chunk. Both have a 10,000-step limit using their own
step counters. The guest JVM also has a 256 MiB heap limit.

When expanding coverage, review the whole source and any host assumptions,
update the affected rows and adjust the coverage test. A failed assertion,
wrong diagnostic, skipped execution or changed source must be investigated
using the printed fixture ID.
