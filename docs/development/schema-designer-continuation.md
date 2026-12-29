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

## Code map

The designer is in `sqlapp-swing/src/main/java/dev/sqlapp/swing/designer/`.

| Class | Responsibility |
|---|---|
| `SchemaDesigner` | Window; its `Comparison` interface opens the comparison screen |
| `DesignerPanel` | Toolbar, saving, questions to the user |
| `DesignerPrompts` | All dialogs, as an interface so that tests can answer |
| `DesignerDocument` | One open file with its layout, viewpoints and renames |
| `SchemaEditor` | Every change to the model, with undo and redo. Refused changes are `IllegalArgumentException` |
| `DesignerRenames` | Baseline name of each table and column object; the renames are computed from it when saving |
| `DiagramModel`, `DiagramCanvas` | Layout, drawing and mouse input |
| `TablePropertiesPanel`, `ForeignKeyPanel` | Forms |
| `SaveReview`, `DesignerFiles`, `LayoutFile`, `DesignerProject` | First save review, atomic writes, layout file, project folders |

`SchemaComparisonService` and `SchemaComparisonPanel` are one package above. They use
`GenerateDiffSqlCommand`; `RenamesFile` in `sqlapp-command` reads and writes declarations.
`MigrationApplication` connects the screens.

## Open tasks

Do them in this order. Tasks 1 and 2 wait for the named-type references, which somebody
else is implementing. Check the status line of that specification and the log first. Until
it is finished, do not change `Column`, `AbstractColumn`, `SchemaUtils`,
`NamedReferenceRenames`, the diff or the SQL generation in `sqlapp-core`; ask the user when
the designer needs a fix there.

### 1. After delivery A: types that refer to a Type or Domain

- `SchemaEditor.setType` and its undo store the properties in `TYPE_PROPERTIES`. Add what A
  adds to a column, otherwise undo loses the reference.
- Show the referenced name as the type in `TablePropertiesPanel` and in the diagram.
- Decide what happens when the user replaces such a type by a plain one.
- Test: change, undo, redo, save and reopen a column with a Domain and with a Type.

### 2. After delivery B: hand-over to the migration

B changes `GenerateDiffSqlCommand` to generate SQL for a whole selection at once.

- Run the comparison and designer tests again with B, before changing anything.
- Lead from the comparison result to the Schema migration plan. It works on the saved SQL
  files; **Use saved SQL directory** already exists, so first see what is still missing.
- Let `generateDesignDiffSql` in `examples/gradle/build.gradle.kts` use the rename file when
  it exists. Check first that the pinned `sqlappVersion` has `renameDetection` and
  `renamesFile`; an unknown property breaks the build script.
- Done when a table and a column renamed in a Catalog file reach the migration SQL as
  renames. Check it from the designer to the plan, and run the SQL only in an in-memory HSQLDB.
- Then update the specification status, the README, both example READMEs and, when it
  changes, `docs/gradle-plugin/column-renames.md` with its Japanese translation.

### 3. Stage 4

Indexes, unique and check constraints, viewpoint editing. The user has not decided the scope;
ask before starting.

### Not verified

- macOS and Linux, and use by hand with a real mouse. On Windows the real application was
  driven by a script: rename a table, save, record, compare. The draft was one
  `ALTER TABLE ... RENAME`.
- The combination with the unfinished named-type changes.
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
