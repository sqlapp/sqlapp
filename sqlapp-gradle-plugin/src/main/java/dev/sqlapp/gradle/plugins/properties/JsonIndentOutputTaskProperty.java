/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins.properties;

import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;

/** JSON pretty printing; defaults to true. */
public interface JsonIndentOutputTaskProperty {

	@Input
	Property<Boolean> getJsonIndentOutput();
}
