package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import dev.sqlapp.data.db.command.generator.GenerateDataInsertCommand
import java.time.LocalDateTime

class GenerateDataTaskPropertiesTest extends AbstractTaskTest {
    @Test
    void mapsOptionalReproducibilityProperties() {
        def project = createProject(testProjectDir)
        def task = project.tasks.register('generateData', GenerateDataTask).get()
        assertTrue(task.countRowsBeforeInsert.get())
        assertFalse(task.preview.get())
        assertEquals(10, task.previewLimit.get())
        task.preview.set(true)
        task.previewLimit.set(3)
        task.failOnPreviewDiagnostics.set(true)
        def reportFile = new File(testProjectDir, 'preview-report.json')
        task.previewReportFile.set(reportFile)
        task.maxRowsPerTable.set(500L)
        task.allowCustomSqlHooks.set(false)
        task.allowedDataDirectory.set(testProjectDir)
        task.countRowsBeforeInsert.set(false)
        assertFalse(task.randomSeed.present)
        assertFalse(task.baseTime.present)
        task.directory.set(testProjectDir)
        task.includes.set([])
        task.excludes.set([])
        task.randomSeed.set(42L)
        task.baseTime.set('2026-01-02T03:04:00')
        assertFalse(task.dataLocale.present)
        task.dataLocale.set('ja-JP')
        def command = new GenerateDataInsertCommand()
        task.beforeRun(command)
        assertFalse(command.countRowsBeforeInsert)
        assertTrue(command.preview)
        assertEquals(3, command.previewLimit)
        assertTrue(command.failOnPreviewDiagnostics)
        assertEquals(reportFile, command.previewReportFile)
        assertEquals(500L, command.maxRowsPerTable)
        assertFalse(command.allowCustomSqlHooks)
        assertEquals(testProjectDir, command.allowedDataDirectory)
        assertEquals(42L, command.randomSeed)
        assertEquals('ja-JP', command.dataLocale)
        assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4), command.baseTime)
    }
    @Test
    void previewExampleRegistersTaskWithExistingConfiguration() {
        settingsFile.text = "rootProject.name = 'generator-preview-example'"
        buildFile.text = """
plugins { id 'dev.sqlapp.db' }
tasks.register('generateData', dev.sqlapp.gradle.plugins.GenerateDataTask) {
    directory.set(layout.projectDirectory)
    includeSchemas.add('PUBLIC')
}
tasks.register('verifyPreviewExample') {
    doLast {
        def previewTask = tasks.named('previewData').get()
        assert previewTask.preview.get()
        assert previewTask.previewLimit.get() == 10
        assert previewTask.includeSchemas.get() == ['PUBLIC']
        assert previewTask.directory.get().asFile == projectDir
        println 'preview example configured'
    }
}
"""
        def initScript = new File('../docs/examples/generator-preview/preview.init.gradle').canonicalFile
        assertTrue(initScript.isFile())
        def result = org.gradle.testkit.runner.GradleRunner.create()
            .withProjectDir(testProjectDir).withPluginClasspath()
            .withArguments('-I', initScript.absolutePath, 'verifyPreviewExample', '--stacktrace').build()
        assertTrue(result.output.contains('preview example configured'))
    }

    @Test
    void mapsTreeJsonlGenerateAndInsertTaskProperties() {
        def project = createProject(testProjectDir)
        def genTask = project.tasks.register('generateTreeJsonl', GenerateDataTreeJsonlTask).get()
        def outFile = new File(testProjectDir, 'tree.jsonl')
        genTask.directory.set(testProjectDir)
        genTask.includes.set([])
        genTask.excludes.set([])
        genTask.outputFile.set(outFile)
        genTask.rootTableName.set('ORDERS')
        genTask.randomSeed.set(7L)
        genTask.dataLocale.set('ja-JP')
        genTask.dataFilter.put('address.region', ['東京都'])
        genTask.baseTime.set('2026-05-01T09:00:00')
        genTask.maxRootRows.set(100L)
        genTask.omitIdentityColumns.set(false)
        genTask.omitTreeForeignKeys.set(false)
        def genCmd = genTask.createCommand()
        genTask.beforeRun(genCmd)
        assertEquals(outFile, genCmd.outputFile)
        assertEquals('ORDERS', genCmd.rootTableName)
        assertEquals(7L, genCmd.randomSeed)
        assertEquals('ja-JP', genCmd.dataLocale)
        assertEquals(['address.region': ['東京都']], genCmd.dataFilter)
        assertEquals(LocalDateTime.of(2026, 5, 1, 9, 0), genCmd.baseTime)
        assertEquals(100L, genCmd.maxRootRows)
        assertFalse(genCmd.omitIdentityColumns)
        assertFalse(genCmd.omitTreeForeignKeys)

        def insertTask = project.tasks.register('insertTreeJsonl', InsertDataTreeJsonlTask).get()
        insertTask.inputFile.set(outFile)
        insertTask.rootTableName.set('ORDERS')
        insertTask.rootBatchSize.set(50)
        insertTask.commitEveryRootBatches.set(2L)
        def insertCmd = insertTask.createCommand()
        insertTask.beforeRun(insertCmd)
        assertEquals(outFile, insertCmd.inputFile)
        assertEquals('ORDERS', insertCmd.rootTableName)
        assertEquals(50, insertCmd.rootBatchSize)
        assertEquals(2L, insertCmd.commitEveryRootBatches)
    }

    @Test
    void mapsDataLocaleOfTheConfigTask() {
        def project = createProject(testProjectDir)
        def task = project.tasks.register('generateDataConfig', GenerateDataConfigTask).get()
        task.dataLocale.set('ja-JP')
        def command = task.createCommand()
        task.beforeRun(command)
        assertEquals('ja-JP', command.dataLocale)
    }

    @Test
    void mapsGenerateDataFileTaskProperties() {
        def project = createProject(testProjectDir)
        def fileTask = project.tasks.register('generateDataCsv', GenerateDataFileTask).get()
        fileTask.directory.set(testProjectDir)
        fileTask.includes.set([])
        fileTask.excludes.set([])
        fileTask.randomSeed.set(9L)
        fileTask.dataLocale.set('en-US')
        fileTask.baseTime.set('2026-05-01T09:00:00')
        fileTask.maxRowsPerTable.set(250L)
        fileTask.parentKeyCacheLimit.set(5000)
        def fileCmd = fileTask.createCommand()
        fileTask.beforeRun(fileCmd)
        assertEquals(9L, fileCmd.randomSeed)
        assertEquals('en-US', fileCmd.dataLocale)
        assertEquals(null, fileCmd.dataFilter)
        assertEquals(LocalDateTime.of(2026, 5, 1, 9, 0), fileCmd.baseTime)
        assertEquals(250L, fileCmd.maxRowsPerTable)
        assertEquals(5000, fileCmd.parentKeyCacheLimit)
    }

}
