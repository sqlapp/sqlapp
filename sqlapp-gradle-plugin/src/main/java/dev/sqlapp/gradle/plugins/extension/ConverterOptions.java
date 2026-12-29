/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins.extension;

import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Optional;

/** Declarative settings; formatter instances are created only during execution. */
public abstract class ConverterOptions {
	@Input @Optional public abstract Property<String> getOutputPattern();
	@Input @Optional public abstract ListProperty<String> getInputPatterns();
	@Input @Optional public abstract Property<String> getLocale();
	@Input @Optional public abstract Property<String> getZoneId();
	@Input @Optional public abstract Property<String> getRoundingMode();
	@Input @Optional public abstract Property<String> getTrueString();
	@Input @Optional public abstract Property<String> getFalseString();
	@Input @Optional public abstract Property<String> getTrim();
	@Input @Optional public abstract Property<Boolean> getUseIntern();
	boolean hasSettings() {
		return getOutputPattern().isPresent() || !getInputPatterns().getOrElse(java.util.List.of()).isEmpty()
				|| getLocale().isPresent() || getZoneId().isPresent() || getRoundingMode().isPresent()
				|| getTrueString().isPresent() || getFalseString().isPresent() || getTrim().isPresent()
				|| getUseIntern().isPresent();
	}
}
