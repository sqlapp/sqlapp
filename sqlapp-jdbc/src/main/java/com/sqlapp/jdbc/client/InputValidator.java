/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.schemas.Row;

/**
 * Shared row/duplicate validation; each input row is fresh, and retained keys
 * are stable copies.
 */
final class InputValidator {
	/** First occurrence of a checked key across one or more files. */
	record KeyLocation(String file, long line) {
	}

	private final ImportColumns columns;
	private final String source;
	private final boolean javaValues;
	private final Integer maxKeys;
	private final Map<Object, KeyLocation> keys;

	InputValidator(final ImportColumns columns, final String source, final boolean javaValues, final Integer maxKeys) {
		this(columns, source, javaValues, maxKeys, new HashMap<>());
	}

	InputValidator(final ImportColumns columns, final String source, final boolean javaValues, final Integer maxKeys,
			final Map<Object, KeyLocation> keys) {
		this.columns = columns;
		this.source = source;
		this.javaValues = javaValues;
		this.maxKeys = maxKeys;
		this.keys = keys;
	}

	void check(final ImportReader.Line line, final Row row, final List<ImportError> errors) {
		final List<ImportColumns.Field> fields = columns.fields();
		if (line.values().size() != fields.size()) {
			errors.add(new ImportError(source, line.number(), null, null, ImportError.Code.FIELD_COUNT,
					line.values().size() + " fields; the header has " + fields.size(), null));
			return;
		}
		final int before = errors.size();
		for (int i = 0; i < fields.size(); i++) {
			final ImportColumns.Field field = fields.get(i);
			if (field.column() == null)
				continue;
			final Object read = line.values().get(i);
			final Object value = field.values().normalize(read);
			ImportError.Code code = null;
			String detail = null;
			if (field.required() && field.values().isNull(value)) {
				code = ImportError.Code.NULL_VALUE;
				detail = "The column needs a value";
			} else {
				try {
					if (javaValues)
						field.values().putJava(row, value);
					else
						field.values().put(row, value);
				} catch (final ImportValues.InvalidException e) {
					code = e.code();
					detail = e.getMessage();
				}
			}
			if (code != null) {
				errors.add(new ImportError(source, line.number(), field.header(), field.column().getName(), code,
						detail, javaValues || read == null ? null : read.toString()));
			}
		}
		if (errors.size() > before || keys == null || columns.checkedKey().isEmpty())
			return;
		final List<Object> key = columns.checkedKey().stream().map(name -> comparable(row.get(name))).toList();
		final KeyLocation first = keys.get(key);
		if (first != null) {
			final String location = first.file().equals(source) ? "at line " + first.line()
					: "in " + first.file() + " at line " + first.line();
			errors.add(new ImportError(source, line.number(), null, String.join(", ", columns.checkedKey()),
					ImportError.Code.DUPLICATE_KEY, "Same key as the record " + location,
					javaValues ? null : String.valueOf(key)));
		} else if (maxKeys != null && keys.size() >= maxKeys) {
			errors.add(new ImportError(source, line.number(), null, null, ImportError.Code.OUT_OF_RANGE,
					"Distinct-key tracking limit " + maxKeys + " exceeded; increase maxTrackedKeys", null));
		} else {
			keys.put(key, new KeyLocation(source, line.number()));
		}
	}

	private static Object comparable(final Object value) {
		return value instanceof BigDecimal decimal
				? decimal.signum() == 0 ? BigDecimal.ZERO : decimal.stripTrailingZeros()
				: value instanceof byte[] bytes ? ByteBuffer.wrap(bytes.clone())
						: value instanceof java.util.Date date ? date.clone() : value;
	}
}
