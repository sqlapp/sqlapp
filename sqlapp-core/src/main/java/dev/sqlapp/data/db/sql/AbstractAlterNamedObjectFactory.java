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

import java.util.List;
import java.util.Map;

import dev.sqlapp.data.schemas.AbstractNamedObject;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Difference;
import dev.sqlapp.util.AbstractSqlBuilder;

/**
 * Alter Object Factory
 * 
 * @author satoh
 * 
 */
public abstract class AbstractAlterNamedObjectFactory<S extends AbstractSqlBuilder<?>>
		extends SimpleSqlFactory<AbstractNamedObject<?>, S> {

	@Override
	public List<SqlOperation> createSql(AbstractNamedObject<?> obj) {
		throw new UnsupportedOperationException();
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		Map<String, Difference<?>> allDiff = difference.toDifference().getChangedProperties(this.getDialect());
		return doCreateDiffSql(difference, allDiff);
	}

	protected abstract List<SqlOperation> doCreateDiffSql(DbObjectDifference difference,
			Map<String, Difference<?>> allDiff);

}
