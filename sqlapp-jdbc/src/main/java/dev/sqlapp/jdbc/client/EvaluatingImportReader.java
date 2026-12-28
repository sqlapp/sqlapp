/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.rowiterator.ExpressionConverter;

/** Evaluates input once per pass and fingerprints the resulting scalar values. */
final class EvaluatingImportReader implements ImportReader {
	/** Typed evaluation result with its source text retained for diagnostics. */
	record Value(Object value, String original) {
		@Override
		public String toString() {
			return "Evaluated input";
		}
	}

	/** Keeps the original input out of exception messages, but available in reports. */
	record Failure(String original, String detail) {
		@Override
		public String toString() {
			return "Invalid input";
		}
	}

	private final ImportReader source;
	private final ImportColumns columns;
	private final Set<String> binaryColumns = new HashSet<>();
	private final Path directory;
	private final boolean outside;
	private final int maxBytes;
	private final boolean objectRecords;
	private final ExpressionConverter expressions;
	private final ParametersContext context = new ParametersContext();
	private final MessageDigest digest;
	private List<String> header;
	private String fingerprint;

	EvaluatingImportReader(final ImportReader source, final FileImport settings, final EntityBinding binding,
			final ImportOperation operation, final boolean objectRecords, final Set<String> binaryNames,
			final Path directory, final boolean evaluateExpressions, final Map<String, Object> variables,
			final int maxBytes, final boolean outside) {
		this.source = source;
		this.columns = new ImportColumns(binding, settings, operation);
		for (final String name : binaryNames) {
			final Column column = columns.requireColumn(name);
			binaryColumns.add(column.getName());
		}
		this.directory = directory;
		this.maxBytes = maxBytes;
		this.outside = outside;
		this.objectRecords = objectRecords;
		this.expressions = new ExpressionConverter();
		expressions.setPlaceholders(evaluateExpressions);
		expressions.setFileDirectory(directory.toFile());
		context.putAll(variables);
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (final NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public Line read() throws IOException {
		final Line line = source.read();
		if (line == null) {
			if (fingerprint == null) {
				update(source.fingerprint().getBytes(StandardCharsets.UTF_8));
				fingerprint = HexFormat.of().formatHex(digest.digest());
			}
			return null;
		}
		if (!objectRecords && header == null) {
			header = line.values().stream().map(v -> v == null ? "" : v.toString()).toList();
			return line;
		}
		final List<String> names = objectRecords ? line.names() : header;
		if (names.size() != line.values().size())
			return line;
		final List<Object> values = new ArrayList<>(line.values());
		for (int i = 0; i < values.size(); i++) {
			final Column column = columns.inputColumn(names.get(i));
			if (column == null)
				continue;
			final Object original = values.get(i);
			try {
				Object value = expressions.convert(original instanceof ExcelReader.Cell cell
						? cell.value(column.getDataType()) : original, context);
				if (binaryColumns.contains(column.getName()) && value != null && !(value instanceof byte[])) {
					if (!(value instanceof String path) || path.isEmpty())
						throw new IOException("Expected a nonempty file path");
					value = readFile(path);
				}
				if (value instanceof byte[] bytes && bytes.length > maxBytes)
					throw new IOException("Binary value exceeds maxFileBytes");
				fingerprintValue(value);
				values.set(i, new Value(value, original == null ? null : original.toString()));
			} catch (final IOException | RuntimeException e) {
				final String detail = e instanceof java.nio.file.NoSuchFileException ? "Binary file does not exist"
						: e instanceof IOException && e.getClass() == IOException.class ? e.getMessage()
								: "Input evaluation failed (" + e.getClass().getSimpleName()
										+ "); check the expression and file path";
				values.set(i, new Failure(original == null ? null : original.toString(), detail));
			}
		}
		return new Line(line.number(), values, line.names());
	}

	private byte[] readFile(final String path) throws IOException {
		final Path base = directory.toRealPath();
		final Path target = base.resolve(path).toRealPath();
		if (!outside && !target.startsWith(base))
			throw new IOException("File is outside fileDirectory");
		if (!Files.isRegularFile(target))
			throw new IOException("Not a regular file");
		try (var input = Files.newInputStream(target)) {
			final byte[] bytes = input.readNBytes(maxBytes + 1);
			if (bytes.length > maxBytes)
				throw new IOException("File exceeds maxFileBytes");
			return bytes;
		}
	}

	private void fingerprintValue(final Object value) throws IOException {
		if (value == null) {
			update(new byte[0]);
			return;
		}
		if (!(value instanceof String || value instanceof Number || value instanceof Boolean
				|| value instanceof byte[] || value instanceof java.time.temporal.TemporalAccessor
				|| value instanceof java.util.Date))
			throw new IOException("Expression must return a scalar value");
		update(value.getClass().getName().getBytes(StandardCharsets.UTF_8));
		update(value instanceof byte[] bytes ? bytes : value.toString().getBytes(StandardCharsets.UTF_8));
	}

	private void update(final byte[] bytes) {
		digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
		digest.update(bytes);
	}

	@Override
	public String fingerprint() {
		return fingerprint;
	}

	@Override
	public void close() throws IOException {
		source.close();
	}
}
