/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertTrue

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

import dev.sqlapp.util.JsonConverter

/**
 * Runs plugin tasks twice with the configuration cache (and isolated projects):
 * the first run stores the cache without problems and the second run reuses it.
 * Explicit converter objects are a documented exception, verified separately.
 */
class ConfigurationCacheTest {
	@TempDir
	File testProjectDir

	@Test
	void customScalarConverterRequiresConfigurationCacheDisabled() {
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-custom-converter'\n"
		new File(testProjectDir, 'input').mkdirs()
		new File(testProjectDir, 'input/table.xml').bytes = new File('./src/test/resources/convert/table.xml').bytes
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
tasks.register('convertData', dev.sqlapp.gradle.plugins.ConvertDataTask) {
    directory = file('input')
    includes.add('**/*.*')
    outputDirectory = layout.buildDirectory.dir('converted')
    outputFileType = 'json'
    converters.put(String, new dev.sqlapp.data.converter.StringConverter(useIntern: true))
    doLast { task ->
        assert task.converters.converters.convertObject(new String('custom-value'), String).is('custom-value'.intern())
    }
}
"""
		def runner = GradleRunner.create().withProjectDir(testProjectDir).withPluginClasspath()
		for (boolean isolatedProjects : [false, true]) {
			List<String> args = [':convertData', '--configuration-cache', '--offline']
			if (isolatedProjects) {
				args.add('-Dorg.gradle.unsafe.isolated-projects=true')
			}
			def failure = runner.withArguments(args).buildAndFail()
			assertTrue(failure.output.contains("error writing value of type 'java.util.Locale'"), failure.output)
			assertTrue(failure.output.contains('Configuration cache entry discarded'), failure.output)
		}
		// Keep the real customization intact, and verify the documented workaround.
		def result = runner.withArguments(':convertData', '--no-configuration-cache', '--offline').build()
		assertEquals(TaskOutcome.SUCCESS, result.task(':convertData').outcome, result.output)
		assertEquals('[]', new File(testProjectDir, 'build/converted/input/table.json').getText('UTF-8').trim())
	}

	@ParameterizedTest
	@CsvSource(['false, false', 'false, true', 'true, false', 'true, true'])
	void jsonIndentOutputStoresAndReusesConfigurationCache(boolean indent, boolean isolatedProjects) {
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-json-indent'\n"
		new File(testProjectDir, 'input').mkdirs()
		new File(testProjectDir, 'input/items.jsonl').setText('{"ID":1}\n', 'UTF-8')
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
tasks.register('convertData', dev.sqlapp.gradle.plugins.ConvertDataTask) {
    directory = file('input')
    includes.add('**/*.jsonl')
    outputDirectory = layout.buildDirectory.dir('converted')
    outputFileType = 'json'
    jsonIndentOutput = providers.provider { ${indent} }
}
"""
		runTwiceWithConfigCache(':convertData', isolatedProjects, {
			File output = new File(testProjectDir, 'build/converted/input/items.json')
			String json = output.getText('UTF-8').trim()
			assertEquals([[ID: 1]], new JsonConverter().fromJsonString(json, List))
			// The streaming file writer keeps its array/row separators in both modes.
			assertEquals(indent, json.contains('\n  "ID"'), json)
			if (!indent) {
				assertEquals('[\n{"ID":1}\n]', json)
			}
			// Force execution after restoration, even if task output tracking changes.
			assertTrue(output.delete())
		})
	}

	private static String jarPath(Class<?> type) {
		return "'" + new File(type.protectionDomain.codeSource.location.toURI()).path.replace('\\', '/') + "'"
	}

	private void runTwiceWithConfigCache(String taskPath, boolean isolatedProjects = true, Closure verifyOutput = null) {
		// Reuse configuration while still executing the real action on both runs.
		List<String> args = [taskPath, '--configuration-cache', '--rerun-tasks', '--offline', '--stacktrace']
		if (isolatedProjects) {
			args.add('-Dorg.gradle.unsafe.isolated-projects=true')
		}
		def runner = GradleRunner.create().withProjectDir(testProjectDir).withPluginClasspath()
				.withArguments(args)
		def first = runner.build()
		assertEquals(TaskOutcome.SUCCESS, first.task(taskPath).outcome, first.output)
		assertTrue(first.output.contains('Configuration cache entry stored'), first.output)
		verifyOutput?.call()
		def second = runner.build()
		assertEquals(TaskOutcome.SUCCESS, second.task(taskPath).outcome, second.output)
		assertTrue(second.output.contains('Reusing configuration cache'), second.output)
		verifyOutput?.call()
	}

	@Test
	void diffSchemaXmlStoresAndReusesConfigurationCache() {
		for (String name : ['schema.xml', 'schema2.xml']) {
			new File(testProjectDir, name).bytes = new File("./src/test/resources/diffschemaxml/${name}").bytes
		}
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-test'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
tasks.register('diffXml', dev.sqlapp.gradle.plugins.DiffSchemaXmlTask) {
    targetFile = file('schema.xml')
    originalFile = file('schema2.xml')
}
"""
		runTwiceWithConfigCache(':diffXml')
	}

	@Test
	void generateHtmlDocsWithRenderOptionsStoresAndReusesConfigurationCache() {
		new File(testProjectDir, 'Catalog.xml').bytes = new File('./src/test/resources/html/Catalog.xml').bytes
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-html'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
generateHtmlDocs {
    targetFile = file('Catalog.xml')
    outputDirectory = layout.buildDirectory.dir('docs')
    multiThread = false
    jsonIndentOutput = false
    def opts = objects.newInstance(dev.sqlapp.gradle.plugins.extension.RenderOptionExtension)
    opts.tableClass = 'striped'
    opts.withRows = false
    renderOptions = opts
}
"""
		runTwiceWithConfigCache(':generateHtmlDocs')
	}

	@Test
	void updateDictionariesStoresAndReusesConfigurationCache() {
		new File(testProjectDir, 'schema.xml').bytes = new File('./src/test/resources/schema.xml').bytes
		new File(testProjectDir, 'dictionaries').mkdirs()
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-dict'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
tasks.register('updateDictionaries', dev.sqlapp.gradle.plugins.UpdateDictionariesTask) {
    targetFile = file('schema.xml')
    directory = file('dictionaries')
    fileType = 'csv'
    jsonIndentOutput = false
    outputRemarksAsDisplayName = true
}
"""
		runTwiceWithConfigCache(':updateDictionaries')
	}

	@Test
	void convertDataStoresAndReusesConfigurationCache() {
		def inDir = new File(testProjectDir, 'input')
		inDir.mkdirs()
		new File(inDir, 'table.xml').bytes = new File('./src/test/resources/convert/table.xml').bytes
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-convert'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
tasks.register('convertData', dev.sqlapp.gradle.plugins.ConvertDataTask) {
    directory = file('input')
    includes.add('**/*.*')
    outputDirectory = layout.buildDirectory.dir('converted')
    outputFileType = 'json'
}
"""
		runTwiceWithConfigCache(':convertData')
	}

	@Test
	void checkSchemaDriftAndDiagnoseDdlRiskWorkInIsolatedSubproject() {
		def subDir = new File(testProjectDir, 'sub')
		subDir.mkdirs()
		for (String name : ['schema.xml', 'schema2.xml']) {
			new File(subDir, name).bytes = new File("./src/test/resources/diffschemaxml/${name}").bytes
		}
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-multi'\ninclude ':sub'\n"
		new File(subDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
checkSchemaDrift {
    expectedSchemaFile = file('schema.xml')
    actualSchemaFile = file('schema2.xml')
    databaseProduct = 'PostgreSQL'
    databaseVersion = '16'
    reportFile = layout.buildDirectory.file('drift.json')
    sarifReportFile = layout.buildDirectory.file('drift.sarif')
    failOnSeverity = 'NONE'
}
diagnoseDdlRisk {
    beforeSchemaFile = file('schema.xml')
    afterSchemaFile = file('schema2.xml')
    databaseProduct = 'PostgreSQL'
    databaseVersion = '16'
    reportFile = layout.buildDirectory.file('risk.json')
    sarifReportFile = layout.buildDirectory.file('risk.sarif')
    failOnSeverity = 'NONE'
}
"""
		runTwiceWithConfigCache(':sub:checkSchemaDrift')
		String driftSarif = new File(subDir, 'build/drift.sarif').text
		assertTrue(driftSarif.contains('"uri" : "sub/schema.xml"'), driftSarif)
		assertTrue(driftSarif.contains(testProjectDir.name + '/'), driftSarif)
		runTwiceWithConfigCache(':sub:diagnoseDdlRisk')
		String riskSarif = new File(subDir, 'build/risk.sarif').text
		assertTrue(riskSarif.contains(testProjectDir.name + '/'), riskSarif)
	}

	@Test
	void normalizationTasksStoreAndReusesConfigurationCache() {
		new File(testProjectDir, 'schema.xml').bytes = new File('./src/test/resources/schema.xml').bytes
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-norm'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
firstNormalForm {
    targetFile = file('schema.xml')
    outputDirectory = layout.buildDirectory.dir('1nf')
}
generateNormalizationPlan {
    targetFile = file('schema.xml')
    outputDirectory = layout.buildDirectory.dir('plan')
}
"""
		runTwiceWithConfigCache(':firstNormalForm')
		runTwiceWithConfigCache(':generateNormalizationPlan')
	}

	@Test
	void sqlGenerationTasksStoreAndReusesConfigurationCache() {
		for (String name : ['Schemas1.xml', 'Schemas2.xml']) {
			new File(testProjectDir, name).bytes = new File("./src/test/resources/diffsql/${name}").bytes
		}
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-sql'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
generateDiffSql {
    originalFile = file('Schemas1.xml')
    targetFile = file('Schemas2.xml')
    outputDirectory = layout.buildDirectory.dir('diff-sql')
}
generateSql {
    targetFile = file('Schemas1.xml')
    outputDirectory = layout.buildDirectory.dir('gen-sql')
}
"""
		runTwiceWithConfigCache(':generateDiffSql')
		runTwiceWithConfigCache(':generateSql')
	}

	@Test
	void dbTasksAndMigrationExtensionStoreAndReusesConfigurationCache() {
		def sqlDir = new File(testProjectDir, 'sql')
		sqlDir.mkdirs()
		new File(sqlDir, '0000000010_create_t1.sql').text = 'CREATE TABLE t1 (id INTEGER PRIMARY KEY);\n'
		def dbPath = new File(testProjectDir, 'hsqldb/testdb').absolutePath.replace('\\', '/')
		def hsqlDriver = jarPath(org.hsqldb.jdbc.JDBCDriver)
		def hsqlDialect = jarPath(dev.sqlapp.data.db.dialect.hsql.Hsql)
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-db'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
def dbRuntime = files(${hsqlDriver}, ${hsqlDialect})
migration {
    dataSource {
        driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
        jdbcUrl = 'jdbc:hsqldb:file:${dbPath};shutdown=true'
        username = 'SA'
        password = ''
    }
    sqlDirectory = file('sql')
}
tasks.named('migration') {
    runtimeClasspath.from(dbRuntime)
}
exportSchemaXml {
    runtimeClasspath.from(dbRuntime)
    dataSource {
        driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
        jdbcUrl = 'jdbc:hsqldb:file:${dbPath};shutdown=true'
        username = 'SA'
        password = ''
    }
    outputDirectory = layout.buildDirectory.dir('exported')
    dumpRows = false
}
countAllTables {
    runtimeClasspath.from(dbRuntime)
    dataSource {
        driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
        jdbcUrl = 'jdbc:hsqldb:file:${dbPath};shutdown=true'
        username = 'SA'
        password = ''
    }
}
"""
		runTwiceWithConfigCache(':migration')
		runTwiceWithConfigCache(':exportSchemaXml')
		runTwiceWithConfigCache(':countAllTables')
	}

	@Test
	void generateDataTasksStoreAndReusesConfigurationCache() {
		def dbPath = new File(testProjectDir, 'hsqldb/gendb').absolutePath.replace('\\', '/')
		def conn = java.sql.DriverManager.getConnection("jdbc:hsqldb:file:${dbPath};shutdown=true", 'SA', '')
		try {
			conn.createStatement().execute('CREATE TABLE ITEM (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))')
		} finally {
			conn.close()
		}
		def hsqlDriver = jarPath(org.hsqldb.jdbc.JDBCDriver)
		def hsqlDialect = jarPath(dev.sqlapp.data.db.dialect.hsql.Hsql)
		def genDir = new File(testProjectDir, 'gen-cfg')
		genDir.mkdirs()
		def dataDir = new File(testProjectDir, 'gen-data')
		dataDir.mkdirs()
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-gen'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
def dbRuntime = files(${hsqlDriver}, ${hsqlDialect})
tasks.register('genCfg', dev.sqlapp.gradle.plugins.GenerateDataConfigTask) {
    runtimeClasspath.from(dbRuntime)
    dataSource {
        driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
        jdbcUrl = 'jdbc:hsqldb:file:${dbPath};shutdown=true'
        username = 'SA'
        password = ''
    }
    includeSchemas = ['PUBLIC']
    outputDirectory = file('gen-cfg')
}
tasks.register('genData', dev.sqlapp.gradle.plugins.GenerateDataTask) {
    runtimeClasspath.from(dbRuntime)
    dataSource {
        driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
        jdbcUrl = 'jdbc:hsqldb:file:${dbPath};shutdown=true'
        username = 'SA'
        password = ''
    }
    includeSchemas = ['PUBLIC']
    directory = file('gen-data')
    preview = true
}
"""
		runTwiceWithConfigCache(':genCfg')
		runTwiceWithConfigCache(':genData')
	}
}
