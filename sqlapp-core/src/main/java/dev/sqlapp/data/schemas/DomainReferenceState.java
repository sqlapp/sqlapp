/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.Objects;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.util.StaxWriter;

/**
 * Shared Domain reference state for {@link Column} and {@link TypeColumn}.
 * Keeps written identity independent of lookup and avoids leaking source-tree
 * bindings across clones.
 */
final class DomainReferenceState {

	private String domainName;
	private String domainSchemaName;
	private String domainColumnName;
	private DomainReferenceSemantics domainReferenceSemantics;
	private transient Domain explicitDomain;

	boolean hasAnyDomainProperty() {
		return domainName != null || domainSchemaName != null || domainColumnName != null;
	}

	String getDomainName() {
		return domainName;
	}

	String getDomainSchemaName() {
		return domainSchemaName;
	}

	String getDomainColumnName() {
		return domainColumnName;
	}

	String getDomainColumnName(final AbstractColumn<?> owner) {
		if (domainColumnName == null) {
			return null;
		}
		final Domain resolved = NamedTypeReferences.resolveDomainTarget(owner, this);
		if (resolved != null) {
			final var matches = resolved.getColumns().find(domainColumnName);
			if (matches.size() == 1) {
				return matches.getFirst().getName();
			}
		}
		return domainColumnName;
	}

	DomainReferenceSemantics getDomainReferenceSemantics() {
		return domainReferenceSemantics;
	}

	void setDomainReferenceSemantics(final DomainReferenceSemantics semantics) {
		this.domainReferenceSemantics = semantics;
	}

	Domain getDomain(final AbstractColumn<?> owner) {
		if (domainName == null) {
			return null;
		}
		final Domain resolved = NamedTypeReferences.resolveDomainTarget(owner, this);
		if (resolved != null) {
			return resolved;
		}
		if (explicitDomain != null && Objects.equals(explicitDomain.getName(), domainName)
				&& Objects.equals(explicitDomain.getSchemaName(), domainSchemaName)) {
			return explicitDomain;
		}
		return new Domain(domainName).setSchemaName(domainSchemaName);
	}

	void setDomain(final Domain domain) {
		if (domain == null) {
			this.explicitDomain = null;
			this.domainName = null;
			this.domainSchemaName = null;
			this.domainColumnName = null;
			return;
		}
		this.explicitDomain = domain;
		this.domainName = domain.getName();
		this.domainSchemaName = domain.getSchemaName();
		this.domainColumnName = null;
	}

	void setDomainName(final String name) {
		if (Objects.equals(this.domainName, name)) {
			if (name == null) {
				this.explicitDomain = null;
				this.domainColumnName = null;
			}
			return;
		}
		this.domainName = name;
		this.explicitDomain = null;
		if (name == null) {
			this.domainColumnName = null;
		}
	}

	void setDomainSchemaName(final String schema) {
		if (Objects.equals(this.domainSchemaName, schema)) {
			return;
		}
		this.domainSchemaName = schema;
		this.explicitDomain = null;
	}

	void setDomainColumnName(final String name) {
		this.domainColumnName = name;
	}

	void rewriteIdentity(final String newSchemaName, final String newName) {
		this.domainSchemaName = newSchemaName;
		this.domainName = newName;
		this.explicitDomain = null;
	}

	void copyTo(final DomainReferenceState target) {
		target.domainName = this.domainName;
		target.domainSchemaName = this.domainSchemaName;
		target.domainColumnName = this.domainColumnName;
		target.domainReferenceSemantics = this.domainReferenceSemantics;
		target.explicitDomain = null;
	}

	DomainReferenceSemantics persistedSemantics(final AbstractColumn<?> owner) {
		if (domainReferenceSemantics == null) {
			return null;
		}
		final DomainReferenceSemantics dialectDefault = NamedTypeReferences.dialectDefaultDomainSemantics(owner);
		if (dialectDefault != null && dialectDefault == domainReferenceSemantics) {
			return null;
		}
		return domainReferenceSemantics;
	}

	void writeXmlAttributes(final AbstractColumn<?> owner, final StaxWriter stax) throws XMLStreamException {
		stax.writeAttribute("domainName", this.domainName);
		stax.writeAttribute("domainSchemaName", this.domainSchemaName);
		stax.writeAttribute("domainColumnName", this.domainColumnName);
		final DomainReferenceSemantics persisted = persistedSemantics(owner);
		stax.writeAttribute("domainReferenceSemantics", persisted == null ? null : persisted.name());
	}
}
