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
 * Declares a table CHECK constraint for a {@link SchemaDeclaration}.
 * <p>
 * The expression is trusted SQL, written as it should appear inside
 * {@code CHECK ( ... )} without the keyword. It uses the final database column
 * names and their quoting: Java property names, {@code nameCase} and column
 * rename declarations do not change it, and it has no bind parameters. The
 * compiler does not execute or translate it, and an expression is not
 * equivalent across database products.
 * </p>
 * <p>
 * When the baseline already has a CHECK constraint of the same name whose text
 * differs from the declaration even after ignoring whitespace and enclosing
 * parentheses, compilation fails: sqlapp cannot tell a real change from the
 * database rewriting the same expression.
 * </p>
 *
 * <pre>
 * &#64;DbTable("employee")
 * &#64;DbCheck(name = "ck_employee_salary", expression = "salary >= 0")
 * public class Employee { ... }
 * </pre>
 */
@Documented
@Repeatable(DbCheck.List.class)
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface DbCheck {
	/** Constraint name; required. */
	String name();

	/** The condition, without the CHECK keyword; required. */
	String expression();

	/** Container of repeated declarations. */
	@Documented
	@Retention(RetentionPolicy.RUNTIME)
	@Target(ElementType.TYPE)
	@interface List {
		DbCheck[] value();
	}
}
