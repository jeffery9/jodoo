# TDD, Verification and Commit Conventions

## 1:1 Feature / BDD Mapping

`features/*.feature` are core platform specifications and
`addons/<name>/tests/features/*.feature` are addon-owned specifications. All are pure
specifications; no framework executes Gherkin directly. Each scenario has exactly one corresponding
`@Test` method: core scenarios in `test/jodoo/core/bdd/*BddTest.java` (registered in
`TestSuite.CLASSES`), addon scenarios in the owning addon's `addons/<name>/tests/java/**/*.java`
(declared in `manifest.toml` `[tests] java`). Each addon feature is declared in `[tests] features`
and each addon JS test in `[tests] js`. Addon-specific features and tests never belong in the core
`features/` or `test/` trees, and addon test classes are never registered in `TestSuite.CLASSES`.
Mirror production subsystems under `test/jodoo/core/<subsystem>/` for core unit tests.

Current baseline: 61 core + 12 addon-owned `.feature` files, 67 core `*BddTest` classes plus 14
addon-owned Java test classes, 637 core BDD `@Test` cases, 202 production sources under `src/`
plus 24 production sources under `addons/`, **1044 PASS / 0 FAIL** Java cases and **161 PASS / 0
FAIL** JavaScript tests in `./run-tests.sh`. Recompute these counts with:

```bash
echo "core_features=$(ls features/*.feature | wc -l)"
echo "addon_features=$(find addons -path '*/tests/features/*.feature' | wc -l)"
echo "core_bdd=$(grep -rh '@Test' test/jodoo/core/bdd/*BddTest.java | wc -l)"
echo "addon_test_classes=$(find addons -path '*/tests/java/*.java' | wc -l)"
echo "prod_src=$(find src -name '*.java' | wc -l)"
echo "prod_addons=$(find addons -path '*/tests' -prune -o -name '*.java' -print | wc -l)"
```

For addon tests, verify every `[tests]` declaration in `addons/<name>/manifest.toml` points to an
existing file under `addons/<name>/tests/{java,js,features}` using the required path prefix and
extension.

## Verification Gates

```bash
./run-tests.sh                                   # Compile src, addons, tests; run all cases
bash -n run-server.sh && bash -n run-tests.sh && bash -n run-js-tests.sh  # Shell syntax
for f in addons/web/static/app.js addons/web/static/sdk/*.js \
         addons/web/static/runtime/*.js addons/*/static/src/js/*.js; do
  node --check "$f" || exit 1
done
bash skills/jodoo-addon-dev-assistant/scripts/verify_addon.sh addons/<name>
```

For lifecycle or HTTP route changes, also run a real host smoke test with an isolated store:

```bash
javac -d out -cp out host/*.java
java -cp out jodoo.host.JodooServerMain --store-dir /tmp/jodoo-smoke \
  --set server.port=18710 --set server.workers=2 --set worker.enabled=false
curl -s -H 'Content-Type: application/json' \
  -d '{"action":"enable_module","module":"<name>"}' http://127.0.0.1:18710/admin
```

Stop the background server and remove the temporary store afterwards. Report exactly which
checks ran and their results; never upgrade a static check or an unexecuted smoke test into a
runtime claim.

For safety-critical invariants (ACL boundaries, workflow state machines, lifecycle withdrawal,
idempotency, concurrency/lease protocols), formal proof practice is encouraged alongside BDD/TDD:
state the invariant and assumptions precisely, keep any pure proof model under `artifacts/` using
the existing Lean/Lake precedent, report the actual build/axiom audit results, and list out-of-scope
or unverified properties. Model proofs do not prove production Java conformance and never replace
`./run-tests.sh`; never introduce a runtime dependency for proof tooling.

## Documentation Synchronization

Update these files whenever behavior or counts change:

- `AGENTS.md` — core invariants, subsystem table, dependency direction, test plan counts.
- `README.md` — baseline line, directory table, implemented capabilities.
- `docs/README.md` — document index and reading paths.
- `docs/PROJECT-ADDON.md`, `docs/MODULE-LIFECYCLE.md`, `docs/WEB-ADDON.md` — addon, lifecycle,
  and webclient semantics.

All documentation is in English, with no numeric numbering in headings or lists. Validate
relative links and scan for stale counts before finishing.

## Commit Conventions

Use English Conventional Commits with a capitalized short subject and no numeric numbering:
`feat: ...`, `fix: ...`, `refactor: ...`, `test: ...`, `docs: ...`, `deploy: ...`.
Split changes into dependency-closed logical units so each commit compiles:

1. Interdependent core / backend web / host / build changes.
2. Each addon package (`addons/web`, `addons/project`, ...), including its `tests/features`,
   `tests/java`, `tests/js`, and `manifest.toml` `[tests]` declarations.
3. Documentation and counts.

Verify `./run-tests.sh` at the final commit and confirm `git status` reflects only intended
changes. Leave commits to the user unless explicitly asked to commit.
