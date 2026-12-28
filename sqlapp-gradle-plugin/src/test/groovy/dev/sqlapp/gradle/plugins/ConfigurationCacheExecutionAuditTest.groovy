/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertTrue

import java.sql.DriverManager

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import dev.sqlapp.util.JsonConverter

/** Executes real task actions; databases are temporary local HSQLDB files only. */
class ConfigurationCacheExecutionAuditTest {

	@TempDir
	File testProjectDir

	private static String jarPath(Class<?> type) {
		return "'" + new File(type.protectionDomain.codeSource.location.toURI()).path.replace('\\', '/') + "'"
	}

	private void runTwice(String task, List<String> expectedTasks, Closure verify) {
		def runner = GradleRunner.create().withProjectDir(testProjectDir).withPluginClasspath()
				.withArguments(task, '--configuration-cache', '--offline', '--stacktrace',
						'-Dorg.gradle.unsafe.isolated-projects=true')
		def first = runner.build()
		assertTrue(first.output.contains('Configuration cache entry stored'), first.output)
		for (String name : expectedTasks) {
			assertEquals(TaskOutcome.SUCCESS, first.task(":${name}").outcome, first.output)
		}
		verify.call()
		def second = runner.build()
		assertTrue(second.output.contains('Reusing configuration cache'), second.output)
		for (String name : expectedTasks) {
			assertEquals(TaskOutcome.SUCCESS, second.task(":${name}").outcome, second.output)
		}
		verify.call()
	}

	@Test
	void importExportAndSqlTasksExecuteAfterCacheRestoration() {
		String dbPath = new File(testProjectDir, 'db/items').absolutePath.replace('\\', '/')
		String url = "jdbc:hsqldb:file:${dbPath};shutdown=true"
		DriverManager.getConnection(url, 'SA', '').withCloseable { connection ->
			connection.createStatement().withCloseable { statement ->
				statement.execute('CREATE TABLE ITEM (ID INTEGER PRIMARY KEY, NAME VARCHAR(30))')
				statement.execute("INSERT INTO ITEM VALUES (2, 'initial')")
			}
		}
		new File(testProjectDir, 'input').mkdirs()
		new File(testProjectDir, 'sql').mkdirs()
		new File(testProjectDir, 'input/ITEM.jsonl').setText('{"ID":1,"NAME":"one"}\n', 'UTF-8')
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-data-execution'\n"
		String dataSource = """runtimeClasspath.from(dbRuntime)
    dataSource {
        driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
        jdbcUrl = '${url}'
        username = 'SA'
        password = ''
    }
"""
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
def dbRuntime = files(${jarPath(org.hsqldb.jdbc.JDBCDriver)}, ${jarPath(dev.sqlapp.data.db.dialect.hsql.Hsql)})
tasks.register('importData', dev.sqlapp.gradle.plugins.ImportDataTask) {
    ${dataSource}
    directory = file('input')
    useSchemaNameDirectory = false
    includeSchemas.add('PUBLIC')
    includeTables.add('ITEM')
    tableOptions { withCheckConstraint = true }
}
tasks.register('executeSql', dev.sqlapp.gradle.plugins.SqlExecuteTask) {
    dependsOn 'importData'
    ${dataSource}
    directory = file('sql')
    sqlText = "UPDATE ITEM SET NAME = 'two' WHERE ID = 2"
}
tasks.register('exportData', dev.sqlapp.gradle.plugins.ExportDataTask) {
    dependsOn 'executeSql'
    ${dataSource}
    includeSchemas.add('PUBLIC')
    includeTables.add('ITEM')
    useSchemaNameDirectory = false
    outputDirectory = layout.buildDirectory.dir('exported')
    outputFileType = 'json'
    converters { enumEmptyToNull = true }
}
tasks.register('exportCsv', dev.sqlapp.gradle.plugins.ExportDataTask) {
    dependsOn 'exportData'
    ${dataSource}
    includeSchemas.add('PUBLIC')
    includeTables.add('ITEM')
    useSchemaNameDirectory = false
    outputDirectory = layout.buildDirectory.dir('csv')
    outputFileType = 'csv'
    converters { number { outputPattern = '000'; locale = 'en-US' } }
}
tasks.register('queryData', dev.sqlapp.gradle.plugins.SqlQueryTask) {
    dependsOn 'exportCsv'
    ${dataSource}
    sql = 'SELECT COUNT(*) FROM ITEM'
}
"""
		runTwice('queryData', ['importData', 'executeSql', 'exportData', 'exportCsv', 'queryData'], {
			File output = new File(testProjectDir, 'build/exported/ITEM.json')
			List rows = new JsonConverter().fromJsonString(output, List)
			assertEquals([[ID: 1, NAME: 'one'], [ID: 2, NAME: 'two']], rows.sort { it.ID })
			String csv = new File(testProjectDir, 'build/csv/ITEM.csv').getText('UTF-8')
			assertTrue(csv.contains('001'), csv)
			assertTrue(csv.contains('002'), csv)
			DriverManager.getConnection(url, 'SA', '').withCloseable { connection ->
				connection.createStatement().withCloseable { statement ->
					statement.executeQuery('SELECT COUNT(*) FROM ITEM').withCloseable { result ->
						assertTrue(result.next())
						assertEquals(2, result.getInt(1))
					}
				}
			}
		})
	}

	@Test
	void excelDocumentationAndFontListingExecuteAfterCacheRestoration() {
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-file-execution'\n"
		new File(testProjectDir, 'Catalog.xml').bytes = new File('src/test/resources/html/Catalog.xml').bytes
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
generateExcelDocs {
    targetFile = file('Catalog.xml')
    outputFile = layout.buildDirectory.file('docs/schema.xlsx')
    outputs.upToDateWhen { false }
}
tasks.register('availableFonts', dev.sqlapp.gradle.plugins.AvailableFontsTask) {
    dependsOn 'generateExcelDocs'
}
"""
		runTwice('availableFonts', ['generateExcelDocs', 'availableFonts'], {
			File output = new File(testProjectDir, 'build/docs/schema.xlsx')
			assertTrue(output.isFile())
			new java.util.zip.ZipFile(output).withCloseable { zip ->
				assertTrue(zip.getEntry('xl/workbook.xml') != null)
			}
		})
	}
}
