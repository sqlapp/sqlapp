/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-phoenix.
 *
 * sqlapp-core-phoenix is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-phoenix is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-phoenix.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

module dev.sqlapp.core.phoenix {
	requires java.xml;
	requires java.sql;
	requires dev.sqlapp.core;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider
		with dev.sqlapp.data.db.dialect.phoenix.bulk.PhoenixBulkUpsertProvider;
	exports dev.sqlapp.data.db.dialect.phoenix;
//	exports dev.sqlapp.data.db.dialect.phoenix.metadata;
	exports dev.sqlapp.data.db.dialect.phoenix.resolver;
}
