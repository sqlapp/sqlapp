/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.properties.object;

import dev.sqlapp.data.schemas.Clustering;

public interface ClusteringProperty<T> {
	Clustering getClustering();

	T setClustering(Clustering value);
}
