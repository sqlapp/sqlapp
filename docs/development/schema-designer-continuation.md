# Schema designer continuation

[Development index](README.md) · [Specification](schema-designer-spec.md)

Hand-over for the person or AI agent that continues the Schema designer of sqlapp Desktop.
State of commit `22392f733` on `develop`, 2026-12-29. Check it against the code and
`git log` first: other work continues in the same repository.

## Read first

1. `AGENTS.md` and the `AGENTS.md` of the module you change
2. [Design principles](design-principles.md)
3. [Schema designer specification](schema-designer-spec.md), which holds the agreed rules
4. "Schema designer" and "Schema comparison" in the [sqlapp-swing README](../../sqlapp-swing/README.md)
5. [Named-type references](named-type-references-spec.md) before task 1 or 2

## Done

| Commit | Contents |
|---|---|
| `1fce991fa` | Stage 1: view, layout file, projects, viewpoints |
| `a56c75695` | Core fixes that editing needed: column insertion, primary key replacement, `displayName` |
| `4206e2f7b` | Stage 2: edit and save |
| `22392f733` | Stage 3, first part: rename file, comparison with renames, Catalog files and row data |
| `c69885897` | Stage 3, second part: Type/Domain reference display, replacement and undo; migration plan hand-over (`src/main/sql/migration/up` default for SQL drafts); `examples/gradle` `generateDesignDiffSql` rename-file integration; HSQLDB end-to-end rename test |
| *(uncommitted)* | Stage 4: indexes, unique constraints, check constraints and project viewpoint editing |

## Code map

The designer is in `sqlapp-swing/src/main/java/dev/sqlapp/swing/designer/`.

| Class | Responsibility |
|---|---|
| `SchemaDesigner` | Window; its `Comparison` interface opens the comparison screen |
| `DesignerPanel` | Toolbar, saving, questions to the user |
| `DesignerPrompts` | All dialogs, as an interface so that tests can answer |
| `DesignerDocument` | One open file with its layout, viewpoints and renames |
| `SchemaEditor` | Every change to the model, with undo and redo. Refused changes are `IllegalArgumentException` |
| `DesignerRenames` | Baseline name of each table and column object; the renames are computed from it when saving. `rebase` continues from a replaced baseline |
| `SavedNames` | Names that each object had in the saved designs, to find it in a new baseline |
| `DiagramModel`, `DiagramCanvas` | Layout, drawing and mouse input |
| `TablePropertiesPanel`, `ForeignKeyPanel` | Forms |
| `SaveReview`, `DesignerFiles`, `LayoutFile`, `SqlappProject` (package `dev.sqlapp.swing.project`) | First save review, atomic writes, layout file, project folders |

`SchemaComparisonService` and `SchemaComparisonPanel` are one package above. They use
`GenerateDiffSqlCommand`; `RenamesFile` in `sqlapp-command` reads and writes declarations.
`DesktopApplication` connects the screens.

## Open tasks

All planned implementation stages (1 through 4) are done. Only manual desktop checks remain.

### Not verified

- macOS and Linux, and use by hand with a real mouse. On Windows the real application was
  driven by a script: rename a table, save, record, compare. The draft was one
  `ALTER TABLE ... RENAME`.
- macOS and Linux packages: see the [desktop distribution specification](desktop-distribution-spec.md).

## Decisions of the user

- Swing, not JavaFX, in the existing application, called "sqlapp Desktop". It must not be
  limited to Windows; on macOS only Apple Silicon.
- Usability comes before strictness: judge a feature by how it is really used.
- The layout file is stored beside the Schema XML and committed.
- The Gradle folder layout is the normal case, not a requirement.
- There are no external users yet. Incompatible changes are fine, but report them and record
  them in [upgrading](../upgrading.md).
- Commit and push only when the user asks. Answer the user in Japanese.

## Working in this checkout

- The user and other sessions edit, stage, build and commit here at the same time. Commit only
  your own changes; do not stage everything, stash, reset or stop their processes. When you
  started, uncommitted files of others may already be there.
- `sqlapp-core` in the checkout may not compile while others work on it. Test in a separate
  clone at `HEAD` with only your files copied into it.
- Working files have CRLF. Git Bash `sed -i` changes them to LF; use another editor and
  check `git diff --stat`.
- Memory is short: parallel builds crashed the Gradle daemon. This worked:

  ```shell
  ./gradlew "-Dorg.gradle.jvmargs=-Xmx1g -Dfile.encoding=UTF-8" :sqlapp-swing:test --max-workers=2
  ```

- Read the result from Gradle's exit code. A pipe or a following command hides a failure, and
  the XML reports of an earlier run stay when compilation fails.
- Do not use an external database without the user's permission.

Last results, for `22392f733`: `sqlapp-swing` 722 tests, no failures (about 140 seconds);
`sqlapp-command` 1688 tests, 38 skipped, no failures.

Check the documentation with `python -B scripts/check_documentation.py`. For translated pages
follow `.agents/skills/sqlapp-docs-sync/SKILL.md`. This page and the designer specification
have no translation.

Delete this page and its link when the open tasks are finished.
