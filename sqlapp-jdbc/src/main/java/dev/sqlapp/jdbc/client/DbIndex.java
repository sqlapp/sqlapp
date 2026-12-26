/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares an index for a {@link SchemaDeclaration}. Describe expression and
 * vendor-specific indexes in the supplemental Schema instead.
 * <p>
 * An attribute that is not stated keeps its baseline value: an index whose keys
 * change keeps its predicate and included columns. {@link #noWhere()} and
 * {@link #noIncludes()} remove them explicitly. A database that cannot create
 * the predicate or the included columns fails the compilation; they are never
 * left out.
 * </p>
 */
@Documented
@Repeatable(DbIndex.List.class)
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface DbIndex {
	/** Index name. */
	String name();

	/** Property names, in key order. */
	String[] properties();

	/**
	 * Whether the index is unique. With {@link #where()}, the index is unique only
	 * among the rows that satisfy the predicate: it is no unique key for merges or
	 * foreign keys.
	 */
	boolean unique() default false;

	/**
	 * The predicate of a partial or filtered index: trusted SQL after WHERE,
	 * without the keyword, using the database column names with any quoting they
	 * need. Neither Java property names nor bind parameters are replaced. Empty
	 * keeps the baseline predicate.
	 */
	String where() default "";

	/** Removes the baseline predicate; not with {@link #where()}. */
	boolean noWhere() default false;

	/**
	 * Property names of included, non-key columns, such as INCLUDE of PostgreSQL 11
	 * and SQL Server. Their order means nothing; sqlapp writes them ordered by
	 * column name. Empty keeps the baseline columns.
	 */
	String[] includes() default {};

	/** Removes the baseline included columns; not with {@link #includes()}. */
	boolean noIncludes() default false;

	/** Container of repeated declarations. */
	@Documented
	@Retention(RetentionPolicy.RUNTIME)
	@Target(ElementType.TYPE)
	@interface List {
		DbIndex[] value();
	}
}
