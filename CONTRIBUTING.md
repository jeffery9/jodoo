# Contributing to jodoo

jodoo is a clean-room, pure-JDK Odoo-compatible server. All contributions are
licensed under AGPL-3.0 (see [LICENSE](./LICENSE)).

## Contributor License Agreement (CLA)

All code contributors must sign [CLA.md](./CLA.md) before their pull request can
be merged. Signing is done per commit with Git's sign-off trailer:

```bash
git commit -s -m "feat: Short English description"
```

This appends `Signed-off-by: Your Name <your.email@example.com>` to the commit
message. The CI `cla` job checks **every commit** in the pull request for a valid
sign-off whose email matches the commit author's email (`git config user.email`).
The founder and core maintainers listed in `.github/MAINTAINERS` are exempt;
all other contributors must sign off. Amend or rebase commits to add missing
sign-offs:

```bash
git rebase --signoff origin/dev
```

Do not edit or forge someone else's `Signed-off-by` line.

## Development gates

1. Write the behaviour as Gherkin scenarios in `features/*.feature`, then Java
   test cases registered in `TestSuite.CLASSES` (TDD red -> green -> refactor).
2. Run the full verification suite before opening a pull request:

   ```bash
   ./run-tests.sh
   ```

   This compiles `src`, `addons`, and `host`, generates the WASM kernel, runs all
   Java BDD/unit cases and the Node.js SDK tests under `test/js/`.
3. Keep code, comments, commit messages, and documentation in English.
4. Keep production code pure JDK (zero third-party runtime dependencies) and
   preserve the core invariants in `AGENTS.md` §3.
5. CI runs on every push and pull request (`/.github/workflows/ci.yml`); both the
   `test` and `cla` jobs must pass.
