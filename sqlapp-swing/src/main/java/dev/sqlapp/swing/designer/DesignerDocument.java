/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import dev.sqlapp.data.db.command.RenamesFile;
import dev.sqlapp.data.db.command.viewpoint.SchemaViewpointsIO;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ColumnRenameDeclarations;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.RenameDeclarationException;
import dev.sqlapp.data.schemas.RenameDeclarations;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TableRenameDeclarations;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoint;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpointResolver;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoints;
import dev.sqlapp.swing.SchemaXmlInput;
import dev.sqlapp.swing.designer.LayoutFile.Position;
import dev.sqlapp.swing.project.SqlappProject;

/** The Schema that is open in the designer, with its files. */
final class DesignerDocument {
	private static final RenameDeclarations NO_RENAMES = new RenameDeclarations(TableRenameDeclarations.EMPTY,
			ColumnRenameDeclarations.EMPTY);

	private final DbCommonObject<?> root;
	private final DiagramModel diagram;
	private final SchemaEditor editor;
	private final List<String> problems = new ArrayList<>();
	private final Map<String, Set<Table>> viewpoints = new LinkedHashMap<>();
	/** References of the viewpoint file with their tables as opened. */
	private final Map<String, Table> viewpointReferences = new LinkedHashMap<>();
	/** Project that was opened, also when the file is in another folder. */
	private SqlappProject project;
	private Path file;
	private String fingerprint;
	private String layoutFingerprint;
	private String viewpointsFingerprint;
	private boolean layoutUnreadable;
	private boolean reviewed;
	private Map<TableKey, Position> savedPositions;
	/** {@code null} when there is nothing to compare names with. */
	private DesignerRenames renames;
	/** Content of the rename file, or {@code null} without a file. */
	private RenameDeclarations savedRenames;
	private String renamesFingerprint;
	private boolean renamesUnreadable;
	private boolean renameEntriesRemoved;
	private final SavedNames savedNames = new SavedNames();
	/** Hash of the baseline that the renames are compared with. */
	private String baselineFingerprint;
	private String baselineProblem;

	private DesignerDocument(final DbCommonObject<?> root, final DiagramModel diagram) {
		this.root = root;
		this.diagram = diagram;
		this.editor = new SchemaEditor(root);
	}

	/** A Schema without a file. */
	static DesignerDocument create(final Schema schema, final SqlappProject project,
			final DiagramModel.Options options) {
		final var document = new DesignerDocument(schema,
				DiagramModel.create(List.of(), Map.of(), options, () -> false));
		document.project = project;
		document.savedPositions = Map.of();
		document.reviewed = true;
		return document;
	}

	/**
	 * Reads the file and its companions. Only a problem with the Schema XML is an
	 * error; a layout or viewpoint file that cannot be used is reported.
	 */
	static DesignerDocument open(final Path file, final SqlappProject project, final DiagramModel.Options options,
			final BooleanSupplier cancelled) throws IOException {
		final var input = SchemaXmlInput.read(file);
		final var tables = DiagramModel.tables(input.root());
		final List<String> problems = new ArrayList<>();
		final Path layoutFile = LayoutFile.of(input.file());
		Map<TableKey, Position> positions = Map.of();
		String layoutFingerprint = null;
		boolean unreadable = false;
		try {
			final var layout = LayoutFile.read(layoutFile);
			positions = layout.positions();
			layoutFingerprint = layout.fingerprint();
		} catch (final IOException e) {
			unreadable = true;
			problems.add(e.getMessage() + ". The diagram was arranged automatically.");
		}
		final var document = new DesignerDocument(input.root(),
				DiagramModel.create(tables, positions, options, cancelled));
		document.project = project;
		document.file = input.file();
		document.fingerprint = input.fingerprint();
		document.layoutFingerprint = layoutFingerprint;
		document.layoutUnreadable = unreadable;
		document.problems.addAll(problems);
		document.savedPositions = document.diagram.positions();
		document.readViewpoints();
		document.readRenames();
		document.savedNames.record(document.editor.tables());
		return document;
	}

	/** {@code catalog.xml} has the rename file {@code catalog.renames.yaml}. */
	static Path renamesFile(final Path schemaXml) {
		return DesignerFiles.companion(schemaXml, ".renames.yaml");
	}

	private void readRenames() throws IOException {
		final var owner = project();
		final var kind = owner == null ? null : owner.kind(file);
		if (kind == SqlappProject.Kind.BASELINE || kind == SqlappProject.Kind.LATEST)
			return;
		final Path renamesFile = renamesFile(file);
		renamesFingerprint = DesignerFiles.fingerprint(renamesFile);
		if (renamesFingerprint != null) {
			try {
				savedRenames = RenamesFile.read(renamesFile.toFile());
			} catch (final RenameDeclarationException | UncheckedIOException e) {
				renamesUnreadable = true;
				problems.add(e.getMessage() + " Renames are not recorded.");
				return;
			}
		}
		final Path baseline = baselineFile();
		List<Table> before = null;
		if (baseline != null && Files.exists(baseline)) {
			baselineFingerprint = DesignerFiles.fingerprint(baseline);
			try {
				before = DiagramModel.tables(SchemaXmlInput.read(baseline).root());
			} catch (final IOException | RuntimeException e) {
				problems.add("Renames are not recorded, because the baseline cannot be read: " + e.getMessage());
				return;
			}
		} else if (baseline != null && savedRenames == null) {
			// Nothing was created in a database from this design yet.
			return;
		}
		renames = new DesignerRenames(editor.tables(), before, savedRenames == null ? NO_RENAMES : savedRenames);
		final var entries = renames.entries();
		if (!entries.isEmpty())
			problems.add(entries.size() + " entries of " + renamesFile.getFileName()
					+ " are finished or do not fit. Use Renames to remove them.");
	}

	/** @return whether the baseline was replaced since the renames were computed */
	boolean isBaselineChanged() throws IOException {
		final Path baseline = baselineFile();
		return baseline != null && (baselineProblem != null
				|| !java.util.Objects.equals(baselineFingerprint, DesignerFiles.fingerprint(baseline)));
	}

	/**
	 * Computes the renames from the present baseline. The edited Schema and its undo
	 * history stay. {@link #baselineProblem()} tells when it cannot be read.
	 */
	void refreshBaseline() throws IOException {
		final Path baseline = baselineFile();
		if (!Files.exists(baseline)) {
			baselineProblem = "The baseline " + baseline + " does not exist any more. Renames are not stored.";
			return;
		}
		final SchemaXmlInput input;
		final List<Table> before;
		try {
			input = SchemaXmlInput.read(baseline);
			before = DiagramModel.tables(input.root());
		} catch (final IOException | RuntimeException e) {
			baselineProblem = "The new baseline cannot be read, so renames are not stored: " + e.getMessage();
			return;
		}
		baselineProblem = null;
		baselineFingerprint = input.fingerprint();
		if (renamesUnreadable)
			return;
		final RenameDeclarations declared = savedRenames == null ? NO_RENAMES : savedRenames;
		if (renames == null)
			renames = new DesignerRenames(editor.tables(), before, declared);
		renames.rebase(editor.tables(), before, declared, savedNames);
	}

	/** @return why the baseline cannot be used, or {@code null} */
	String baselineProblem() {
		return baselineProblem;
	}

	List<DesignerRenames.Question> renameQuestions() {
		return renames == null ? List.of() : renames.questions();
	}

	void answer(final DesignerRenames.Question question, final String name) {
		renames.answer(question, name, savedNames);
	}

	private void readViewpoints() {
		viewpoints.clear();
		viewpointReferences.clear();
		final Path viewpointFile = viewpointFile();
		if (viewpointFile == null) {
			viewpointsFingerprint = null;
			return;
		}
		try {
			viewpointsFingerprint = DesignerFiles.fingerprint(viewpointFile);
		} catch (final IOException e) {
			problems.add("The viewpoint file cannot be read: " + e.getMessage());
			return;
		}
		final SchemaViewpoints definitions;
		try {
			definitions = new SchemaViewpointsIO().read(viewpointFile.toFile());
		} catch (final RuntimeException e) {
			problems.add("The viewpoint file cannot be read: " + e.getMessage());
			return;
		}
		final Catalog catalog = catalog(root);
		final var resolver = new SchemaViewpointResolver();
		for (final SchemaViewpoint viewpoint : definitions.getViewpoints()) {
			try {
				final Set<Table> tables = SchemaEditor.identitySet();
				resolver.resolve(catalog, definitions, viewpoint.getId()).tables()
						.forEach(table -> tables.add(own(table)));
				final String name = viewpoint.getName() == null || viewpoint.getName().isBlank() ? viewpoint.getId()
						: viewpoint.getName();
				viewpoints.put(viewpoints.containsKey(name) ? name + " (" + viewpoint.getId() + ")" : name, tables);
				for (final String reference : viewpoint.getTables())
					viewpointReferences.put(reference, own(resolver.resolveReference(catalog, reference)));
			} catch (final IllegalArgumentException e) {
				problems.add("Viewpoint " + viewpoint.getId() + ": " + e.getMessage());
			}
		}
	}

	boolean canEditViewpoints() {
		return project() != null;
	}

	boolean isViewpointsChangedOnDisk() throws IOException {
		final var owner = project();
		if (owner == null)
			return false;
		return !java.util.Objects.equals(viewpointsFingerprint, DesignerFiles.fingerprint(owner.path(SqlappProject.Item.VIEWPOINTS)));
	}

	List<SchemaViewpoint> viewpointDefinitions() throws IOException {
		final Path file = viewpointFile();
		if (file == null)
			return List.of();
		try {
			return new ArrayList<>(new SchemaViewpointsIO().read(file.toFile()).getViewpoints());
		} catch (final RuntimeException e) {
			throw new IOException("The viewpoint file cannot be read: " + e.getMessage(), e);
		}
	}

	void saveViewpoints(final List<SchemaViewpoint> list) throws IOException {
		final var owner = project();
		if (owner == null)
			throw new IllegalStateException("Viewpoints belong to a project.");
		final Path target = owner.path(SqlappProject.Item.VIEWPOINTS);
		Files.createDirectories(target.getParent());
		final Path temporary = Files.createTempFile(target.getParent(), ".sqlapp-viewpoint-", ".yaml");
		try {
			final var definitions = new SchemaViewpoints();
			definitions.setViewpoints(new ArrayList<>(list));
			new SchemaViewpointsIO().write(temporary.toFile(), definitions);
			viewpointsFingerprint = DesignerFiles.write(target, Files.readAllBytes(temporary));
		} catch (final RuntimeException e) {
			throw new IOException("The viewpoint file cannot be saved: " + e.getMessage(), e);
		} finally {
			Files.deleteIfExists(temporary);
		}
		problems.removeIf(problem -> problem.startsWith("Viewpoint ") || problem.startsWith("The viewpoint file"));
		readViewpoints();
	}

	/** The table of this document for a table of {@link #catalog}. */
	private Table own(final Table table) {
		return root instanceof Schema schema ? schema.getTable(table.getName()) : table;
	}

	/** The resolver needs a Catalog; a single Schema is copied with names only. */
	private static Catalog catalog(final DbCommonObject<?> root) {
		if (root instanceof Catalog catalog)
			return catalog;
		final Schema schema = (Schema) root;
		final Schema names = new Schema(schema.getName());
		final Catalog catalog = new Catalog(schema.getCatalogName());
		catalog.getSchemas().add(names);
		schema.getTables().forEach(table -> names.getTables().add(new Table(table.getName())));
		return catalog;
	}

	private Path viewpointFile() {
		final var owner = project();
		return owner == null || !Files.isRegularFile(owner.path(SqlappProject.Item.VIEWPOINTS)) ? null
				: owner.path(SqlappProject.Item.VIEWPOINTS);
	}

	/** @return the project of the file, or {@code null} */
	SqlappProject project() {
		if (file == null || project != null && project.kind(file) != null)
			return project;
		final var containing = SqlappProject.containing(file);
		return containing == null ? project : containing;
	}

	/** @return the baseline of this design, or {@code null} for another file */
	Path baselineFile() {
		final var owner = project();
		return file == null || owner == null ? null : owner.baselineFile(file);
	}

	DiagramModel diagram() {
		return diagram;
	}

	SchemaEditor editor() {
		return editor;
	}

	List<String> problems() {
		return problems;
	}

	Map<String, Set<Table>> viewpoints() {
		return viewpoints;
	}

	/** @return the Schema XML file, or {@code null} for a new Schema */
	Path file() {
		return file;
	}

	String name() {
		return file == null ? "New Schema" : file.getFileName().toString();
	}

	/** @return the name to propose for a file */
	String proposedFileName() {
		if (file != null)
			return file.getFileName().toString();
		final String name = editor.schemas().getFirst().getName();
		return (name == null || name.isBlank() ? "schema" : name.replaceAll("[\\\\/:*?\"<>|]", "_")) + ".xml";
	}

	boolean isLayoutUnreadable() {
		return layoutUnreadable;
	}

	/** @return whether the differences to the file were already shown */
	boolean isReviewed() {
		return reviewed;
	}

	boolean isPositionsModified() {
		return !diagram.positions().equals(savedPositions);
	}

	boolean isModified() {
		return editor.isModified() || isPositionsModified() || renameEntriesRemoved;
	}

	/** @return whether another program changed the Schema XML since it was read */
	boolean isChangedOnDisk() throws IOException {
		return file != null && fingerprint != null && !fingerprint.equals(DesignerFiles.fingerprint(file));
	}

	boolean isLayoutChangedOnDisk() throws IOException {
		return !java.util.Objects.equals(layoutFingerprint, DesignerFiles.fingerprint(LayoutFile.of(file)));
	}

	/** Runs on the event thread, which also draws the model. */
	byte[] content() throws IOException {
		return SaveReview.content(root, file);
	}

	/** Stores the Schema XML; the model must be unchanged since {@link #content}. */
	void saveSchema(final Path target, final byte[] content) throws IOException {
		fingerprint = DesignerFiles.write(target, content);
		if (!target.toAbsolutePath().normalize().equals(file)) {
			file = target.toAbsolutePath().normalize();
			layoutFingerprint = DesignerFiles.fingerprint(LayoutFile.of(file));
			layoutUnreadable = false;
			savedPositions = null;
			savedRenames = null;
			renamesUnreadable = false;
			renamesFingerprint = DesignerFiles.fingerprint(renamesFile(file));
		}
		reviewed = true;
		savedNames.record(editor.tables());
		editor.saved();
	}

	void saveLayout() throws IOException {
		layoutFingerprint = LayoutFile.write(LayoutFile.of(file), diagram.storedPositions());
		layoutUnreadable = false;
		savedPositions = diagram.positions();
	}

	/** @return the renames, or {@code null} when they are not recorded */
	DesignerRenames.State renames() {
		return renames == null ? null : renames.state(editor.tables());
	}

	List<DesignerRenames.Entry> renameEntries() {
		return renames == null ? List.of() : renames.entries();
	}

	void removeRenameEntries(final Collection<DesignerRenames.Entry> entries) {
		renames.remove(entries);
		renameEntriesRemoved = !entries.isEmpty();
	}

	/** @return whether the rename file has to be written for these renames */
	boolean isRenamesFileOutdated(final RenameDeclarations current) {
		if (renamesUnreadable)
			return false;
		if (renamesFingerprint == null)
			return !current.equals(NO_RENAMES);
		return savedRenames == null
				|| !Set.copyOf(current.tables().declarations()).equals(Set.copyOf(savedRenames.tables().declarations()))
				|| !Set.copyOf(current.columns().declarations())
						.equals(Set.copyOf(savedRenames.columns().declarations()));
	}

	boolean supportsTableRename() {
		return editor.tables().stream().findFirst()
				.map(table -> table.getDialect() != null && table.getDialect().supportsTableRename()).orElse(true);
	}

	boolean isRenamesFileChangedOnDisk() throws IOException {
		return !java.util.Objects.equals(renamesFingerprint, DesignerFiles.fingerprint(renamesFile(file)));
	}

	void saveRenames(final RenameDeclarations current) throws IOException {
		renamesFingerprint = DesignerFiles.write(renamesFile(file),
				RenamesFile.toYaml(current).getBytes(StandardCharsets.UTF_8));
		savedRenames = current;
		renameEntriesRemoved = false;
	}

	/**
	 * @return new names for references of the viewpoint file whose table was
	 *         renamed, by the reference in the file
	 */
	Map<String, String> renamedViewpointReferences() {
		final Map<String, String> result = new LinkedHashMap<>();
		if (viewpointFile() == null)
			return result;
		final Set<Table> tables = SchemaEditor.identitySet();
		tables.addAll(editor.tables());
		viewpointReferences.forEach((reference, table) -> {
			final int dot = reference.lastIndexOf('.') + 1;
			if (tables.contains(table) && !table.getName().equalsIgnoreCase(reference.substring(dot)))
				result.put(reference, reference.substring(0, dot) + table.getName());
		});
		return result;
	}

	/** @return references of the viewpoint file whose table was deleted */
	List<String> deletedViewpointReferences() {
		final Set<Table> tables = SchemaEditor.identitySet();
		tables.addAll(editor.tables());
		return viewpointReferences.entrySet().stream().filter(entry -> !tables.contains(entry.getValue()))
				.map(Map.Entry::getKey).toList();
	}

	/** Rewrites the viewpoint file with the new names. */
	void renameViewpointReferences(final Map<String, String> renames) throws IOException {
		final Path target = viewpointFile();
		final Path temporary = Files.createTempFile(target.getParent(), ".sqlapp-viewpoint-", ".yaml");
		try {
			final var definitions = new SchemaViewpointsIO().read(target.toFile());
			for (final SchemaViewpoint viewpoint : definitions.getViewpoints())
				viewpoint.setTables(new ArrayList<>(viewpoint.getTables().stream()
						.map(reference -> renames.getOrDefault(reference, reference)).toList()));
			new SchemaViewpointsIO().write(temporary.toFile(), definitions);
			viewpointsFingerprint = DesignerFiles.write(target, Files.readAllBytes(temporary));
		} catch (final RuntimeException e) {
			throw new IOException("The viewpoint file cannot be changed: " + e.getMessage(), e);
		} finally {
			Files.deleteIfExists(temporary);
		}
		renames.forEach((before, after) -> viewpointReferences.put(after, viewpointReferences.remove(before)));
	}
}
