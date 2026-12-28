package dev.sqlapp.data.schemas.properties;

import dev.sqlapp.data.schemas.TypeStructure;

/**
 * Optional anonymous type structure; the native dataTypeName is retained
 * separately.
 */
public interface TypeStructureProperty<T> {
	TypeStructure getTypeStructure();

	T setTypeStructure(TypeStructure value);
}
