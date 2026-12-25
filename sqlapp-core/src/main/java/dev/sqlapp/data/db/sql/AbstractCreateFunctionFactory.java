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

package dev.sqlapp.data.db.sql;

import static dev.sqlapp.util.CommonUtils.isEmpty;

import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.util.CommonUtils;

/**
 * Create Function生成クラス
 * 
 * @author satoh
 * 
 */
public abstract class AbstractCreateFunctionFactory<S extends AbstractSqlBuilder<?>>
		extends AbstractCreateNamedObjectFactory<Function, S> {

	@Override
	protected void addCreateObject(final Function obj, S builder) {
		if (!isEmpty(obj.getDefinition())) {
			builder._add(obj.getDefinition());
		} else {
			builder.create().function();
			builder.name(obj, this.getOptions().isDecorateSchemaName());
			if (!CommonUtils.isEmpty(obj.getArguments())) {
				builder.arguments(obj.getArguments());
			}
			builder.lineBreak().returns().space()._add(obj.getReturning());
			builder.lineBreak()._add(obj.getStatement());
		}
	}

}
