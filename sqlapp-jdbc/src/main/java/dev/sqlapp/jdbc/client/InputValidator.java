/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.schemas.Row;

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
	private final ImportValueValidator.Session valueSession;
	private final EntityBinding.PropertyBinding[] activeProperties;

	InputValidator(final ImportColumns columns, final String source, final boolean javaValues, final Integer maxKeys) {
		this(columns, source, javaValues, maxKeys, new HashMap<>(), null, null);
	}

	InputValidator(final ImportColumns columns, final String source, final boolean javaValues, final Integer maxKeys,
			final Map<Object, KeyLocation> keys) {
		this(columns, source, javaValues, maxKeys, keys, null, null);
	}

	InputValidator(final ImportColumns columns, final String source, final boolean javaValues, final Integer maxKeys,
			final Map<Object, KeyLocation> keys, final ImportValueValidator.Session valueSession,
			final EntityBinding.PropertyBinding[] activeProperties) {
		this.columns = columns;
		this.source = source;
		this.javaValues = javaValues;
		this.maxKeys = maxKeys;
		this.keys = keys;
		this.valueSession = valueSession;
		this.activeProperties = activeProperties;
	}

	/**
	 * Opens an {@link ImportValueValidator.Session} and verifies type compatibility
	 * across all constrained mapped properties on the entity before any row is
	 * read. Returns {@code null} when no validator is configured.
	 */
	static ImportValueValidator.Session openSession(final ImportValueValidator validator, final EntityBinding binding,
			final ImportOperation operation) {
		if (validator == null) {
			return null;
		}
		final Map<String, Class<?>> propertyTypes = new LinkedHashMap<>();
		for (final EntityBinding.PropertyBinding property : binding.properties()) {
			propertyTypes.put(property.name(), property.javaType());
		}
		final ImportValueValidator.Context context = new ImportValueValidator.Context(binding.type(), operation,
				propertyTypes, binding.nonColumnProperties());
		final ImportValueValidator.Session session;
		try {
			session = validator.open(context);
		} catch (final ImportException e) {
			throw e;
		} catch (final RuntimeException e) {
			throw new ImportException("Value validator rejected import configuration: " + e.getMessage(),
					ImportException.Reason.UNSUPPORTED, null, e);
		}
		if (session == null) {
			throw ImportColumns.unsupported("ImportValueValidator.open(...) returned null");
		}
		try {
			for (final EntityBinding.PropertyBinding property : binding.properties()) {
				if (session.appliesTo(property.name())
						&& !PropertyValueConverter.isCompatible(property.column(), property.javaType())) {
					throw ImportColumns.unsupported(
							"Constrained property '" + property.name() + "' (" + property.javaType().getSimpleName()
									+ ") on " + binding.type().getName() + " cannot be strictly converted from column "
									+ property.column().getName() + " (" + property.column().getDataType() + ")");
				}
			}
		} catch (final RuntimeException e) {
			try {
				session.close();
			} catch (final RuntimeException suppressed) {
				e.addSuppressed(suppressed);
			}
			if (e instanceof ImportException) {
				throw e;
			}
			throw new ImportException("Value validator rejected import configuration: " + e.getMessage(),
					ImportException.Reason.UNSUPPORTED, null, e);
		}
		return session;
	}

	/**
	 * Precomputes which field positions have active {@link ImportValueValidator}
	 * constraints, so unconstrained columns incur zero per-row overhead.
	 */
	static EntityBinding.PropertyBinding[] activeProperties(final ImportColumns columns,
			final ImportValueValidator.Session session) {
		if (session == null) {
			return null;
		}
		final List<ImportColumns.Field> fields = columns.fields();
		final EntityBinding binding = columns.binding();
		final EntityBinding.PropertyBinding[] active = new EntityBinding.PropertyBinding[fields.size()];
		for (int i = 0; i < fields.size(); i++) {
			final ImportColumns.Field field = fields.get(i);
			if (field.column() != null) {
				final EntityBinding.PropertyBinding property = binding.propertyForColumn(field.column().getName());
				if (property != null && session.appliesTo(property.name())) {
					active[i] = property;
				}
			}
		}
		return active;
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
			final String rawValue = read instanceof EvaluatingImportReader.Value evaluated ? evaluated.original()
					: read instanceof EvaluatingImportReader.Failure failure ? failure.original()
							: javaValues || read == null ? null : read.toString();
			ImportError.Code code = null;
			String detail = null;
			Object step4Value = null;
			if (field.required() && field.values().isNull(value)) {
				code = ImportError.Code.NULL_VALUE;
				detail = "The column needs a value";
			} else {
				try {
					step4Value = javaValues ? field.values().putJava(row, value) : field.values().put(row, value);
				} catch (final ImportValues.InvalidException e) {
					code = e.code();
					detail = e.getMessage();
				}
			}
			if (code != null) {
				errors.add(new ImportError(source, line.number(), field.header(), field.column().getName(), code,
						detail, rawValue));
			} else if (valueSession != null && activeProperties != null && activeProperties[i] != null) {
				final EntityBinding.PropertyBinding property = activeProperties[i];
				final Object propertyValue;
				try {
					propertyValue = PropertyValueConverter.convert(step4Value, property.javaType());
				} catch (final ImportValues.InvalidException e) {
					errors.add(new ImportError(source, line.number(), field.header(), field.column().getName(),
							e.code(), e.getMessage(), rawValue));
					continue;
				}
				try {
					valueSession
							.validate(property.name(), propertyValue,
									message -> errors.add(new ImportError(source, line.number(), field.header(),
											field.column().getName(), ImportError.Code.CONSTRAINT_VIOLATION, message,
											rawValue)));
				} catch (final RuntimeException e) {
					throw new ImportException(
							"Value validator failed at " + source + ":" + line.number() + " ["
									+ field.column().getName() + "/" + property.name() + "]",
							ImportException.Reason.VALIDATOR_FAILED, null, e);
				}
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
