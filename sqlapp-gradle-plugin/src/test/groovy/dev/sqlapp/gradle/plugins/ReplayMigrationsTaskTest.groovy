/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import dev.sqlapp.data.schemas.Catalog
import dev.sqlapp.data.schemas.SchemaUtils

class ReplayMigrationsTaskTest extends AbstractTaskTest {

    @Test
    void mapsBaselineSettingsAndOnlyInheritsItsHistoryNameForStripping() {
        def project = createProject(testProjectDir)
        project.plugins.apply(DbPlugin)
        def sql = new File(testProjectDir, 'sql'); sql.mkdirs()
        new File(sql, '1_old.sql').text = 'INVALID COVERED SQL;'
        new File(sql, '10_new.sql').text = 'ALTER TABLE REPLAY_CUSTOMER ADD EMAIL VARCHAR(200);'
        def baseline = new File(testProjectDir, 'baseline.xml')
        baseline.bytes = new File('../examples/gradle/src/replay/baseline.xml').bytes
        def migration = project.extensions.getByName('migration')
        migration.sqlDirectory.set(sql)
        migration.dataSource.jdbcUrl.set('jdbc:must-never-be-opened:production')
        migration.changeTable.name.set('PUBLIC.original_history')
        def task = project.tasks.named('replayMigrations', ReplayMigrationsTask).get()
        assertEquals('PUBLIC.original_history', task.baselineHistoryTableName.get())
        task.baselineHistoryTableName.set('PUBLIC.changelog')
        task.baselineSchemaFile.set(baseline)
        task.baselineVersion.set(5L)
        task.replayEnabled.set(true)
        task.outputFile.set(new File(testProjectDir, 'before.xml'))
        task.dataSource {
            driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
            jdbcUrl = 'jdbc:hsqldb:mem:baselineTask' + UUID.randomUUID().toString().replace('-', '')
            username = 'SA'
            password = ''
        }
        task.exec()
        def command = task.internalCommand()
        assertEquals(baseline, command.baselineSchemaFile)
        assertEquals(5L, command.baselineVersion)
        assertEquals('PUBLIC.changelog', command.baselineHistoryTableName)
        assertEquals([1L], command.baselineAppliedVersions)
        assertEquals([10L], command.result.migration().committedVersions())
        assertNotNull(SchemaUtils.readXml(task.outputFile.get().asFile).tables.get('REPLAY_CUSTOMER').columns.get('EMAIL'))
    }

    @Test
    void neverInheritsMigrationConnectionOrOperationalSettings() {
        def project = createProject(testProjectDir)
        project.plugins.apply(DbPlugin)
        def migration = project.extensions.getByName('migration')
        migration.dataSource.jdbcUrl.set('jdbc:must-never-be-opened:production')
        migration.sqlDirectory.set(new File(testProjectDir, 'sql'))
        migration.sqlDirectory.get().asFile.mkdirs()
        migration.lastChangeNumber.set('1')
        migration.showVersionOnly.set(true)
        migration.expectedPlanFile.set(new File(testProjectDir, 'production-plan.json'))
        migration.preMigrationSchemaFile.set(new File(testProjectDir, 'production.xml'))
        migration.executionReportFile.set(new File(testProjectDir, 'production-report.json'))
        def task = project.tasks.named('replayMigrations', ReplayMigrationsTask).get()
        task.replayEnabled.set(true)
        task.outputFile.set(new File(testProjectDir, 'before.xml'))
        assertFalse(task.dataSource.isConfigured())
        def failure = assertThrows(RuntimeException) { task.exec() }
        assertTrue(failure.message.contains('explicitly'), failure.message)
        assertNull(task.internalCommand().dataSource)
        assertFalse(task.outputs.upToDateSpec.isSatisfiedBy(task))
    }

    @Test
    void inheritsOnlySqlSettingsAndSupportsOverridesAndProviderWiring() {
        def project = createProject(testProjectDir)
        project.plugins.apply(DbPlugin)
        def sql = new File(testProjectDir, 'sql'); sql.mkdirs()
        new File(sql, '1_create.sql').text = 'CREATE TABLE T(ID INT);'
        new File(sql, '2_alter.sql').text = 'ALTER TABLE T ADD NAME VARCHAR(10);'
        new File(sql, 'R__view.sql').text = 'CREATE VIEW V AS SELECT * FROM T;'
        def setup = new File(testProjectDir, 'setup'); setup.mkdirs()
        def finalize = new File(testProjectDir, 'finalize'); finalize.mkdirs()
        def migration = project.extensions.getByName('migration')
        migration.sqlDirectory.set(sql)
        migration.setupSqlDirectory.set(setup)
        migration.finalizeSqlDirectory.set(finalize)
        migration.recursive.set(true)
        migration.encoding.set('UTF-8')
        migration.repeatableMigrations.set(true)
        migration.rejectNonTransactional.set(true)
        migration.lockTimeoutSeconds.set(4)
        migration.lastChangeNumber.set('1')
        migration.showVersionOnly.set(true)
        migration.dataSource.jdbcUrl.set('jdbc:must-never-be-opened:production')
        migration.changeTable.name.set('APP.changelog')
        def task = project.tasks.named('replayMigrations', ReplayMigrationsTask).get()
        task.replayEnabled.set(true)
        task.outputFile.set(new File(testProjectDir, 'before.xml'))
        task.dataSource {
            driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
            jdbcUrl = 'jdbc:hsqldb:mem:replaytask' + UUID.randomUUID().toString().replace('-', '')
            username = 'SA'
            password = ''
        }
        project.tasks.named('generateDiffSql') {
            originalFile = project.tasks.named('replayMigrations').flatMap { it.outputFile }
        }
        assertEquals(task.outputFile.get().asFile, project.tasks.generateDiffSql.originalFile.get().asFile)
        task.exec()
        def command = task.internalCommand()
        assertEquals(sql, command.sqlDirectory)
        assertEquals(setup, command.setupSqlDirectory)
        assertEquals(finalize, command.finalizeSqlDirectory)
        assertTrue(command.recursive)
        assertTrue(command.repeatableMigrations)
        assertTrue(command.rejectNonTransactional)
        assertEquals(4, command.lockTimeoutSeconds)
        def schema = SchemaUtils.readXml(task.outputFile.get().asFile)
        assertEquals('schema', command.target)
        assertEquals(2, schema.tables.get('T').columns.size())
        assertEquals(1, schema.views.size())
        task.repeatableMigrations.set(false)
        task.target.set('schema')
        task.includeSchemas.set(['PUBLIC'])
        task.keepObjects.set(true)
        task.exec()
        assertEquals('PUBLIC', SchemaUtils.readXml(task.outputFile.get().asFile).name)
        assertTrue(command.result.objectsKept())
    }
}
