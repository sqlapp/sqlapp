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
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.OperatorArgument;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.properties.JoinFunctionNameProperty;
import dev.sqlapp.data.schemas.properties.JoinFunctionSchemaNameProperty;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.SimpleBeanUtils;

/**
 * JoinFunction IF
 * 
 * @author satoh
 * 
 */
public interface JoinFunctionProperty<T extends DbCommonObject<?>>
		extends JoinFunctionNameProperty<T>, JoinFunctionSchemaNameProperty<T> {

	default Function getJoinFunction() {
		Function obj = SimpleBeanUtils.getField(this,
				SchemaProperties.JOIN_FUNCTION_NAME.getLabel().replaceAll("Name", ""));
		if (obj != null && obj.getParent() == null) {
			setJoinFunction(obj);
		}
		return obj;
	}

	@SuppressWarnings("unchecked")
	default T setJoinFunction(Function value) {
		if (this instanceof DbCommonObject) {
			OperatorArgument leftArgument = SimpleBeanUtils.getField(this, "leftArgument");
			OperatorArgument rightArgument = SimpleBeanUtils.getField(this, "rightArgument");
			value = SchemaUtils.getFunctionFromParent(value, leftArgument, rightArgument, (DbCommonObject<?>) this);
		}
		SimpleBeanUtils.setNullableField(this, SchemaProperties.JOIN_FUNCTION_NAME.getLabel().replaceAll("Name", ""),
				value);
		return (T) this;
	}

	@Override
	default String getJoinFunctionSchemaName() {
		return getJoinFunction() == null ? null : getJoinFunction().getSchemaName();
	}

	@Override
	default String getJoinFunctionName() {
		return getJoinFunction() == null ? null : getJoinFunction().getName();
	}

	@SuppressWarnings("unchecked")
	@Override
	default T setJoinFunctionName(String name) {
		if (CommonUtils.isEmpty(name)) {
			this.setJoinFunction(null);
		} else {
			if (this.getJoinFunction() == null || !CommonUtils.eq(this.getJoinFunctionName(), name)) {
				String[] args = name.split("\\.");
				Function obj = new Function(CommonUtils.last(args));
				if (this.getJoinFunction() != null && CommonUtils.isEmpty(this.getJoinFunctionName())) {
					obj.setSchemaName(this.getJoinFunctionSchemaName());
				}
				if (args.length > 1) {
					obj.setSchemaName(args[args.length - 2]);
				}
				this.setJoinFunction(obj);
			}
		}
		return (T) this;
	}

	@SuppressWarnings("unchecked")
	@Override
	default T setJoinFunctionSchemaName(String schemaName) {
		if (this.getJoinFunction() == null || !CommonUtils.eq(this.getJoinFunctionSchemaName(), schemaName)) {
			Function obj = new Function();
			obj.setName(this.getJoinFunctionName());
			obj.setSchemaName(schemaName);
			this.setJoinFunction(obj);
		}
		return (T) this;
	}

}
