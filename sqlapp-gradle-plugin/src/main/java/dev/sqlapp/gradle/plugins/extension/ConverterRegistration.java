/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins.extension;

import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;

/** A converter class or factory and its scalar configuration. */
public abstract class ConverterRegistration {
	@Input public abstract Property<String> getTargetType();
	@Input public abstract Property<String> getImplementationClass();
	@Input public abstract Property<Boolean> getFactory();
	@Input public abstract MapProperty<String, String> getParameters();
}
