/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.elk.NameMode;
import dev.sqlapp.elk.SVGDrawMode;
import dev.sqlapp.elk.TableBox;
import dev.sqlapp.elk.TableSvgCreator;
import dev.sqlapp.swing.designer.LayoutFile.Position;

/**
 * Tables, positions and relations of a diagram. It has no Swing component and
 * does not change the Schema model.
 */
final class DiagramModel {
	/** Free space kept around a table that is placed automatically. */
	private static final double GAP = 40;
	/** Horizontal run of a relation before it turns. */
	private static final double RUN = 24;

	/**
	 * @param names    physical or logical names
	 * @param keysOnly show only primary and foreign key columns
	 */
	record Options(NameMode names, boolean keysOnly) {
		static final Options DEFAULT = new Options(NameMode.NORMAL, false);
	}

	/** A table in the diagram. */
	static final class Node {
		TableKey key;
		TableBox box;
		double x;
		double y;
		/** Relations to tables that are not shown. */
		int hiddenRelations;

		private Node(final TableBox box) {
			this.key = TableKey.of(box.table());
			this.box = box;
		}

		Rectangle2D bounds() {
			return new Rectangle2D.Double(x, y, box.width(), box.height());
		}

		/** Centre of the rows of the columns, or of the header when none is shown. */
		private double rowY(final Collection<String> columns) {
			double sum = 0;
			int count = 0;
			for (int i = 0; i < box.rows().size(); i++) {
				if (columns.contains(box.rows().get(i).column().getName())) {
					sum += TableSvgCreator.HEADER_HEIGHT + (i + 0.5) * TableSvgCreator.ROW_HEIGHT;
					count++;
				}
			}
			return y + (count == 0 ? TableSvgCreator.HEADER_HEIGHT / 2 : sum / count);
		}
	}

	/** A foreign key between two tables of the diagram. */
	record Edge(ForeignKeyConstraint constraint, Node child, Node parent) {

		/** Points of the line from the referenced to the referencing table. */
		List<Point2D> points() {
			final double startY = parent
					.rowY(constraint.getRelatedColumns().stream().map(column -> column.getName()).toList());
			final double endY = child.rowY(constraint.getColumns().stream().map(Column::getName).toList());
			final double parentRight = parent.x + parent.box.width();
			final double childRight = child.x + child.box.width();
			final double startX;
			final double endX;
			final double middle;
			if (parentRight + 2 * RUN <= child.x) {
				startX = parentRight;
				endX = child.x;
				middle = (startX + endX) / 2;
			} else if (childRight + 2 * RUN <= parent.x) {
				startX = parent.x;
				endX = childRight;
				middle = (startX + endX) / 2;
			} else {
				// Tables above each other, or a self reference: both ends on the right.
				startX = parentRight;
				endX = childRight;
				middle = Math.max(startX, endX) + RUN;
			}
			return List.of(new Point2D.Double(startX, startY), new Point2D.Double(middle, startY),
					new Point2D.Double(middle, endY), new Point2D.Double(endX, endY));
		}

		Path2D path() {
			final Path2D path = new Path2D.Double();
			final List<Point2D> points = points();
			path.moveTo(points.getFirst().getX(), points.getFirst().getY());
			points.stream().skip(1).forEach(point -> path.lineTo(point.getX(), point.getY()));
			return path;
		}
	}

	private final Map<TableKey, Node> nodes = new LinkedHashMap<>();
	/** Positions of the layout file whose tables are not in the Schema. */
	private final Map<TableKey, Position> unused = new LinkedHashMap<>();
	private Options options;
	private Set<Table> shown;
	/** Positions of deleted tables, for undo. */
	private final Map<Table, Position> removed = new IdentityHashMap<>();
	private List<Edge> edges = List.of();

	private DiagramModel(final Options options) {
		this.options = options;
	}

	/** @return the tables of a Catalog or Schema */
	static List<Table> tables(final DbCommonObject<?> root) {
		final List<Table> result = new ArrayList<>();
		if (root instanceof Catalog catalog)
			catalog.getSchemas().forEach(schema -> result.addAll(schema.getTables()));
		else if (root instanceof Schema schema)
			result.addAll(schema.getTables());
		else
			throw new IllegalArgumentException("Select XML with a Catalog or Schema root.");
		return result;
	}

	/**
	 * Uses the stored positions. Without any for these tables, the whole diagram is
	 * arranged; otherwise only tables without a position are placed.
	 *
	 * @throws java.util.concurrent.CancellationException when cancelled
	 */
	static DiagramModel create(final Collection<Table> tables, final Map<TableKey, Position> positions,
			final Options options, final BooleanSupplier cancelled) {
		final var model = new DiagramModel(options);
		final boolean arrange = tables.stream().map(TableKey::of).noneMatch(positions::containsKey);
		if (arrange) {
			for (final TableBox box : creator(options).layout(tables, cancelled)) {
				final Node node = model.add(box);
				node.x = Math.rint(box.x());
				node.y = Math.rint(box.y());
			}
		} else {
			final TableSvgCreator creator = creator(options);
			tables.forEach(table -> model.add(creator.measure(table)));
			final List<Node> unplaced = new ArrayList<>();
			for (final Node node : model.nodes.values()) {
				final Position position = positions.get(node.key);
				if (position == null) {
					unplaced.add(node);
				} else {
					node.x = position.x();
					node.y = position.y();
				}
			}
			model.connect();
			model.place(unplaced, cancelled);
		}
		positions.forEach((key, position) -> {
			if (!model.nodes.containsKey(key))
				model.unused.put(key, position);
		});
		model.connect();
		return model;
	}

	private static TableSvgCreator creator(final Options options) {
		final var creator = new TableSvgCreator(SVGDrawMode.NORMAL, options.names());
		if (options.keysOnly())
			creator.setTableNodeConsumer(
					node -> node.setColumnFilter(column -> column.isPrimaryKey() || column.isForeignKey()));
		return creator;
	}

	private Node add(final TableBox box) {
		final Node node = new Node(box);
		nodes.put(node.key, node);
		return node;
	}

	private void connect() {
		final List<Edge> result = new ArrayList<>();
		nodes.values().forEach(node -> node.hiddenRelations = 0);
		for (final Node child : nodes.values()) {
			for (final ForeignKeyConstraint constraint : child.box.table().getConstraints().getForeignKeyConstraints()) {
				final Table related = constraint.getRelatedTable();
				final Node parent = related == null ? null : nodes.get(TableKey.of(related));
				if (parent == null || !isShown(parent)) {
					child.hiddenRelations++;
				} else if (!isShown(child)) {
					parent.hiddenRelations++;
				} else {
					result.add(new Edge(constraint, child, parent));
				}
			}
		}
		edges = List.copyOf(result);
	}

	private void place(final List<Node> unplaced, final BooleanSupplier cancelled) {
		final List<Node> placed = new ArrayList<>(nodes.values());
		placed.removeAll(unplaced);
		for (final Node node : unplaced) {
			if (cancelled.getAsBoolean())
				throw new java.util.concurrent.CancellationException("The layout was cancelled");
			placeNear(node, placed);
			placed.add(node);
		}
	}

	/** Takes the free place nearest to a related table, or below the diagram. */
	private void placeNear(final Node node, final List<Node> placed) {
		Node anchor = null;
		for (final Edge edge : edges) {
			final Node other = edge.child() == node ? edge.parent() : edge.parent() == node ? edge.child() : null;
			if (other != null && other != node && placed.contains(other)) {
				anchor = other;
				break;
			}
		}
		if (anchor == null) {
			node.x = placed.stream().mapToDouble(other -> other.x).min().orElse(0);
			node.y = placed.stream().mapToDouble(other -> other.y + other.box.height() + GAP).max().orElse(0);
			return;
		}
		placeAround(node, anchor.bounds(), placed);
	}

	/** Takes the nearest free place around an area. */
	private static void placeAround(final Node node, final Rectangle2D anchor, final List<Node> placed) {
		final double stepX = node.box.width() + GAP;
		final double stepY = node.box.height() + GAP;
		// Growing squares around the area; ends below or beside every table.
		for (int ring = 1;; ring++) {
			double best = Double.MAX_VALUE;
			for (int column = -ring; column <= ring; column++) {
				for (int row = -ring; row <= ring; row++) {
					if (Math.max(Math.abs(column), Math.abs(row)) != ring)
						continue;
					final double x = column > 0 ? anchor.getMaxX() + GAP + (column - 1) * stepX
							: anchor.getX() + column * stepX;
					final double y = row > 0 ? anchor.getMaxY() + GAP + (row - 1) * stepY
							: anchor.getY() + row * stepY;
					final double distance = Math.hypot(x - anchor.getX(), y - anchor.getY());
					if (distance < best && isFree(x, y, node, placed)) {
						best = distance;
						node.x = Math.rint(x);
						node.y = Math.rint(y);
					}
				}
			}
			if (best < Double.MAX_VALUE)
				return;
		}
	}

	private static boolean isFree(final double x, final double y, final Node node, final List<Node> placed) {
		final var area = new Rectangle2D.Double(x - GAP / 2, y - GAP / 2, node.box.width() + GAP,
				node.box.height() + GAP);
		return placed.stream().noneMatch(other -> area.intersects(other.bounds()));
	}

	/**
	 * Calculates a new arrangement of the shown tables without applying it, so that
	 * it can run outside the event thread.
	 */
	Map<TableKey, Position> arrangement(final BooleanSupplier cancelled) {
		final Map<TableKey, Position> result = new LinkedHashMap<>();
		for (final TableBox box : creator(options).layout(shownNodes().stream().map(node -> node.box.table()).toList(),
				cancelled))
			result.put(TableKey.of(box.table()), new Position((int) Math.rint(box.x()), (int) Math.rint(box.y())));
		return result;
	}

	/** Changes names or columns; positions stay. */
	void setOptions(final Options options) {
		this.options = options;
		final TableSvgCreator creator = creator(options);
		nodes.values().forEach(node -> node.box = creator.measure(node.box.table()));
	}

	Options options() {
		return options;
	}

	/** @param tables tables to show, or {@code null} for all */
	void show(final Set<Table> tables) {
		if (tables == null) {
			shown = null;
		} else {
			shown = SchemaEditor.identitySet();
			shown.addAll(tables);
		}
		connect();
	}

	/**
	 * Follows a change of the Schema. Tables keep their positions; a new table is
	 * placed near a point.
	 *
	 * @param tables  all tables of the Schema
	 * @param changed tables to measure again
	 * @param at      where to place a new table
	 */
	void refresh(final Collection<Table> tables, final Set<Table> changed, final Point2D at) {
		final Map<Table, Node> before = new IdentityHashMap<>();
		nodes.values().forEach(node -> before.put(node.box.table(), node));
		nodes.clear();
		final TableSvgCreator creator = creator(options);
		final List<Node> added = new ArrayList<>();
		for (final Table table : tables) {
			Node node = before.remove(table);
			if (node == null) {
				node = new Node(creator.measure(table));
				final Position position = removed.remove(table);
				if (position == null) {
					added.add(node);
				} else {
					node.x = position.x();
					node.y = position.y();
				}
				if (shown != null)
					shown.add(table);
			} else if (changed.contains(table)) {
				node.box = creator.measure(table);
			}
			node.key = TableKey.of(table);
			nodes.put(node.key, node);
		}
		before.forEach((table, node) -> removed.put(table,
				new Position((int) Math.rint(node.x), (int) Math.rint(node.y))));
		final List<Node> placed = new ArrayList<>(nodes.values());
		placed.removeAll(added);
		for (final Node node : added) {
			node.x = Math.rint(at.getX());
			node.y = Math.rint(at.getY());
			if (!isFree(node.x, node.y, node, placed))
				placeAround(node, new Rectangle2D.Double(node.x, node.y, 0, 0), placed);
			placed.add(node);
		}
		connect();
	}

	Node node(final Table table) {
		for (final Node node : nodes.values())
			if (node.box.table() == table)
				return node;
		return null;
	}

	boolean isShown(final Node node) {
		return shown == null || shown.contains(node.box.table());
	}

	List<Node> shownNodes() {
		return nodes.values().stream().filter(this::isShown).toList();
	}

	Node node(final TableKey key) {
		return nodes.get(key);
	}

	int size() {
		return nodes.size();
	}

	List<Edge> edges() {
		return edges;
	}

	/** @return positions of all tables, without those that have no table */
	Map<TableKey, Position> positions() {
		final Map<TableKey, Position> result = new LinkedHashMap<>();
		nodes.values().forEach(node -> result.put(node.key,
				new Position((int) Math.rint(node.x), (int) Math.rint(node.y))));
		return result;
	}

	void setPositions(final Map<TableKey, Position> positions) {
		positions.forEach((key, position) -> {
			final Node node = nodes.get(key);
			if (node != null) {
				node.x = position.x();
				node.y = position.y();
			}
		});
	}

	/** @return everything to store, positions without a table included */
	Map<TableKey, Position> storedPositions() {
		final Map<TableKey, Position> result = new LinkedHashMap<>(unused);
		result.putAll(positions());
		return result;
	}

	/** @return the area of the shown tables, or an empty area */
	Rectangle2D bounds() {
		Rectangle2D result = null;
		for (final Node node : shownNodes())
			result = result == null ? node.bounds() : result.createUnion(node.bounds());
		return result == null ? new Rectangle2D.Double() : result;
	}

	/** @return the topmost shown table at a point, or {@code null} */
	Node nodeAt(final double x, final double y) {
		Node result = null;
		for (final Node node : nodes.values())
			if (isShown(node) && node.bounds().contains(x, y))
				result = node;
		return result;
	}

	/** Shown tables whose physical or logical name, or that of a column, has the text. */
	List<Node> search(final String text) {
		final String key = text.strip().toLowerCase(Locale.ROOT);
		if (key.isEmpty())
			return List.of();
		final List<Node> byTable = new ArrayList<>();
		final List<Node> byColumn = new ArrayList<>();
		for (final Node node : shownNodes()) {
			final Table table = node.box.table();
			if (matches(key, table.getName(), table.getDisplayName()))
				byTable.add(node);
			else if (table.getColumns().stream()
					.anyMatch(column -> matches(key, column.getName(), column.getDisplayName())))
				byColumn.add(node);
		}
		byTable.addAll(byColumn);
		return byTable;
	}

	private static boolean matches(final String key, final String... names) {
		for (final String name : names)
			if (name != null && name.toLowerCase(Locale.ROOT).contains(key))
				return true;
		return false;
	}
}
