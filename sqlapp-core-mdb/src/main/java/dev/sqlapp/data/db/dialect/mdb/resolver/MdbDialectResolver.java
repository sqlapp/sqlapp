/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-mdb.
 *
 * sqlapp-core-mdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-mdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-mdb.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.mdb.resolver;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mdb.DialectHolder;
import dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;
import dev.sqlapp.data.db.dialect.resolver.VersionResolver;

/**
 * Dialect resolver for MDB
 * 
 * @author satoh
 * 
 */
public class MdbDialectResolver extends ProductNameDialectResolver {

	public MdbDialectResolver() {
		// UCanAccess reports "Microsoft Access" since 5.5.0; older versions put their own
		// name in the product name.
		super(".*(MS *Jet|UCanAccess|Microsoft *Access).*", new MdbVersionResolver());
	}

	/**
	 * MDB用のバージョンResolver
	 * 
	 * @author satoh
	 * 
	 */
	static class MdbVersionResolver implements VersionResolver {

		/**
		 * serialVersionUID
		 */
		private static final long serialVersionUID = 1L;

		/**
		 * コンストラクタ
		 */
		public MdbVersionResolver() {
		}

		/*
		 * (non-Javadoc)
		 * 
		 * @see dev.sqlapp.data.db.dialect.resolver.VersionResolver#getDialect(int, int,
		 * java.lang.Integer)
		 */
		@Override
		public Dialect getDialect(int majorVersion, int minorVersion, Integer revision) {
			return DialectHolder.defaultDialect;
		}

	}

}
