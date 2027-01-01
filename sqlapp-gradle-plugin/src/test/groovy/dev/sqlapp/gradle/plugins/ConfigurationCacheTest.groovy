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
import org.junit.jupiter.params.provider.ValueSource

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
    void javaEntitiesViewpointPreviewReusesConfigurationCacheWithoutOutput() {
        new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-entities'\n"
        new File(testProjectDir, 'schema.xml').text = '<schema name="APP"><tables><table name="EMPLOYEE"><columns><column name="ID" dataType="BIGINT"/></columns></table></tables></schema>'
        new File(testProjectDir, 'viewpoints.yaml').text = 'viewpoints:\n  - id: employees\n    tables: [EMPLOYEE]\n'
        new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
generateJavaEntities {
    schemaFile = layout.projectDirectory.file('schema.xml')
    packageName = 'example'
    viewpointsFile = layout.projectDirectory.file('viewpoints.yaml')
    viewpointId = 'employees'
    dryRun = true
}
"""
        runTwiceWithConfigCache(':generateJavaEntities')
        assertTrue(!new File(testProjectDir, 'build/generated/sources/sqlapp/entities').exists())
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    void replayMigrationsReusesConfigurationCacheAndAlwaysRuns(boolean baseline) {
        new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-replay'\n"
        def sql = new File(testProjectDir, 'sql'); sql.mkdirs()
        new File(sql, '1_create.sql').text = 'CREATE TABLE T(ID INT);'
        if (baseline) {
            new File(sql, '1_create.sql').text = 'INVALID COVERED SQL;'
            new File(testProjectDir, 'baseline.xml').text = '<schema name="PUBLIC"><tables><table name="T"><columns><column name="ID" dataType="INT"/></columns></table></tables></schema>'
        }
        def hsqlDriver = jarPath(org.hsqldb.jdbc.JDBCDriver)
        def hsqlDialect = jarPath(dev.sqlapp.data.db.dialect.hsql.Hsql)
        new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
migration {
    sqlDirectory = file('sql')
    lastChangeNumber = '0'
    showVersionOnly = true
    dataSource { jdbcUrl = 'jdbc:must-never-be-opened:production' }
}
replayMigrations {
    ${baseline ? "baselineSchemaFile = layout.projectDirectory.file('baseline.xml'); baselineVersion = 1L" : ''}
    runtimeClasspath.from(files(${hsqlDriver}, ${hsqlDialect}))
    replayEnabled = true
    outputFile = layout.buildDirectory.file('schema/before.xml')
    dataSource {
        driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
        jdbcUrl = 'jdbc:hsqldb:mem:ccreplay'
        username = 'SA'
        password = ''
    }
}
"""
        def runner = GradleRunner.create().withProjectDir(testProjectDir).withPluginClasspath()
                .withArguments(':replayMigrations', '--configuration-cache', '--offline',
                        '-Dorg.gradle.unsafe.isolated-projects=true', '--stacktrace')
        def first = runner.build()
        assertEquals(TaskOutcome.SUCCESS, first.task(':replayMigrations').outcome)
        assertTrue(first.output.contains('Configuration cache entry stored'), first.output)
        def second = runner.build()
        assertEquals(TaskOutcome.SUCCESS, second.task(':replayMigrations').outcome)
        assertTrue(second.output.contains('Reusing configuration cache'), second.output)
        assertTrue(new File(testProjectDir, 'build/schema/before.xml').text.contains('name="T"'))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    void runnableReplayExampleExecutesWithTheLocalPlugin(boolean baseline) {
        new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'replay-example'\n"
        def example = new File('../examples/gradle').canonicalFile
        new File(testProjectDir, 'replay.gradle').bytes = new File(example, 'replay.gradle').bytes
        new File(testProjectDir, 'replay-baseline.gradle').bytes = new File(example, 'replay-baseline.gradle').bytes
        def sql = new File(testProjectDir, 'src/replay/sql'); sql.mkdirs()
        new File(example, 'src/replay/sql').listFiles().each { source ->
            new File(sql, source.name).bytes = source.bytes
        }
        def baselineSql = new File(testProjectDir, 'src/replay/baseline-sql'); baselineSql.mkdirs()
        new File(example, 'src/replay/baseline-sql').listFiles().each { source ->
            new File(baselineSql, source.name).bytes = source.bytes
        }
        new File(testProjectDir, 'src/replay/baseline.xml').bytes = new File(example, 'src/replay/baseline.xml').bytes
        def hsqlDriver = jarPath(org.hsqldb.jdbc.JDBCDriver)
        def hsqlDialect = jarPath(dev.sqlapp.data.db.dialect.hsql.Hsql)
        new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
apply from: 'replay.gradle'
${baseline ? "apply from: 'replay-baseline.gradle'" : ''}
tasks.named('replayMigrations') {
    runtimeClasspath.from(files(${hsqlDriver}, ${hsqlDialect}))
}
"""
        def result = GradleRunner.create().withProjectDir(testProjectDir).withPluginClasspath()
                .withArguments(':replayMigrations', '--offline', '--stacktrace').build()
        assertEquals(TaskOutcome.SUCCESS, result.task(':replayMigrations').outcome)
        def xml = new File(testProjectDir, baseline ? 'build/schema/replay-baseline-before.xml' : 'build/schema/replay-before.xml').text
        assertTrue(xml.contains('REPLAY_CUSTOMER_VIEW'), xml)
        assertTrue(xml.contains('EMAIL'), xml)
        assertTrue(!xml.contains('__sqlapp_replay_history'), xml)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    void replayGuideExportsAndBothDiffTasksProduceNoSql(boolean multipleSchemas) {
        new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'catalog-replay-example'\n"
        def example = new File('../examples/gradle').canonicalFile
        new File(testProjectDir, 'replay-catalog.gradle').bytes = new File(example, 'replay-catalog.gradle').bytes
        def script = new File(example, 'replay-catalog.gradle').getText('UTF-8').replace('\r\n', '\n')
        def guide = new File('../docs/gradle-plugin/migration-replay.md').getText('UTF-8').replace('\r\n', '\n')
        assertTrue(guide.contains('```groovy\n' + script + '```'), 'Execute the exact catalog example from the guide')
        def sql = new File(testProjectDir, 'sql'); sql.mkdirs()
        new File(sql, '1_public.sql').text = 'CREATE TABLE PUBLIC.CUSTOMER(ID INT NOT NULL, CONSTRAINT CUSTOMER_PK PRIMARY KEY(ID));'
        if (multipleSchemas) new File(sql, '2_app.sql').text = 'CREATE SCHEMA APP AUTHORIZATION DBA; CREATE TABLE APP.EVENT(ID INT NOT NULL, CONSTRAINT EVENT_PK PRIMARY KEY(ID));'
        def hsqlDriver = jarPath(org.hsqldb.jdbc.JDBCDriver)
        def hsqlDialect = jarPath(dev.sqlapp.data.db.dialect.hsql.Hsql)
        new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
def runtime = files(${hsqlDriver}, ${hsqlDialect})
migration {
    sqlDirectory = file('sql')
    dataSource {
        driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
        jdbcUrl = 'jdbc:hsqldb:mem:catalog_target'
        username = 'SA'
        password = ''
    }
}
tasks.named('migration') { runtimeClasspath.from(runtime) }
replayMigrations {
    runtimeClasspath.from(runtime)
    replayEnabled = true
    outputFile = layout.buildDirectory.file('schema/before.xml')
    dataSource {
        driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
        jdbcUrl = 'jdbc:hsqldb:mem:catalog_replay'
        username = 'SA'
        password = ''
    }
}
exportSchemaXml {
    dependsOn tasks.named('migration')
    runtimeClasspath.from(runtime)
    target = 'schema'
    includeSchemas.add('PUBLIC')
    excludeObjects.addAll('changelog', 'changelog_repeatable')
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
    outputFileName = 'target.xml'
    dataSource {
        driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
        jdbcUrl = 'jdbc:hsqldb:mem:catalog_target'
        username = 'SA'
        password = ''
    }
}
${multipleSchemas ? "apply from: 'replay-catalog.gradle'" : ''}
generateDiffSql {
    dependsOn tasks.named('exportSchemaXml')
    originalFile = tasks.named('replayMigrations').flatMap { it.outputFile }
    targetFile = layout.buildDirectory.file('schema/target.xml')
    outputDirectory = layout.buildDirectory.dir('forward')
}
tasks.register('reverseDiff', dev.sqlapp.gradle.plugins.GenerateDiffSqlTask) {
    dependsOn tasks.named('exportSchemaXml')
    originalFile = layout.buildDirectory.file('schema/target.xml')
    targetFile = tasks.named('replayMigrations').flatMap { it.outputFile }
    outputDirectory = layout.buildDirectory.dir('reverse')
}
"""
        def result = GradleRunner.create().withProjectDir(testProjectDir).withPluginClasspath()
                .withArguments(':generateDiffSql', ':reverseDiff', '--offline', '--stacktrace').build()
        assertEquals(TaskOutcome.SUCCESS, result.task(':generateDiffSql').outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(':reverseDiff').outcome)
        ['forward', 'reverse'].each { name ->
            def directory = new File(testProjectDir, 'build/' + name)
            assertTrue(!directory.exists() || directory.listFiles().length == 0, directory.path)
        }
        def before = dev.sqlapp.data.schemas.SchemaUtils.readXml(new File(testProjectDir, 'build/schema/before.xml'))
        def target = dev.sqlapp.data.schemas.SchemaUtils.readXml(new File(testProjectDir, 'build/schema/target.xml'))
        if (multipleSchemas) {
            assertEquals(['APP', 'PUBLIC'], before.schemas.collect { it.name })
            assertEquals(before.schemas.collect { it.name }, target.schemas.collect { it.name })
            assertTrue(target.roles.isEmpty())
            assertTrue(target.users.isEmpty())
            assertTrue(target.settings.isEmpty())
            assertTrue(target.objectPrivileges.isEmpty())
        } else {
            assertEquals('PUBLIC', before.name)
            assertEquals('PUBLIC', target.name)
        }
    }

    @ParameterizedTest
    @CsvSource(['false, false', 'false, true', 'true, false', 'true, true'])
    void declarativeConvertersReuseCache(boolean isolated, boolean factory) {
        new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-converters'\n"
        new File(testProjectDir, 'input').mkdirs()
        new File(testProjectDir, 'input/items.jsonl').text = '{"NAME":"  item  ","VALUE":12,"FLAG":true}\n'
        File customClasses = new File(testProjectDir, 'custom-classes'); customClasses.mkdirs()
        File converterSource = new File(testProjectDir, 'PrefixConverter.java')
        converterSource.text = '''public class PrefixConverter extends dev.sqlapp.data.converter.StringConverter {
    private String prefix;
    public void setPrefix(String prefix) { this.prefix = prefix; }
    public String format(String value) { return value == null ? null : prefix + value.trim(); }
}'''
        File factorySource = new File(testProjectDir, 'PrefixFactory.java')
        factorySource.text = '''public class PrefixFactory implements dev.sqlapp.gradle.plugins.extension.ConverterFactory {
    public dev.sqlapp.data.converter.Converter<?> create(dev.sqlapp.data.converter.Converters registry, java.util.Map<String, String> parameters) {
        PrefixConverter converter = new PrefixConverter();
        converter.setPrefix(parameters.get("prefix"));
        return converter;
    }
}'''
        String compileClasspath = [dev.sqlapp.data.converter.StringConverter,
                dev.sqlapp.gradle.plugins.extension.ConverterFactory].collect {
                    new File(it.protectionDomain.codeSource.location.toURI()).path
                }.join(File.pathSeparator)
        assertEquals(0, javax.tools.ToolProvider.systemJavaCompiler.run(null, null, null,
                '-classpath', compileClasspath, '-d', customClasses.path, converterSource.path, factorySource.path))
        String registration = factory
                ? "registerFactory(String, 'PrefixFactory', [prefix: 'custom:'])"
                : "register(String, 'PrefixConverter', [prefix: 'custom:'])"
        new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
tasks.register('convertData', dev.sqlapp.gradle.plugins.ConvertDataTask) {
    directory = file('input')
    includes.add('**/*.jsonl')
    outputDirectory = layout.buildDirectory.dir('converted')
    outputFileType = 'csv'
    runtimeClasspath.from(files('custom-classes'))
    converters {
        number { outputPattern = '000.00'; locale = 'en-US' }
        booleanValues { trueString = 'true' }
        string { trim = 'BOTH' }
        forType(Integer) { outputPattern = '0000' }
        ${registration}
    }
    doLast { task ->
        def registry = task.internalCommand().converters
        assert registry.convertString(12) == '0012'
        assert registry.convertString(true) == 'true'
        assert registry.convertString('  item  ') == 'custom:item'
    }
}
"""
        runTwiceWithConfigCache(':convertData', isolated, {
            def csv = new File(testProjectDir, 'build/converted/input/items.csv').getText('UTF-8')
            assertTrue(csv.contains('custom:item'), csv)
            assertTrue(csv.contains('true'), csv)
            assertTrue(csv.contains('012.00'), csv)
        })
    }

    @Test
    void converterExampleExecutesWithCache() {
        new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-converter-example'\n"
        new File(testProjectDir, 'build.gradle').text = "plugins { id 'dev.sqlapp.db' }\n" +
                new File('../examples/gradle/converters.gradle').getText('UTF-8')
        def input = new File(testProjectDir, 'src/converters'); input.mkdirs()
        new File(input, 'items.jsonl').text = new File('../examples/gradle/src/converters/items.jsonl').getText('UTF-8')
        runTwiceWithConfigCache(':convertFormattedCsv', true, {
            def outputs = []
            new File(testProjectDir, 'build/formatted-csv').eachFileRecurse { if (it.name == 'items.csv') outputs.add(it) }
            assertEquals(1, outputs.size())
            String text = outputs[0].getText('UTF-8')
            assertTrue(text.contains('012.00'), text)
            assertTrue(text.contains('sample'), text)
            assertTrue(!text.contains('  sample  '), text)
        })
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

	@Test
	void testDataProvidersAreLoadedFromTheRuntimeClasspath() {
		def dbPath = new File(testProjectDir, 'hsqldb/testdata').absolutePath.replace('\\', '/')
		def conn = java.sql.DriverManager.getConnection("jdbc:hsqldb:file:${dbPath};shutdown=true", 'SA', '')
		try {
			conn.createStatement().execute('CREATE TABLE CUSTOMERS (ID INTEGER PRIMARY KEY, EMAIL VARCHAR(100), ZIP_CODE VARCHAR(8))')
		} finally {
			conn.close()
		}
		def hsqlDriver = jarPath(org.hsqldb.jdbc.JDBCDriver)
		def hsqlDialect = jarPath(dev.sqlapp.data.db.dialect.hsql.Hsql)
		def testData = jarPath(dev.sqlapp.testdata.JapaneseTestDataProvider)
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-testdata'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
def dbRuntime = files(${hsqlDriver}, ${hsqlDialect}, ${testData})
def db = {
    driverClassName = 'org.hsqldb.jdbc.JDBCDriver'
    jdbcUrl = 'jdbc:hsqldb:file:${dbPath};shutdown=true'
    username = 'SA'
    password = ''
}
tasks.register('genCfg', dev.sqlapp.gradle.plugins.GenerateDataConfigTask) {
    runtimeClasspath.from(dbRuntime)
    dataSource(db)
    includeSchemas = ['PUBLIC']
    outputDirectory = file('gen')
    fileType = 'YAML'
    dataLocale = 'ja-JP'
}
tasks.register('genData', dev.sqlapp.gradle.plugins.GenerateDataTask) {
    runtimeClasspath.from(dbRuntime)
    dataSource(db)
    includeSchemas = ['PUBLIC']
    directory = file('gen')
    includes.add('**/*.yaml')
    dataFilter = ['address.postalCode': ['10*', '90*']]
    preview = true
    previewReportFile = file('preview.json')
    evaluator.addAllStaticMethodsImport(Functions)
    evaluator { addPackageImport('java.math') }
}
tasks.register('genFile', dev.sqlapp.gradle.plugins.GenerateDataFileTask) {
    runtimeClasspath.from(dbRuntime)
    dataSource(db)
    includeSchemas = ['PUBLIC']
    directory = file('gen')
    includes.add('**/*.yaml')
    dataFilter = ['address.postalCode': ['10*', '90*']]
    outputDirectory = file('files')
    evaluator.addAllStaticMethodsImport(Functions)
    evaluator { addPackageImport('java.math') }
}
tasks.register('genTree', dev.sqlapp.gradle.plugins.GenerateDataTreeJsonlTask) {
    runtimeClasspath.from(dbRuntime)
    dataSource(db)
    includeSchemas = ['PUBLIC']
    directory = file('gen')
    includes.add('**/*.yaml')
    dataFilter = ['address.postalCode': ['10*', '90*']]
    outputFile = file('tree.jsonl')
    evaluator.addAllStaticMethodsImport(Functions)
    evaluator { addPackageImport('java.math') }
}
class Functions {
    static String tag(Object value) { '<' + value + '>' }
}
"""
		runTwiceWithConfigCache(':genCfg', true) {
			assertTrue(new File(testProjectDir, 'gen/CUSTOMERS.yaml').getText('UTF-8').contains('internet.email'))
		}
		def config = new File(testProjectDir, 'gen/CUSTOMERS.yaml')
		def yaml = config.getText('UTF-8')
		def custom = yaml.replaceAll(/(?m)^ +formatExpression:.*\R/, '').replaceFirst(/generator: "?internet\.email"?/) { it + '\n    formatExpression: "tag(_value) + RoundingMode.UP"' }
		assertTrue(custom != yaml, yaml)
		config.setText(custom, 'UTF-8')
		def verify = { String path ->
			def output = new File(testProjectDir, path).getText('UTF-8')
			assertTrue((output =~ /<[^<>]+@example\.(com|net|org)>UP/).find(), output)
			assertTrue((output =~ /\b(10|90)\d-\d{4}/).find(), output)
		}
		runTwiceWithConfigCache(':genData', true) { verify('preview.json') }
		runTwiceWithConfigCache(':genFile', true) { verify('files/CUSTOMERS.csv') }
		runTwiceWithConfigCache(':genTree', true) { verify('tree.jsonl') }
	}
}
