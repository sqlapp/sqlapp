# Desktop project support

[Development index](README.md) · [Design principles](design-principles.md) · [Schema designer](schema-designer-spec.md) · [Desktop distribution](desktop-distribution-spec.md)

Status: stages 1 and 2 are implemented, and stage 3 without the rule editor. Updated: 2027-01-02.

Agreed with the maintainer on 2027-01-02:

- sqlapp Desktop mainly supports a Gradle project that uses sqlapp: ER diagram
  maintenance, Schema change management and test data. Transfer between databases was
  its first purpose and is no longer the main one.
- The transfer features stay, and still work without a project. They move behind the
  project work in the navigation.
- The application does not start Gradle and does not read build scripts. It relies on
  the usual folders and calls the shared commands directly.
- The work is delivered in the order of [Delivery](#delivery).

The remaining rules on this page are proposals. Names of new screens, classes and
settings are provisional.

## Purpose

A transfer is done a few times for each migration. A Schema is changed throughout
development. We therefore expect the project work to be used more often; this is an
expectation, not a measurement.

> sqlapp Desktop helps you design, change and fill the database of a Gradle project that
> uses sqlapp. It also moves data between databases, with or without a project.

The product direction of sqlapp as a whole does not change. Scheduled and CI runs stay
with `sqlapp-command` and Gradle; the application prepares, reviews and runs the same
work interactively.

### Not included

- Running any Gradle task, or editing build scripts.
- Creating a new Gradle project.
- Version control operations. The application writes files; the user commits them.
- Maintenance, health and slow query screens. Consider them separately.
- Removing or redesigning transfer screens.

## Current state

Checked in the code on 2027-01-02, before stage 1:

| Area | Today | Missing |
|---|---|---|
| Start | Three of five cards are transfers; comparison and migration plan are under **More tools** | An entry for project work |
| Project | Only the designer knows it (`DesignerProject`, package-private) | A project shared by all screens |
| Connections | `ConnectionCatalog` reads `<folder>/<name>/dataSource.*` from one folder remembered for each user | The folder of the open project |
| Comparison | Derives `src/main/sql/migration/up` from the path of the target file; passes it on by **Use saved SQL directory** | Inputs filled from the project, down SQL |
| Migration plan | Reviews and applies up and repeatable SQL | Connection and folders from the project, drift check |
| Diagnostics | `DiagnoseDdlRiskCommand`, `CheckSchemaDriftCommand` | Screens |
| Test data | `GenerateDataConfigCommand`, `GenerateDataInsertCommand` with preview | Screens |

## Project

**Open project** moves from the designer to the application. One project is open at a
time, and every screen uses it.

| Path in the project | Used for |
|---|---|
| `schemas/baseline`, `latest`, `design` | As in the [designer specification](schema-designer-spec.md#project-folder) |
| `src/main/viewpoint/viewpoint.yaml` | Viewpoints |
| `src/main/config/<name>/dataSource.*` | Connections |
| `src/main/sql/migration/up`, `down` | Versioned SQL |
| `src/main/generator` | Test data templates |
| `src/main/foreignkey` | Logical foreign keys for templates |

Rules:

- These are the folders of [`examples/gradle`](../../examples/gradle/README.md). The
  Gradle plugin has no default folders, so they are a convention, not a requirement.
- Any folder can be opened. A missing folder is shown as missing with the action that
  creates it; it is not an error. Nothing is created by opening a project.
- When a project uses other folders, the user chooses them once in **Project settings**.
  The choice is remembered for the project on that computer, as the designer already
  does for Schema files. A shared settings file in the project is a later option; see
  [Open questions](#open-questions).
- A project can have several levels (`catalog.xml`, `public.xml`). The level is chosen
  once for the project and used by all screens.
- Opening a project never connects to a database. The chosen connection is always
  visible, and every screen that writes names it in its confirmation.
- Opening a project sets its connection folder while the project is open. The folder that
  the user remembered for work without a project is not overwritten.
- Screens are filled from the project but stay editable. A value the user has changed is
  not replaced until another project is opened.
- Changing the project is refused while an operation runs. The designer asks about unsaved
  changes and closes, because it shows the project. The SQL and job editors keep their
  text, so they do not ask.
- Another project always clears the connection of the one before, so that its SQL does not
  meet the wrong database.
- A relative path in the URL of a file database is resolved from the folder in which the
  application was started. The Project screen points this out.
- The last project is offered on **Start**, not opened automatically.

### Agreement with Gradle

Settings in a build script, such as another folder, filter or SQL option, are not seen by
the application. Its result can then differ from the Gradle task. To keep this visible:

- each screen shows the files, connection and options it uses before it runs;
- from stage 2, it names the corresponding Gradle task and offers a configuration to copy, as the
  transfer screens do. The example registers some tasks itself, for example `generateData`;
  the text says so instead of claiming that the plugin provides them;
- defaults are those of the command. Where a screen differs for safety, it says so;
- both use the same commands, so equal settings give equal results.

Starting Gradle tasks from the application can be added later if this is not enough. It
needs a Gradle installation or wrapper, runs code of the project and is slow to start.

## Navigation

The top row follows the work:

| Tab | Contents |
|---|---|
| **Project** | Start screen: open project, state of the project, next steps |
| **Migrations** | Comparison, SQL draft, risk, pending migrations, apply, baseline |
| **Test data** | Templates, rules, preview, load (from stage 3) |
| **Transfer** | Direct JDBC transfer, file transfer, Access file migration |
| **Reports** | Saved reports, unchanged |
| **Tools** | SQL editor, job YAML editor, JDBC drivers, Advanced Data Job |

- The designer keeps its own window and opens from **Project** and **Migrations**.
- Without a project, **Project** offers **Open project**, the last projects, **Open a
  Schema file** and **Transfer data between databases**. A user who only wants a transfer
  reaches it with one click, as today.
- With a project, it shows the files and their state: whether a design exists, whether it
  differs from the baseline, and the number of migration and template files. This uses
  local files only. What is applied in a database is shown only after the user connects.
- A tab appears when its stage is delivered. There are no empty tabs.
- A Schema XML file on the command line still opens in the designer. A folder opens as a
  project.

## Migrations

The screen leads through one change. Each step can be used alone.

| Step | Shared part | Result |
|---|---|---|
| 1. Design | Schema designer | `schemas/design/<level>.xml`, renames |
| 2. Compare | `GenerateDiffSqlCommand` | Differences between baseline and design |
| 3. Check risk | `DiagnoseDdlRiskCommand` | Findings beside the SQL |
| 4. Save SQL | Same SQL generation | Files in `up` and, when chosen, `down` |
| 5. Plan and apply | `MigrationPlanCommand`, `MigrationCommand` | Existing review and safety checks |
| 6. Update baseline | `ExportSchemaXmlCommand` and a comparison | New `schemas/baseline/<level>.xml` |

- **SQL files** get a timestamp version and a description entered by the user. The up and
  down files share the same name. An existing file is not overwritten.
- **Down SQL** is the comparison in the other direction, with the renames reversed. It
  restores the structure but not deleted data; the screen says this. Creating it is
  offered and can be switched off.
- **Risk findings** inform. They do not prevent saving the draft.
- **Drift**: before applying, **Check drift** compares the connected database with the
  baseline by `CheckSchemaDriftCommand`. It is an offered step, not a condition. See
  [Results of checks](#results-of-checks). The application exports the metadata first and
  compares the files, so that the history tables of the migration are not reported as extra.
- **Update baseline** exports the database to `latest`, shows how it differs from the
  design, and replaces the baseline after confirmation. The history tables are left out
  unless the design or the baseline has them, because the next comparison would drop them. Differences are common, because a
  database normalizes types and defaults, so they are shown and do not block. An open
  designer follows the new baseline; see [Baseline and open designer](#baseline-and-open-designer).
- Generated SQL is a draft. The SQL editor opens it before it is applied.
- Setup and finalize directories are still reviewed but not applied by the application.

### Results of checks

A check that failed says nothing about the Schema. Risk and drift checks therefore have
separate states, shown with text and not only by color:

| State | When | Display |
|---|---|---|
| Not checked | Not run, or an input has changed since | **Not checked** |
| No findings | Completed without findings | **Checked, no findings** |
| Findings | Completed with findings | Number and list. A failed policy is marked |
| Could not check | Connection, input, configuration or internal error | **Check failed, state unknown**, with the cause |

- The commands also report a failed policy as an exception. `FailureKind.POLICY_FAILED`
  is a completed check: show the result that the exception carries. Every other kind is
  **Could not check**.
- Items that the check could not judge are counted separately. With such items the state is
  never **No findings**.
- After **Could not check**, offer **Retry**. The user can still save the draft, or go on to
  plan and apply. The confirmation to apply then says that the risk or drift is unknown.
  The same line appears when a check was not run.
- An earlier result is not shown as current after a failed retry.
- This concerns the offered checks only. The checks of the migration plan itself still
  block.

### Baseline and open designer

`DesignerDocument` reads the baseline when a design is opened and keeps the original names
from it. Without a refresh, a second change in the same window would record renames that
are already applied. After the baseline is replaced:

- The designer reads the new baseline and computes the renames again. The edited Schema,
  unsaved changes, selection and undo history stay.
- A rename is finished only when the new baseline has the new name and not the old one.
  A rename that is not in the new baseline stays open. Replacing the file alone finishes
  nothing.
- A rename made after the applied design was saved continues from the applied name. When
  `A` to `B` is applied and the table is meanwhile renamed to `C`, the new rename is `B` to
  `C`. This needs the names of the saved design that the SQL was made from.
- When the earlier name cannot be determined, show the table or column and let the user
  decide. Do not guess, and do not discard the entry.
- Undoing an applied rename gives a new rename in the other direction, because the
  database has the new name. Objects that undo brings back need their original names too.
- Finished entries are offered for removal from the rename file, as today. The file is not
  changed without the user.
- The baseline can also be replaced outside the application, for example by `mvSchemaXml`.
  Compare its fingerprint before saving renames and before **Compare…**, and refresh in
  the same way.
- When the new baseline cannot be read, say so and do not write renames until it can.

## Test data

Workbook files stay the canonical templates, so Gradle and Excel keep working with them.
The application does not replace Excel.

1. **Create templates** for selected tables, from Schema XML without a connection or from
   a database. Existing templates are kept (`SKIP`). The command default is `OVERWRITE`,
   which would lose edited rules; replacing uses `BACKUP` and is a separate choice.
2. **Edit the common rules**: number of rows, minimum and maximum, candidate values, and
   next-value and format expressions. Other fields are shown read-only with **Open in Excel**.
3. **Preview** a few rows with the diagnostics of the command. With Schema XML this needs
   no connection; rules that read lookup data from a database need one, and the preview
   says which.
4. **Load** into the chosen connection after a confirmation that names the database, the
   tables and the planned rows.

- Ranges are half-open, as [everywhere](design-principles.md#ranges-are-half-open). The
  editor labels the maximum as exclusive.
- Writing a workbook must keep the sheets, formulas and cells that the editor does not
  know. If that cannot be achieved, edit in Excel only and deliver steps 1, 3 and 4.
  Check this before building the editor.
- The number of rows is a factor for each starting row, not always the final count. Show
  the calculated count when it is known and say when it is not.
- Load order follows the command. Clearing tables before loading is not part of the first
  version.

### Interrupted load

`GenerateDataInsertCommand` commits each completed table, and within a table at the
configured batch interval. A load is not one transaction: rows stay after a failure.

- The confirmation says that a failure can leave rows behind, and that running the same
  templates again adds rows instead of replacing them.
- After a failure, show for each table: **Completed** with the number of rows,
  **Failed, rows may remain**, or **Not started**, together with the cause. Do not say that
  everything was rolled back.
- The command reports this only as log text today. Add a structured result, also available
  on failure, to the command; the screen does not parse the log. State committed rows only
  when the command knows them. Custom SQL hooks can change other tables, and some databases
  commit DDL by themselves, so the result covers the generated tables only.
- **Count rows** reads the present number of rows in the affected tables on request. It
  includes rows from before the load, so it is not shown as the loaded number.
- There is no automatic retry and no resume. Before another load, including one after a
  success, warn when tables were already loaded in this session, and explain the choices:
  clear or recreate the test database outside the load, or select only the tables that
  were not started. The failed table needs to be checked first.
- The result is kept until the next load or until the application closes, and can be saved.
  After a restart the application does not know of an earlier load; the confirmation always
  has the warning about running again.

## Structure

| Part | Location |
|---|---|
| Project folders, level, remembered choices, without Swing types | `sqlapp-swing`, new package `dev.sqlapp.swing.project`, taken from `DesignerProject` and `ProjectFiles` |
| Screens | `sqlapp-swing` |
| Comparison, risk, drift, planning, generation | `sqlapp-command`, existing commands |

- Missing behavior is added to the command, not to a screen, so that Gradle gets it too.
- Screens receive the project from the application; they do not look it up from file
  paths. The path rule in `SchemaComparisonPanel` is then removed.
- `MigrationApplication` and `MigrationStartPanel` are renamed to match their purpose. The
  module name, the package and the packaged application name stay.

## Delivery

| Stage | Contents | Done when |
|---|---|---|
| 1. Project | Shared project, **Project** screen, new tab order, connections and folders filled in, README and site texts | Opening `examples/gradle` is enough to reach designer, comparison and plan without choosing a folder again; a transfer without a project needs no additional step |
| 2. Migrations | Down SQL, risk, drift, baseline update, one screen for the steps | Two successive design changes reach a local HSQLDB database and the new baseline without leaving the application or reopening the designer |
| 3. Test data | Templates, preview, load, then the rule editor | A designed table can be filled with valid rows in a local HSQLDB database without writing configuration, and a failed load shows what remains |

The first part of stage 3 leaves the rule editor out; rules are edited in Excel, see
[Open questions](#open-questions). Decided while it was built:

- Listing templates runs none of their expressions. The number of rows is shown only for
  `iterator(n)`; before a load, `GenerateDataInsertCommand.plan()` counts the rows in the
  database. The count of a table that reads a table of the same load is not known.
- The migration history tables are not offered, because filling them breaks the migrations.
- Previews read the Schema XML by default. Reading a database is a choice on the screen.
- `sqlapp-testdata` is not packaged. Its data comes from sources under the MIT License and
  the Apache License 2.0, whose notices the distribution would have to contain. Templates
  that use `generator` therefore fail with the message of the command.
- Functions that a build adds to the evaluator, as `examples/gradle` does, are not available.

Stage 1 mostly rearranges existing screens and is useful alone. Review the order of the
remaining work after it has been used.

## Tests

- Project: complete, partial and empty folders, several levels, other folders, a folder
  that disappeared, switching with unsaved work and during an operation.
- The remembered connection folder is unchanged after a project is closed.
- Navigation: each destination is reachable with and without a project; nothing connects
  or writes when a project is opened.
- Migrations: up and down SQL with renames, existing file names, baseline replacement,
  run on HSQLDB.
- Checks: a failed policy shows its findings; connection, input and internal errors show
  **Could not check** and never **No findings**; items that cannot be judged; changed
  inputs; applying after a failed check names the unknown state.
- Baseline: two successive changes in one open designer, each with a rename, where the
  second rename file and SQL contain only the second rename; unsaved edits and undo across
  the update; a partly applied rename; `A` to `B` to `C` across the update; a baseline
  replaced outside the application or unreadable.
- Interrupted load: failure in the second of three tables, with and without commits inside
  a table; the reported states match the rows in HSQLDB; the warning before running again;
  loading only the tables that were not started.
- Test data: existing templates are kept, a workbook survives an edit, preview without a
  connection, load on HSQLDB.
- Mouse operation and layout need a manual check on a graphical desktop.

No external database is needed.

## Compatibility and documentation

- Stage 1 changes the tab order and the start screen, and renames internal classes. Gradle
  tasks, commands and file formats do not change in stage 1. Stage 3 adds a load result to
  the generator command. The main class in the README launch
  command changes; record it in [upgrading](../upgrading.md).
- Stage 1 rewrites the opening of `sqlapp-swing/README.md` and orders it by the new tabs,
  keeping existing heading anchors, which other guides link to. The root README, the site
  start pages and their translations follow.
- Describe the new purpose to users only when stage 1 is implemented.

## Open questions

- Should other folders be stored in a file in the project, so that a team shares them?
  Decide after stage 1; a file that Gradle does not read is another place that can differ.
- Is the rule editor worth building, or are templates, preview and load with Excel enough?
  Decide after the first part of stage 3 has been used.
