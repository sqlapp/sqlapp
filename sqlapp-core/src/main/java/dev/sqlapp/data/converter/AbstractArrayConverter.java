/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.converter;

import java.lang.reflect.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

import dev.sqlapp.exceptions.SqlappDataConversionException;
import dev.sqlapp.util.CommonUtils;

/**
 * Abstract Array Converter
 * 
 * @author tatsuo satoh
 * 
 * @param <T>
 * @param <S>
 */
@SuppressWarnings("serial")
public abstract class AbstractArrayConverter<T, S> implements Converter<T> {

	private final Converter<S> unitConverter;

	private Supplier<T> defaultObject = null;

	private boolean frozen = false;

	protected AbstractArrayConverter(final Converter<S> unitConverter) {
		this.unitConverter = unitConverter;
	}

	public final boolean isFrozen() {
		return frozen;
	}

	public final void freeze() {
		if (this.frozen) {
			return;
		}
		this.frozen = true;
		freezeDelegates();
	}

	protected void freezeDelegates() {
		Converters.freezeConverter(unitConverter);
	}

	protected final void checkMutable() {
		if (this.frozen) {
			throw new UnsupportedOperationException(getClass().getSimpleName() + " is frozen and cannot be modified");
		}
	}

	protected final void unfreeze() {
		this.frozen = false;
	}

	@Override
	public T convertObject(final Object value) {
		return convertObject(value, null);
	}

	@Override
	public T convertObject(final Object value, final Connection conn) {
		return convertObjectInternal(value, conn, false);
	}

	private T convertObjectInternal(final Object value, final Connection conn, final boolean copyElements) {
		if (value instanceof Supplier<?> supplier) {
			return convertObjectInternal(supplier.get(), conn, copyElements);
		} else if (value instanceof java.util.Optional<?> optional) {
			return convertObjectInternal(optional.orElse(null), conn, copyElements);
		} else if (value instanceof java.util.OptionalInt optionalInt) {
			return convertObjectInternal(optionalInt.isPresent() ? optionalInt.getAsInt() : null, conn, copyElements);
		} else if (value instanceof java.util.OptionalLong optionalLong) {
			return convertObjectInternal(optionalLong.isPresent() ? optionalLong.getAsLong() : null, conn, copyElements);
		} else if (value instanceof java.util.OptionalDouble optionalDouble) {
			return convertObjectInternal(optionalDouble.isPresent() ? optionalDouble.getAsDouble() : null, conn,
					copyElements);
		}
		if (value == null) {
			return copyElements ? null : getDefaultValue();
		} else if (value.getClass().isArray()) {
			final int size = Array.getLength(value);
			final T array = newArrayInstance(size);
			for (int i = 0; i < size; i++) {
				final Object obj = Array.get(value, i);
				setArray(array, i, convertElement(obj, conn, copyElements));
			}
			return array;
		} else if (value instanceof Collection) {
			final Collection<?> c = (Collection<?>) value;
			final T array = newArrayInstance(c.size());
			int i = 0;
			for (final Object obj : c) {
				setArray(array, i, convertElement(obj, conn, copyElements));
				i++;
			}
			return array;
		} else if (value instanceof Iterable) {
			final Iterable<?> c = (Iterable<?>) value;
			final List<S> list = CommonUtils.list();
			for (final Object obj : c) {
				list.add(convertElement(obj, conn, copyElements));
			}
			final T array = newArrayInstance(list.size());
			for (int i = 0; i < list.size(); i++) {
				setArray(array, i, list.get(i));
			}
			return array;
		} else if (value instanceof java.sql.Array) {
			final java.sql.Array c = (java.sql.Array) value;
			Object arr;
			try {
				arr = c.getArray();
				if (arr == null) {
					return copyElements ? null : getDefaultValue();
				}
				final int size = Array.getLength(arr);
				final T array = newArrayInstance(size);
				for (int i = 0; i < size; i++) {
					final Object obj = Array.get(arr, i);
					setArray(array, i, convertElement(obj, conn, copyElements));
				}
				return array;
			} catch (final SQLException e) {
				throw new SqlappDataConversionException(e);
			} finally {
				try {
					c.free();
				} catch (final SQLException e) {
				}
			}
		}
		final T array = newArrayInstance(1);
		setArray(array, 0, convertElement(value, conn, copyElements));
		return array;
	}

	private S convertElement(final Object obj, final Connection conn, final boolean copyElements) {
		if (copyElements) {
			return unitConverter.copy(obj);
		}
		return unitConverter.convertObject(obj, conn);
	}

	protected void setArray(final T array, final int i, final S value) {
		Array.set(array, i, value);
	}

	/**
	 * @return the unitConverter
	 */
	public Converter<S> getUnitConverter() {
		return unitConverter;
	}

	@Override
	public T getDefaultValue() {
		return defaultObject == null ? null : copy(defaultObject.get());
	}

	@Override
	public Converter<T> setDefaultValue(final Supplier<T> defaultObject) {
		checkMutable();
		this.defaultObject = defaultObject;
		return this;
	}

	@Override
	public String format(final T value) {
		if (value == null) {
			return null;
		}
		if (!value.getClass().isArray()) {
			return null;
		}
		final Object[] arr;
		if (value instanceof Object[]) {
			arr = (Object[]) value;
		} else {
			arr = new Object[Array.getLength(value)];
			for (int i = 0; i < arr.length; i++) {
				arr[i] = Array.get(value, i);
			}
		}
		return Arrays.deepToString(arr);
	}

	@Override
	public T copy(final Object value) {
		if (value == null) {
			return null;
		}
		return convertObjectInternal(value, null, true);
	}

	@Override
	public boolean equals(final Object obj) {
		if (obj == this) {
			return true;
		}
		if (obj == null || getClass() != obj.getClass()) {
			return false;
		}
		final AbstractArrayConverter<?, ?> other = (AbstractArrayConverter<?, ?>) obj;
		if (!CommonUtils.eq(this.unitConverter, other.unitConverter)) {
			return false;
		}
		if (!java.util.Objects.deepEquals(this.getDefaultValue(), other.getDefaultValue())) {
			return false;
		}
		return true;
	}

	@Override
	public int hashCode() {
		return java.util.Objects.hash(getClass(), unitConverter);
	}

	protected abstract T newArrayInstance(int size);

}
