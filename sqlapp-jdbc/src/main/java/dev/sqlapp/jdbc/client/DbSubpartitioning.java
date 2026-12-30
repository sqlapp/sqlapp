/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Optional HASH subpartitioning of each range period in {@link DbPartitioning}. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface DbSubpartitioning {
	/** Mapped Java property; empty with count zero means no subpartitioning. */
	String property() default "";
	/** Hash buckets per period, at least two when configured. Zero means unspecified. */
	int count() default 0;
}
