/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.schemas;

import static dev.sqlapp.util.CommonUtils.cast;
import static dev.sqlapp.util.CommonUtils.coalesce;
import static dev.sqlapp.util.CommonUtils.eq;
import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.util.Comparator;
import java.util.function.Supplier;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.data.schemas.properties.CompressionProperty;
import dev.sqlapp.data.schemas.properties.CompressionTypeProperty;
import dev.sqlapp.data.schemas.properties.EnabledProperty;
import dev.sqlapp.data.schemas.properties.IncludedColumnsProperty;
import dev.sqlapp.data.schemas.properties.IndexTypeProperty;
import dev.sqlapp.data.schemas.properties.PartitioningProperty;
import dev.sqlapp.data.schemas.properties.TableNameProperty;
import dev.sqlapp.data.schemas.properties.UniqueProperty;
import dev.sqlapp.data.schemas.properties.VectorDistanceTypeProperty;
import dev.sqlapp.data.schemas.properties.FillFactorProperty;
import dev.sqlapp.data.schemas.properties.NullsDistinctProperty;
import dev.sqlapp.data.schemas.properties.VisibleProperty;
import dev.sqlapp.data.schemas.properties.WhereProperty;
import dev.sqlapp.data.schemas.properties.complex.TableSpaceProperty;
import dev.sqlapp.data.schemas.properties.object.ReferenceColumnsProperty;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.StaxWriter;
import dev.sqlapp.util.ToStringBuilder;

/**
 * インデックス
 * 
 * @author satoh
 * 
 */
public final class Index extends AbstractSchemaObject<Index>
		implements HasParent<IndexCollection>, TableNameProperty<Index>, UniqueProperty<Index>, EnabledProperty<Index>,
		ReferenceColumnsProperty<Index>, IncludedColumnsProperty<Index>, CompressionProperty<Index>,
		CompressionTypeProperty<Index>, IndexTypeProperty<Index>, PartitioningProperty<Index>, WhereProperty<Index>,
		VectorDistanceTypeProperty<Index>, TableSpaceProperty<Index>, VisibleProperty<Index>,
		NullsDistinctProperty<Index>, FillFactorProperty<Index> {
	/** ユニーク */
	private boolean unique = (Boolean) SchemaProperties.UNIQUE.getDefaultValue();
	/** インデックスタイプ */
	private IndexType indexType = null;
	/** VECTORインデックスの距離尺度 */
	private VectorDistanceType vectorDistanceType = null;
	/** 圧縮 */
	private boolean compression = (Boolean) SchemaProperties.COMPRESSION.getDefaultValue();
	/** 圧縮タイプ */
	private String compressionType = null;
	/** インデックスカラム名の一覧 */
	private ReferenceColumnCollection columns = new ReferenceColumnCollection(this);
	/** 非クラスター化インデックスのリーフ レベルに、追加する非キー列 */
	private ReferenceColumnCollection includes = new ReferenceColumnCollection(this);
	/** パーティション情報 */
	private Partitioning partitioning = null;
	/** 部分インデックス条件(where以降) */
	private String where = null;
	/** テーブル名 */
	private String tableName = null;
	/** テーブルスペース */
	private final TableSpace tableSpace = null;
	/** インデックスが有効かを表す */
	private boolean enable = (Boolean) SchemaProperties.ENABLED.getDefaultValue();
	/** False when the optimizer ignores the index although it is maintained */
	private boolean visible = (Boolean) SchemaProperties.VISIBLE.getDefaultValue();
	/** Null treatment of a unique key; null means the database default */
	private NullsDistinct nullsDistinct = null;
	/** Percentage of a page filled at build; null means the database default */
	private Integer fillFactor = null;

	protected Index() {
	}

	@Override
	protected Supplier<Index> newInstance() {
		return () -> new Index();
	}

	/**
	 * コンストラクタ
	 * 
	 * @param indexName
	 */
	public Index(final String indexName) {
		super(indexName);
	}

	/**
	 * コンストラクタ
	 * 
	 * @param indexName
	 * @param columns
	 */
	public Index(final String indexName, final Column... columns) {
		super(indexName);
		this.columns.addAll(columns);
	}

	@Override
	public boolean isEnabled() {
		return enable;
	}

	@Override
	public Index setEnabled(final boolean enable) {
		this.enable = enable;
		return instance();
	}

	@Override
	public boolean isVisible() {
		return visible;
	}

	@Override
	public Index setVisible(final boolean visible) {
		this.visible = visible;
		return this;
	}

	@Override
	public Integer getFillFactor() {
		return fillFactor;
	}

	@Override
	public Index setFillFactor(final Integer fillFactor) {
		this.fillFactor = FillFactorProperty.check(fillFactor);
		return this;
	}

	@Override
	public NullsDistinct getNullsDistinct() {
		return nullsDistinct;
	}

	@Override
	public Index setNullsDistinct(final NullsDistinct nullsDistinct) {
		this.nullsDistinct = nullsDistinct;
		return this;
	}

	@Override
	public boolean isUnique() {
		return unique;
	}

	@Override
	public Index setUnique(final boolean unique) {
		this.unique = unique;
		return this;
	}

	@Override
	public IndexType getIndexType() {
		return indexType;
	}

	@Override
	public Index setIndexType(final IndexType indexType) {
		this.indexType = indexType;
		return this;
	}

	@Override
	public VectorDistanceType getVectorDistanceType() {
		return vectorDistanceType;
	}

	@Override
	public Index setVectorDistanceType(final VectorDistanceType vectorDistanceType) {
		this.vectorDistanceType = vectorDistanceType;
		return this;
	}

	/**
	 * インデックスの属するテーブルの取得
	 * 
	 */
	public final Table getTable() {
		if (getParent() == null) {
			return null;
		}
		return getParent().getParent();
	}

	/**
	 * Comparator of included columns: by name, case-sensitive, locale-independent.
	 */
	static final Comparator<ReferenceColumn> INCLUDE_ORDER = Comparator.comparing(ReferenceColumn::getName,
			Comparator.nullsFirst(Comparator.naturalOrder()));

	/**
	 * The included columns ordered by {@link #INCLUDE_ORDER}, without changing this
	 * index; the collection itself when it is in that order.
	 */
	ReferenceColumnCollection sortedIncludes() {
		if (isSorted(includes)) {
			return includes;
		}
		final ReferenceColumnCollection sorted = includes.clone();
		sorted.sort(INCLUDE_ORDER);
		return sorted;
	}

	private static boolean isSorted(final ReferenceColumnCollection columns) {
		for (int i = 1; i < columns.size(); i++) {
			if (INCLUDE_ORDER.compare(columns.get(i - 1), columns.get(i)) > 0) {
				return false;
			}
		}
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.dataset.AbstractNamedObject#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(final Object obj, final EqualsHandler equalsHandler) {
		if (!(obj instanceof Index)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		final Index val = (Index) obj;
		if (!equals(SchemaProperties.UNIQUE, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.INDEX_TYPE, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.VECTOR_DISTANCE_TYPE, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaObjectProperties.REFERENCE_COLUMNS, val, equalsHandler)) {
			return false;
		}
		// Included columns are a set: their order means nothing to the database.
		if (!equals(SchemaObjectProperties.INCLUDED_COLUMNS.getLabel(), val, sortedIncludes(), val.sortedIncludes(),
				equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.WHERE, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.ENABLED, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.VISIBLE, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.NULLS_DISTINCT, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.FILL_FACTOR, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.COMPRESSION, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.COMPRESSION_TYPE, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaObjectProperties.PARTITIONING, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.TABLE_SPACE_NAME, val, equalsHandler)) {
			return false;
		}
		return equalsHandler.equalsResult(this, obj);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.schemas.DbCommonObject#toStringSimple()
	 */
	@Override
	public String toStringSimple() {
		final ToStringBuilder builder = new ToStringBuilder(this.getSimpleName());
		if (this.getParent() == null) {
			builder.add(SchemaProperties.CATALOG_NAME.getLabel(), this.getCatalogName());
			builder.add(SchemaProperties.SCHEMA_NAME.getLabel(), this.getSchemaName());
			builder.add(SchemaProperties.TABLE_NAME, this.getTableName());
		}
		builder.add(SchemaProperties.NAME, this.getName());
		builder.add(SchemaObjectProperties.REFERENCE_COLUMNS, getColumns().toStringSimple());
		return builder.toString();
	}

	@Override
	protected void toStringDetail(final ToStringBuilder builder) {
		builder.add(SchemaProperties.UNIQUE, this.isUnique());
		builder.add(SchemaProperties.INDEX_TYPE, this.getIndexType());
		builder.add(SchemaProperties.VECTOR_DISTANCE_TYPE, this.getVectorDistanceType());
		if (!CommonUtils.isEmpty(this.getColumns())) {
			builder.add(SchemaObjectProperties.REFERENCE_COLUMNS, this.getColumns().toStringSimple());
		}
		if (!CommonUtils.isEmpty(this.getIncludedColumns())) {
			builder.add(SchemaObjectProperties.INCLUDED_COLUMNS, this.getIncludedColumns().toStringSimple());
		}
		builder.add(SchemaProperties.WHERE, this.getWhere());
		builder.add(SchemaProperties.ENABLED, this.isEnabled());
		builder.add(SchemaProperties.VISIBLE, this.isVisible());
		builder.add(SchemaProperties.NULLS_DISTINCT, this.getNullsDistinct());
		builder.add(SchemaProperties.FILL_FACTOR, this.getFillFactor());
		builder.add(SchemaProperties.COMPRESSION, this.isCompression());
		builder.add(SchemaProperties.COMPRESSION_TYPE, this.getCompressionType());
		builder.add(SchemaProperties.TABLE_SPACE_NAME, this.getTableSpaceName());
		builder.add(SchemaObjectProperties.PARTITIONING, this.getPartitioning());
	}

	@Override
	public ReferenceColumnCollection getColumns() {
		return columns;
	}

	protected Index setColumns(final ReferenceColumnCollection columns) {
		if (columns != null) {
			columns.setParent(this);
		}
		this.columns = columns;
		return instance();
	}

	@Override
	public ReferenceColumnCollection getIncludedColumns() {
		return includes;
	}

	protected Index setIncludedColumns(final ReferenceColumnCollection includes) {
		if (includes != null) {
			includes.setParent(this);
		}
		this.includes = includes;
		return instance();
	}

	/**
	 * @return カタログ名を取得します
	 */
	@Override
	public String getCatalogName() {
		if (getParent() != null) {
			final IndexCollection indexes = cast(getParent());
			if (indexes.getParent() != null) {
				return coalesce(indexes.getParent().getCatalogName(), super.getCatalogName());
			}
		}
		return super.getCatalogName();
	}

	/**
	 * @return スキーマ名を取得します
	 */
	@Override
	public String getSchemaName() {
		if (getParent() != null) {
			final IndexCollection indexes = cast(getParent());
			if (indexes.getParent() != null) {
				return coalesce(indexes.getParent().getSchemaName(), schemaName);
			}
		}
		return schemaName;
	}

	@Override
	public String getWhere() {
		return where;
	}

	@Override
	public Index setWhere(final String where) {
		this.where = where;
		return instance();
	}

	/**
	 * @return the compression
	 */
	@Override
	public boolean isCompression() {
		return compression;
	}

	/**
	 * @param compression the compression to set
	 */
	@Override
	public Index setCompression(final boolean compression) {
		this.compression = compression;
		return instance();
	}

	/**
	 * @param compressionType the compressionType to set
	 */
	@Override
	public Index setCompressionType(final String compressionType) {
		this.compressionType = compressionType;
		return instance();
	}

	/**
	 * @return the compressionType
	 */
	@Override
	public String getCompressionType() {
		return compressionType;
	}

	/**
	 * @return the partitioning
	 */
	@Override
	public Partitioning getPartitioning() {
		return partitioning;
	}

	/**
	 * @param partitioning the partitioning to set
	 */
	@Override
	public Index setPartitioning(final Partitioning partitioning) {
		if (this.partitioning != null) {
			this.partitioning.setIndex(null);
		}
		if (partitioning != null) {
			partitioning.setIndex(this);
		}
		this.partitioning = partitioning;
		return this;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.dataset.AbstractNamedObject#getParent()
	 */
	@Override
	public IndexCollection getParent() {
		return (IndexCollection) super.getParent();
	}

	@Override
	protected void writeXmlOptionalAttributes(final StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalAttributes(stax);
		stax.writeAttribute(SchemaProperties.UNIQUE.getLabel(), this.isUnique());
		stax.writeAttribute(SchemaProperties.INDEX_TYPE.getLabel(), this.getIndexType());
		stax.writeAttribute(SchemaProperties.VECTOR_DISTANCE_TYPE.getLabel(), this.getVectorDistanceType());
		if (this.isCompression()) {
			stax.writeAttribute(SchemaProperties.COMPRESSION.getLabel(), this.isCompression());
			stax.writeAttribute(SchemaProperties.COMPRESSION_TYPE.getLabel(), this.getCompressionType());
		}
		stax.writeAttribute(SchemaProperties.WHERE.getLabel(), this.getWhere());
		stax.writeAttribute(SchemaProperties.TABLE_SPACE_NAME.getLabel(), this.getTableSpaceName());
		if (!this.isEnabled()) {
			stax.writeAttribute(SchemaProperties.ENABLED.getLabel(), this.isEnabled());
		}
		if (!this.isVisible()) {
			stax.writeAttribute(SchemaProperties.VISIBLE.getLabel(), this.isVisible());
		}
		stax.writeAttribute(SchemaProperties.NULLS_DISTINCT.getLabel(), this.getNullsDistinct());
		stax.writeAttribute(SchemaProperties.FILL_FACTOR.getLabel(), this.getFillFactor());
	}

	@Override
	protected void writeXmlOptionalValues(final StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalValues(stax);
		if (!isEmpty(columns)) {
			columns.writeXml(stax);
		}
		if (!isEmpty(includes)) {
			includes.writeXml(SchemaObjectProperties.INCLUDED_COLUMNS.getLabel(), stax);
		}
		if (partitioning != null) {
			partitioning.writeXml(stax);
		}
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.schemas.TableNameProperty#getTableName()
	 */
	@Override
	public String getTableName() {
		if (this.getParent() != null) {
			final IndexCollection indexes = cast(getParent());
			if (indexes.getParent() != null) {
				return indexes.getParent().getName();
			}
		}
		return tableName;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.schemas.TableNameProperty#setTableName(java.lang.String)
	 */
	@Override
	public Index setTableName(final String tableName) {
		this.tableName = tableName;
		return instance();
	}

	@Override
	public boolean like(final Object obj) {
		if (!(obj instanceof Index)) {
			return false;
		}
		final Index con = (Index) obj;
		if (!CommonUtils.eq(this.getName(), con.getName())) {
			if (this.getParent() != null && con.getParent() != null) {
				if (this.getParent().contains(con.getName()) || con.getParent().contains(this.getName())) {
					return false;
				}
			}
		}
		if (!eq(this.getTableName(), con.getTableName())) {
			return false;
		}
		if (!eq(this.getColumns(), con.getColumns())) {
			return false;
		}
		return true;
	}

	@Override
	protected void validate() {
		super.validate();
		setTableSpace(this.getTableSpaceFromParent(tableSpace));
	}
}
