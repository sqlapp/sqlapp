/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.properties;

/**
 * Whether the optimizer may use an index. An invisible (ignored) index is still
 * maintained and still enforces uniqueness, unlike a disabled one.
 */
public interface VisibleProperty<T> {

	boolean isVisible();

	T setVisible(boolean value);
}
