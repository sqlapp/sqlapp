/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.StylesTable;

import dev.sqlapp.data.db.datatype.DataType;

/** Pull reader: one worksheet row in memory, shared strings indexed on disk. */
final class ExcelReader implements ImportReader {

	/**
	 * Numeric cells retain both their stored value and their Excel display text.
	 */
	record Cell(String raw, String display, LocalDateTime date) {
		Object value(final DataType type) {
			if (type == null || type.isCharacter())
				return display;
			if (date != null && type.isDateTime()) {
				if (type.getDefaultClass() == java.time.LocalDate.class)
					return date.toLocalTime().equals(java.time.LocalTime.MIDNIGHT) ? date.toLocalDate()
							: date.toString();
				if (type.getDefaultClass() == java.time.LocalTime.class)
					return date.toLocalTime();
				if (type.getDefaultClass() == java.time.LocalDateTime.class
						|| type.getDefaultClass() == java.sql.Timestamp.class)
					return date;
				// Excel does not supply an offset for offset-aware targets.
				return date.toString();
			}
			if (type.isNumeric() && !type.isBoolean())
				return new BigDecimal(raw);
			return raw;
		}
	}

	private final FileImport settings;
	private final XMLInputFactory factory = XMLInputFactory.newFactory();
	private final DataFormatter formatter = new DataFormatter(Locale.ROOT);
	private final MessageDigest digest;
	private OPCPackage workbook;
	private StylesTable styles;
	private InputStream sheet;
	private XMLStreamReader xml;
	private Path stringsPath;
	private Path offsetsPath;
	private RandomAccessFile strings;
	private RandomAccessFile offsets;
	private long stringCount;
	private boolean date1904;
	private long row;
	private int width = -1;
	private boolean ended;
	private String fingerprint;

	ExcelReader(final FileImport settings) throws IOException {
		this(settings.resolveFiles().get(0).path(), settings);
	}

	ExcelReader(final Path path, final FileImport settings) throws IOException {
		this.settings = settings;
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (final NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
		factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
		factory.setProperty("javax.xml.stream.isSupportingExternalEntities", false);
		try {
			workbook = OPCPackage.open(path.toFile(), PackageAccess.READ);
			final XSSFReader reader = new XSSFReader(workbook);
			styles = reader.getStylesTable();
			try (InputStream input = reader.getWorkbookData()) {
				final XMLStreamReader info = factory.createXMLStreamReader(input);
				try {
					while (info.hasNext()) {
						if (info.next() == XMLStreamConstants.START_ELEMENT
								&& info.getLocalName().equals("workbookPr")) {
							final String value = info.getAttributeValue(null, "date1904");
							date1904 = "1".equals(value) || "true".equals(value);
						}
					}
				} finally {
					info.close();
				}
			}
			final XSSFReader.SheetIterator sheets = reader.getSheetIterator();
			int index = 0;
			while (sheets.hasNext()) {
				final InputStream candidate = sheets.next();
				if (settings.sheetName() == null ? index == settings.sheetIndex()
						: settings.sheetName().equals(sheets.getSheetName())) {
					sheet = candidate;
					break;
				}
				candidate.close();
				index++;
			}
			if (sheet == null)
				throw malformed("The selected sheet does not exist");
			loadStrings(reader);
			xml = factory.createXMLStreamReader(sheet);
		} catch (final Exception e) {
			try {
				close();
			} catch (final IOException closing) {
				e.addSuppressed(closing);
			}
			if (e instanceof IOException io)
				throw io;
			throw new MalformedException(1, "Cannot read XLSX workbook", e);
		}
	}

	private void loadStrings(final XSSFReader reader) throws Exception {
		try (InputStream input = reader.getSharedStringsData()) {
			if (input == null)
				return;
			stringsPath = Files.createTempFile("sqlapp-excel-strings-", ".tmp");
			offsetsPath = Files.createTempFile("sqlapp-excel-index-", ".tmp");
			final XMLStreamReader text = factory.createXMLStreamReader(input);
			try (var data = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(stringsPath)));
					var index = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(offsetsPath)))) {
				long position = 0;
				StringBuilder value = null;
				int phonetic = 0;
				while (text.hasNext()) {
					final int event = text.next();
					if (event == XMLStreamConstants.START_ELEMENT) {
						switch (text.getLocalName()) {
						case "si" -> value = new StringBuilder();
						case "rPh" -> phonetic++;
						case "t" -> {
							if (value != null && phonetic == 0)
								append(value, text(text));
						}
						default -> {
						}
						}
					} else if (event == XMLStreamConstants.END_ELEMENT) {
						if (text.getLocalName().equals("rPh"))
							phonetic--;
						if (text.getLocalName().equals("si")) {
							final byte[] bytes = value.toString().getBytes(StandardCharsets.UTF_8);
							index.writeLong(position);
							data.writeInt(bytes.length);
							data.write(bytes);
							position += Integer.BYTES + (long) bytes.length;
							stringCount++;
							value = null;
						}
					}
				}
			} finally {
				text.close();
			}
			strings = new RandomAccessFile(stringsPath.toFile(), "r");
			offsets = new RandomAccessFile(offsetsPath.toFile(), "r");
		}
	}

	private void append(final StringBuilder builder, final String value) throws IOException {
		if ((long) builder.length() + value.length() > DelimitedReader.MAX_FIELD_LENGTH)
			throw malformed("Excel cell exceeds the field length limit");
		builder.append(value);
	}

	private String text(final XMLStreamReader reader) throws XMLStreamException, IOException {
		final StringBuilder value = new StringBuilder();
		while (reader.hasNext()) {
			final int event = reader.next();
			if (event == XMLStreamConstants.END_ELEMENT)
				return value.toString();
			if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA
					|| event == XMLStreamConstants.SPACE)
				append(value, reader.getText());
			else if (event == XMLStreamConstants.START_ELEMENT || event == XMLStreamConstants.ENTITY_REFERENCE)
				throw malformed("Invalid cell text XML");
		}
		throw malformed("Unclosed cell text");
	}

	@Override
	public Line read() throws IOException {
		if (ended)
			return null;
		try {
			while (xml.hasNext()) {
				if (xml.next() != XMLStreamConstants.START_ELEMENT || !xml.getLocalName().equals("row"))
					continue;
				final String number = xml.getAttributeValue(null, "r");
				final long next = number == null ? row + 1 : Long.parseLong(number);
				if (next <= row || next > 1_048_576)
					throw malformed("Invalid worksheet row number");
				row = next;
				if (row < settings.headerRow()) {
					skipRow();
					continue;
				}
				if (width < 0 && row != settings.headerRow())
					throw malformed("The selected header row is missing");
				final List<Object> values = readRow();
				if (width < 0) {
					// Formatted trailing blanks must not become unnamed header columns.
					while (!values.isEmpty() && values.getLast() == null)
						values.removeLast();
					width = values.size();
					if (width == 0)
						throw malformed("The selected header row is empty");
					for (int i = 0; i < width; i++) {
						if (values.get(i) instanceof Cell cell)
							values.set(i, cell.display());
					}
				} else {
					while (values.size() > width && values.getLast() == null)
						values.removeLast();
					if (values.stream().allMatch(v -> v == null))
						continue;
					while (values.size() < width)
						values.add(null);
				}
				update(Long.toString(row));
				update(Integer.toString(values.size()));
				for (final Object value : values)
					update(value == null ? null : value.getClass().getName() + ":" + value);
				return new Line(row, values);
			}
			if (width < 0)
				throw malformed("The selected header row is missing");
			ended = true;
			fingerprint = HexFormat.of().formatHex(digest.digest());
			return null;
		} catch (final XMLStreamException | IllegalArgumentException | IndexOutOfBoundsException e) {
			throw new MalformedException(Math.max(1, row), "Invalid XLSX cell or worksheet XML", e);
		}
	}

	private void skipRow() throws XMLStreamException {
		while (xml.hasNext()) {
			if (xml.next() == XMLStreamConstants.END_ELEMENT && xml.getLocalName().equals("row"))
				return;
		}
	}

	private List<Object> readRow() throws XMLStreamException, IOException {
		final List<Object> values = new ArrayList<>();
		while (xml.hasNext()) {
			final int event = xml.next();
			if (event == XMLStreamConstants.END_ELEMENT && xml.getLocalName().equals("row"))
				break;
			if (event != XMLStreamConstants.START_ELEMENT || !xml.getLocalName().equals("c"))
				continue;
			final String reference = xml.getAttributeValue(null, "r");
			int column = values.size();
			if (reference != null) {
				int end = 0;
				column = 0;
				while (end < reference.length() && reference.charAt(end) >= 'A' && reference.charAt(end) <= 'Z') {
					column = column * 26 + reference.charAt(end++) - 'A' + 1;
					if (column > 16_384)
						throw malformed("Invalid cell reference");
				}
				if (end == 0 || !reference.substring(end).equals(Long.toString(row)))
					throw malformed("Invalid cell reference");
				column--;
			}
			if (column < values.size() || column >= 16_384)
				throw malformed("Invalid cell order or column number");
			while (values.size() < column)
				values.add(null);
			values.add(readCell());
		}
		return values;
	}

	private Object readCell() throws XMLStreamException, IOException {
		final String type = xml.getAttributeValue(null, "t");
		final String styleText = xml.getAttributeValue(null, "s");
		final int style = styleText == null ? 0 : Integer.parseInt(styleText);
		String raw = null;
		final StringBuilder inline = new StringBuilder();
		boolean formula = false;
		boolean hasInline = false;
		int phonetic = 0;
		while (xml.hasNext()) {
			final int event = xml.next();
			if (event == XMLStreamConstants.END_ELEMENT) {
				if (xml.getLocalName().equals("c"))
					break;
				if (xml.getLocalName().equals("rPh"))
					phonetic--;
			} else if (event == XMLStreamConstants.START_ELEMENT) {
				switch (xml.getLocalName()) {
				case "f" -> formula = true;
				case "v" -> raw = text(xml);
				case "is" -> hasInline = true;
				case "rPh" -> phonetic++;
				case "t" -> {
					if (phonetic == 0)
						append(inline, text(xml));
				}
				default -> {
				}
				}
			}
		}
		if (formula && settings.isRejectFormulas())
			throw malformed("Formula cells are refused by rejectFormulas()");
		if (formula && raw == null)
			throw malformed("Formula has no saved result; recalculate and save the workbook");
		if ("e".equals(type))
			throw malformed("Excel error cell; correct and save the workbook");
		if ("inlineStr".equals(type))
			return hasInline ? inline.toString() : null;
		if (raw == null)
			return null;
		if (raw.length() > DelimitedReader.MAX_FIELD_LENGTH)
			throw malformed("Excel cell exceeds the field length limit");
		if ("s".equals(type)) {
			final long index = Long.parseLong(raw);
			if (index < 0 || index >= stringCount)
				throw malformed("Invalid shared string index");
			offsets.seek(index * Long.BYTES);
			strings.seek(offsets.readLong());
			final byte[] bytes = new byte[strings.readInt()];
			strings.readFully(bytes);
			return new String(bytes, StandardCharsets.UTF_8);
		}
		if ("str".equals(type) || "d".equals(type))
			return raw;
		if ("b".equals(type)) {
			if (!raw.equals("0") && !raw.equals("1"))
				throw malformed("Invalid boolean cell");
			return raw.equals("1") ? "true" : "false";
		}
		if (type != null && !type.equals("n"))
			throw malformed("Unsupported Excel cell type");
		final double number = Double.parseDouble(raw);
		if (!Double.isFinite(number))
			throw malformed("Non-finite Excel number");
		int formatId = 0;
		String pattern = "General";
		if (styles != null && styles.getNumCellStyles() > 0) {
			final var cellStyle = styles.getStyleAt(style);
			formatId = Short.toUnsignedInt(cellStyle.getDataFormat());
			pattern = cellStyle.getDataFormatString();
		} else if (style != 0)
			throw malformed("Missing Excel cell style");
		final boolean date = DateUtil.isADateFormat(formatId, pattern);
		if (date && !DateUtil.isValidExcelDate(number))
			throw malformed("Invalid Excel date serial");
		if (date && !date1904 && number >= 60 && number < 61)
			throw malformed("Excel's fictitious 1900-02-29 is not a valid date");
		return new Cell(raw, formatter.formatRawCellContents(number, formatId, pattern, date1904),
				date ? DateUtil.getLocalDateTime(number, date1904) : null);
	}

	private void update(final String value) {
		final byte[] bytes = value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
		final int length = value == null ? -1 : bytes.length;
		for (int shift = 24; shift >= 0; shift -= 8)
			digest.update((byte) (length >>> shift));
		digest.update(bytes);
	}

	private MalformedException malformed(final String message) {
		return new MalformedException(Math.max(1, row), message, null);
	}

	@Override
	public String fingerprint() {
		if (!ended)
			throw new IllegalStateException("Read the worksheet to the end first");
		return fingerprint;
	}

	@Override
	public void close() throws IOException {
		IOException failure = null;
		if (xml != null) {
			try {
				xml.close();
			} catch (final XMLStreamException e) {
				failure = new IOException(e);
			}
			xml = null;
		}
		for (final AutoCloseable resource : new AutoCloseable[] { sheet, strings, offsets, workbook }) {
			if (resource == null)
				continue;
			try {
				resource.close();
			} catch (final Exception e) {
				if (failure == null)
					failure = new IOException(e);
				else
					failure.addSuppressed(e);
			}
		}
		sheet = null;
		strings = null;
		offsets = null;
		workbook = null;
		for (final Path path : new Path[] { stringsPath, offsetsPath }) {
			if (path == null)
				continue;
			try {
				Files.deleteIfExists(path);
			} catch (final IOException e) {
				if (failure == null)
					failure = e;
				else
					failure.addSuppressed(e);
			}
		}
		if (failure != null)
			throw failure;
	}
}
