/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.*

import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import dev.sqlapp.data.db.datatype.DataType
import dev.sqlapp.data.schemas.Catalog
import dev.sqlapp.data.schemas.Column
import dev.sqlapp.data.schemas.Schema
import dev.sqlapp.data.schemas.Table
import dev.sqlapp.jdbc.client.DbTable
import dev.sqlapp.jdbc.client.EntityGenerationOptions.TableSelector

class GenerateJavaEntitiesTaskTest {

	@TempDir
	File directory

	private static String jar(Class<?> type) {
		return "'" + new File(type.protectionDomain.codeSource.location.toURI()).path.replace('\\', '/') + "'"
	}

	private void fixture(String configuration = '') {
		new File(directory, 'settings.gradle').text = "rootProject.name = 'java-entities'\n"
		new File(directory, 'build.gradle').text = """plugins { id 'java'; id 'dev.sqlapp.db' }
dependencies { implementation files(${jar(DbTable)}, ${jar(Catalog)}) }
generateJavaEntities {
    schemaFile = layout.projectDirectory.file('schema.xml')
    packageName = 'example.generated'
    ${configuration}
}
"""
		Catalog catalog = new Catalog('SOURCE')
		Schema schema = new Schema('APP')
		catalog.schemas.add(schema)
		Table table = new Table('EMPLOYEE')
		schema.tables.add(table)
		table.columns.add(new Column('ID').setDataType(DataType.BIGINT).setNotNull(true))
		table.columns.add(new Column('STATE').setDataType(DataType.VARCHAR).setLength(20))
		table.setPrimaryKey('PK_EMPLOYEE', table.columns.first())
		catalog.writeXml(new File(directory, 'schema.xml'))
	}

	private GradleRunner runner(String... arguments) {
		return GradleRunner.create().withProjectDir(directory).withPluginClasspath()
				.withArguments((arguments as List) + ['--configuration-cache', '--offline', '--stacktrace'])
	}

	private File generated() {
		return new File(directory, 'build/generated/sources/sqlapp/entities')
	}

	@Test
	void defaultsAndEveryPropertyReachTheCommand() {
		def project = ProjectBuilder.builder().withProjectDir(directory).build()
		project.pluginManager.apply('java')
		project.pluginManager.apply(DbPlugin)
		def task = project.tasks.named('generateJavaEntities', GenerateJavaEntitiesTask).get()
		assertFalse(task.tables.present)
		assertFalse(task.dryRun.get())
		assertTrue(task.validationClasspath.empty)
		assertEquals(new File(directory, 'build/generated/sources/sqlapp/entities'), task.outputDirectory.get().asFile)
		task.schemaFile.set(new File(directory, 'schema.xml'))
		task.packageName.set('example')
		task.outputDirectory.set(new File(directory, 'output'))
		task.configFile.set(new File(directory, 'overrides.yml'))
		task.addTable('SOURCE', 'APP', 'EMPLOYEE')
		task.viewpointsFile.set(new File(directory, 'viewpoints.yml'))
		task.viewpointId.set('employees')
		task.validationClasspath.from(new File(directory, 'types.jar'))
		task.dryRun.set(true)
		def command = task.internalCommand()
		task.beforeRun(command)
		assertEquals(task.schemaFile.get().asFile, command.schemaFile)
		assertEquals('example', command.packageName)
		assertEquals(task.outputDirectory.get().asFile, command.outputDirectory)
		assertEquals(task.configFile.get().asFile, command.configFile)
		assertEquals([new TableSelector('SOURCE', 'APP', 'EMPLOYEE')], command.tables)
		assertEquals(task.viewpointsFile.get().asFile, command.viewpointsFile)
		assertEquals('employees', command.viewpointId)
		assertEquals([new File(directory, 'types.jar')], command.validationClasspath)
		assertTrue(command.dryRun)
		assertFalse(task.publishedOutputDirectory.present)
	}

	@Test
	void registrationDefaultsRerunAndConfigurationCacheWithoutCompilation() {
		fixture("addTable('EMPLOYEE')")
		def first = runner('generateJavaEntities').build()
		assertEquals(TaskOutcome.SUCCESS, first.task(':generateJavaEntities').outcome)
		assertNull(first.task(':compileJava'))
		assertTrue(new File(generated(), 'example/generated/Employee.java').isFile())
		assertTrue(new File(generated(), 'sqlapp-entities-manifest.json').isFile())
		def second = runner('generateJavaEntities').build()
		assertTrue(second.output.contains('Reusing configuration cache.'), second.output)
		assertEquals(TaskOutcome.UP_TO_DATE, second.task(':generateJavaEntities').outcome)
		def forced = runner('generateJavaEntities', '--rerun-tasks').build()
		assertEquals(TaskOutcome.SUCCESS, forced.task(':generateJavaEntities').outcome)
	}

	@Test
	void sourceSetIsConnectedOnlyWhenExplicitlyConfigured() {
		fixture()
		def unconnected = runner('compileJava').build()
		assertNull(unconnected.task(':generateJavaEntities'))
		assertFalse(generated().exists())
		new File(directory, 'build.gradle') << '''
sourceSets.main.java.srcDir(tasks.named('generateJavaEntities'))
'''
		def connected = runner('compileJava').build()
		assertEquals(TaskOutcome.SUCCESS, connected.task(':generateJavaEntities').outcome)
		assertEquals(TaskOutcome.SUCCESS, connected.task(':compileJava').outcome)
		assertTrue(new File(directory, 'build/classes/java/main/example/generated/Employee.class').isFile())
		def again = runner('compileJava').build()
		assertTrue(again.output.contains('Reusing configuration cache.'), again.output)
		assertEquals(TaskOutcome.UP_TO_DATE, again.task(':compileJava').outcome)
	}

	@Test
	void dryRunDoesNotCreateOutputAndExplicitEmptySelectionFails() {
		fixture()
		assertEquals(TaskOutcome.SUCCESS, runner('generateJavaEntities', '--preview').build()
				.task(':generateJavaEntities').outcome)
		assertFalse(generated().exists())
		new File(directory, 'build.gradle') << "\ngenerateJavaEntities { tables = [] }\n"
		def failed = runner('generateJavaEntities').buildAndFail()
		assertTrue(failed.output.contains('NO_TABLES'), failed.output)
		assertFalse(new File(generated(), 'sqlapp-entities-manifest.json').exists())
	}

	@Test
	void sameProjectEnumDoesNotIntroduceATaskCycle() {
		fixture("configFile = layout.projectDirectory.file('overrides.yml')")
		new File(directory, 'overrides.yml').text = '''tables:
  - table: EMPLOYEE
    columns:
      STATE:
        javaType: example.State
'''
		File source = new File(directory, 'src/main/java/example/State.java')
		source.parentFile.mkdirs()
		source.text = 'package example; public enum State { ACTIVE, INACTIVE }\n'
		new File(directory, 'build.gradle') << '''
sourceSets.main.java.srcDir(tasks.named('generateJavaEntities'))
'''
		def first = runner('compileJava').build()
		assertEquals(TaskOutcome.SUCCESS, first.task(':generateJavaEntities').outcome)
		assertEquals(TaskOutcome.SUCCESS, first.task(':compileJava').outcome)
		assertTrue(first.output.contains('UNVERIFIED_TYPE'), first.output)
		assertTrue(new File(generated(), 'example/generated/Employee.java').text.contains('example.State'))
		assertTrue(runner('compileJava').build().output.contains('Reusing configuration cache.'))
	}

	@Test
	void explicitValidationClasspathIsTrackedAndUsed() {
		fixture("configFile = layout.projectDirectory.file('overrides.yml'); validationClasspath.from('types')")
		File source = new File(directory, 'State.java')
		source.text = 'package external; public enum State { ACTIVE }\n'
		File types = new File(directory, 'types')
		types.mkdirs()
		assertEquals(0, javax.tools.ToolProvider.systemJavaCompiler.run(null, null, null,
				'-d', types.path, source.path))
		new File(directory, 'overrides.yml').text = '''tables:
  - table: EMPLOYEE
    columns:
      STATE:
        javaType: external.State
'''
		def first = runner('generateJavaEntities').build()
		assertFalse(first.output.contains('UNVERIFIED_TYPE'), first.output)
		assertTrue(runner('generateJavaEntities').build().output.contains('Reusing configuration cache.'))
	}
	@Test
	void editedOutputIsRejectedAndDeletionAllowsRecovery() {
		fixture()
		runner('generateJavaEntities').build()
		File source = new File(generated(), 'example/generated/Employee.java')
		source << '\n// handwritten edit\n'
		def failed = runner('generateJavaEntities').buildAndFail()
		assertTrue(failed.output.contains('Employee.java'), failed.output)
		assertTrue(source.text.contains('handwritten edit'))
		assertTrue(source.delete())
		assertEquals(TaskOutcome.SUCCESS, runner('generateJavaEntities').build()
				.task(':generateJavaEntities').outcome)
		assertFalse(source.text.contains('handwritten edit'))
	}

	@Test
	void officialOfflineExampleGeneratesAndCompiles() {
		fixture()
		File root = new File('..').canonicalFile
		File schema = new File(directory, 'schemas/baseline/catalog.xml')
		schema.parentFile.mkdirs()
		schema.bytes = new File(root, 'examples/gradle/schemas/baseline/catalog.xml').bytes
		File script = new File(directory, 'java-entities.gradle')
		script.bytes = new File(root, 'examples/gradle/java-entities.gradle').bytes
		new File(directory, 'build.gradle') << "\napply from: 'java-entities.gradle'\n"
		def preview = runner('generateJavaEntities', '--preview').build()
		assertEquals(TaskOutcome.SUCCESS, preview.task(':generateJavaEntities').outcome)
		assertFalse(generated().exists())
		def compile = runner('compileJava', '-PcompileEntities=true').build()
		assertEquals(TaskOutcome.SUCCESS, compile.task(':generateJavaEntities').outcome)
		assertEquals(TaskOutcome.SUCCESS, compile.task(':compileJava').outcome)
		assertTrue(new File(generated(), 'example/entities/Customers.java').isFile())
	}

	@Test
	void jsonBeanAndGenericMapCompileWithTheProjectAndReuseConfigurationCache() {
		fixture("configFile = layout.projectDirectory.file('overrides.yml')")
		new File(directory, 'overrides.yml').text = """tables:
  - table: EMPLOYEE
    columns:
      STATE:
        javaType: java.util.Map<java.lang.String, java.util.List<example.Body>>
        json: true
        ignoreUnknownProperties: true
"""
		File bean = new File(directory, 'src/main/java/example/Body.java')
		bean.parentFile.mkdirs()
		bean.text = 'package example; public class Body { public String title; public Body() {} }'
		new File(directory, 'build.gradle') << "\nsourceSets.main.java.srcDir(tasks.named('generateJavaEntities'))\n"
		def first = runner('compileJava').build()
		assertEquals(TaskOutcome.SUCCESS, first.task(':generateJavaEntities').outcome)
		assertEquals(TaskOutcome.SUCCESS, first.task(':compileJava').outcome)
		assertTrue(first.output.contains('UNVERIFIED_TYPE'), first.output)
		assertTrue(new File(generated(), 'example/generated/Employee.java').text.contains('DbJson'))
		def second = runner('compileJava').build()
		assertTrue(second.output.contains('Reusing configuration cache.'), second.output)
		assertEquals(TaskOutcome.UP_TO_DATE, second.task(':generateJavaEntities').outcome)
	}

}
