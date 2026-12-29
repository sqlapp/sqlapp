# Gradle Configuration Cache audit

Status: investigated on 2026-12-28; task-state round trips verified for all 81
public task types, successful action round trips covered for 21 types. This is
not a blanket guarantee for arbitrary task configuration or every command path.

Environment: Java 25, repository Gradle 9.9.3 wrapper, offline TestKit builds.
Only temporary local HSQLDB databases and fictional file fixtures are used.
No external database, deployment or remote service is accessed.

## Later converter support

The scalar converter limitation below records the former instance-based Gradle
API. Declarative settings and class/factory registration now replace that API;
see [scalar converter settings](../gradle-plugin/custom-tasks-and-migrations.md#scalar-converter-settings).
The historical failure evidence remains useful, but does not describe the new
configuration model. Script-local implementation classes are not supported;
custom implementation classes belong on the task runtime classpath.

## What was checked

- All 81 non-base task classes in `sqlapp-gradle-plugin` are discovered from
  source by `ConfigurationCacheAuditTest`. Each is registered in a real TestKit
  build, disabled, stored and restored, with and without Isolated Projects.
  Directory tasks receive an existing empty input directory because their file
  trees participate in dependency resolution even before the task action.
  Both runs must report every audited task as SKIPPED. This verifies task-state
  serialization, not valid input configuration or command execution.
- The negative control registers `converters.put(...)` on disabled
  `ConvertDataTask` and `ExportDataTask`. Both still fail on `java.util.Locale`,
  proving that disabled actions do not bypass serialization of task state.
- `ConfigurationCacheTest` executes the existing 15 task types listed below.
  Its helper forces task actions on both runs with `--rerun-tasks`, requires
  SUCCESS rather than UP-TO-DATE, and verifies cache storage and reuse.
- `ConfigurationCacheExecutionAuditTest` adds six successful task types.
  Import, SQL execution, export and query run in dependency order against a
  disposable local HSQLDB file. The test verifies the two persisted rows and
  exported values after both runs. The import also configures `tableOptions`;
  the export configures `converters.enumEmptyToNull` without creating a registry
  during configuration. Excel documentation is checked as a valid XLSX ZIP.
- Successful execution coverage uses Isolated Projects. The JSON indentation
  cases additionally exercise normal Configuration Cache without isolation.

Sources: [state audit test](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/ConfigurationCacheAuditTest.groovy),
[execution audit test](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/ConfigurationCacheExecutionAuditTest.groovy),
[existing execution suite](../../sqlapp-gradle-plugin/src/test/groovy/dev/sqlapp/gradle/plugins/ConfigurationCacheTest.groovy).

## Findings and limits

Default task-state serialization succeeds for all 81 task types in both modes.
The 60 types marked Not exercised below have not completed a successful command
under cache reuse in this audit. Their state-round-trip result must not be
reported as full execution compatibility.

The confirmed incompatibility is materializing a scalar converter registry in
the configuration phase, including `converters.put(...)` or directly obtaining
`converters.converters`. The registry contains Locale-bearing converter state
whose Java serialization uses `ObjectOutputStream.putFields`, unsupported by this
Gradle version. This affects `ConvertDataTask` and `ExportDataTask`, irrespective
of the selected output format. Configuration Cache fails; disabling it applies
to the entire build invocation. Merely setting `enumEmptyToNull` keeps the
registry lazy and succeeds in the real export execution test.

The shared `AbstractTask` keeps the command transient and creates it during the
task action. Data sources and runtime class loaders are created through the
execution path, rather than retained in task state. Static inspection of task
methods found no execution-time `getProject()` calls: the direct accesses occur
in constructors or extension construction. This supports the state-test result,
but is not a substitute for running the remaining commands.

Custom callbacks, factories, clocks, executors, render options, TableOptions and
arbitrary objects in parameter maps require their own configuration-specific
checks. An `@Internal` annotation does not exempt an object from Configuration
Cache serialization. The audit does not promise support for user objects that
capture Gradle Project/Configuration objects or other unsupported live state.
`@DisableCachingByDefault` concerns the build cache and does not itself disable
Configuration Cache.

## Complete inventory

State round trip means successful storage and reuse with actions skipped,
with and without Isolated Projects. Successful execution means real task actions
run successfully on both store and reuse, for the fixtures described above.
Task names for custom registrations are chosen by the consuming build.

| Task type | Default registration | State round trip | Successful execution round trip |
|---|---|---|---|
| [ApplyMaintenanceTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ApplyMaintenanceTask.java) | `applyMaintenance` | Passed | Not exercised |
| [AssessDatabaseMigrationTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/AssessDatabaseMigrationTask.java) | `assessDatabaseMigration` | Passed | Not exercised |
| [AssessMigrationTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/AssessMigrationTask.java) | `assessMigration` | Passed | Not exercised |
| [AvailableFontsTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/AvailableFontsTask.java) | Custom registration | Passed | Passed (new execution audit) |
| [CheckDatabaseHealthTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/CheckDatabaseHealthTask.java) | `checkDatabaseHealth` | Passed | Not exercised |
| [CheckSchemaDriftTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/CheckSchemaDriftTask.java) | `checkSchemaDrift` | Passed | Passed (existing suite) |
| [CobolSchemaImportTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/CobolSchemaImportTask.java) | `cobolSchemaImport` | Passed | Not exercised |
| [ColumnRuleTransformTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ColumnRuleTransformTask.java) | `columnRuleTransform` | Passed | Not exercised |
| [CompareMigrationEnvironmentsTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/CompareMigrationEnvironmentsTask.java) | `compareMigrationEnvironments` | Passed | Not exercised |
| [CompareTransferStagingTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/CompareTransferStagingTask.java) | `compareTransferStaging` | Passed | Not exercised |
| [ConvertDataTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ConvertDataTask.java) | Custom registration | Passed | Passed (existing suite) |
| [ConvertGeneratorConfigTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ConvertGeneratorConfigTask.java) | Custom registration | Passed | Not exercised |
| [CountAllTableTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/CountAllTableTask.java) | `countAllTables` | Passed | Passed (existing suite) |
| [DiagnoseDdlRiskTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/DiagnoseDdlRiskTask.java) | `diagnoseDdlRisk` | Passed | Passed (existing suite) |
| [DiffSchemaXmlTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/DiffSchemaXmlTask.java) | `diffSchemaXml` | Passed | Passed (existing suite) |
| [DropObjectsTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/DropObjectsTask.java) | Custom registration | Passed | Not exercised |
| [ExecuteBulkMigrationJobRepairTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ExecuteBulkMigrationJobRepairTask.java) | `executeBulkMigrationJobRepair` | Passed | Not exercised |
| [ExecuteBulkMigrationJobTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ExecuteBulkMigrationJobTask.java) | `executeBulkMigrationJob` | Passed | Not exercised |
| [ExecuteMigrationModelsTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ExecuteMigrationModelsTask.java) | `executeMigrationModels` | Passed | Not exercised |
| [ExecuteMigrationSnapshotTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ExecuteMigrationSnapshotTask.java) | `executeMigrationSnapshot` | Passed | Not exercised |
| [ExportAccessSchemaXmlTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ExportAccessSchemaXmlTask.java) | `exportAccessSchemaXml` | Passed | Not exercised |
| [ExportDataTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ExportDataTask.java) | Custom registration | Passed | Passed (new execution audit) |
| [ExportSchemaXmlTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ExportSchemaXmlTask.java) | `exportSchemaXml` | Passed | Passed (existing suite) |
| [ExportSqliteSchemaXmlTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ExportSqliteSchemaXmlTask.java) | `exportSqliteSchemaXml` | Passed | Not exercised |
| [ExportTransferFileTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ExportTransferFileTask.java) | `exportTransferFile` | Passed | Not exercised |
| [ExtractCobolCsvTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ExtractCobolCsvTask.java) | `extractCobolCsv` | Passed | Not exercised |
| [FirstNormalFormTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/FirstNormalFormTask.java) | `firstNormalForm` | Passed | Passed (existing suite) |
| [GenerateAccessBulkMigrationJobConfigurationTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateAccessBulkMigrationJobConfigurationTask.java) | `generateAccessBulkMigrationJobConfiguration` | Passed | Not exercised |
| [GenerateBulkMigrationJobRepairPlanReportTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateBulkMigrationJobRepairPlanReportTask.java) | `generateBulkMigrationJobRepairPlanReport` | Passed | Not exercised |
| [GenerateBulkMigrationOperationalReportTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateBulkMigrationOperationalReportTask.java) | `generateBulkMigrationOperationalReport` | Passed | Not exercised |
| [GenerateDataConfigTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateDataConfigTask.java) | Custom registration | Passed | Passed (existing suite) |
| [GenerateDataFileTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateDataFileTask.java) | Custom registration | Passed | Not exercised |
| [GenerateDataTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateDataTask.java) | Custom registration | Passed | Passed (existing suite) |
| [GenerateDataTreeJsonlTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateDataTreeJsonlTask.java) | Custom registration | Passed | Not exercised |
| [GenerateDiffSqlTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateDiffSqlTask.java) | `generateDiffSql` | Passed | Passed (existing suite) |
| [GenerateExcelDocsTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateExcelDocsTask.java) | `generateExcelDocs` | Passed | Passed (new execution audit) |
| [GenerateHtmlDocsTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateHtmlDocsTask.java) | `generateHtmlDocs` | Passed | Passed (existing suite) |
| [GenerateJavaSchemaTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateJavaSchemaTask.java) | `generateJavaSchema` | Passed | Not exercised |
| [GenerateLegacyMigrationContractTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateLegacyMigrationContractTask.java) | `generateLegacyMigrationContract` | Passed | Not exercised |
| [GenerateLegacyRdbLoaderTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateLegacyRdbLoaderTask.java) | `generateLegacyRdbLoader` | Passed | Not exercised |
| [GenerateLogicMigrationRequestTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateLogicMigrationRequestTask.java) | `generateLogicMigrationRequest` | Passed | Not exercised |
| [GenerateMigrationSnapshotApprovalReportTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateMigrationSnapshotApprovalReportTask.java) | `generateMigrationSnapshotApprovalReport` | Passed | Not exercised |
| [GenerateNormalizationPlanTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateNormalizationPlanTask.java) | `generateNormalizationPlan` | Passed | Passed (existing suite) |
| [GeneratePliCsvExtractorTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GeneratePliCsvExtractorTask.java) | `generatePliCsvExtractor` | Passed | Not exercised |
| [GenerateSqlTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/GenerateSqlTask.java) | `generateSql` | Passed | Passed (existing suite) |
| [ImportDataTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ImportDataTask.java) | Custom registration | Passed | Passed (new execution audit) |
| [ImportLogicMigrationResponseTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ImportLogicMigrationResponseTask.java) | `importLogicMigrationResponse` | Passed | Not exercised |
| [ImportTransferFileTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ImportTransferFileTask.java) | `importTransferFile` | Passed | Not exercised |
| [InsertDataTreeJsonlTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/InsertDataTreeJsonlTask.java) | Custom registration | Passed | Not exercised |
| [LoadLegacyHierarchyTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/LoadLegacyHierarchyTask.java) | `loadLegacyHierarchy` | Passed | Not exercised |
| [MigrationDownTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/MigrationDownTask.java) | Custom registration | Passed | Not exercised |
| [MigrationEnvironmentSnapshotTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/MigrationEnvironmentSnapshotTask.java) | `migrationEnvironmentSnapshot` | Passed | Not exercised |
| [MigrationInsertTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/MigrationInsertTask.java) | `migrationInsert` | Passed | Not exercised |
| [MigrationPlanTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/MigrationPlanTask.java) | `migrationPlan` | Passed | Not exercised |
| [MigrationRepairTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/MigrationRepairTask.java) | `migrationRepair` | Passed | Not exercised |
| [MigrationSeriesDownTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/MigrationSeriesDownTask.java) | Custom registration | Passed | Not exercised |
| [MigrationTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/MigrationTask.java) | `migration` | Passed | Passed (existing suite) |
| [MigrationValidateTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/MigrationValidateTask.java) | `migrationValidate` | Passed | Not exercised |
| [PlanMaintenanceTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/PlanMaintenanceTask.java) | `planMaintenance` | Passed | Not exercised |
| [PliSchemaImportTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/PliSchemaImportTask.java) | `pliSchemaImport` | Passed | Not exercised |
| [RehearseDdlTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/RehearseDdlTask.java) | `rehearseDdl` | Passed | Not exercised |
| [ReportIndexUsageTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ReportIndexUsageTask.java) | `reportIndexUsage` | Passed | Not exercised |
| [ReportSlowQueriesTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ReportSlowQueriesTask.java) | `reportSlowQueries` | Passed | Not exercised |
| [RunMigrationPipelineTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/RunMigrationPipelineTask.java) | `runMigrationPipeline` | Passed | Not exercised |
| [SqlExecuteTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/SqlExecuteTask.java) | Custom registration | Passed | Passed (new execution audit) |
| [SqlQueryTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/SqlQueryTask.java) | Custom registration | Passed | Passed (new execution audit) |
| [SynchronizeSchemaTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/SynchronizeSchemaTask.java) | Custom registration | Passed | Not exercised |
| [TableSqlExecuteTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/TableSqlExecuteTask.java) | Custom registration | Passed | Not exercised |
| [TransferDatabaseTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/TransferDatabaseTask.java) | `transferDatabase` | Passed | Not exercised |
| [UpdateDictionariesTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/UpdateDictionariesTask.java) | Custom registration | Passed | Passed (existing suite) |
| [ValidateBulkMigrationTargetTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/ValidateBulkMigrationTargetTask.java) | `validateBulkMigrationTarget` | Passed | Not exercised |
| [VerifyBulkMigrationEvidenceReportTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/VerifyBulkMigrationEvidenceReportTask.java) | `verifyBulkMigrationEvidenceReport` | Passed | Not exercised |
| [VerifyBulkMigrationEvidenceTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/VerifyBulkMigrationEvidenceTask.java) | `verifyBulkMigrationEvidence` | Passed | Not exercised |
| [VerifyBulkMigrationJobRepairEvidenceTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/VerifyBulkMigrationJobRepairEvidenceTask.java) | `verifyBulkMigrationJobRepairEvidence` | Passed | Not exercised |
| [VerifyBulkMigrationJobRepairFailureEvidenceTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/VerifyBulkMigrationJobRepairFailureEvidenceTask.java) | `verifyBulkMigrationJobRepairFailureEvidence` | Passed | Not exercised |
| [VerifyBulkMigrationJobRepairOutcomeReportTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/VerifyBulkMigrationJobRepairOutcomeReportTask.java) | `verifyBulkMigrationJobRepairOutcomeReport` | Passed | Not exercised |
| [VerifyBulkMigrationJobRepairOutcomeTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/VerifyBulkMigrationJobRepairOutcomeTask.java) | `verifyBulkMigrationJobRepairOutcome` | Passed | Not exercised |
| [VerifyDatabaseMigrationDdlPhasesTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/VerifyDatabaseMigrationDdlPhasesTask.java) | `verifyDatabaseMigrationDdlPhases` | Passed | Not exercised |
| [VerifyMigrationExecutionReportTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/VerifyMigrationExecutionReportTask.java) | `verifyMigrationExecutionReport` | Passed | Not exercised |
| [VerifyMigrationSnapshotFailureReportTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/VerifyMigrationSnapshotFailureReportTask.java) | `verifyMigrationSnapshotFailureReport` | Passed | Not exercised |
| [VerifyMigrationSnapshotReportTask](../../sqlapp-gradle-plugin/src/main/java/dev/sqlapp/gradle/plugins/VerifyMigrationSnapshotReportTask.java) | `verifyMigrationSnapshotReport` | Passed | Not exercised |

## Reproduction and remaining verification

Validation executed on 2026-12-28:

| Command | Result |
|---|---|
| `./gradlew :sqlapp-gradle-plugin:test --tests '*ConfigurationCacheAuditTest' --tests '*ConfigurationCacheExecutionAuditTest' --offline` | 6 tests passed; all 81 state round trips and six new successful action paths |
| `./gradlew :sqlapp-gradle-plugin:test :sqlapp-command:test --tests '*ImportFileReadingTest' --tests '*GenerateExcelDocsCommandTest' --offline` | Plugin module: 208 tests passed; selected embedded/file-only command tests: 43 passed |
| `./gradlew :sqlapp-gradle-plugin:test --tests '*ConfigurationCacheTest' --offline` | 14 tests passed after strengthening the helper to execute both runs |

The legacy `ImportDataCommandTest` and `ExportDataCommandTest` read a configured
JDBC target, so they were not run. The new temporary-file HSQLDB execution test
provides the import/export Configuration Cache evidence without such access.

```shell
./gradlew :sqlapp-gradle-plugin:test --tests '*ConfigurationCacheAuditTest' --tests '*ConfigurationCacheExecutionAuditTest' --tests '*ConfigurationCacheTest' --offline
```

The initial state-audit fixture failed dependency resolution because it omitted
required directory properties; assigning the temporary empty directory fixed
that fixture. It was not a Configuration Cache incompatibility.

Before claiming full coverage, add valid isolated fixtures for the remaining
60 task types, especially maintenance, bulk migration, snapshot verification,
Transform and legacy loader workflows. Keep real-server scenarios separate:
no PostgreSQL/MySQL/etc. maintenance operation was executed by this audit.
Vendor SQL correctness, failure recovery, callback variants and every optional
configuration combination remain outside the cache-state result.

Production source, public APIs and dependency versions are unchanged by this
audit. Tests and this internal investigation record are the only changes.
