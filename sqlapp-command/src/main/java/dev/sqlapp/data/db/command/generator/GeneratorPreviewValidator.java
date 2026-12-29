package dev.sqlapp.data.db.command.generator;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.CharacterSemantics;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.util.CommonUtils;

import static dev.sqlapp.data.db.command.generator.GeneratorPreviewDiagnostic.Code.*;

/**
 * Conservative, advisory checks against the canonical Schema column
 * definitions.
 */
final class GeneratorPreviewValidator {
	private GeneratorPreviewValidator() {
	}

	static List<GeneratorPreviewDiagnostic> validate(Table table, GeneratorPreviewRow row) {
		return validate(table, row, Collections.emptySet());
	}

	static List<GeneratorPreviewDiagnostic> validate(Table table, GeneratorPreviewRow row, Set<String> skippedColumns) {
		final List<GeneratorPreviewDiagnostic> diagnostics = new ArrayList<>();
		for (Column column : table.getColumns()) {
			if (column.isIdentity() || (column.getFormula() != null && !column.getFormula().isBlank())
					|| column.getArrayDimension() > 0) {
				continue;
			}
			if (!row.values().containsKey(column.getName())) {
				if (column.isNotNull() && CommonUtils.isBlank(column.getDefaultValue())
						&& !containsIgnoreCase(skippedColumns, column.getName())) {
					diagnostics.add(new GeneratorPreviewDiagnostic(row, column.getName(), UNCONFIGURED_REQUIRED_COLUMN,
							"NOT NULL column has no default and no generated value in this sample."));
				}
				continue;
			}
			final Object value = row.values().get(column.getName());
			if (value == null) {
				if (column.isNotNull()) {
					diagnostics.add(new GeneratorPreviewDiagnostic(row, column.getName(), NULL_FOR_NOT_NULL,
							"Explicit null sample for a NOT NULL column; a column default does not imply replacement of explicit null."));
				}
				continue;
			}
			final DataType type = column.getDataType();
			if (type == null) {
				continue;
			}
			checkTypeCompatibility(row, column, type, value, diagnostics);
			if (type.isCharacter() && column.getCharacterSemantics() == CharacterSemantics.Char
					&& column.getLength() != null && column.getLength() > 0 && value instanceof String text) {
				final int characters = text.codePointCount(0, text.length());
				if (characters > column.getLength()) {
					diagnostics.add(new GeneratorPreviewDiagnostic(row, column.getName(), CHARACTER_LENGTH_EXCEEDED,
							"Unicode code-point length=" + characters + " exceeds declared character length="
									+ column.getLength() + "."));
				}
			}
			if ((type == DataType.DECIMAL || type == DataType.NUMERIC) && column.getLength() != null
					&& column.getLength() > 0 && column.getScale() != null && column.getScale() >= 0) {
				final BigDecimal decimal = exactDecimal(value);
				if (decimal == null) {
					continue;
				}
				final long integerDigits = (long) decimal.precision() - decimal.scale();
				final long allowedIntegerDigits = column.getLength() - column.getScale();
				if (decimal.signum() != 0 && integerDigits > allowedIntegerDigits) {
					diagnostics
							.add(new GeneratorPreviewDiagnostic(row, column.getName(), NUMERIC_INTEGER_DIGITS_EXCEEDED,
									"Decimal position=" + integerDigits + " exceeds precision-scale="
											+ allowedIntegerDigits + " (precision=" + column.getLength() + ", scale="
											+ column.getScale() + ")."));
				}
				final int fractionalDigits = decimal.scale() <= 0 ? 0
						: Math.max(0, decimal.stripTrailingZeros().scale());
				if (fractionalDigits > column.getScale()) {
					diagnostics.add(new GeneratorPreviewDiagnostic(row, column.getName(), NUMERIC_SCALE_EXCEEDED,
							"Nonzero fractional digits=" + fractionalDigits + " exceed declared scale="
									+ column.getScale() + "; database rounding/truncation is not simulated."));
				}
			}
		}
		return List.copyOf(diagnostics);
	}

	/**
	 * Detects duplicate primary-key or unique-key tuples across the preview samples
	 * generated for a single table. Rows where any key column is missing or null
	 * are skipped (SQL unique constraints allow multiple nulls).
	 */
	static List<GeneratorPreviewDiagnostic> validateUniqueKeys(Table table, List<GeneratorPreviewRow> tableRows) {
		if (tableRows.size() < 2) {
			return List.of();
		}
		final Map<String, List<String>> keyDefinitions = collectUniqueKeyColumns(table);
		if (keyDefinitions.isEmpty()) {
			return List.of();
		}
		final List<GeneratorPreviewDiagnostic> diagnostics = new ArrayList<>();
		for (Map.Entry<String, List<String>> keyEntry : keyDefinitions.entrySet()) {
			final String keyName = keyEntry.getKey();
			final List<String> keyCols = keyEntry.getValue();
			final Map<List<Object>, GeneratorPreviewRow> seen = new HashMap<>();
			for (GeneratorPreviewRow row : tableRows) {
				final List<Object> tuple = new ArrayList<>(keyCols.size());
				boolean complete = true;
				for (String col : keyCols) {
					if (!row.values().containsKey(col)) {
						complete = false;
						break;
					}
					final Object v = row.values().get(col);
					if (v == null) {
						complete = false;
						break;
					}
					tuple.add(v);
				}
				if (!complete) {
					continue;
				}
				final GeneratorPreviewRow first = seen.putIfAbsent(tuple, row);
				if (first != null) {
					final String colLabel = String.join(", ", keyCols);
					diagnostics.add(new GeneratorPreviewDiagnostic(row, colLabel, DUPLICATE_UNIQUE_KEY,
							"Duplicate value " + tuple + " for unique key [" + keyName + "] (" + colLabel
									+ "); first seen at startRowIndex=" + first.startRowIndex() + ", iterateIndex="
									+ first.iterateIndex() + "."));
				}
			}
		}
		return List.copyOf(diagnostics);
	}

	private static Map<String, List<String>> collectUniqueKeyColumns(Table table) {
		final Map<String, List<String>> keys = new LinkedHashMap<>();
		final UniqueConstraint pk = table.getPrimaryKeyConstraint();
		if (pk != null && !pk.getColumns().isEmpty()) {
			final List<String> cols = pk.getColumns().stream().map(ReferenceColumn::getName).toList();
			keys.put(CommonUtils.isBlank(pk.getName()) ? "PRIMARY KEY" : pk.getName(), cols);
		}
		for (UniqueConstraint uk : table.getConstraints().getUniqueConstraints(c -> !c.isPrimaryKey())) {
			if (!uk.getColumns().isEmpty()) {
				final List<String> cols = uk.getColumns().stream().map(ReferenceColumn::getName).toList();
				keys.put(CommonUtils.isBlank(uk.getName()) ? "UNIQUE(" + String.join(",", cols) + ")" : uk.getName(),
						cols);
			}
		}
		for (Index index : table.getIndexes()) {
			if (!index.isUnique() || index.getColumns().isEmpty()) {
				continue;
			}
			if (!CommonUtils.isBlank(index.getName()) && table.getConstraints().contains(index.getName())) {
				continue;
			}
			final List<String> cols = index.getColumns().stream().map(ReferenceColumn::getName).toList();
			if (!keys.containsValue(cols)) {
				keys.put(CommonUtils.isBlank(index.getName()) ? "UNIQUE_INDEX(" + String.join(",", cols) + ")"
						: index.getName(), cols);
			}
		}
		return keys;
	}

	private static void checkTypeCompatibility(GeneratorPreviewRow row, Column column, DataType type, Object value,
			List<GeneratorPreviewDiagnostic> diagnostics) {
		final Class<?> targetClass;
		if (type == DataType.UUID) {
			targetClass = UUID.class;
		} else if (type == DataType.BOOLEAN) {
			targetClass = Boolean.class;
		} else if (type.isDateTime()) {
			targetClass = type.getDefaultClass();
		} else if (type.isNumeric() && value instanceof String) {
			targetClass = BigDecimal.class;
		} else {
			return;
		}
		if (targetClass == null || targetClass.isInstance(value)) {
			return;
		}
		try {
			final Object converted = SqlappConfig.getDefault().getConverters().convertObject(value, targetClass);
			if (converted == null) {
				diagnostics.add(new GeneratorPreviewDiagnostic(row, column.getName(), INCOMPATIBLE_VALUE_TYPE,
						"Value of type " + value.getClass().getSimpleName() + " could not be converted to "
								+ type + " (" + targetClass.getSimpleName() + ")."));
			}
		} catch (RuntimeException e) {
			diagnostics.add(new GeneratorPreviewDiagnostic(row, column.getName(), INCOMPATIBLE_VALUE_TYPE,
					"Value of type " + value.getClass().getSimpleName() + " is not compatible with " + type + " ("
							+ targetClass.getSimpleName() + "): " + e.getMessage()));
		}
	}

	private static boolean containsIgnoreCase(Set<String> set, String name) {
		if (set == null || set.isEmpty()) {
			return false;
		}
		for (String item : set) {
			if (CommonUtils.eqIgnoreCase(item, name)) {
				return true;
			}
		}
		return false;
	}

	private static BigDecimal exactDecimal(Object value) {
		if (value instanceof BigDecimal decimal)
			return decimal;
		if (value instanceof BigInteger integer)
			return new BigDecimal(integer);
		if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
			return BigDecimal.valueOf(((Number) value).longValue());
		}
		return null;
	}
}
