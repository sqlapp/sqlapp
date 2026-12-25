/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.properties;

import dev.sqlapp.data.schemas.ClusteringMethod;

public interface ClusteringMethodProperty<T> {
	ClusteringMethod getClusteringMethod();

	T setClusteringMethod(ClusteringMethod value);
}
