/**
 * Copyright (C) 2007-2025 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-gradle-plugin.
 *
 * sqlapp-gradle-plugin is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-gradle-plugin is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-gradle-plugin.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.gradle.plugins;

import org.gradle.api.Action;
import org.gradle.api.tasks.Internal;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.generator.GenerateDataInsertCommand;
import dev.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import dev.sqlapp.data.db.command.generator.util.CachedMvelEvaluatorUtils;
import dev.sqlapp.data.db.sql.TableOptions;
import dev.sqlapp.gradle.plugins.properties.BatchesPerCommitTaskProperty;
import dev.sqlapp.gradle.plugins.properties.DmlBatchSizeTaskProperty;
import dev.sqlapp.gradle.plugins.properties.FetchSizeTaskProperty;
import dev.sqlapp.gradle.plugins.properties.ForeignKeyDefinitionDirectoryTaskProperty;
import dev.sqlapp.gradle.plugins.properties.GeneratorConfigFactoryTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OnlyCurrentCatalogTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OnlyCurrentSchemaTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OptionalDataSourceTaskProperty;
import dev.sqlapp.gradle.plugins.properties.SchemaTargetTaskProperty;
import dev.sqlapp.gradle.plugins.properties.TableOptionsTaskProperty;
import dev.sqlapp.gradle.plugins.properties.TableTargetTaskProperty;
import dev.sqlapp.gradle.plugins.properties.TargetFileTaskProperty;
import dev.sqlapp.gradle.plugins.properties.UseSchemaNameDirectoryTaskProperty;
import dev.sqlapp.util.eval.mvel.CachedMvelEvaluator;

@DisableCachingByDefault
public abstract class GenerateDataTask extends AbstractDirectoryTask<GenerateDataInsertCommand>
		implements OptionalDataSourceTaskProperty, TargetFileTaskProperty, TableOptionsTaskProperty,
		BatchesPerCommitTaskProperty, SchemaTargetTaskProperty, TableTargetTaskProperty,
		OnlyCurrentCatalogTaskProperty, OnlyCurrentSchemaTaskProperty, UseSchemaNameDirectoryTaskProperty,
		GeneratorConfigFactoryTaskProperty, ForeignKeyDefinitionDirectoryTaskProperty, FetchSizeTaskProperty,
		DmlBatchSizeTaskProperty {

	public void call(Action<GenerateDataTask> cons) {
		cons.execute(this);
	}

	@org.gradle.api.tasks.Input
	@org.gradle.api.tasks.Optional
	public abstract org.gradle.api.provider.Property<Long> getRandomSeed();

	/** ISO local date/time exposed to generation expressions as _baseTime. */
	@org.gradle.api.tasks.Input
	@org.gradle.api.tasks.Optional
	public abstract org.gradle.api.provider.Property<String> getBaseTime();

	/** Language tag, such as ja-JP, of generated names, addresses and similar data. */
	@org.gradle.api.tasks.Input
	@org.gradle.api.tasks.Optional
	public abstract org.gradle.api.provider.Property<String> getDataLocale();

	/** Accepted values by generator name, such as address.region, for all tables. */
	@org.gradle.api.tasks.Input
	@org.gradle.api.tasks.Optional
	public abstract org.gradle.api.provider.MapProperty<String, java.util.List<String>> getDataFilter();

	/** Keep exact progress by default; false avoids count-only source scans. */
	@org.gradle.api.tasks.Input
	public abstract org.gradle.api.provider.Property<Boolean> getCountRowsBeforeInsert();

	/** Generate samples without INSERT or lifecycle SQL hooks. */
	@org.gradle.api.tasks.Input
	public abstract org.gradle.api.provider.Property<Boolean> getPreview();

	/** Maximum sample rows per table generator configuration. */
	@org.gradle.api.tasks.Input
	public abstract org.gradle.api.provider.Property<Integer> getPreviewLimit();

	/** Optional JSON or YAML file receiving structured preview rows, diagnostics and notes. */
	@org.gradle.api.tasks.OutputFile
	@org.gradle.api.tasks.Optional
	public abstract org.gradle.api.file.RegularFileProperty getPreviewReportFile();

	/** Fail preview execution when any schema diagnostic is detected. */
	@org.gradle.api.tasks.Input
	public abstract org.gradle.api.provider.Property<Boolean> getFailOnPreviewDiagnostics();

	/** Optional hard cap on generated rows per table. */
	@org.gradle.api.tasks.Input
	@org.gradle.api.tasks.Optional
	public abstract org.gradle.api.provider.Property<Long> getMaxRowsPerTable();

	/** When false, rejects custom initializeSql, finalizeSql, and insertSql. */
	@org.gradle.api.tasks.Input
	public abstract org.gradle.api.provider.Property<Boolean> getAllowCustomSqlHooks();

	/** Optional directory restricting fileIterator/fileIteratorRecursive access. */
	@Internal
	public abstract org.gradle.api.file.DirectoryProperty getAllowedDataDirectory();

	/**
	 * JDBC_BATCH (default), AUTO (vendor bulk insert such as COPY when possible) or
	 * NATIVE (vendor bulk insert required).
	 */
	@org.gradle.api.tasks.Input
	@org.gradle.api.tasks.Optional
	public abstract org.gradle.api.provider.Property<String> getInsertMethod();

	public GenerateDataTask() {
		getPreview().convention(false);
		getPreviewLimit().convention(10);
		getFailOnPreviewDiagnostics().convention(false);
		getAllowCustomSqlHooks().convention(true);
		getCountRowsBeforeInsert().convention(true);
	}

	private TableOptions tableOptions;

	@Internal
	public TableOptions getTableOptions() {
		return this.tableOptions;
	}

	public void setTableOptions(TableOptions tableOptions) {
		this.tableOptions = tableOptions;
	}

	private CachedMvelEvaluator evaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();

	@Internal
	public CachedMvelEvaluator getEvaluator() {
		return this.evaluator;
	}

	public void setEvaluator(CachedMvelEvaluator evaluator) {
		this.evaluator = evaluator;
	}

	public void evaluator(Action<CachedMvelEvaluator> cons) {
		cons.execute(getEvaluator());
	}

	private TableGeneratorConfigFactory generatorConfigFactory = new TableGeneratorConfigFactory();

	@Internal
	@Override
	public TableGeneratorConfigFactory getGeneratorConfigFactory() {
		return this.generatorConfigFactory;
	}

	@Override
	public void setGeneratorConfigFactory(TableGeneratorConfigFactory generatorConfigFactory) {
		this.generatorConfigFactory = generatorConfigFactory;
	}

	@Override
	protected void beforeRun(GenerateDataInsertCommand command) {
		super.beforeRun(command);
		command.setCountRowsBeforeInsert(getCountRowsBeforeInsert().get());
		command.setPreview(getPreview().get());
		command.setPreviewLimit(getPreviewLimit().get());
		if (getPreviewReportFile().isPresent()) {
			command.setPreviewReportFile(getPreviewReportFile().get().getAsFile());
		}
		command.setFailOnPreviewDiagnostics(getFailOnPreviewDiagnostics().get());
		command.setMaxRowsPerTable(getMaxRowsPerTable().getOrNull());
		command.setAllowCustomSqlHooks(getAllowCustomSqlHooks().get());
		if (getAllowedDataDirectory().isPresent()) {
			command.setAllowedDataDirectory(getAllowedDataDirectory().get().getAsFile());
		}
		if (getInsertMethod().isPresent()) {
			command.setInsertMethod(getInsertMethod().get());
		}
		command.setRandomSeed(getRandomSeed().getOrNull());
		command.setDataLocale(getDataLocale().getOrNull());
		if (!getDataFilter().getOrElse(java.util.Map.of()).isEmpty()) {
			command.setDataFilter(getDataFilter().get());
		}
		if (getBaseTime().isPresent()) {
			command.setBaseTime(java.time.LocalDateTime.parse(getBaseTime().get()));
		}
		if (getTableOptions() != null) {
			command.setTableOptions(getTableOptions());
		}
		if (getEvaluator() != null) {
			command.setEvaluator(getEvaluator());
		}
		if (getGeneratorConfigFactory() != null) {
			command.setGeneratorConfigFactory(this.getGeneratorConfigFactory());
		}
	}

	@Override
	protected GenerateDataInsertCommand createCommand() {
		return new GenerateDataInsertCommand();
	}
}