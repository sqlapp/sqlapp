/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.imageio.ImageIO;

/**
 * Draws the sqlapp Desktop icon and writes every format from the same shapes.
 * Run from the repository root: {@code java design/logo/GenerateIcons.java}
 */
class GenerateIcons {
	private static final Color BACKGROUND = new Color(0x0C151E);
	private static final Color SYMBOL = new Color(0x04D6B9);
	private static final double CANVAS = 1024;
	/** Up to this size the table cells would blur; a simpler symbol is used. */
	private static final int SMALL = 32;

	public static void main(final String[] args) throws IOException {
		final Path root = Path.of("").toAbsolutePath();
		if (!Files.isDirectory(root.resolve("sqlapp-swing")))
			throw new IllegalStateException("Run from the repository root.");
		final Path resources = Files
				.createDirectories(root.resolve("sqlapp-swing/src/main/resources/dev/sqlapp/swing/icons"));
		for (final int size : new int[] { 16, 24, 32, 48, 64, 128, 256 })
			Files.write(resources.resolve("sqlapp-desktop-" + size + ".png"), png(size, false));
		final Path packaging = Files.createDirectories(root.resolve("sqlapp-swing/gradle/icons"));
		Files.write(packaging.resolve("sqlapp-desktop.png"), png(512, false));
		Files.write(packaging.resolve("sqlapp-desktop.ico"), ico(16, 24, 32, 48, 64, 128, 256));
		Files.write(packaging.resolve("sqlapp-desktop.icns"), icns());
		Files.writeString(root.resolve("design/logo/sqlapp-desktop-icon.svg"), svg());
	}

	/**
	 * Database cylinder connected to two tables, on a 1024 x 1024 canvas. The small
	 * form uses multiples of 64, the size of a pixel at 16 x 16.
	 */
	private static Area symbol(final boolean small) {
		final Area result = small ? cylinder(64, 128, 384, 768, 88, 64) : cylinder(120, 224, 356, 576, 72, 32);
		final double left = small ? 640 : 616;
		final double width = small ? 320 : 292;
		final double height = small ? 320 : 248;
		final double top = small ? 128 : 224;
		final double bottom = small ? 576 : 552;
		final double line = small ? 64 : 36;
		final double spine = small ? 544 : 546;
		final var link = new Path2D.Double();
		final double bend = small ? 0 : 56;
		link.moveTo(left + 20, top + height / 2);
		link.lineTo(spine + bend, top + height / 2);
		link.quadTo(spine, top + height / 2, spine, top + height / 2 + bend);
		link.lineTo(spine, bottom + height / 2 - bend);
		link.quadTo(spine, bottom + height / 2, spine + bend, bottom + height / 2);
		link.lineTo(left + 20, bottom + height / 2);
		final var stroke = new BasicStroke((float) line, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER);
		result.add(new Area(stroke.createStrokedShape(link)));
		result.add(new Area(new Rectangle2D.Double(440, 512 - line / 2, spine - 440, line)));
		result.add(table(left, top, width, height, small));
		result.add(table(left, bottom, width, height, small));
		return result;
	}

	private static Area cylinder(final double x, final double y, final double width, final double height,
			final double radius, final double gap) {
		final Area body = new Area(new Rectangle2D.Double(x, y + radius, width, height - 2 * radius));
		body.add(new Area(new Ellipse2D.Double(x, y, width, 2 * radius)));
		body.add(new Area(new Ellipse2D.Double(x, y + height - 2 * radius, width, 2 * radius)));
		final double step = (height - 2 * radius) / 3;
		for (int index = 0; index < 2; index++) {
			final double middle = y + radius + (index == 0 ? 0.35 : 1.75) * step;
			final var arc = new Path2D.Double();
			arc.moveTo(x - 40, middle - radius * 0.25);
			arc.curveTo(x + width * 0.25, middle + radius * 1.35, x + width * 0.75, middle + radius * 1.35,
					x + width + 40, middle - radius * 0.25);
			body.subtract(new Area(
					new BasicStroke((float) gap, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND).createStrokedShape(arc)));
		}
		return body;
	}

	private static Area table(final double x, final double y, final double width, final double height,
			final boolean small) {
		final double arc = small ? 64 : 80;
		final Area result = new Area(new RoundRectangle2D.Double(x, y, width, height, arc, arc));
		final int columns = small ? 2 : 3;
		final int rows = small ? 1 : 2;
		final double border = small ? 64 : 28;
		final double line = small ? 64 : 20;
		final double header = small ? 128 : 76;
		final double cellWidth = (width - 2 * border - (columns - 1) * line) / columns;
		final double cellHeight = (height - header - border - (rows - 1) * line) / rows;
		for (int row = 0; row < rows; row++) {
			for (int column = 0; column < columns; column++)
				result.subtract(new Area(new Rectangle2D.Double(x + border + column * (cellWidth + line),
						y + header + row * (cellHeight + line), cellWidth, cellHeight)));
		}
		return result;
	}

	private static Shape background() {
		return new RoundRectangle2D.Double(0, 0, CANVAS, CANVAS, 400, 400);
	}

	private static byte[] png(final int size, final boolean mac) throws IOException {
		final var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
		final Graphics2D graphics = image.createGraphics();
		graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
		graphics.scale(size / CANVAS, size / CANVAS);
		// macOS icons keep a margin around the rounded square.
		if (mac) {
			graphics.translate(100, 100);
			graphics.scale(824 / CANVAS, 824 / CANVAS);
		}
		graphics.setColor(BACKGROUND);
		graphics.fill(background());
		graphics.setColor(SYMBOL);
		graphics.fill(symbol(size <= SMALL));
		graphics.dispose();
		final var output = new ByteArrayOutputStream();
		ImageIO.write(image, "png", output);
		return output.toByteArray();
	}

	private static byte[] ico(final int... sizes) throws IOException {
		final List<byte[]> images = new ArrayList<>();
		for (final int size : sizes)
			images.add(size == 256 ? png(size, false) : bitmap(size));
		int offset = 6 + 16 * sizes.length;
		final var output = new ByteArrayOutputStream();
		output.write(little(6).putShort((short) 0).putShort((short) 1).putShort((short) sizes.length).array());
		for (int index = 0; index < sizes.length; index++) {
			final byte edge = (byte) (sizes[index] == 256 ? 0 : sizes[index]);
			output.write(little(16).put(edge).put(edge).put((byte) 0).put((byte) 0).putShort((short) 1)
					.putShort((short) 32).putInt(images.get(index).length).putInt(offset).array());
			offset += images.get(index).length;
		}
		for (final byte[] image : images)
			output.write(image);
		return output.toByteArray();
	}

	/** 32-bit bitmap with an empty mask; older Windows parts read PNG only at 256. */
	private static byte[] bitmap(final int size) throws IOException {
		final var image = ImageIO.read(new java.io.ByteArrayInputStream(png(size, false)));
		final int mask = (size + 31) / 32 * 4 * size;
		final ByteBuffer buffer = little(40 + size * size * 4 + mask);
		buffer.putInt(40).putInt(size).putInt(size * 2).putShort((short) 1).putShort((short) 32).putInt(0)
				.putInt(size * size * 4 + mask).putInt(0).putInt(0).putInt(0).putInt(0);
		for (int y = size - 1; y >= 0; y--) {
			for (int x = 0; x < size; x++)
				buffer.putInt(image.getRGB(x, y));
		}
		return buffer.array();
	}

	private static ByteBuffer little(final int size) {
		return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
	}

	private static byte[] icns() throws IOException {
		final Map<String, Integer> types = new LinkedHashMap<>();
		types.put("ic11", 32);
		types.put("ic12", 64);
		types.put("ic07", 128);
		types.put("ic13", 256);
		types.put("ic08", 256);
		types.put("ic14", 512);
		types.put("ic09", 512);
		types.put("ic10", 1024);
		final var body = new ByteArrayOutputStream();
		for (final var type : types.entrySet()) {
			final byte[] image = png(type.getValue(), true);
			body.write(type.getKey().getBytes(StandardCharsets.US_ASCII));
			body.write(ByteBuffer.allocate(4).putInt(image.length + 8).array());
			body.write(image);
		}
		final var output = new ByteArrayOutputStream();
		output.write("icns".getBytes(StandardCharsets.US_ASCII));
		output.write(ByteBuffer.allocate(4).putInt(body.size() + 8).array());
		output.write(body.toByteArray());
		return output.toByteArray();
	}

	private static String svg() {
		return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1024 1024\">\n" + "  <title>sqlapp Desktop</title>\n"
				+ "  <rect width=\"1024\" height=\"1024\" rx=\"200\" fill=\"" + hex(BACKGROUND) + "\"/>\n"
				+ "  <path fill=\"" + hex(SYMBOL) + "\" fill-rule=\"evenodd\" d=\"" + path(symbol(false)) + "\"/>\n"
				+ "</svg>\n";
	}

	private static String hex(final Color color) {
		return String.format("#%06X", color.getRGB() & 0xFFFFFF);
	}

	private static String path(final Shape shape) {
		final var text = new StringBuilder();
		final double[] points = new double[6];
		for (final PathIterator iterator = shape.getPathIterator(new AffineTransform()); !iterator.isDone(); iterator
				.next()) {
			final int type = iterator.currentSegment(points);
			text.append("MLQCZ".charAt(type));
			final int count = new int[] { 2, 2, 4, 6, 0 }[type];
			for (int index = 0; index < count; index++)
				text.append(index == 0 ? "" : " ").append(String.format(Locale.ROOT, "%.1f", points[index]));
		}
		return text.toString();
	}
}
