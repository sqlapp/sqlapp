/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.html;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Hyperlink;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.migration.internal.AtomicMigrationFile;
import dev.sqlapp.data.db.command.util.ExcelUtils;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.ExcludeConstraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.NotNullConstraint;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.util.CommonUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * Generates an output-only Excel (.xlsx) workbook from the sqlapp Schema model
 * for spreadsheet-based filtering, review, comments, and handoff.
 * <p>
 * Schema XML remains the canonical machine-readable representation and HTML
 * remains the complete documentation format. Relationships, inheritance,
 * partitioning, viewpoints, and vendor DDL are intentionally omitted from this
 * tabular workbook.
 * </p>
 */
@Getter
@Setter
public class GenerateExcelDocsCommand extends AbstractSchemaFileCommand {

	public static final String SHEET_SUMMARY = "Summary";
	public static final String SHEET_OBJECTS = "Objects";
	public static final String SHEET_COLUMNS = "Columns";
	public static final String SHEET_CONSTRAINTS = "Constraints";
	public static final String SHEET_INDEXES = "Indexes";
	public static final String SHEET_GAPS = "Documentation Gaps";

	/** Excel .xlsx maximum rows per sheet (1,048,576) minus header row. */
	public static final int EXCEL_MAX_DATA_ROWS = 1_048_575;
	/** Excel .xlsx maximum characters per cell. */
	public static final int EXCEL_MAX_CELL_CHARS = 32_767;
	/** Excel .xlsx maximum hyperlinks per sheet (65,530) with safety margin. */
	public static final int EXCEL_MAX_HYPERLINKS = 50_000;

	/** Output .xlsx file path. */
	private File outputFile;

	/** Include view columns in the Columns sheet (default true). */
	private boolean includeViews = true;

	/** Include the Documentation Gaps sheet (default true). */
	private boolean includeDocumentationGaps = true;

	/**
	 * Maximum data rows written per sheet before truncating and recording a warning
	 * in Summary (default 100,000; must be between 1 and {@value #EXCEL_MAX_DATA_ROWS}).
	 */
	private int maxRowsPerSheet = 100_000;

	/** Summary counts populated after execution. */
	@Setter(lombok.AccessLevel.NONE)
	private final Map<String, Integer> writtenRowsBySheet = new LinkedHashMap<>();

	/** Sheets that hit {@link #maxRowsPerSheet} and were truncated. */
	@Setter(lombok.AccessLevel.NONE)
	private final Map<String, Integer> truncatedRowsBySheet = new LinkedHashMap<>();

	@Override
	protected void doRun() {
		validateProperties();
		writtenRowsBySheet.clear();
		truncatedRowsBySheet.clear();
		super.doRun();
	}

	private void validateProperties() {
		if (getCatalog() == null && (getTargetFile() == null || !getTargetFile().isFile())) {
			throw new CommandException("targetFile must be an existing Schema XML file when catalog is not set");
		}
		if (outputFile == null || outputFile.isDirectory()) {
			throw new CommandException("outputFile must be a .xlsx file path");
		}
		if (maxRowsPerSheet <= 0 || maxRowsPerSheet > EXCEL_MAX_DATA_ROWS) {
			throw new CommandException("maxRowsPerSheet must be between 1 and " + EXCEL_MAX_DATA_ROWS);
		}
	}

	@Override
	protected void create(final Catalog catalog) throws Exception {
		final Path target = outputFile.toPath().toAbsolutePath().normalize();
		AtomicMigrationFile.write(target, temporary -> {
			try (Workbook workbook = new XSSFWorkbook()) {
				writeWorkbook(workbook, catalog);
				try (var out = new BufferedOutputStream(new FileOutputStream(temporary.toFile()))) {
					workbook.write(out);
				}
			} catch (final IOException e) {
				throw new CommandException("Failed to write Excel schema documentation: " + outputFile, e);
			}
		});
		info("Excel schema documentation generated: ", outputFile.getAbsolutePath());
	}

	private void writeWorkbook(final Workbook workbook, final Catalog catalog) {
		final Styles styles = new Styles(workbook);

		final Sheet summarySheet = workbook.createSheet(SHEET_SUMMARY);
		final Sheet objectsSheet = workbook.createSheet(SHEET_OBJECTS);
		final Sheet columnsSheet = workbook.createSheet(SHEET_COLUMNS);
		final Sheet constraintsSheet = workbook.createSheet(SHEET_CONSTRAINTS);
		final Sheet indexesSheet = workbook.createSheet(SHEET_INDEXES);
		final Sheet gapsSheet = includeDocumentationGaps ? workbook.createSheet(SHEET_GAPS) : null;

		// Write Columns first so we know each table's first row in Columns for hyperlinks from Objects.
		final Map<String, Integer> tableFirstColumnRow = new LinkedHashMap<>();
		final Stats stats = new Stats();

		writeColumnsSheet(columnsSheet, catalog, styles, tableFirstColumnRow, stats);
		writeObjectsSheet(objectsSheet, catalog, styles, tableFirstColumnRow, stats);
		writeConstraintsSheet(constraintsSheet, catalog, styles, stats);
		writeIndexesSheet(indexesSheet, catalog, styles, stats);
		if (gapsSheet != null) {
			writeGapsSheet(gapsSheet, catalog, styles, stats);
		}
		writeSummarySheet(summarySheet, catalog, styles, stats);
	}

	private void writeObjectsSheet(final Sheet sheet, final Catalog catalog, final Styles styles,
			final Map<String, Integer> tableFirstColumnRow, final Stats stats) {
		final String[] headers = { "Schema", "Object Type", "Object Name", "Qualified Name", "Display Name", "Remarks",
				"Details" };
		writeHeader(sheet, headers, styles.header);
		final SheetWriter writer = new SheetWriter(sheet, SHEET_OBJECTS, styles.cell, maxRowsPerSheet);
		final var helper = sheet.getWorkbook().getCreationHelper();
		int hyperlinkCount = 0;

		for (final Schema schema : catalog.getSchemas()) {
			final String schemaName = safe(schema.getName());
			for (final Table table : schema.getTables()) {
				stats.tables++;
				if (hasText(table.getRemarks())) {
					stats.documentedTables++;
				}
				final String qualified = qualified(schemaName, table.getName());
				final String details = "columns=" + table.getColumns().size()
						+ (table.getPrimaryKeyConstraint() != null ? ", pk=yes" : ", pk=no")
						+ ", constraints=" + table.getConstraints().size()
						+ ", indexes=" + table.getIndexes().size();
				final Row row = writer.writeRow(schemaName, "TABLE", safe(table.getName()), qualified,
						safe(table.getDisplayName()), safe(table.getRemarks()), details);
				if (row != null && hyperlinkCount < EXCEL_MAX_HYPERLINKS) {
					final Integer firstColRow = tableFirstColumnRow.get(qualified);
					if (firstColRow != null) {
						final Cell nameCell = row.getCell(2);
						final Hyperlink link = helper.createHyperlink(HyperlinkType.DOCUMENT);
						link.setAddress("'" + SHEET_COLUMNS + "'!A" + firstColRow);
						nameCell.setHyperlink(link);
						nameCell.setCellStyle(styles.link);
						hyperlinkCount++;
					}
				}
			}
			for (final Table view : schema.getViews()) {
				stats.views++;
				final String qualified = qualified(schemaName, view.getName());
				writer.writeRow(schemaName, "VIEW", safe(view.getName()), qualified, safe(view.getDisplayName()),
						safe(view.getRemarks()), "columns=" + view.getColumns().size());
			}
			for (final Table materializedView : schema.getMaterializedViews()) {
				stats.materializedViews++;
				final String qualified = qualified(schemaName, materializedView.getName());
				writer.writeRow(schemaName, "MATERIALIZED_VIEW", safe(materializedView.getName()), qualified, safe(materializedView.getDisplayName()),
						safe(materializedView.getRemarks()), "columns=" + materializedView.getColumns().size());
			}
			for (final Sequence seq : schema.getSequences()) {
				stats.sequences++;
				writer.writeRow(schemaName, "SEQUENCE", safe(seq.getName()), qualified(schemaName, seq.getName()),
						safe(seq.getDisplayName()), safe(seq.getRemarks()), "");
			}
			for (final Trigger trigger : schema.getTriggers()) {
				stats.triggers++;
				writer.writeRow(schemaName, "TRIGGER", safe(trigger.getName()),
						qualified(schemaName, trigger.getName()), safe(trigger.getDisplayName()),
						safe(trigger.getRemarks()), safe(trigger.getTableName()));
			}
			for (final Function function : schema.getFunctions()) {
				stats.functions++;
				writer.writeRow(schemaName, "FUNCTION", safe(function.getName()),
						qualified(schemaName, function.getName()), safe(function.getDisplayName()),
						safe(function.getRemarks()), "");
			}
			for (final Procedure procedure : schema.getProcedures()) {
				stats.procedures++;
				writer.writeRow(schemaName, "PROCEDURE", safe(procedure.getName()),
						qualified(schemaName, procedure.getName()), safe(procedure.getDisplayName()),
						safe(procedure.getRemarks()), "");
			}
			for (final Domain domain : schema.getDomains()) {
				stats.domains++;
				writer.writeRow(schemaName, "DOMAIN", safe(domain.getName()), qualified(schemaName, domain.getName()),
						safe(domain.getDisplayName()), safe(domain.getRemarks()), safe(domain.getDataTypeName()));
			}
			for (final Synonym synonym : schema.getSynonyms()) {
				stats.synonyms++;
				writer.writeRow(schemaName, "SYNONYM", safe(synonym.getName()),
						qualified(schemaName, synonym.getName()), safe(synonym.getDisplayName()),
						safe(synonym.getRemarks()), safe(synonym.getObjectName()));
			}
			for (final Type type : schema.getTypes()) {
				stats.types++;
				writer.writeRow(schemaName, "TYPE", safe(type.getName()), qualified(schemaName, type.getName()),
						safe(type.getDisplayName()), safe(type.getRemarks()), "");
			}
		}
		finalizeSheet(sheet, headers.length, writer, new int[] { 18, 14, 28, 40, 26, 44, 34 });
	}

	private void writeColumnsSheet(final Sheet sheet, final Catalog catalog, final Styles styles,
			final Map<String, Integer> tableFirstColumnRow, final Stats stats) {
		final String[] headers = { "Schema", "Object Type", "Table / View", "Column", "Qualified Name", "Ordinal",
				"Data Type", "Length", "Scale", "Nullable", "PK", "Identity", "Default", "Display Name", "Remarks" };
		writeHeader(sheet, headers, styles.header);
		final SheetWriter writer = new SheetWriter(sheet, SHEET_COLUMNS, styles.cell, maxRowsPerSheet);

		for (final Schema schema : catalog.getSchemas()) {
			final String schemaName = safe(schema.getName());
			for (final Table table : schema.getTables()) {
				final String tableQualified = qualified(schemaName, table.getName());
				int ordinal = 1;
				for (final Column column : table.getColumns()) {
					stats.columns++;
					if (hasText(column.getRemarks())) {
						stats.documentedColumns++;
					}
					final Row row = writer.writeRow(schemaName, "TABLE", safe(table.getName()), safe(column.getName()),
							qualified(tableQualified, column.getName()), ordinal++, formatDataType(column),
							column.getLength(), column.getScale(), column.isNotNull() ? "NO" : "YES",
							column.isPrimaryKey() ? "YES" : "", column.isIdentity() ? "YES" : "",
							safe(column.getDefaultValue()), safe(column.getDisplayName()), safe(column.getRemarks()));
					if (row != null) {
						tableFirstColumnRow.putIfAbsent(tableQualified, row.getRowNum() + 1);
					}
				}
			}
			if (includeViews) {
				for (final Table view : schema.getViews()) {
					final String viewQualified = qualified(schemaName, view.getName());
					int ordinal = 1;
					for (final Column column : view.getColumns()) {
						writer.writeRow(schemaName, "VIEW", safe(view.getName()), safe(column.getName()),
								qualified(viewQualified, column.getName()), ordinal++, formatDataType(column),
								column.getLength(), column.getScale(), column.isNotNull() ? "NO" : "YES", "", "",
								safe(column.getDefaultValue()), safe(column.getDisplayName()),
								safe(column.getRemarks()));
					}
				}
			}
		}
		finalizeSheet(sheet, headers.length, writer,
				new int[] { 16, 12, 26, 26, 44, 9, 20, 10, 8, 10, 6, 10, 22, 24, 44 });
	}

	private void writeConstraintsSheet(final Sheet sheet, final Catalog catalog, final Styles styles,
			final Stats stats) {
		final String[] headers = { "Schema", "Table", "Constraint Name", "Qualified Name", "Type", "Columns",
				"Reference Table", "Reference Columns", "Update Rule", "Delete Rule", "Expression", "Enforced", "Validated", "No Inherit",
				"Remarks" };
		writeHeader(sheet, headers, styles.header);
		final SheetWriter writer = new SheetWriter(sheet, SHEET_CONSTRAINTS, styles.cell, maxRowsPerSheet);

		for (final Schema schema : catalog.getSchemas()) {
			final String schemaName = safe(schema.getName());
			for (final Table table : schema.getTables()) {
				final String tableQualified = qualified(schemaName, table.getName());
				for (final Constraint constraint : table.getConstraints()) {
					stats.constraints++;
					String type = constraint.getClass().getSimpleName();
					String cols = "";
					String refTable = "";
					String refCols = "";
					String updateRule = "";
					String deleteRule = "";
					String expression = "";

					if (constraint instanceof UniqueConstraint uc) {
						type = uc.isPrimaryKey() ? "PRIMARY KEY" : "UNIQUE";
						cols = uc.getColumns().stream().map(c -> safe(c.getName())).collect(Collectors.joining(", "));
					} else if (constraint instanceof ForeignKeyConstraint fk) {
						type = "FOREIGN KEY";
						cols = fk.getColumns().stream().map(c -> safe(c.getName())).collect(Collectors.joining(", "));
						refTable = qualified(safe(fk.getRelatedTableSchemaName()), safe(fk.getRelatedTableName()));
						refCols = fk.getRelatedColumns().stream().map(c -> safe(c.getName()))
								.collect(Collectors.joining(", "));
						updateRule = fk.getUpdateRule() == null ? "" : fk.getUpdateRule().name();
						deleteRule = fk.getDeleteRule() == null ? "" : fk.getDeleteRule().name();
					} else if (constraint instanceof CheckConstraint ck) {
						type = "CHECK";
						expression = safe(ck.getExpression());
					} else if (constraint instanceof NotNullConstraint nn) {
						type = "NOT NULL";
						cols = nn.getColumns().stream().map(c -> safe(c.getName())).collect(Collectors.joining(", "));
					} else if (constraint instanceof ExcludeConstraint ex) {
						type = "EXCLUDE";
						cols = ex.getColumns().stream().map(c -> safe(c.getName())).collect(Collectors.joining(", "));
					}

					writer.writeRow(schemaName, safe(table.getName()), safe(constraint.getName()),
							qualified(tableQualified, constraint.getName()), type, cols, refTable, refCols, updateRule,
							deleteRule, expression, constraint.getEnforced() == null ? "" : constraint.getEnforced() ? "YES" : "NO",
							constraint.getValidated() == null ? "" : constraint.getValidated() ? "YES" : "NO",
							constraint instanceof dev.sqlapp.data.schemas.properties.NoInheritProperty<?> p ? p.isNoInherit() ? "YES" : "NO" : "",
							safe(constraint.getRemarks()));
				}
			}
		}
		finalizeSheet(sheet, headers.length, writer,
				new int[] { 16, 26, 28, 42, 14, 28, 28, 28, 14, 14, 36, 10, 10, 10, 36 });
	}

	private void writeIndexesSheet(final Sheet sheet, final Catalog catalog, final Styles styles, final Stats stats) {
		final String[] headers = { "Schema", "Table", "Index Name", "Qualified Name", "Unique", "Index Type", "Columns",
				"Includes", "Where", "Remarks" };
		writeHeader(sheet, headers, styles.header);
		final SheetWriter writer = new SheetWriter(sheet, SHEET_INDEXES, styles.cell, maxRowsPerSheet);

		for (final Schema schema : catalog.getSchemas()) {
			final String schemaName = safe(schema.getName());
			for (final Table table : schema.getTables()) {
				final String tableQualified = qualified(schemaName, table.getName());
				for (final Index index : table.getIndexes()) {
					stats.indexes++;
					final String cols = index.getColumns().stream()
							.map(c -> safe(c.getName()) + (c.getOrder() == null ? "" : " " + c.getOrder().name()))
							.collect(Collectors.joining(", "));
					final String includes = index.getIncludedColumns().stream().map(c -> safe(c.getName()))
							.collect(Collectors.joining(", "));
					writer.writeRow(schemaName, safe(table.getName()), safe(index.getName()),
							qualified(tableQualified, index.getName()), index.isUnique() ? "YES" : "NO",
							index.getIndexType() == null ? "" : index.getIndexType().name(), cols, includes,
							safe(index.getWhere()), safe(index.getRemarks()));
				}
			}
		}
		finalizeSheet(sheet, headers.length, writer, new int[] { 16, 26, 28, 42, 10, 16, 36, 24, 30, 36 });
	}

	private void writeGapsSheet(final Sheet sheet, final Catalog catalog, final Styles styles, final Stats stats) {
		final String[] headers = { "Schema", "Object Type", "Table", "Object Name", "Qualified Name",
				"Missing Documentation" };
		writeHeader(sheet, headers, styles.header);
		final SheetWriter writer = new SheetWriter(sheet, SHEET_GAPS, styles.cell, maxRowsPerSheet);

		for (final Schema schema : catalog.getSchemas()) {
			final String schemaName = safe(schema.getName());
			for (final Table table : schema.getTables()) {
				final String tableQualified = qualified(schemaName, table.getName());
				final String tableMissing = missingFields(table.getDisplayName(), table.getRemarks());
				if (!tableMissing.isEmpty()) {
					stats.documentationGaps++;
					writer.writeRow(schemaName, "TABLE", safe(table.getName()), safe(table.getName()), tableQualified,
							tableMissing);
				}
				for (final Column column : table.getColumns()) {
					final String colMissing = missingFields(column.getDisplayName(), column.getRemarks());
					if (!colMissing.isEmpty()) {
						stats.documentationGaps++;
						writer.writeRow(schemaName, "COLUMN", safe(table.getName()), safe(column.getName()),
								qualified(tableQualified, column.getName()), colMissing);
					}
				}
			}
			for (final Table view : schema.getViews()) {
				final String viewMissing = missingFields(view.getDisplayName(), view.getRemarks());
				if (!viewMissing.isEmpty()) {
					stats.documentationGaps++;
					writer.writeRow(schemaName, "VIEW", safe(view.getName()), safe(view.getName()),
							qualified(schemaName, view.getName()), viewMissing);
				}
			}
		}
		finalizeSheet(sheet, headers.length, writer, new int[] { 18, 14, 26, 28, 44, 26 });
	}

	private void writeSummarySheet(final Sheet sheet, final Catalog catalog, final Styles styles, final Stats stats) {
		final String[] headers = { "Metric", "Value", "Notes" };
		writeHeader(sheet, headers, styles.header);
		final SheetWriter writer = new SheetWriter(sheet, SHEET_SUMMARY, styles.cell, EXCEL_MAX_DATA_ROWS);

		writer.writeRow("Artifact Type", "Output-only Excel schema documentation",
				"Schema XML is the canonical machine-readable representation; HTML is the complete documentation format.");
		writer.writeRow("Generated At", OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), "");
		writer.writeRow("Catalog", safe(catalog.getName()), "");
		writer.writeRow("Product", safe(catalog.getProductName()), versionString(catalog));
		writer.writeRow("Schemas", catalog.getSchemas().size(),
				catalog.getSchemas().stream().map(s -> safe(s.getName())).collect(Collectors.joining(", ")));
		writer.writeRow("Tables", stats.tables,
				"Documented (with remarks): " + stats.documentedTables + " / " + stats.tables);
		writer.writeRow("Columns (Tables)", stats.columns,
				"Documented (with remarks): " + stats.documentedColumns + " / " + stats.columns);
		writer.writeRow("Views", stats.views, "");
		writer.writeRow("Materialized Views", stats.materializedViews, "");
		writer.writeRow("Constraints", stats.constraints, "");
		writer.writeRow("Indexes", stats.indexes, "");
		writer.writeRow("Sequences", stats.sequences, "");
		writer.writeRow("Triggers", stats.triggers, "");
		writer.writeRow("Functions", stats.functions, "");
		writer.writeRow("Procedures", stats.procedures, "");
		writer.writeRow("Domains", stats.domains, "");
		writer.writeRow("Synonyms", stats.synonyms, "");
		writer.writeRow("Types", stats.types, "");
		if (includeDocumentationGaps) {
			writer.writeRow("Documentation Gaps", stats.documentationGaps,
					"Objects/columns missing displayName or remarks");
		}
		writer.writeRow("Max Rows Per Sheet", maxRowsPerSheet, "");

		for (final Map.Entry<String, Integer> entry : truncatedRowsBySheet.entrySet()) {
			final Row warnRow = writer.writeRow("WARNING: Truncated Sheet", entry.getKey(),
					entry.getValue() + " row(s) omitted because maxRowsPerSheet=" + maxRowsPerSheet + " was reached.");
			if (warnRow != null) {
				for (int i = 0; i < headers.length; i++) {
					warnRow.getCell(i).setCellStyle(styles.warning);
				}
			}
			warn("Sheet '" + entry.getKey() + "' truncated: " + entry.getValue()
					+ " row(s) omitted (maxRowsPerSheet=" + maxRowsPerSheet + ")");
		}
		finalizeSheet(sheet, headers.length, writer, new int[] { 28, 38, 72 });
	}

	private void finalizeSheet(final Sheet sheet, final int columnCount, final SheetWriter writer,
			final int[] columnWidths) {
		sheet.createFreezePane(0, 1);
		final int lastRow = Math.max(0, writer.writtenRows);
		sheet.setAutoFilter(new CellRangeAddress(0, lastRow, 0, columnCount - 1));
		for (int i = 0; i < columnWidths.length && i < columnCount; i++) {
			sheet.setColumnWidth(i, columnWidths[i] * 256);
		}
		writtenRowsBySheet.put(writer.sheetName, writer.writtenRows);
		if (writer.truncatedRows > 0) {
			truncatedRowsBySheet.put(writer.sheetName, writer.truncatedRows);
		}
	}

	private static void writeHeader(final Sheet sheet, final String[] headers, final CellStyle headerStyle) {
		final Row headerRow = sheet.createRow(0);
		headerRow.setHeightInPoints(20);
		for (int i = 0; i < headers.length; i++) {
			final Cell cell = headerRow.createCell(i);
			cell.setCellValue(headers[i]);
			cell.setCellStyle(headerStyle);
		}
	}

	private static String formatDataType(final Column column) {
		if (hasText(column.getDataTypeName())) {
			return column.getDataTypeName();
		}
		return column.getDataType() == null ? "" : column.getDataType().name();
	}

	private static String missingFields(final String displayName, final String remarks) {
		final List<String> missing = new ArrayList<>(2);
		if (!hasText(displayName)) {
			missing.add("displayName");
		}
		if (!hasText(remarks)) {
			missing.add("remarks");
		}
		return String.join(", ", missing);
	}

	private static String versionString(final Catalog catalog) {
		final List<String> parts = new ArrayList<>(3);
		if (catalog.getProductMajorVersion() != null) {
			parts.add(catalog.getProductMajorVersion().toString());
			if (catalog.getProductMinorVersion() != null) {
				parts.add(catalog.getProductMinorVersion().toString());
				if (catalog.getProductRevision() != null) {
					parts.add(catalog.getProductRevision().toString());
				}
			}
		}
		return String.join(".", parts);
	}

	private static String qualified(final String prefix, final String name) {
		if (!hasText(prefix)) {
			return safe(name);
		}
		if (!hasText(name)) {
			return prefix;
		}
		return prefix + "." + name;
	}

	private static String safe(final String value) {
		return value == null ? "" : value;
	}

	private static boolean hasText(final String value) {
		return !CommonUtils.isEmpty(value) && !value.isBlank();
	}

	private static String truncateCellText(final String text) {
		if (text.length() <= EXCEL_MAX_CELL_CHARS) {
			return text;
		}
		return text.substring(0, EXCEL_MAX_CELL_CHARS - 3) + "...";
	}

	private static final class SheetWriter {
		private final Sheet sheet;
		private final String sheetName;
		private final CellStyle cellStyle;
		private final int maxRows;
		private int writtenRows;
		private int truncatedRows;

		private SheetWriter(final Sheet sheet, final String sheetName, final CellStyle cellStyle, final int maxRows) {
			this.sheet = sheet;
			this.sheetName = sheetName;
			this.cellStyle = cellStyle;
			this.maxRows = maxRows;
		}

		private Row writeRow(final Object... values) {
			if (writtenRows >= maxRows) {
				truncatedRows++;
				return null;
			}
			writtenRows++;
			final Row row = sheet.createRow(writtenRows);
			for (int i = 0; i < values.length; i++) {
				final Cell cell = row.createCell(i);
				cell.setCellStyle(cellStyle);
				final Object val = values[i];
				if (val == null) {
					cell.setCellValue("");
				} else if (val instanceof Number number) {
					cell.setCellValue(number.doubleValue());
				} else if (val instanceof Boolean bool) {
					cell.setCellValue(bool);
				} else {
					cell.setCellValue(truncateCellText(val.toString()));
				}
			}
			return row;
		}
	}

	private static final class Styles {
		final CellStyle header;
		final CellStyle cell;
		final CellStyle link;
		final CellStyle warning;

		private Styles(final Workbook wb) {
			final Font headerFont = wb.createFont();
			headerFont.setFontHeightInPoints((short) 11);
			headerFont.setBold(true);

			this.header = ExcelUtils.createCellStyle(wb, BorderStyle.THIN);
			this.header.setFillForegroundColor(IndexedColors.PALE_BLUE.getIndex());
			this.header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
			this.header.setAlignment(HorizontalAlignment.CENTER);
			this.header.setVerticalAlignment(VerticalAlignment.CENTER);
			this.header.setFont(headerFont);

			final Font bodyFont = ExcelUtils.getOrCreateFont(wb, (short) 10, Font.COLOR_NORMAL);
			this.cell = ExcelUtils.createCellStyle(wb, BorderStyle.THIN);
			this.cell.setVerticalAlignment(VerticalAlignment.TOP);
			this.cell.setWrapText(true);
			this.cell.setFont(bodyFont);

			final Font linkFont = wb.createFont();
			linkFont.setFontHeightInPoints((short) 10);
			linkFont.setUnderline(Font.U_SINGLE);
			linkFont.setColor(IndexedColors.BLUE.getIndex());
			this.link = ExcelUtils.createCellStyle(wb, BorderStyle.THIN);
			this.link.setVerticalAlignment(VerticalAlignment.TOP);
			this.link.setWrapText(true);
			this.link.setFont(linkFont);

			this.warning = ExcelUtils.createCellStyle(wb, BorderStyle.THIN);
			this.warning.setFillForegroundColor(IndexedColors.LIGHT_YELLOW.getIndex());
			this.warning.setFillPattern(FillPatternType.SOLID_FOREGROUND);
			this.warning.setVerticalAlignment(VerticalAlignment.TOP);
			this.warning.setWrapText(true);
			this.warning.setFont(headerFont);
		}
	}

	private static final class Stats {
		int tables;
		int documentedTables;
		int columns;
		int documentedColumns;
		int views;
		int materializedViews;
		int constraints;
		int indexes;
		int sequences;
		int triggers;
		int functions;
		int procedures;
		int domains;
		int synonyms;
		int types;
		int documentationGaps;
	}
}
