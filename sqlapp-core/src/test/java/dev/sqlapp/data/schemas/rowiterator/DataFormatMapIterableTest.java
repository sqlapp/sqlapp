package dev.sqlapp.data.schemas.rowiterator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DataFormatMapIterableTest {
	@TempDir
	Path directory;

	@ParameterizedTest
	@EnumSource(value = DataFormat.class, names = { "CSV", "TSV", "SSV", "JSONL", "YAML" })
	void readsAllInputKinds(final DataFormat format) throws Exception {
		final String text = switch (format) {
		case CSV -> "name,value\nfirst,one\nsecond,two\n";
		case TSV -> "name\tvalue\nfirst\tone\nsecond\ttwo\n";
		case SSV -> "name value\nfirst one\nsecond two\n";
		case JSONL -> "{\"name\":\"first\",\"value\":\"one\"}\n{\"name\":\"second\",\"value\":\"two\"}\n";
		case YAML -> "---\nname: first\nvalue: one\n---\nname: second\nvalue: two\n";
		default -> throw new AssertionError(format);
		};
		final Path path = directory.resolve("rows." + format.getFileExtension());
		Files.writeString(path, text, StandardCharsets.UTF_8);
		final List<Map<String, Object>> expected = List.of(Map.of("name", "first", "value", "one"),
				Map.of("name", "second", "value", "two"));
		assertEquals(expected, read(format.createMapIterable(path)));
		assertEquals(expected, read(format.createMapIterable(path.toFile())));
		assertEquals(expected, read(format.createMapIterable(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)))));
		assertEquals(expected, read(format.createMapIterable(new StringReader(text))));
		Files.writeString(path, "");
		assertTrue(read(format.createMapIterable(path)).isEmpty());
		assertTrue(read(format.createMapIterable(path.toFile())).isEmpty());
		if (format.isCsv()) {
			// File/Path have an empty-file shortcut; stream inputs still require a header.
			assertThrows(RuntimeException.class, () -> read(format.createMapIterable(new StringReader(""))));
			assertThrows(RuntimeException.class,
					() -> read(format.createMapIterable(new ByteArrayInputStream(new byte[0]))));
		} else {
			assertTrue(read(format.createMapIterable(new StringReader(""))).isEmpty());
			assertTrue(read(format.createMapIterable(new ByteArrayInputStream(new byte[0]))).isEmpty());
		}
	}

	@Test
	void closesReaderOnExhaustionAndEarlyClose() throws Exception {
		final TrackingReader exhausted = new TrackingReader("{\"name\":\"first\"}\n");
		assertEquals(1, read(DataFormat.JSONL.createMapIterable(exhausted)).size());
		assertTrue(exhausted.closed);
		final TrackingReader early = new TrackingReader("{\"name\":\"first\"}\n{\"name\":\"second\"}\n");
		final Iterator<Map<String, Object>> iterator = DataFormat.JSONL.createMapIterable(early).iterator();
		assertTrue(iterator.hasNext());
		((AutoCloseable) iterator).close();
		assertTrue(early.closed);
	}

	@Test
	void reportsLaterMalformedRowDuringIterationAndClosesReader() throws Exception {
		final TrackingReader reader = new TrackingReader("{\"name\":\"first\"}\n{\"name\":");
		final Iterator<Map<String, Object>> iterator = DataFormat.JSONL.createMapIterable(reader).iterator();
		try (AutoCloseable closeable = (AutoCloseable) iterator) {
			assertEquals(Map.of("name", "first"), iterator.next());
			assertThrows(RuntimeException.class, () -> {
				while (iterator.hasNext()) {
					iterator.next();
				}
			});
			assertTrue(reader.closed);
		}
	}

	private static List<Map<String, Object>> read(final Iterable<Map<String, Object>> rows) throws Exception {
		final Iterator<Map<String, Object>> iterator = rows.iterator();
		try (AutoCloseable closeable = iterator instanceof AutoCloseable resource ? resource : null) {
			final List<Map<String, Object>> result = new ArrayList<>();
			iterator.forEachRemaining(result::add);
			return result;
		}
	}

	private static final class TrackingReader extends StringReader {
		private boolean closed;

		TrackingReader(final String text) {
			super(text);
		}

		@Override
		public void close() {
			closed = true;
			super.close();
		}
	}
}
