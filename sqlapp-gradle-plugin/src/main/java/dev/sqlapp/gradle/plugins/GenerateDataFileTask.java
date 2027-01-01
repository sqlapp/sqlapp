/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

import java.time.LocalDateTime;

import org.gradle.api.Action;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.generator.GenerateDataFileCommand;
import dev.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import dev.sqlapp.data.db.command.generator.util.CachedMvelEvaluatorUtils;
import dev.sqlapp.gradle.plugins.properties.CsvEncodingTaskProperty;
import dev.sqlapp.gradle.plugins.properties.FetchSizeTaskProperty;
import dev.sqlapp.gradle.plugins.properties.ForeignKeyDefinitionDirectoryTaskProperty;
import dev.sqlapp.gradle.plugins.properties.GeneratorConfigFactoryTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OnlyCurrentCatalogTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OnlyCurrentSchemaTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OptionalDataSourceTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OutputDirectoryTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OutputFileTypeTaskProperty;
import dev.sqlapp.gradle.plugins.properties.SchemaTargetTaskProperty;
import dev.sqlapp.gradle.plugins.properties.TableTargetTaskProperty;
import dev.sqlapp.gradle.plugins.properties.TargetFileTaskProperty;
import dev.sqlapp.gradle.plugins.properties.UseSchemaNameDirectoryTaskProperty;
import dev.sqlapp.util.eval.mvel.CachedMvelEvaluator;

@DisableCachingByDefault
public abstract class GenerateDataFileTask extends AbstractDirectoryTask<GenerateDataFileCommand>
		implements OptionalDataSourceTaskProperty, TargetFileTaskProperty, OutputDirectoryTaskProperty,
		OutputFileTypeTaskProperty, CsvEncodingTaskProperty, SchemaTargetTaskProperty, TableTargetTaskProperty,
		OnlyCurrentCatalogTaskProperty, OnlyCurrentSchemaTaskProperty, UseSchemaNameDirectoryTaskProperty,
		GeneratorConfigFactoryTaskProperty, ForeignKeyDefinitionDirectoryTaskProperty, FetchSizeTaskProperty {

	@Input
	@Optional
	public abstract Property<Long> getRandomSeed();

	@Input
	@Optional
	public abstract Property<String> getBaseTime();

	/** Language tag, such as ja-JP, of generated names, addresses and similar data. */
	@Input
	@Optional
	public abstract Property<String> getDataLocale();

	/** Accepted values by generator name, such as address.region, for all tables. */
	@Input
	@Optional
	public abstract org.gradle.api.provider.MapProperty<String, java.util.List<String>> getDataFilter();

	@Input
	@Optional
	public abstract Property<Long> getMaxRowsPerTable();

	@Internal
	public abstract DirectoryProperty getAllowedDataDirectory();

	@Input
	public abstract Property<Integer> getParentKeyCacheLimit();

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

	public GenerateDataFileTask() {
		getParentKeyCacheLimit().convention(100000);
	}

	@Override
	protected void beforeRun(GenerateDataFileCommand command) {
		super.beforeRun(command);
		command.setRandomSeed(getRandomSeed().getOrNull());
		command.setDataLocale(getDataLocale().getOrNull());
		if (!getDataFilter().getOrElse(java.util.Map.of()).isEmpty()) {
			command.setDataFilter(getDataFilter().get());
		}
		if (getBaseTime().isPresent()) {
			command.setBaseTime(LocalDateTime.parse(getBaseTime().get()));
		}
		command.setMaxRowsPerTable(getMaxRowsPerTable().getOrNull());
		if (getAllowedDataDirectory().isPresent()) {
			command.setAllowedDataDirectory(getAllowedDataDirectory().get().getAsFile());
		}
		command.setParentKeyCacheLimit(getParentKeyCacheLimit().get());
		if (getEvaluator() != null) {
			command.setEvaluator(getEvaluator());
		}
		if (getGeneratorConfigFactory() != null) {
			command.setGeneratorConfigFactory(getGeneratorConfigFactory());
		}
	}

	@Override
	protected GenerateDataFileCommand createCommand() {
		return new GenerateDataFileCommand();
	}
}
