/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import dev.sqlapp.data.db.command.viewpoint.SchemaViewpointsIO;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoint;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpointResolver;
import dev.sqlapp.data.schemas.viewpoint.SchemaViewpoints;
import dev.sqlapp.swing.SchemaXmlInput;
import dev.sqlapp.swing.designer.LayoutFile.Position;

/**
 * A Schema XML file opened in the designer, with its layout and viewpoints.
 *
 * @param input             the Schema XML
 * @param diagram           the diagram
 * @param layoutFile        file for the positions
 * @param layoutFingerprint hash of the layout file as read, or {@code null}
 *                          when it did not exist or could not be read
 * @param layoutUnreadable  whether an existing layout file could not be used
 * @param viewpoints        tables of each viewpoint, by name
 * @param problems          what could not be used, for the user
 */
record DesignerDocument(SchemaXmlInput input, DiagramModel diagram, Path layoutFile, String layoutFingerprint,
		boolean layoutUnreadable, Map<String, Set<TableKey>> viewpoints, List<String> problems) {

	/**
	 * Reads the file and its companions. Only a problem with the Schema XML is an
	 * error; a layout or viewpoint file that cannot be used is reported.
	 */
	static DesignerDocument open(final Path file, final DiagramModel.Options options, final BooleanSupplier cancelled)
			throws IOException {
		final var input = SchemaXmlInput.read(file);
		final var tables = DiagramModel.tables(input.root());
		final List<String> problems = new ArrayList<>();
		final Path layoutFile = LayoutFile.of(input.file());
		Map<TableKey, Position> positions = Map.of();
		String fingerprint = null;
		boolean unreadable = false;
		try {
			final var layout = LayoutFile.read(layoutFile);
			positions = layout.positions();
			fingerprint = layout.fingerprint();
		} catch (final IOException e) {
			unreadable = true;
			problems.add(e.getMessage() + ". The diagram was arranged automatically.");
		}
		final var viewpoints = viewpoints(input, problems);
		return new DesignerDocument(input, DiagramModel.create(tables, positions, options, cancelled), layoutFile,
				fingerprint, unreadable, viewpoints, List.copyOf(problems));
	}

	private static Map<String, Set<TableKey>> viewpoints(final SchemaXmlInput input, final List<String> problems) {
		final Map<String, Set<TableKey>> result = new LinkedHashMap<>();
		final var project = DesignerProject.containing(input.file());
		if (project == null || !Files.isRegularFile(project.viewpointFile()))
			return result;
		final SchemaViewpoints definitions;
		try {
			definitions = new SchemaViewpointsIO().read(project.viewpointFile().toFile());
		} catch (final RuntimeException e) {
			problems.add("The viewpoint file cannot be read: " + e.getMessage());
			return result;
		}
		final Catalog catalog = catalog(input.root());
		final var resolver = new SchemaViewpointResolver();
		for (final SchemaViewpoint viewpoint : definitions.getViewpoints()) {
			try {
				final Set<TableKey> tables = new HashSet<>();
				resolver.resolve(catalog, definitions, viewpoint.getId()).tables()
						.forEach(table -> tables.add(TableKey.of(table)));
				final String name = viewpoint.getName() == null || viewpoint.getName().isBlank() ? viewpoint.getId()
						: viewpoint.getName();
				result.put(result.containsKey(name) ? name + " (" + viewpoint.getId() + ")" : name, tables);
			} catch (final IllegalArgumentException e) {
				problems.add("Viewpoint " + viewpoint.getId() + ": " + e.getMessage());
			}
		}
		return result;
	}

	/** The resolver needs a Catalog; a single Schema is copied without its rows. */
	private static Catalog catalog(final DbCommonObject<?> root) {
		if (root instanceof Catalog catalog)
			return catalog;
		final Schema schema = (Schema) root;
		final Schema names = new Schema(schema.getName());
		final Catalog catalog = new Catalog(schema.getCatalogName());
		catalog.getSchemas().add(names);
		schema.getTables().forEach(table -> names.getTables().add(new dev.sqlapp.data.schemas.Table(table.getName())));
		return catalog;
	}
}
