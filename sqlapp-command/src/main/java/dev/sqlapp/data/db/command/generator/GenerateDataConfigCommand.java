/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.command.generator;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.command.AbstractTableCommand;
import dev.sqlapp.data.db.command.dataconfig.ConfigFileType;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import dev.sqlapp.data.db.command.properties.ForeignKeyDefinitionDirectoryProperty;
import dev.sqlapp.data.db.command.properties.GeneratorConfigFactoryProperty;
import dev.sqlapp.data.db.command.properties.OutputDirectoryProperty;
import dev.sqlapp.data.db.command.properties.RowAmplificationFactorProperty;
import dev.sqlapp.data.db.command.properties.SqlTypeProperty;
import dev.sqlapp.data.db.command.properties.TargetFileProperty;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.SchemaTypeHandler;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.VirtualForeignKeyLoader;
import dev.sqlapp.data.schemas.function.ExceptionSupplier;
import dev.sqlapp.util.CommonUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * Generate Data and Insert Command
 */
@Getter
@Setter
public class GenerateDataConfigCommand extends AbstractTableCommand implements TargetFileProperty, SqlTypeProperty,
		OutputDirectoryProperty, RowAmplificationFactorProperty, ForeignKeyDefinitionDirectoryProperty,
		GeneratorConfigFactoryProperty {
	/**
	 * SQL Type
	 */
	private SqlType sqlType = SqlType.INSERT;

	/** file input */
	private File targetFile;
	/** file directory */
	private File outputDirectory = new File("./");
	/** fileType */
	private ConfigFileType fileType = ConfigFileType.EXCEL;
	/** locale */
	private Locale locale = Locale.getDefault();
	/** Virtual foreign Key definitions */
	private File foreignKeyDefinitionDirectory = null;
	/** TableDataGeneratorConfigFactory */
	private TableGeneratorConfigFactory generatorConfigFactory = new TableGeneratorConfigFactory();
	/** What to do when a configuration file already exists. */
	private GeneratorConfigOverwriteMode overwriteMode = GeneratorConfigOverwriteMode.OVERWRITE;

	public void setOverwriteMode(GeneratorConfigOverwriteMode overwriteMode) {
		this.overwriteMode = overwriteMode == null ? GeneratorConfigOverwriteMode.OVERWRITE : overwriteMode;
	}

	public void setOverwriteMode(String overwriteMode) {
		setOverwriteMode(GeneratorConfigOverwriteMode.parse(overwriteMode));
	}

	private VirtualForeignKeyLoader createVirtualForeignKeyLoader() {
		VirtualForeignKeyLoader loader = new VirtualForeignKeyLoader();
		return loader;
	}

	@Override
	protected void doRun() {
		final List<File> files = CommonUtils.list();
		if (targetFile != null) {
			final List<Table> tables = readFromFile(targetFile);
			final Dialect dialect = getDialect(tables);
			execute(() -> {
				// Virtual foreign keys were already applied while reading the file.
				outputFiles(files, () -> dialect, () -> tables, false);
			});
		} else {
			execute(getDataSource(), connection -> {
				final Dialect dialect = this.getDialect(connection);
				outputFiles(files, () -> dialect, () -> getTables(dialect, connection), true);
			});
		}
		doRunAfter(files);
	}

	private Dialect getDialect(List<Table> tables) {
		for (Table table : tables) {
			return table.getDialect();
		}
		return null;
	}

	private List<Table> readFromFile(File inputFile) {
		try {
			DbCommonObject<?> obj = SchemaUtils.readXml(inputFile);
			VirtualForeignKeyLoader loader = createVirtualForeignKeyLoader();
			SchemaTypeHandler handher = new SchemaTypeHandler();
			handher.setCatalogConsumer(catalog -> {
				loader.load(catalog, getForeignKeyDefinitionDirectory());
			});
			handher.setSchemaConsumer(schema -> {
				loader.load(schema, getForeignKeyDefinitionDirectory());
			});
			handher.setTablesConsumer(tables -> {
				loader.loadTables(tables, getForeignKeyDefinitionDirectory());
			});
			handher.apply(obj);
			return SchemaUtils.toTables(obj);
		} catch (IOException e) {
			throw new RuntimeException(e);
		}
	}

	private void outputFiles(List<File> files, Supplier<Dialect> dialectSuppier,
			ExceptionSupplier<List<Table>> tableListSuppier, boolean loadVirtualForeignKeys)
			throws FileNotFoundException, IOException {
		final Dialect dialect = dialectSuppier.get();
		List<Table> tables;
		try {
			tables = tableListSuppier.get();
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
		// Schema XML contains every table; a database was already read with the filters.
		final List<Table> selected = filterTables(tables);
		if (selected.isEmpty()) {
			info("No table found. includeSchemas=" + Arrays.toString(this.getIncludeSchemas()) + ", excludeSchemas="
					+ Arrays.toString(this.getExcludeSchemas()) + ", includeTables="
					+ Arrays.toString(this.getIncludeTables()) + ", excludeTables="
					+ Arrays.toString(this.getExcludeTables()));
			return;
		}
		if (loadVirtualForeignKeys && getForeignKeyDefinitionDirectory() != null) {
			VirtualForeignKeyLoader loader = createVirtualForeignKeyLoader();
			loader.loadTables(tables, getForeignKeyDefinitionDirectory());
		}
		File dir = this.getOutputDirectory();
		if (!dir.exists()) {
			dir.mkdirs();
		}
		// Tables with the same name in different schemas would overwrite each other's
		// configuration file, so their file names are qualified with the schema name.
		final Map<String, Long> nameCounts = tables.stream()
				.collect(Collectors.groupingBy(t -> t.getName().toUpperCase(Locale.ROOT), Collectors.counting()));
		for (Table table : selected) {
			final boolean duplicated = nameCounts.get(table.getName().toUpperCase(Locale.ROOT)) > 1;
			final String baseName = duplicated && !CommonUtils.isBlank(table.getSchemaName())
					? table.getSchemaName() + "." + table.getName()
					: table.getName();
			files.add(writeFile(table, dir, dialect, baseName));
		}
	}

	protected void doRunAfter(List<File> files) {

	}

	private File writeFile(Table table, File dir, Dialect dialect, String baseName)
			throws FileNotFoundException, IOException {
		warn(TableGeneratorConfigFactory.getForeignKeyWarning(table));
		final File target = this.getGeneratorConfigFactory().getConfigFile(dir, fileType, baseName);
		if (target.exists()) {
			switch (overwriteMode) {
			case SKIP:
				info("Generator config exists and is kept. file=" + target.getAbsolutePath());
				return target;
			case FAIL:
				throw new IllegalStateException("Generator config already exists. file=" + target.getAbsolutePath()
						+ ". Use overwriteMode OVERWRITE, SKIP or BACKUP.");
			case BACKUP:
				if (getWriteDirectory(dir).equals(dir)) {
					backup(target);
				}
				break;
			default:
				break;
			}
		}
		final TableGeneratorConfigFactory factory = this.getGeneratorConfigFactory();
		final boolean withSchemaName = factory.isWithSchemaName();
		final TableGeneratorConfig config;
		try {
			// A table name shared by several schemas needs schema-qualified SQL, otherwise
			// every configuration would read from and insert into the default schema.
			factory.setWithSchemaName(withSchemaName || !CommonUtils.eq(baseName, table.getName()));
			config = factory.createDefault(table, dialect, this.getTableOptions(), this.getSqlType());
		} finally {
			factory.setWithSchemaName(withSchemaName);
		}
		config.setFileType(fileType);
		File file = this.getGeneratorConfigFactory().writeFile(getWriteDirectory(dir), locale, config, baseName);
		return file;
	}

	/**
	 * The directory that new configuration files are written to. Subclasses can
	 * redirect writes, for example for a preview.
	 */
	protected File getWriteDirectory(File outputDirectory) {
		return outputDirectory;
	}

	private void backup(File file) throws IOException {
		final String timestamp = java.time.LocalDateTime.now()
				.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
		final File backup = new File(file.getParentFile(), file.getName() + "." + timestamp + ".bak");
		java.nio.file.Files.copy(file.toPath(), backup.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		info("Generator config backed up. file=" + backup.getAbsolutePath());
	}

	@Override
	public Function<Table, Integer> getRowAmplificationFactor() {
		return this.getGeneratorConfigFactory().getRowAmplificationFactor();
	}

	@Override
	public void setRowAmplificationFactor(Function<Table, Integer> value) {
		this.getGeneratorConfigFactory().setRowAmplificationFactor(value);
	}

	public String getDataLocale() {
		return this.getGeneratorConfigFactory().getDataLocale();
	}

	/**
	 * Language tag, such as ja-JP, of the test data that templates suggest. Null uses
	 * the JVM default locale. It is unrelated to {@code locale}, the language of the
	 * labels in Excel templates.
	 */
	public void setDataLocale(String dataLocale) {
		this.getGeneratorConfigFactory().setDataLocale(dataLocale);
	}

	public boolean isMinimal() {
		return this.getGeneratorConfigFactory().isMinimal();
	}

	public void setMinimal(boolean minimal) {
		this.getGeneratorConfigFactory().setMinimal(minimal);
	}

}
