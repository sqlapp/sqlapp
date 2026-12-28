/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.properties;

public interface BucketCountProperty<T> {
	Integer getBucketCount();

	T setBucketCount(Integer value);
}
