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

package dev.sqlapp.data.schemas.properties.complex;

import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.properties.SequenceNameProperty;
import dev.sqlapp.data.schemas.properties.SequenceSchemaNameProperty;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.SimpleBeanUtils;

/**
 * Sequence IF
 * 
 * @author satoh
 * 
 */
public interface SequenceProperty<T extends DbCommonObject<?>>
		extends SequenceNameProperty<T>, SequenceSchemaNameProperty<T> {

	default Sequence getSequence() {
		Sequence obj = SimpleBeanUtils.getField(this, SchemaProperties.SEQUENCE_NAME.getLabel().replaceAll("Name", ""));
		if (obj != null && obj.getParent() == null) {
			setSequence(obj);
		}
		return obj;
	}

	@SuppressWarnings("unchecked")
	default T setSequence(Sequence value) {
		if (value != null && !CommonUtils.isEmpty(value.getName()) && this instanceof DbCommonObject) {
			value = SchemaUtils.getSequenceFromParent(value, (DbCommonObject<?>) this);
		}
		SimpleBeanUtils.setField(this, SchemaProperties.SEQUENCE_NAME.getLabel().replaceAll("Name", ""), value);
		return (T) this;
	}

	@Override
	default String getSequenceSchemaName() {
		return getSequence() == null ? null : getSequence().getSchemaName();
	}

	@Override
	default String getSequenceName() {
		return getSequence() == null ? null : getSequence().getName();
	}

	@SuppressWarnings("unchecked")
	@Override
	default T setSequenceName(String name) {
		if (CommonUtils.isEmpty(name)) {
			this.setSequence(null);
		} else {
			final Sequence current = this.getSequence();
			if (current == null) {
				Sequence obj = new Sequence(name);
				this.setSequence(obj);
			} else if (current.getParent() == null) {
				// A sequence owned by this object: rename it and keep the identity options
				// already set whatever the attribute order.
				current.setName(name);
			} else if (!CommonUtils.eq(current.getName(), name)) {
				// A Sequence of the Schema: refer to another sequence instead of renaming
				// this one, and do not carry its options over.
				final Sequence obj = new Sequence(name);
				obj.setSchemaName(current.getSchemaName());
				this.setSequence(obj);
			}
		}
		return (T) this;
	}

	@SuppressWarnings("unchecked")
	@Override
	default T setSequenceSchemaName(String name) {
		final Sequence current = this.getSequence();
		if (current == null) {
			final Sequence obj = new Sequence();
			obj.setSchemaName(name);
			this.setSequence(obj);
		} else if (!CommonUtils.eq(current.getSchemaName(), name)) {
			// Copy, so that a Sequence shared with the Schema is not changed, and keep
			// the name and identity options already set whatever the attribute order.
			final Sequence obj = current.clone();
			obj.setSchemaName(name);
			this.setSequence(obj);
		}
		return (T) this;
	}

}
