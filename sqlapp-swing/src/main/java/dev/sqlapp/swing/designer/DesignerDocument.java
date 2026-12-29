/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import dev.sqlapp.data.db.command.viewpoint.SchemaViewpointsIO;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoint;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpointResolver;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoints;
import dev.sqlapp.swing.SchemaXmlInput;
import dev.sqlapp.swing.designer.LayoutFile.Position;

/** The Schema that is open in the designer, with its files. */
final class DesignerDocument {
	private final DbCommonObject<?> root;
	private final DiagramModel diagram;
	private final SchemaEditor editor;
	private final List<String> problems = new ArrayList<>();
	private final Map<String, Set<Table>> viewpoints = new LinkedHashMap<>();
	/** References of the viewpoint file with their tables as opened. */
	private final Map<String, Table> viewpointReferences = new LinkedHashMap<>();
	/** Project that was opened, also when the file is in another folder. */
	private DesignerProject project;
	private Path file;
	private String fingerprint;
	private String layoutFingerprint;
	private boolean layoutUnreadable;
	private boolean reviewed;
	private Map<TableKey, Position> savedPositions;

	private DesignerDocument(final DbCommonObject<?> root, final DiagramModel diagram) {
		this.root = root;
		this.diagram = diagram;
		this.editor = new SchemaEditor(root);
	}

	/** A Schema without a file. */
	static DesignerDocument create(final Schema schema, final DesignerProject project,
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
	static DesignerDocument open(final Path file, final DesignerProject project, final DiagramModel.Options options,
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
		return document;
	}

	private void readViewpoints() {
		final Path viewpointFile = viewpointFile();
		if (viewpointFile == null)
			return;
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
		return owner == null || !Files.isRegularFile(owner.viewpointFile()) ? null : owner.viewpointFile();
	}

	/** @return the project of the file, or {@code null} */
	DesignerProject project() {
		final var containing = file == null ? null : DesignerProject.containing(file);
		return containing == null ? project : containing;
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
		return editor.isModified() || isPositionsModified();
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
		}
		reviewed = true;
		editor.saved();
	}

	void saveLayout() throws IOException {
		layoutFingerprint = LayoutFile.write(LayoutFile.of(file), diagram.storedPositions());
		layoutUnreadable = false;
		savedPositions = diagram.positions();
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
			DesignerFiles.write(target, Files.readAllBytes(temporary));
		} catch (final RuntimeException e) {
			throw new IOException("The viewpoint file cannot be changed: " + e.getMessage(), e);
		} finally {
			Files.deleteIfExists(temporary);
		}
		renames.forEach((before, after) -> viewpointReferences.put(after, viewpointReferences.remove(before)));
	}
}
