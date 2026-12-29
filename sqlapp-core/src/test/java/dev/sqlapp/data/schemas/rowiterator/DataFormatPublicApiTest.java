package dev.sqlapp.data.schemas.rowiterator;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

class DataFormatPublicApiTest {

	private static boolean isThirdPartyParserType(final Class<?> type) {
		final String name = type.getName();
		return name.startsWith("org.apache.poi.") || name.startsWith("tools.jackson.");
	}

	@Test
	void jacksonMapIterableIsInternal() {
		assertFalse(Modifier.isPublic(JacksonMapIterable.class.getModifiers()));
		assertThrows(ClassNotFoundException.class,
				() -> Class.forName("dev.sqlapp.iterable.TextMapIterable"));
	}

	@Test
	void publicMethodsHaveNoPoiOrJacksonTypes() {
		for (final Class<?> type : new Class<?>[] { DataFormat.class, ExcelRowIteratorHandler.class }) {
			for (final Method method : type.getMethods()) {
				if (!Modifier.isPublic(method.getModifiers())) {
					continue;
				}
				final boolean exposed = isThirdPartyParserType(method.getReturnType()) || Stream
						.of(method.getParameterTypes()).anyMatch(DataFormatPublicApiTest::isThirdPartyParserType);
				assertFalse(exposed, method.toString());
			}
		}
	}
}
