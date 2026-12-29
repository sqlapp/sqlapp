/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.function.Supplier;

/** A typed component of a row-valued domain. */
public final class DomainColumn extends AbstractColumn<DomainColumn> implements HasParent<DomainColumnCollection> {

	public DomainColumn() {
	}

	public DomainColumn(String name) {
		super(name);
	}

	@Override
	protected Supplier<DomainColumn> newInstance() {
		return DomainColumn::new;
	}

	@Override
	public DomainColumn setName(final String name) {
		final String originalName = this.getName();
		if (dev.sqlapp.util.CommonUtils.eq(originalName, name)) {
			return this;
		}
		if (originalName != null) {
			NamedReferenceRenames.domainColumnRenamed(this, originalName, name);
		}
		return super.setName(name);
	}

	@Override
	public DomainColumnCollection getParent() {
		return (DomainColumnCollection) super.getParent();
	}
}
