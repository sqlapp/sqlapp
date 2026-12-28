/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins.extension;

import java.util.Map;
import dev.sqlapp.data.converter.Converter;
import dev.sqlapp.data.converter.Converters;

/** A public no-argument factory instantiated during task execution. */
public interface ConverterFactory {
	Converter<?> create(Converters converters, Map<String, String> parameters);
}
