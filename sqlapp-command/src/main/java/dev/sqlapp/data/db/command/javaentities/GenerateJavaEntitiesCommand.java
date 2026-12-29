/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.javaentities;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.command.AbstractCommand;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.javaentities.GenerateJavaEntitiesResult.ActionKind;
import dev.sqlapp.data.db.command.javaentities.GenerateJavaEntitiesResult.FileAction;
import dev.sqlapp.data.db.command.viewpoint.SchemaViewpointCommandSupport;
import dev.sqlapp.data.diagnostics.FingerprintBuilder;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaCollection;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.EntityGenerationOptions;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.TableSelector;
import dev.sqlapp.jdbc.client.EntityGenerationResult;
import dev.sqlapp.jdbc.client.EntityGenerator;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

/**
 * Generates Java runtime entities from Schema XML without connecting to a database.
 * Required settings are schemaFile, packageName and outputDirectory. Handwritten
 * edits are protected by {@value #MANIFEST_FILE}; keep that file with committed
 * generated sources. Serialize runs into the same output directory.
 * <p>
 * Set dryRun to perform the same selection and conflict checks without creating
 * files or directories. getResult() is set only after a successful run. A failed
 * publication names completed and pending paths in its CommandException; rerun
 * with the same inputs to finish. No directory-wide atomicity is promised.
 * </p>
 */
@Getter
@Setter
public class GenerateJavaEntitiesCommand extends AbstractCommand {

	public static final String MANIFEST_FILE = EntitySourceFiles.MANIFEST;

	private File schemaFile;
	private String packageName;
	private File outputDirectory;
	/** Optional overrides-only YAML, never a second schema definition. */
	private File configFile;
	/** Null selects all ordinary tables; an explicitly empty list is an error. */
	private List<TableSelector> tables;
	private File viewpointsFile;
	private String viewpointId;
	/** Optional compiled type locations; never infer consuming project output. */
	private List<File> validationClasspath = new ArrayList<>();
	private boolean dryRun;
	/** Null before a run and after any failed run, including partial publication. */
	@Setter(AccessLevel.NONE)
	private GenerateJavaEntitiesResult result;

	/** Adds a literal short table name, which must resolve uniquely. */
	public void addTable(final String name) {
		addTable(null, null, name);
	}

	/** Adds a literal catalog/schema/name selector; omitted qualifiers must resolve uniquely. */
	public void addTable(final String catalog, final String schema, final String name) {
		tables = new ArrayList<>(tables == null ? List.of() : tables);
		tables.add(new TableSelector(catalog, schema, name));
	}

	@Override
	protected void doRun() {
		result = null;
		validate();
		final DbCommonObject<?> input = readSchema();
		final EntityGenerationOptions options = options(input);
		// Preserve EntityGenerationException and its typed diagnostics, just as
		// GenerateJavaSchemaCommand preserves SchemaDeclarationException.
		final EntityGenerationResult generated = EntityGenerator.generate(input, options);
		final EntitySourceFiles files;
		try {
			files = new EntitySourceFiles(outputDirectory.toPath(), generated,
					EntitySourceFiles.hash(Files.readString(schemaFile.toPath())), configFingerprint(options), inputs());
		} catch (final CommandException e) {
			throw e;
		} catch (final IOException | RuntimeException e) {
			throw new CommandException("Cannot prepare Java entity publication: " + e.getMessage(), e);
		}
		if (!dryRun) {
			try {
				files.publish(this::publicationCompleted);
			} catch (final IOException | RuntimeException e) {
				throw new CommandException("Java entity publication failed: " + e.getMessage()
						+ "; completed paths=" + files.completed() + "; pending paths=" + files.pending()
						+ "; rerun with the same inputs after resolving the failure", e);
			}
		}
		final List<FileAction> actions = files.actions().stream()
				.map(action -> new FileAction(action.relativePath(), ActionKind.valueOf(action.kind().name()))).toList();
		generated.diagnostics().forEach(diagnostic -> info(diagnostic.toString()));
		actions.forEach(action -> info(action.kind() + " " + action.relativePath()));
		result = new GenerateJavaEntitiesResult(generated, actions, dryRun, files.completed(), files.pending());
	}

	/** Package-local failure-injection seam, with no public publication lifecycle API. */
	void publicationCompleted(final String relativePath) throws IOException {
	}

	private void validate() {
		requireFile(schemaFile, "schemaFile");
		if (packageName == null || packageName.isBlank()) {
			throw new CommandException("Set packageName to the generated Java package");
		}
		if (outputDirectory == null) {
			throw new CommandException("Set outputDirectory to a separate generated-source directory");
		}
		if ((viewpointsFile == null) != (viewpointId == null)) {
			throw new CommandException("Set viewpointsFile and viewpointId together");
		}
		if (tables != null && viewpointsFile != null) {
			throw new CommandException("Use either tables or viewpointsFile/viewpointId, not both");
		}
		if (viewpointId != null && viewpointId.isBlank()) {
			throw new CommandException("Set viewpointId to a nonblank viewpoint identifier");
		}
		if (configFile != null) {
			requireFile(configFile, "configFile");
		}
		if (viewpointsFile != null) {
			requireFile(viewpointsFile, "viewpointsFile");
		}
		if (validationClasspath == null || validationClasspath.stream().anyMatch(file -> file == null
				|| !file.exists() || !file.canRead() || (!file.isFile() && !file.isDirectory()))) {
			throw new CommandException("validationClasspath must list readable files or directories; omit it if unused");
		}
	}

	private static void requireFile(final File file, final String property) {
		if (file == null || !file.isFile() || !file.canRead()) {
			throw new CommandException("Set " + property + " to an existing readable file: " + file);
		}
	}

	private DbCommonObject<?> readSchema() {
		try {
			final DbCommonObject<?> input = SchemaUtils.readXml(schemaFile);
			if (input instanceof Catalog || input instanceof Schema || input instanceof SchemaCollection) {
				return input;
			}
			throw new CommandException("schemaFile must contain Catalog, Schema or SchemaCollection XML: " + schemaFile);
		} catch (final CommandException e) {
			throw e;
		} catch (final IOException | RuntimeException e) {
			throw new CommandException("Cannot read schemaFile " + schemaFile + ": " + e.getMessage(), e);
		}
	}

	private EntityGenerationOptions options(final DbCommonObject<?> input) {
		final var builder = EntityGenerationOptions.builder(packageName);
		if (tables != null) {
			builder.tables(tables.toArray(TableSelector[]::new));
		} else if (viewpointsFile != null) {
			try {
				final var selection = new SchemaViewpointCommandSupport().resolve(viewpointCatalog(input),
						viewpointsFile, viewpointId);
				builder.tables(selection.tables().stream().map(table -> new TableSelector(table.getCatalogName(),
						table.getSchemaName(), table.getName())).toArray(TableSelector[]::new));
			} catch (final RuntimeException e) {
				throw new CommandException("Cannot resolve viewpoint " + viewpointId + ": " + e.getMessage(), e);
			}
		}
		try {
			if (configFile != null) {
				EntityOverridesFile.apply(configFile.toPath(), builder);
			}
		} catch (final IOException e) {
			throw new CommandException("Cannot read configFile " + configFile + ": " + e.getMessage(), e);
		}
		builder.validationClasspath(validationClasspath.stream().map(File::toPath).toArray(Path[]::new));
		return builder.build();
	}

	/** Adapts only for selection; generation always receives the complete original input. */
	private static Catalog viewpointCatalog(final DbCommonObject<?> input) {
		if (input instanceof final Catalog catalog) {
			return catalog;
		}
		final List<Schema> schemas = input instanceof SchemaCollection collection
				? new ArrayList<>(collection) : List.of((Schema) input);
		final Catalog catalog = new Catalog();
		catalog.setCaseSensitive(true);
		int projectionIndex = 0;
		for (final Schema schema : schemas) {
			// Container names are private to this view; table getters retain the
			// SQL identities. Unique names prevent collection merging in this adapter.
			final Schema projection = new Schema("sqlapp_viewpoint_" + projectionIndex++);
			projection.setCaseSensitive(true);
			for (final Table table : schema.getTables()) {
				projection.getTables().add(viewpointTable(table));
			}
			catalog.getSchemas().add(projection);
		}
		return catalog;
	}

	/** Identity-only resolver view; never reparent or generate from the input tables. */
	private static Table viewpointTable(final Table table) {
		final String resolvedCatalogName = table.getCatalogName();
		final String resolvedSchemaName = table.getSchemaName();
		return new Table(table.getName()) {
			@Override
			public String getCatalogName() {
				return resolvedCatalogName;
			}

			@Override
			public String getSchemaName() {
				return resolvedSchemaName;
			}
		};
	}

	private List<Path> inputs() {
		final List<Path> inputs = new ArrayList<>();
		inputs.add(schemaFile.toPath());
		for (final File file : new File[] { configFile, viewpointsFile }) {
			if (file != null) {
				inputs.add(file.toPath());
			}
		}
		validationClasspath.forEach(file -> inputs.add(file.toPath()));
		return inputs;
	}

	/** Hash settings and classpath contents, never host-specific absolute paths. */
	private String configFingerprint(final EntityGenerationOptions options) throws IOException {
		final FingerprintBuilder hash = new FingerprintBuilder().add(packageName).add(viewpointId)
				.add(configFile == null ? null : EntitySourceFiles.hash(Files.readString(configFile.toPath())))
				.add(viewpointsFile == null ? null : EntitySourceFiles.hash(Files.readString(viewpointsFile.toPath())))
				.add(options.hasTableSelection()).startList(options.tables().size());
		for (final TableSelector table : options.tables()) {
			hash.add(table.catalog()).add(table.schema()).add(table.name());
		}
		hash.startList(validationClasspath.size());
		for (final File file : validationClasspath) {
			final Path path = file.toPath();
			if (file.isFile()) {
				hash.add("file").add(FingerprintBuilder.sha256(Files.readAllBytes(path)));
			} else {
				try (var stream = Files.walk(path)) {
					final List<Path> entries = stream.filter(Files::isRegularFile)
							.sorted(java.util.Comparator.comparing(entry -> relative(path, entry))).toList();
					hash.add("directory").startList(entries.size());
					for (final Path entry : entries) {
						hash.add(relative(path, entry)).add(FingerprintBuilder.sha256(Files.readAllBytes(entry)));
					}
				}
			}
		}
		return hash.sha256();
	}

	private static String relative(final Path root, final Path entry) {
		return root.relativize(entry).toString().replace(File.separatorChar, '/');
	}
}
