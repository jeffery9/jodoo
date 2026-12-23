# TDD, Verification and Commit Conventions

## 1:1 Feature / BDD Mapping

`features/*.feature` are pure specifications; no framework executes Gherkin directly. Each
scenario has exactly one corresponding `@Test` method in `test/jodoo/core/bdd/*BddTest.java`
with the same `@Test("Given ...; when ...; then ...")` description. Register new BDD test
classes in `test/jodoo/core/test/TestSuite.java`. Mirror production subsystems under
`test/jodoo/core/<subsystem>/` for unit tests.

Current baseline: 25 `.feature` files, 25 `*BddTest` classes, 286 BDD `@Test` cases,
101 production classes, **597 PASS / 0 FAIL** Java cases and **46 PASS / 0 FAIL** JavaScript
tests in `./run-tests.sh`. Recompute these counts with:

```bash
echo "features=$(ls features/*.feature | wc -l)"
echo "bdd=$(grep -rh '@Test(' test/jodoo/core/bdd/*BddTest.java | wc -l)"
echo "prod=$(find src -name '*.java' | wc -l)"
echo "js=$(grep -h '^test(' test/js/*.test.js | wc -l)"
```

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

## Documentation Synchronization

Update these files whenever behavior or counts change:

- `AGENTS.md` — core invariants, subsystem table, dependency direction, test plan counts.
- `README.md` — baseline line, directory table, implemented capabilities.
- `docs/README.md` — document index and reading paths.
- `docs/TODO-ADDON.md`, `docs/MODULE-LIFECYCLE.md`, `docs/WEB-ADDON.md` — addon, lifecycle,
  and webclient semantics.

All documentation is in English, with no numeric numbering in headings or lists. Validate
relative links and scan for stale counts before finishing.

## Commit Conventions

Use English Conventional Commits with a capitalized short subject and no numeric numbering:
`feat: ...`, `fix: ...`, `refactor: ...`, `test: ...`, `docs: ...`, `deploy: ...`.
Split changes into dependency-closed logical units so each commit compiles:

1. Interdependent core / backend web / host / build changes.
2. Each addon package (`addons/web`, `addons/todo`, ...).
3. Feature specifications and BDD / unit tests.
4. Documentation and counts.

Verify `./run-tests.sh` at the final commit and confirm `git status` reflects only intended
changes. Leave commits to the user unless explicitly asked to commit.
