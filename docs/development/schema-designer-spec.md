# Schema designer

[Development index](README.md) · [Design principles](design-principles.md) · [Schema viewpoints](../schema/viewpoints.md) · [Desktop project support](desktop-project-support-spec.md)

Status: stages 1 (view), 2 (edit), 3 (connect, including Type/Domain references and
hand-over to the migration plan) and 4 (indexes, unique and check constraints, viewpoint
editing) are implemented. Updated: 2026-12-29.
Working notes and remaining manual checks: [continuation](schema-designer-continuation.md).

Agreed with the maintainer on 2026-12-28:

- The designer is a desktop application and part of the existing Swing application.
- The layout file is stored beside the Schema XML and is normally committed to version
  control.
- The application is called "sqlapp Desktop".
- Stage 2 includes creating a new, empty Schema.
- [Declared table renames](table-renames-spec.md) are provided before stage 3.
- The normal working folder is a Gradle project folder; see
  [Project folder](#project-folder).
- The application must not stay limited to Windows; see
  [desktop distribution](desktop-distribution-spec.md).

The remaining rules on this page are proposals. Names of new classes, files and
options are provisional.

## Purpose

Open a Schema XML file as an ER diagram, change tables, columns and relationships
graphically, and save the result as Schema XML. Schema XML remains the canonical
file. The diagram is a view of the shared Schema model, not a second model.

The common workflow is:

1. Open a Schema XML file, or capture one from a database with the existing screen.
2. Edit the diagram and review the changes.
3. Save the Schema XML.
4. Continue with the existing Schema comparison or Schema migration plan screen.

The designer never changes a database. Applying a change stays with the migration
plan and versioned migrations, which already have review and safety checks.

### Not included

- Direct DDL execution from the diagram.
- Browser use or simultaneous editing by several people.
- Graphical editing of views, routines, triggers, partitions or storage settings.
  They stay in the model and are written back.
- Preserving the text formatting of the original XML file.

## Why the existing Swing application

| Option | Assessment |
|---|---|
| Screen in `sqlapp-swing` | Chosen. The model, dialects, comparison, planning and Windows packaging are in one process. The canvas must be written |
| Local web server and JavaScript | Can reuse the SVG viewer, but needs a server, an editing API and a front end. Reconsider if browser use becomes a requirement |
| Editing inside generated HTML | Rejected. Schema XML reading and writing would be duplicated in JavaScript |
| VS Code extension | The work of the web option plus an extension to maintain |
| Conversion to and from another diagram format | Rejected for editing, because dialect-specific metadata is lost |

A separate application would bundle the dialects, drivers and connection settings a
second time and break the path from capture to migration. Reconsider it only when a
lightweight designer without the migration features is to be distributed.

## Structure

| Part | Location | Responsibility |
|---|---|---|
| Window and canvas | `sqlapp-swing`, package `dev.sqlapp.swing.designer` | Java2D drawing, selection, dialogs |
| Editing operations | Same package, without Swing types | Changes, checks, undo; testable without a display |
| Automatic layout | `sqlapp-elk-svg` | Table sizes and positions from ELK, shared with SVG output |
| Model, XML and SQL | `sqlapp-core` | Existing behavior; fix defects here, not in the designer |

- `sqlapp-swing` has a direct dependency on `sqlapp-elk-svg`. Before stage 1 it reached
  that module only at run time through `sqlapp-command`.
- The canvas does not display the generated SVG. `TableSvgCreator` writes tables as
  HTML inside `foreignObject`, which is intended for browsers.
- `TableSvgCreator.layout` and `measure` return sizes and positions without SVG. The
  SVG output does not change.
- The layout for the designer does not reserve space for the routes of the relations,
  because the designer draws them itself. A column of tables that is far higher than a
  screen is divided into several.
- Some helpers of `sqlapp-swing` are package-private. Widen only those that the
  designer uses.

### Window

The designer opens in its own window, started from the Start screen and from Tools.
The Tools screen already has tabs on its left side, which leaves too little width for
a diagram, and a separate window can be read beside the comparison.

- A command-line argument opens a given Schema XML file directly in the designer.
- Closing the application asks about unsaved designer changes as it does for the
  SQL and job editors.
- The main window title changes from "sqlapp — RDB transfer" to "sqlapp Desktop",
  because the application is no longer only for transfer.
- Shortcuts use the menu key of the system, and quitting on macOS runs the same checks
  as closing the window.

## Project folder

The designer assumes the folders of a Gradle project that uses sqlapp, as in
[`examples/gradle`](../../examples/gradle/README.md). The Gradle plugin itself has no
default folders, so this is a convention and not a requirement.

| Path in the project | Contents | Designer |
|---|---|---|
| `schemas/baseline/<level>.xml` | Reviewed current Schema | Reads it as the baseline |
| `schemas/latest/<level>.xml` | Database export; ignored by Git and overwritten | Reads it only |
| `schemas/design/<level>.xml` | Schema being designed | **New.** Default file to save |
| `schemas/design/<level>.layout.yaml` | Table positions | New |
| `schemas/design/<level>.renames.yaml` | Table and column renames since the baseline | New |
| `src/main/viewpoint/viewpoint.yaml` | Viewpoints | Reads it; edits in stage 4 |
| `src/main/config/<name>/` | Connection settings | Existing connection folder convention |
| `src/main/sql/migration/up`, `down` | Versioned SQL | Not written by the designer |

- **Open project** takes the project folder. It opens the design file, or offers to
  create it from the baseline, from the latest export or as a new Schema.
- Saving a design in `latest` would lose it on the next export, and saving it in
  `baseline` would lose the state to compare with. Both need confirmation.
- The migration SQL comes from the difference between `baseline` and `design`. After it
  has been applied and exported, the existing promotion step updates the baseline. The
  rename file is then finished: its entries are reported as already applied, and the
  designer offers to remove them.
- Build scripts are not run or parsed. When a project uses other folders, the user
  chooses the files once, and the choice is remembered for the project on that computer.
- The root of a file can be a Catalog or a single Schema. The example project exports a
  Catalog. The designer opens both and writes back the same root.
- **Open file** still opens a single Schema XML file without a project. The layout and
  rename files are then stored beside it.
- Opening a project does not start Gradle and does not need Gradle to be installed.

Add the `design` folder to the example project, with a `generateDiffSql` configuration
from `baseline` to `design`.

## Editing

The diagram is for selecting, moving and connecting tables. Details are edited in a
property panel with a column grid, because typing types and lengths into a diagram is
slow.

| Object | Operations in the first editing release |
|---|---|
| Table | Add, rename, delete, logical name, remarks |
| Column | Add, rename, delete, reorder, type, length, scale, nullability, default, logical name, remarks |
| Primary key | Set and change columns |
| Foreign key | Draw between tables, choose column pairs, update and delete rules, physical or logical, delete |

A new Schema asks for its name and target database product and version. The product
decides the offered data types and is recorded in the Schema XML. It can be left out,
with the shared types only.

Rules:

- **Rename** uses the model's `setName`. It already updates foreign keys, keys,
  indexes and other named references. SQL text in views, routines and check
  expressions is not rewritten; the designer says so when such objects exist.
- **Files that name a renamed table** are not part of the model. A viewpoint that still
  has the old name fails to resolve. Offer to update the viewpoint file of the project
  together with the Schema. For logical foreign key, dictionary and generator files,
  tell the user to check them.
- **Names** are checked for duplicates by the designer, with the case rule of the
  model. The model accepts two tables with the same name. Names that differ only in case
  are allowed and listed by **Check**.
- **Delete** lists the foreign keys, indexes and constraints that use the object and
  removes them together after confirmation. The model does not do this: removing a
  referenced table leaves the foreign key pointing to a missing table, and removing the
  only column of a primary key leaves an empty key.
- **Reorder columns** changes the Schema XML and the diagram. The diff may produce no SQL
  for it: a check with HSQLDB produced none. Say that an existing table may keep its
  order.
- **Draw a foreign key** proposes the referenced primary key and columns with matching
  names. A type mismatch is a warning, not a refusal. When no column fits, the designer
  creates one with the type of the referenced column.
- **Logical foreign keys** (`virtual` in the model) are shown with a different line. They
  document a relationship and produce no constraint SQL. A new foreign key is physical
  unless the user chooses otherwise.
- **Data types** are offered for the dialect recorded in the Schema. Other type names
  may be entered. Without a dialect, offer the shared types. Schema XML does not store
  the length of an unknown type, so it is written in the type name, such as `T(10)`.
- **Row data** in the Schema XML follows its columns. A type change that cannot convert
  the values is rejected.
- **Not supported yet:** deleting a table that is partitioned or inherited from, and
  deleting a column that is a partition key or belongs to a period.
- **Invalid input** that cannot be represented is rejected at once. Incomplete work,
  such as a table without a primary key, is allowed and reported.
- **Undo and redo** cover model changes and table moves. A rename and every reference
  it changes are one step.

Record operations for undo. Copies of the whole model made by `clone()` were the first
idea, but [the measurement](#measurements-of-stage-1) shows that they are too slow and
too large. A step records each change together with its opposite, so it needs no copy of
a table. Only the row values of a removed or converted column are kept. The history has
200 steps.

## Large schemas

- Pan, zoom, fit, search and jump to a table.
- Show key columns only, or all columns; physical or logical names.
- Show only the tables of a [viewpoint](../schema/viewpoints.md), using the existing
  file. Foreign keys to tables outside the selection are marked on the table.
- Run loading and automatic layout outside the event thread, with cancellation.
- Tables that already have a position do not move when another table is added.
- ELK arranges a whole diagram. Use it for the first layout and for an explicit
  **Arrange all**, which can be undone. The designer itself places a new table in free
  space near its related tables.
- After a table is moved, the ELK routes no longer fit. The designer draws the lines
  from the current positions with a simple route of its own. Lines may cross tables in
  the first version.

## Layout file

Positions are stored beside the Schema XML, for example `catalog.xml` and
`catalog.layout.yaml`. They are not part of Schema XML, because a new export from the
database would remove them, and moving a table would look like a Schema change. Commit
the file together with the Schema XML, so that reviewers see the same diagram.

```yaml
formatVersion: 1
tables:
  - schema: PUBLIC
    name: CUSTOMERS
    x: 120
    y: 80
```

- The file is optional. Without it, the layout is automatic.
- Tables are identified by catalog, schema and name. A rename in the designer also
  renames the entry.
- A table without an entry is placed automatically. An entry without a table is
  ignored and kept, so that a temporarily smaller export does not lose positions.
- An unreadable layout file is reported and the diagram opens with automatic layout.
  The file is not overwritten without confirmation.
- Write entries in a stable order so that version control shows small differences.
- The first version stores one layout for each Schema file. Positions for each
  viewpoint can be added later.

## Saving

Schema XML is written from the model, not patched as text. A check with the current
classes on 2026-12-28 showed:

| Item | Result |
|---|---|
| Comments and unknown attributes | Lost |
| Order of object privileges in the sample `catalog.xml` | Changed by the first write |
| Second write of the same sample | Identical to the first |

This was one sample, not a guarantee for every dialect. Therefore:

- When the file contains comments, or attributes that the model does not read, warn
  before the first save. Do not refuse. The reader ignores unknown attributes without a
  message, so find them by comparing the elements and attributes of the original XML
  with those of the XML written from the unchanged model.
- Show the difference between the file and the new content before the first save.
  Mark differences that come only from rewriting separately from the user's changes.
- Write to a temporary file and replace the original only after success.
- When the file has changed on disk since it was opened, ask before replacing it.
- Schema XML with credentials is rejected on loading, as it is elsewhere. The designer
  does not offer to include them.

## Handing changes to migration

The schema diff treats a rename as DROP and ADD unless it is declared; see
[column rename declarations](../gradle-plugin/column-renames.md). The designer knows
which tables and columns were renamed, so it offers to write the declaration file.

A design takes several sessions, so the rename file is also the record of earlier
renames. Read it when the design is opened, continue from it, and write it together
with the Schema. When it does not fit the baseline and the design, show the entries and
let the user correct them; do not discard them.

- Combine repeated renames: `A` to `B` to `C` becomes `A` to `C`; `A` to `B` to `A`
  disappears.
- Leave out tables and columns that are not in the baseline, whenever they were added.
- Compare with the Schema as it was when the baseline was chosen, not at the last
  save. In a project it is the file in `schemas/baseline`; for a
  single file it is the content as opened, unless the user selects another one.
- Swaps are not supported by the declarations. Report them and explain the temporary
  name.
- Table renames are written in the same way, as described in
  [table rename declarations](table-renames-spec.md), which must be implemented first.
  A column declaration uses the table name of the baseline.
- For a dialect that cannot rename a table, say so before the declaration is written.

The schema comparison supports this step:

- it takes a declaration file and then uses `EXPLICIT` rename detection. The migration plan
  works on the SQL files that result from it;
- it reads two Catalogs or two single Schemas;
- it says when the files have row data, and offers to compare without the rows.

## Delivery

| Stage | Contents | Done when |
|---|---|---|
| 1. View | Open a project or file, automatic layout, pan, zoom, search, viewpoint, move, layout file | A Schema of several hundred tables is usable |
| 2. Edit | New Schema, tables, columns, primary and foreign keys, undo, checks, save | A change survives save and reopen, and gives the expected diff |
| 3. Connect | Table and column rename declarations, hand-over to comparison and migration plan | Table and column renames in a Catalog file reach the migration SQL as renames |
| 4. Extend | Indexes, unique and check constraints, viewpoint editing | Decided after use of stage 2 |

Stage 1 is useful alone and measures the two main unknowns: drawing speed and the
memory needed for undo.

Moved from stage 1 to stage 2, because they have no use without editing: creating a new
Schema from **Open project**, remembering other file locations for a project, and the
`design` folder of the example project.

### Measurements of stage 1

Measured on 2026-12-29 on one Windows 11 computer with Java 25 and generated Schemas:
20 columns for each table, up to two foreign keys, 5% of the tables referenced by most
others. Drawing is the best of 15 runs into an image of 1600 x 1000 pixels. These are
single measurements for orientation, not limits.

| Tables | Automatic layout | Drawing, whole diagram | Drawing, 45% to 100% zoom | `clone()` of the Schema |
|---|---|---|---|---|
| 200 | 0.4 s | 23 ms | 3 ms | 0.4 s, 8 MB |
| 500 | 1.3 s | 63 ms | 8 ms | 0.9 s, 17 MB |
| 1,000 | 3.2 s | 123 ms | 8 ms | 2.5 s, 41 MB |

- Several hundred tables are usable. At 1,000 tables, moving the view of the whole
  diagram is noticeably slower; a viewpoint or a higher zoom avoids it.
- Drawing at 45% to 100% and `clone()` were measured before the layout became more
  compact. More tables are visible at the same zoom since then.
- With the spacing of the SVG output, 500 tables needed an area of about
  180,000 x 146,000 pixels, 0.2% of it covered by tables. With the layout for the designer
  it is about 14,000 x 7,000 pixels, 62% covered.
- One `clone()` for each edit would block the window for about a second with 500 tables,
  and a history of 100 steps would need more than 1 GB. The time for a Schema with 20,000
  rows was 0.6 s; its memory was not measured reliably.

## Tests

- Editing operations: rename, delete with dependants, composite and self-referencing
  foreign keys, logical foreign keys, several schemas, duplicate names, undo to an
  identical model.
- Save and reopen: no unintended difference, objects that the designer cannot edit
  included.
- Layout file: missing, unreadable, additional and missing tables, rename.
- Rename declarations: chains, reverted renames, new columns, swaps, and all of these
  across two sessions.
- Hand-over with a Catalog and with a Schema root.
- Layout calculation: structural checks without exact coordinates, as required by
  `sqlapp-elk-svg/AGENTS.md`.
- Existing SVG structure tests stay unchanged.
- Drawing and mouse operation need a manual check on a graphical desktop, including
  Japanese names and high-DPI scaling.

No external database is needed.

## Compatibility and documentation

- The designer itself needs no change to Schema XML, Gradle tasks or public command
  APIs. The layout file is a new format. Its prerequisite,
  [table rename declarations](table-renames-spec.md), does rename Gradle and command
  settings.
- With stage 1, add a section to `sqlapp-swing/README.md`. With stage 3, extend the
  guides for column renames and the Swing migration plan.
