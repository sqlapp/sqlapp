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
 * Declares a schema-level sequence for a {@link SchemaDeclaration}. The
 * declaring class only chooses the default schema and catalog: the sequence is
 * not owned by its table, and several classes may declare the same sequence
 * with the same values.
 * <p>
 * A declared sequence is managed: with
 * {@link SchemaDeclaration.Builder#completeScope()} it is dropped once no class
 * declares it, unless a column still uses it. A sequence that a column only
 * uses is not managed.
 * </p>
 * <p>
 * The start applies when the sequence is created. For a sequence that exists in
 * the baseline it is kept, because changing it would restart a live sequence;
 * restart one with a reviewed migration. An unstated start or increment of a
 * new sequence is left to the database's default. Bounds, cache and cycle
 * settings belong in a supplemental Schema.
 * </p>
 *
 * <pre>
 * &#64;DbTable("orders")
 * &#64;DbSequence(name = "order_no_seq", start = 1000, startSpecified = true)
 * public class Order { ... }
 * </pre>
 */
@Documented
@Repeatable(DbSequence.List.class)
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface DbSequence {
	/** Sequence name; required. */
	String name();

	/** Schema name; the schema of the declaring table when empty. */
	String schema() default "";

	/** Catalog name; the catalog of the declaring table when empty. */
	String catalog() default "";

	/** The first value; used only when {@link #startSpecified()} is true. */
	long start() default 0;

	/** Whether {@link #start()} is stated, so that zero is a start too. */
	boolean startSpecified() default false;

	/**
	 * The increment; used only when {@link #incrementSpecified()} is true, and
	 * never zero.
	 */
	long increment() default 0;

	/** Whether {@link #increment()} is stated. */
	boolean incrementSpecified() default false;

	/** Container of repeated {@link DbSequence} annotations. */
	@Documented
	@Retention(RetentionPolicy.RUNTIME)
	@Target(ElementType.TYPE)
	@interface List {
		/** The sequences. */
		DbSequence[] value();
	}
}
