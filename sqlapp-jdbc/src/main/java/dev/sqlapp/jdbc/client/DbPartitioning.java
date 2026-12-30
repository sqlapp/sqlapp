/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;

/**
 * Date/time RANGE partition policy of an entity. Generated maintenance initializes
 * empty ordinary tables on supported databases; it never rebuilds populated tables.
 * The schema candidate remains an ordinary table until maintenance is applied.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface DbPartitioning {
	/** Mapped Java property of the range key. */
	String property();
	/** Explicit calendar time zone, for example Asia/Tokyo. */
	String timeZone();
	/** Calendar unit, monthly by default. */
	PartitionInterval.Unit interval() default PartitionInterval.Unit.MONTH;
	/** Stable policy ID; empty uses the resolved schema and table. */
	String id() default "";
	/** Number of future periods to prepare, excluding the current one. */
	int ahead() default 1;
	/** Retained periods; zero means no expiry reporting. Never authorizes deletion. */
	int retention() default 0;
	/** First month of a YEAR interval; must be 1 for other units. */
	int yearStartMonth() default 1;
	/** Earliest initialization period, ISO local date or date-time; empty means current. */
	String start() default "";
	/** Empty uses the interval's standard partition name. */
	String nameTemplate() default "";
	/** Optional HASH subpartitions, using another mapped property and an explicit bucket count. */
	DbSubpartitioning subpartitionBy() default @DbSubpartitioning;
}
