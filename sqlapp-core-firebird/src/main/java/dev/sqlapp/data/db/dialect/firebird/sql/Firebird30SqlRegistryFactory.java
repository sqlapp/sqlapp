/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-firebird.
 *
 * sqlapp-core-firebird is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-firebird is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-firebird.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.firebird.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.PackageBody;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Function;

public class Firebird30SqlRegistryFactory extends Firebird25SqlFactoryRegistry {

	public Firebird30SqlRegistryFactory(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Function.class, SqlType.CREATE, Firebird30CreateFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.ALTER, Firebird30AlterFunctionFactory.class);
		registerSqlFactory(Sequence.class, SqlType.CREATE, Firebird30CreateSequenceFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.CREATE, Firebird30CreateUserFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.DROP, Firebird30DropUserFactory.class);
		//
		registerSqlFactory(Package.class, SqlType.CREATE, Firebird30CreatePackageFactory.class);
		registerSqlFactory(Package.class, SqlType.ALTER, Firebird30AlterPackageFactory.class);
		//
		registerSqlFactory(PackageBody.class, SqlType.CREATE, Firebird30CreatePackageBodyFactory.class);
		registerSqlFactory(PackageBody.class, SqlType.ALTER, Firebird30AlterPackageBodyFactory.class);
		registerSqlFactory(PackageBody.class, SqlType.DROP, Firebird30DropPackageBodyFactory.class);
	}
}
