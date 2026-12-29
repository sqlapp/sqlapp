/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.elk.TableBox;
import dev.sqlapp.elk.TableSvgCreator;
import dev.sqlapp.swing.designer.DiagramModel.Edge;
import dev.sqlapp.swing.designer.DiagramModel.Node;
import dev.sqlapp.swing.designer.LayoutFile.Position;

/**
 * Draws the diagram and handles pan, zoom, selection and moving tables. Drag the
 * background to pan; the wheel scrolls and, with Ctrl or Cmd, zooms.
 */
final class DiagramCanvas extends JComponent {
	private static final long serialVersionUID = 1L;
	static final double MIN_SCALE = 0.002;
	static final double MAX_SCALE = 4;
	/** Below this scale only the table names are drawn. */
	private static final double DETAIL_SCALE = 0.4;
	private static final double MARGIN = 30;

	private static final Color BACKGROUND = new Color(0xF7F8FA);
	private static final Color HEADER = new Color(0x283593);
	private static final Color BORDER = new Color(0x9FA8DA);
	private static final Color SELECTED = new Color(0xF57C00);
	private static final Color ROW_LINE = new Color(0xE8E8E8);
	private static final Color TYPE_TEXT = new Color(0x595656);
	private static final Color PRIMARY_KEY = new Color(0x58BCFA);
	private static final Color FOREIGN_KEY = new Color(0xD5D9FA);
	private static final Color RELATION = new Color(0x616161);
	private static final Font ROW_FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
	private static final Font HEADER_FONT = new Font(Font.SANS_SERIF, Font.BOLD, 12);
	private static final Font KEY_FONT = new Font(Font.SANS_SERIF, Font.BOLD, 8);

	private transient DiagramModel model;
	private double scale = 1;
	private double offsetX;
	private double offsetY;
	private boolean fitPending;
	private final transient Set<TableKey> selection = new LinkedHashSet<>();
	/** Receives the positions before a move by the user. */
	transient Consumer<Map<TableKey, Position>> moved = before -> {
	};
	transient Runnable viewChanged = () -> {
	};
	/** Receives the referencing and the referenced table of a drawn relation. */
	transient BiConsumer<Node, Node> connected = (child, parent) -> {
	};
	/** Called for a double click on a table. */
	transient Runnable opened = () -> {
	};
	/** Called when drawing a relation starts or ends. */
	transient Runnable connectingChanged = () -> {
	};
	private boolean connecting;
	private transient Node connectFrom;
	private transient Point2D connectTo;

	DiagramCanvas() {
		setOpaque(true);
		setFocusable(true);
		setPreferredSize(new Dimension(760, 700));
		getAccessibleContext().setAccessibleName("Schema diagram");
		final var mouse = new Mouse();
		addMouseListener(mouse);
		addMouseMotionListener(mouse);
		addMouseWheelListener(mouse);
		pan("LEFT", 60, 0);
		pan("RIGHT", -60, 0);
		pan("UP", 0, 60);
		pan("DOWN", 0, -60);
		getInputMap().put(KeyStroke.getKeyStroke("ESCAPE"), "stopConnecting");
		getActionMap().put("stopConnecting", new AbstractAction() {
			private static final long serialVersionUID = 1L;

			@Override
			public void actionPerformed(final ActionEvent event) {
				setConnecting(false);
			}
		});
	}

	@Override
	public AccessibleContext getAccessibleContext() {
		if (accessibleContext == null) {
			accessibleContext = new AccessibleJComponent() {
				private static final long serialVersionUID = 1L;

				@Override
				public AccessibleRole getAccessibleRole() {
					return AccessibleRole.CANVAS;
				}
			};
		}
		return accessibleContext;
	}

	private void pan(final String key, final int dx, final int dy) {
		getInputMap().put(KeyStroke.getKeyStroke(key), "pan" + key);
		getActionMap().put("pan" + key, new AbstractAction() {
			private static final long serialVersionUID = 1L;

			@Override
			public void actionPerformed(final ActionEvent event) {
				scroll(dx, dy);
			}
		});
	}

	void setModel(final DiagramModel model) {
		this.model = model;
		selection.clear();
		fit();
	}

	DiagramModel model() {
		return model;
	}

	double scale() {
		return scale;
	}

	Set<TableKey> selection() {
		return Set.copyOf(selection);
	}

	/** The next two tables that are clicked, or a drag between them, are connected. */
	void setConnecting(final boolean value) {
		if (connecting == value)
			return;
		connecting = value;
		connectFrom = null;
		connectTo = null;
		setCursor(Cursor.getPredefinedCursor(value ? Cursor.CROSSHAIR_CURSOR : Cursor.DEFAULT_CURSOR));
		connectingChanged.run();
		repaint();
	}

	boolean isConnecting() {
		return connecting;
	}

	private void finishConnection(final Node parent) {
		final Node child = connectFrom;
		setConnecting(false);
		if (child != null && parent != null)
			connected.accept(child, parent);
	}

	/** Replaces the selection. */
	void select(final Collection<TableKey> keys) {
		selection.clear();
		selection.addAll(keys);
		repaint();
		viewChanged.run();
	}

	void select(final TableKey key) {
		selection.clear();
		selection.add(key);
		repaint();
		viewChanged.run();
	}

	private void scroll(final double dx, final double dy) {
		offsetX += dx;
		offsetY += dy;
		repaint();
	}

	/** Zooms and keeps the point of the component in place. */
	void zoom(final double factor, final Point2D at) {
		final double next = Math.clamp(scale * factor, MIN_SCALE, MAX_SCALE);
		offsetX = at.getX() - (at.getX() - offsetX) * next / scale;
		offsetY = at.getY() - (at.getY() - offsetY) * next / scale;
		scale = next;
		repaint();
		viewChanged.run();
	}

	void zoom(final double factor) {
		zoom(factor, new Point2D.Double(getWidth() / 2.0, getHeight() / 2.0));
	}

	/** Shows the whole diagram, but not larger than its normal size. */
	void fit() {
		if (getWidth() <= 0 || getHeight() <= 0) {
			fitPending = true;
			return;
		}
		fitPending = false;
		if (model != null) {
			final Rectangle2D area = model.bounds();
			scale = Math.clamp(Math.min((getWidth() - 2 * MARGIN) / Math.max(1, area.getWidth()),
					(getHeight() - 2 * MARGIN) / Math.max(1, area.getHeight())), MIN_SCALE, 1);
			offsetX = (getWidth() - area.getWidth() * scale) / 2 - area.getX() * scale;
			offsetY = (getHeight() - area.getHeight() * scale) / 2 - area.getY() * scale;
		}
		repaint();
		viewChanged.run();
	}

	/** Selects a table and brings it to the centre at a readable size. */
	void reveal(final Node node) {
		scale = Math.max(scale, 0.8);
		final Rectangle2D area = node.bounds();
		offsetX = getWidth() / 2.0 - area.getCenterX() * scale;
		// The header of a table higher than the window stays visible.
		offsetY = Math.max(MARGIN, getHeight() / 2.0 - area.getHeight() * scale / 2) - area.getY() * scale;
		select(node.key);
	}

	Point2D toDiagram(final Point point) {
		return new Point2D.Double((point.x - offsetX) / scale, (point.y - offsetY) / scale);
	}

	/** @return the area of a table on the component */
	Rectangle2D toScreen(final Rectangle2D area) {
		return new AffineTransform(scale, 0, 0, scale, offsetX, offsetY).createTransformedShape(area).getBounds2D();
	}

	@Override
	public String getToolTipText(final MouseEvent event) {
		if (model == null)
			return null;
		final Point2D point = toDiagram(event.getPoint());
		final Node node = model.nodeAt(point.getX(), point.getY());
		if (node == null)
			return null;
		final var table = node.box.table();
		return node.key + (table.getDisplayName() == null ? "" : " - " + table.getDisplayName())
				+ (node.hiddenRelations == 0 ? ""
						: " (" + node.hiddenRelations + " relation(s) to tables that are not shown)");
	}

	@Override
	protected void paintComponent(final Graphics graphics) {
		if (fitPending)
			fit();
		final var g = (Graphics2D) graphics.create();
		try {
			g.setColor(BACKGROUND);
			g.fillRect(0, 0, getWidth(), getHeight());
			if (model == null)
				return;
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
			g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
			g.translate(offsetX, offsetY);
			g.scale(scale, scale);
			final Rectangle2D visible = g.getClipBounds();
			for (final Edge edge : model.edges())
				if (!isHighlighted(edge))
					paintEdge(g, edge, visible, false);
			for (final Node node : model.shownNodes())
				if (!selection.contains(node.key) && visible.intersects(node.bounds()))
					paintNode(g, node, false);
			for (final Edge edge : model.edges())
				if (isHighlighted(edge))
					paintEdge(g, edge, visible, true);
			for (final Node node : model.shownNodes())
				if (selection.contains(node.key) && visible.intersects(node.bounds()))
					paintNode(g, node, true);
			if (connectFrom != null && connectTo != null) {
				final Rectangle2D from = connectFrom.bounds();
				g.setColor(SELECTED);
				g.setStroke(new BasicStroke((float) (2 / scale)));
				g.draw(from);
				g.draw(new Line2D.Double(from.getCenterX(), from.getCenterY(), connectTo.getX(), connectTo.getY()));
			}
		} finally {
			g.dispose();
		}
	}

	private boolean isHighlighted(final Edge edge) {
		return selection.contains(edge.child().key) || selection.contains(edge.parent().key);
	}

	private void paintEdge(final Graphics2D g, final Edge edge, final Rectangle2D visible, final boolean highlighted) {
		final var path = edge.path();
		final Rectangle2D area = path.getBounds2D();
		// A straight line has no height; intersects() would never be true for it.
		area.setRect(area.getX() - 8, area.getY() - 8, area.getWidth() + 16, area.getHeight() + 16);
		if (!visible.intersects(area))
			return;
		final float width = (float) Math.max(highlighted ? 2 : 1.2, 0.7 / scale);
		g.setColor(highlighted ? SELECTED : RELATION);
		// Logical foreign keys are dashed; they have no constraint in the database.
		g.setStroke(edge.constraint().isVirtual()
				? new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10, new float[] { 6, 4 }, 0)
				: new BasicStroke(width));
		g.draw(path);
		if (scale < DETAIL_SCALE)
			return;
		g.setStroke(new BasicStroke(width));
		final List<Point2D> points = edge.points();
		paintOne(g, points.get(0), points.get(1), edge);
		paintMany(g, points.get(3), points.get(2));
	}

	/** One line across the relation, and a circle when the reference is optional. */
	private static void paintOne(final Graphics2D g, final Point2D end, final Point2D from, final Edge edge) {
		final double direction = Math.signum(from.getX() - end.getX());
		final double x = end.getX() + direction * 6;
		g.draw(new Line2D.Double(x, end.getY() - 5, x, end.getY() + 5));
		if (edge.constraint().getColumns().stream().anyMatch(column -> !column.isNotNull())) {
			final var circle = new Ellipse2D.Double(end.getX() + direction * 12 - 4, end.getY() - 4, 8, 8);
			final Color color = g.getColor();
			g.setColor(BACKGROUND);
			g.fill(circle);
			g.setColor(color);
			g.draw(circle);
		}
	}

	private static void paintMany(final Graphics2D g, final Point2D end, final Point2D from) {
		final double x = end.getX() + Math.signum(from.getX() - end.getX()) * 10;
		g.draw(new Line2D.Double(x, end.getY(), end.getX(), end.getY() - 5));
		g.draw(new Line2D.Double(x, end.getY(), end.getX(), end.getY() + 5));
	}

	private void paintNode(final Graphics2D g, final Node node, final boolean selected) {
		final TableBox box = node.box;
		final Rectangle2D area = node.bounds();
		final boolean detail = scale >= DETAIL_SCALE;
		g.setColor(detail ? Color.WHITE : FOREIGN_KEY);
		g.fill(area);
		if (detail) {
			g.setColor(HEADER);
			g.fill(new Rectangle2D.Double(node.x, node.y, box.width(), TableSvgCreator.HEADER_HEIGHT));
			g.setColor(Color.WHITE);
			g.setFont(HEADER_FONT);
			text(g, box.title(), node.x + 8, node.y, box.width() - 12, TableSvgCreator.HEADER_HEIGHT, false);
			for (int i = 0; i < box.rows().size(); i++)
				paintRow(g, node, box.rows().get(i),
						node.y + TableSvgCreator.HEADER_HEIGHT + i * TableSvgCreator.ROW_HEIGHT);
		} else {
			final double size = Math.min(11 / scale, box.height() * 0.6);
			if (size * scale >= 4) {
				g.setColor(HEADER);
				// A long name gets smaller first and is shortened only when unreadable.
				final double width = g.getFontMetrics(HEADER_FONT).getStringBounds(box.title(), g).getWidth()
						/ HEADER_FONT.getSize2D();
				g.setFont(HEADER_FONT.deriveFont((float) Math.min(size,
						Math.max(Math.min(size, 6 / scale), (box.width() - 9) / Math.max(1, width)))));
				text(g, box.title(), node.x + 4, node.y, box.width() - 8, box.height(), false);
			}
		}
		final Stroke stroke = new BasicStroke((float) Math.max(selected ? 2.5 : 1, (selected ? 2 : 0.7) / scale));
		g.setStroke(stroke);
		g.setColor(selected ? SELECTED : BORDER);
		g.draw(area);
		if (node.hiddenRelations > 0 && detail) {
			// Relations that leave the shown part of the Schema.
			g.setFont(KEY_FONT);
			g.setColor(SELECTED);
			text(g, "+" + node.hiddenRelations, node.x, node.y + box.height(), box.width(), 12, true);
		}
	}

	private static void paintRow(final Graphics2D g, final Node node, final TableBox.Row row, final double y) {
		final Column column = row.column();
		final double width = node.box.width();
		final boolean primary = column.isPrimaryKey();
		final boolean foreign = column.isForeignKey();
		double x = node.x + 3;
		g.setFont(KEY_FONT);
		if (primary)
			x += badge(g, "PK", PRIMARY_KEY, x, y);
		if (foreign)
			badge(g, "FK", FOREIGN_KEY, x, y);
		g.setFont(ROW_FONT);
		final double typeWidth = node.box.typeWidth();
		final double nameX = node.x + TableSvgCreator.COLUMN_PREFIX_WIDTH;
		g.setColor(Color.BLACK);
		text(g, row.name(), nameX, y, Math.max(0, width - TableSvgCreator.COLUMN_PREFIX_WIDTH - typeWidth), 24, false);
		g.setColor(TYPE_TEXT);
		text(g, row.type(), node.x + width - typeWidth, y, typeWidth - 6, 24, true);
		g.setColor(ROW_LINE);
		g.fill(new Rectangle2D.Double(node.x, y + TableSvgCreator.ROW_HEIGHT - 1, width, 1));
	}

	private static double badge(final Graphics2D g, final String text, final Color color, final double x,
			final double y) {
		g.setColor(color);
		g.fill(new Rectangle2D.Double(x, y + 6, 13, 12));
		g.setColor(Color.BLACK);
		text(g, text, x + 1, y + 6, 12, 12, false);
		return 14;
	}

	/** Draws one line, vertically centred and shortened to the width. */
	private static void text(final Graphics2D g, final String text, final double x, final double y, final double width,
			final double height, final boolean right) {
		if (text == null || text.isEmpty() || width <= 0)
			return;
		final FontMetrics metrics = g.getFontMetrics();
		String shown = text;
		double size = metrics.getStringBounds(shown, g).getWidth();
		if (size > width) {
			int end = Math.min(text.length(), (int) (text.length() * width / size) + 1);
			do {
				end--;
				if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1)))
					end--;
				shown = text.substring(0, Math.max(0, end)) + "\u2026";
				size = metrics.getStringBounds(shown, g).getWidth();
			} while (end > 0 && size > width);
		}
		g.drawString(shown, (float) (right ? x + width - size : x),
				(float) (y + (height - metrics.getHeight()) / 2.0 + metrics.getAscent()));
	}

	private final class Mouse extends MouseAdapter {
		private Point last;
		private Map<TableKey, Position> before;
		private Point2D start;
		private boolean dragged;

		@Override
		public void mousePressed(final MouseEvent event) {
			requestFocusInWindow();
			if (model == null || !SwingUtilities.isLeftMouseButton(event) && !SwingUtilities.isMiddleMouseButton(event))
				return;
			last = event.getPoint();
			dragged = false;
			before = null;
			final Point2D point = toDiagram(last);
			if (connecting && isEnabled() && SwingUtilities.isLeftMouseButton(event)) {
				final Node pressed = model.nodeAt(point.getX(), point.getY());
				if (connectFrom != null) {
					last = null;
					finishConnection(pressed);
				} else if (pressed != null) {
					connectFrom = pressed;
					connectTo = point;
					repaint();
				}
				return;
			}
			// While a file is read or arranged, only the view moves.
			final Node node = isEnabled() && SwingUtilities.isLeftMouseButton(event)
					? model.nodeAt(point.getX(), point.getY())
					: null;
			if (node == null) {
				setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
				return;
			}
			if (event.isControlDown() || event.isMetaDown() || event.isShiftDown()) {
				if (!selection.remove(node.key))
					selection.add(node.key);
			} else if (!selection.contains(node.key)) {
				selection.clear();
				selection.add(node.key);
			}
			start = point;
			repaint();
			viewChanged.run();
			// After the callback, which can rename the table that was edited before.
			before = model.positions();
			if (event.getClickCount() == 2)
				opened.run();
		}

		@Override
		public void mouseDragged(final MouseEvent event) {
			if (last == null)
				return;
			if (!dragged && last.distance(event.getPoint()) < 3)
				return;
			dragged = true;
			if (connectFrom != null) {
				connectTo = toDiagram(event.getPoint());
				repaint();
				return;
			}
			if (before == null) {
				scroll(event.getX() - last.x, event.getY() - last.y);
				last = event.getPoint();
				return;
			}
			final Point2D point = toDiagram(event.getPoint());
			for (final TableKey key : selection) {
				final Node node = model.node(key);
				final Position from = before.get(key);
				if (node != null && from != null) {
					node.x = Math.rint(from.x() + point.getX() - start.getX());
					node.y = Math.rint(from.y() + point.getY() - start.getY());
				}
			}
			repaint();
		}

		@Override
		public void mouseMoved(final MouseEvent event) {
			if (connectFrom != null) {
				connectTo = toDiagram(event.getPoint());
				repaint();
			}
		}

		@Override
		public void mouseReleased(final MouseEvent event) {
			if (connecting) {
				// Without a drag, the second click chooses the referenced table.
				if (connectFrom != null && dragged && last != null) {
					final Point2D point = toDiagram(event.getPoint());
					finishConnection(model.nodeAt(point.getX(), point.getY()));
				}
				last = null;
				return;
			}
			setCursor(Cursor.getDefaultCursor());
			if (last == null)
				return;
			last = null;
			if (before != null && dragged) {
				moved.accept(before);
			} else if (before == null && !dragged && !selection.isEmpty()) {
				selection.clear();
				repaint();
				viewChanged.run();
			}
			before = null;
		}

		@Override
		public void mouseWheelMoved(final MouseWheelEvent event) {
			final double amount = event.getPreciseWheelRotation();
			if (event.isControlDown() || event.isMetaDown())
				zoom(Math.pow(1.15, -amount), event.getPoint());
			else if (event.isShiftDown())
				scroll(-amount * 60, 0);
			else
				scroll(0, -amount * 60);
		}
	}
}
