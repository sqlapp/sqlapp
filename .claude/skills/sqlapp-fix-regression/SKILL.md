---
name: sqlapp-fix-regression
description: Investigate and fix a reported sqlapp defect or failing test with a focused reproduction and regression test. Use for incorrect behavior, exceptions or build/test failures; a review-only request must remain read-only and a broad dialect audit uses sqlapp-dialect-review.
metadata:
  internal: true
---

# Reproduce and fix a sqlapp regression

Start with root and nearest module `AGENTS.md`, the current worktree diff and
`docs/development/ai-guide.md`. Read `docs/development/design-principles.md` before
changing behavior. Keep unrelated edits intact, including in a failing file.

## Establish what fails

Identify input, expected observable result, actual result, affected entry point
and environment. Distinguish a confirmed reproduction from a source-based
hypothesis. Ask for missing evidence only when local code, tests and supplied
logs cannot resolve it; continue independent investigation meanwhile.

Read the implementation and nearest tests together. Trace the failure to the
owning layer: model/converters/JDBC in core, vendor SQL in the dialect, command
validation and I/O in command, task forwarding in the plugin, rendering in ELK.
Search callers and subclasses before changing shared behavior.

For converter reports, consult the agreed conversion policy before treating
fraction truncation, permissive conversion or JVM-zone handling as a defect.
For version issues, resolve the actual dialect and inspect both sides of the
version boundary. Use `sqlapp-dialect-review` only if a broader review is requested.

## Make the regression observable

Prefer a minimal test in the owning module that fails because of the reported
behavior. Assert returned values, model structure, SQL, side effects or errors;
avoid a test that merely repeats the new implementation. Include the relevant
boundary or invalid-input case rather than growing an unrelated test matrix.

Run the test before the fix when practical and record the actual failure. If the
original failure cannot be reproduced, state why; do not claim a red/green result.
Review-only tasks may use existing checks or temporary probes but must not edit
tracked code or tests.

## Fix at the narrowest shared cause

Keep command behavior out of task classes and vendor workarounds out of shared
core. When the correction changes public names, formats or defaults, update all
affected callers and report the incompatible change under the pre-1.0 policy.
Do not weaken an assertion or swallow an exception merely to make a test pass.

Run a focused test from the repository root, substituting the actual module and
class after inspecting its test setup:

```powershell
.\gradlew.bat :sqlapp-core:test --tests 'dev.sqlapp.data.schemas.TableTest'
```

Then expand to the changed module and directly affected consumers. Check
`docs/development/build-and-test.md` and module build files before execution:
`sqlapp-core-dialect-test:test` deliberately includes only database-free dialect
tests; other test sources can connect to a local database. Do not enable excluded
tests or access an external database without authorization.

Separate compilation failures, fixture/environment failures and assertion
failures. Attribute a failure to this change only with evidence; do not repair
unrelated dirty files or change dependency versions/local settings to bypass it.

Update public behavior documentation when needed, using `sqlapp-docs-sync` for
translations. Report cause, fix, affected modules and API impact, exact checks
and results, database access, and unresolved reproduction or coverage limits.
