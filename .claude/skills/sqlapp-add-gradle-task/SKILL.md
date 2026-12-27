---
name: sqlapp-add-gradle-task
description: Add a sqlapp command and expose it as a Gradle task, or add properties to an existing one, without missing a step. Covers the command in sqlapp-command, the task class, registration in DbPlugin, up-to-date and configuration cache behavior, tests, task reference, guide, translations and the public skill. Use for requests such as "新しいGradleタスクを追加して", "このコマンドをGradleから使えるようにして" or "add a property to planMaintenance". Not for extending a feature to another database (sqlapp-add-dialect-support).
metadata:
  internal: true
---

# Add a command and its Gradle task

Read `sqlapp-command/AGENTS.md` and `sqlapp-gradle-plugin/AGENTS.md` first. The model for a
small, complete task is `reportIndexUsage`: see `git show --stat bc8109315` and
`ReportIndexUsageCommand`, `ReportIndexUsageTask` and their tests.

## 1. Design

- Is a new task necessary? A property of an existing task is easier to find and to learn.
- Name the task with a verb and its object (`checkDatabaseHealth`). Use the property names
  that similar tasks have: `reportFile`, `markdownReportFile`, `statementTimeout`,
  `schemas`, `excludeObjects`, `policyFile`.
- The shortest useful configuration should be the connection and an output file. Give the
  rest safe defaults.
- A task that changes a database needs a plan or preview without changes, and an explicit
  setting for anything that deletes. Look at `planMaintenance` and `applyMaintenance`.

## 2. Command (`sqlapp-command`)

- The command works without Gradle and holds all checks and behavior. Database-independent
  analysis belongs in `sqlapp-core`, vendor queries in the dialect module.
- Extend `AbstractDataSourceCommand` if it needs a connection, else `AbstractCommand`.
- Check the settings before connecting, and throw `CommandException` with the property and
  what to do about it.
- Write the reports **before** failing on a finding, so that the evidence is kept. Reports
  contain no JDBC URL, user or password.
- An unsupported database is an error, not an empty report.
- Keep the detailed result available from a getter.

## 3. Task (`sqlapp-gradle-plugin`)

- Extend `AbstractDbTask` or `AbstractTask`, and reuse the interfaces in `properties/`, such
  as `OptionalDataSourceTaskProperty`, before you declare a property again.
- Use lazy types with exact annotations. Optional files need `@Optional`; a directory that
  is only a location is `@Internal`.
- Set the conventions in the constructor, equal to the defaults of the command. In
  `beforeRun` only copy values.
- A task that reads or changes a live database must never be up to date:
  `getOutputs().upToDateWhen(task -> false)` and `@DisableCachingByDefault(because = "...")`.
- Do not use `Project` while the task runs: it breaks the configuration cache.
- Add `@Option` for values that users change for a single run.

Register it in `DbPlugin` with one of the `GROUP_...` constants and a description of one
sentence. A type that needs several differently configured instances, such as
`GenerateDataTask`, is not registered; users register it, and the reference says so.

## 4. Tests

| Test | Checks |
|---|---|
| `<Name>CommandTest` in `sqlapp-command` | Success, invalid settings, unsupported database, reports written before a failure |
| `<Name>TaskTest` in `sqlapp-gradle-plugin` | Defaults equal those of the command; every property reaches the command |
| `DbPluginTaskGroupTest` | Contains the **number of registered tasks**: raise it |
| `ConfigurationCacheTest` | Add the task if it has unusual inputs or uses project locations |

```shell
./gradlew :sqlapp-command:test --tests '*<Name>CommandTest'
./gradlew :sqlapp-gradle-plugin:test --tests '*<Name>TaskTest' --tests '*DbPluginTaskGroupTest' --tests '*ConfigurationCacheTest'
```

Use HSQLDB in memory when SQL must run. A real database belongs in
`sqlapp-core-dialect-test/src/dockerTest`.

## 5. Documents

- `docs/gradle-plugin/task-reference.md`: the task in its group list **and** a row with type,
  properties, defaults, result and **database effect**. This also applies to a new property.
- A guide in `docs/gradle-plugin/` for a new user-visible feature, with a minimal example,
  linked from `docs/gradle-plugin/README.md`, `docs/README.md` and `site/config.mjs`.
- `docs/compatibility.md` if the databases or versions are limited.
- `docs/upgrading.md` if a name, default or format changed.
- An example in `examples/gradle/` for a user-facing change, if it runs without an external
  database.
- `skills/sqlapp/SKILL.md`, the workflow table, if users would ask an agent for it. Check it
  with `./gradlew :sqlapp-gradle-plugin:test --tests '*SkillExamplesTest'`, which configures
  every example with the real plugin.

Then use the `sqlapp-docs-sync` skill for the Japanese pages.

## 6. Report

Name the task and properties with their defaults, the database effect, incompatible
changes, the tests run with their results, and the documents changed.
