# Publish Banda to Elide Cloud

This optional workflow stages licensed Cloud downloads. Public [Banda releases](https://github.com/elide-dev/banda/releases) carry the end-user binaries, checksums and notices. Use the [source build](../../integration/native/README.md) for local development. Keep symbols and build reports out of public assets.

1. Compute `shasum -a 256 SHA256SUMS` from the verified final release directory.
   Review and commit the lowercase digest alone in `tools/banda/pins/<tag>` on
   main before publication. This anchors the assets independently of editable
   GitHub release attachments. Never change an existing pin to reuse a version.
2. Publish the TruffleStar release with its four raw binaries and `SHA256SUMS`.
   The publish event runs the private R2 workflow. To retry or backfill, run
   `gh workflow run publish-banda-r2.yml --ref main -f release_tag=v9.3.3-trufflestar.3`.
3. The workflow conditionally creates objects, verifies each by downloading it,
   then activates each approved manifest. A different approval for the same
   platform and version fails. Inspect any conflict before retrying.
4. Verify the licensed Software view, fresh downloads and negative access cases
   using the Cloud runbook in the Cloud repository.

The protected `licensed-bundles` environment allows main and release tags.
Use the organization `CLOUDFLARE_ACCOUNT_ID` and separate bucket-scoped R2
Object Read & Write credentials. Set `BANDA_BUNDLES_R2_ACCESS_KEY_ID` and
`BANDA_BUNDLES_R2_SECRET_ACCESS_KEY` for `elide-licensed-bundles`, and
`BANDA_APPROVAL_R2_ACCESS_KEY_ID` and `BANDA_APPROVAL_R2_SECRET_ACCESS_KEY`
for `elide-banda-release-approvals`. Neither bucket should have a public URL.

To test locally with Python 3.11 or later, run
`python3 -m unittest discover -s tools/banda` and
`python3 tools/banda/stage.py <tag> <release-directory> <new-directory>`.
The JSON result maps artifact IDs to content-addressed manifests.
