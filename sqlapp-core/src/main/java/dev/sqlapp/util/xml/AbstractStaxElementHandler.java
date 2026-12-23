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

package dev.sqlapp.util.xml;

import static dev.sqlapp.util.CommonUtils.cast;
import static dev.sqlapp.util.CommonUtils.eq;
import static dev.sqlapp.util.CommonUtils.eqIgnoreCase;
import static dev.sqlapp.util.CommonUtils.isEmpty;
import static dev.sqlapp.util.CommonUtils.linkedMap;
import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.upperMap;

import java.util.List;
import java.util.Map;

import javax.xml.stream.XMLStreamException;

import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.StaxReader;
import dev.sqlapp.util.ToStringBuilder;

public abstract class AbstractStaxElementHandler implements StaxElementHandler {

	private String namespaceURI = null;
	private StaxElementHandler parent = null;

	private StaxElementHandler[] children = new StaxElementHandler[0];

	private Map<String, StaxElementHandler> childMap = upperMap();

	protected AbstractStaxElementHandler() {
	}

	/**
	 * XMLのハンドルメソッド
	 */
	@Override
	public boolean handle(StaxReader reader, Object parentObject) throws XMLStreamException {
		if (!match(reader)) {
			return false;
		}
		if (reader.isEndDocument()) {
			return true;
		}
		if (reader.isStartDocument()) {
			reader.next();
		}
		doHandle(reader, parentObject);
		return true;
	}

	protected void callChildren(StaxReader reader, Object ownObject) throws XMLStreamException {
		while (reader.hasNext()) {
			callChild(reader, ownObject);
			if (match(reader) && reader.isEndElement()) {
				break;
			}
		}
	}

	/**
	 * 子供の要素の読み込み
	 * 
	 * @param reader
	 * @throws XMLStreamException
	 */
	private void callChild(StaxReader reader, Object parentObject) throws XMLStreamException {
		if (reader.isStartElement()) {
			if (CommonUtils.isEmpty(reader.getNamespaceURI())) {
				String localName = reader.getLocalName();
				StaxElementHandler child = childMap.get(localName);
				if (child != null) {
					boolean ret = child.handle(reader, parentObject);
					if (ret) {
						return;
					}
				}
			}
		}
		int size = children.length;
		for (int i = 0; i < size; i++) {
			StaxElementHandler child = children[i];
			boolean ret = child.handle(reader, parentObject);
			if (ret) {
				return;
			}
		}
		reader.raiseElementException(this.getLocalName());
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.util.xml.StaxElementHandler#match(dev.sqlapp.util.StaxReader)
	 */
	@Override
	public boolean match(StaxReader reader) {
		if (reader.isStartElement() || reader.isEndElement()) {
			String localName = reader.getLocalName();
			String namespaceURI = reader.getNamespaceURI();
			if (CommonUtils.eq(localName, this.getLocalName()) && CommonUtils.eq(CommonUtils.emptyToNull(namespaceURI),
					CommonUtils.emptyToNull(this.getNamespaceURI()))) {
				return true;
			}
			return eqIgnoreCase(localName, this.getLocalName()) && eqIgnoreCase(CommonUtils.emptyToNull(namespaceURI),
					CommonUtils.emptyToNull(this.getNamespaceURI()));
		}
		return false;
	}

	protected abstract void doHandle(StaxReader reader, Object parentObject) throws XMLStreamException;

	protected void callParent(StaxReader reader, String name, Object parentObject, Object value)
			throws XMLStreamException {
		if (this.getParent() != null) {
			this.getParent().callback(reader, name, parentObject, value);
		}
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * dev.sqlapp.util.xml.StaxElementHandler#callback(dev.sqlapp.util.StaxReader ,
	 * java.lang.String, java.lang.Object, java.lang.Object)
	 */
	@Override
	public void callback(StaxReader reader, String name, Object parentObject, Object value) throws XMLStreamException {
		if (value == null) {
			if (!reader.hasNext()) {
				return;
			}
		}
		doCallback(reader, this, name, parentObject, value);
	}

	protected abstract void doCallback(StaxReader reader, StaxElementHandler child, String name, Object parentObject,
			Object value) throws XMLStreamException;

	/**
	 * 属性のマップの取得
	 * <p>
	 * The map keeps document order, so that attributes are applied in the same
	 * order whatever their number.
	 * </p>
	 * 
	 * @param reader
	 */
	protected Map<String, String> getAttributeMap(StaxReader reader) {
		int size = reader.getAttributeCount();
		Map<String, String> map = linkedMap(size, 1.0f);
		for (int i = 0; i < size; i++) {
			String key = reader.getAttributeLocalName(i);
			String value = reader.getAttributeValue(i);
			map.put(key, value);
		}
		return map;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.util.xml.StaxElementHandler#getNamespaceURI()
	 */
	@Override
	public String getNamespaceURI() {
		return namespaceURI;
	}

	public StaxElementHandler getParent() {
		return parent;
	}

	public void setNamespaceURI(String namespaceURI) {
		this.namespaceURI = namespaceURI;
	}

	public void setParent(StaxElementHandler parent) {
		this.parent = parent;
	}

	protected void registerChild(String localName, String namespaceURI, StaxElementHandler child) {
		child.setParent(this);
		if (isEmpty(namespaceURI) && !isEmpty(localName)) {
			childMap.put(localName, child);
		} else {
			List<StaxElementHandler> list = list(this.children);
			list.add(child);
			this.children = list.toArray(new StaxElementHandler[0]);
		}
	}

	protected void registerChild(String localName, StaxElementHandler child) {
		registerChild(localName, null, child);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.util.xml.StaxElementHandler#registerChild(dev.sqlapp.util.
	 * xml.StaxElementHandler)
	 */
	@Override
	public void registerChild(StaxElementHandler child) {
		registerChild(child.getLocalName(), child.getNamespaceURI(), child);
	}

	protected void setChildren(StaxElementHandler... children) {
		List<StaxElementHandler> list = list(this.children);
		for (StaxElementHandler child : children) {
			child.setParent(this);
			if (isEmpty(child.getNamespaceURI()) && !isEmpty(child.getLocalName())) {
				childMap.put(child.getLocalName(), child);
			} else {
				list.add(child);
			}
		}
		this.children = list.toArray(new StaxElementHandler[0]);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(Object obj) {
		if (this == obj) {
			return true;
		}
		if (!(obj instanceof AbstractStaxElementHandler)) {
			return false;
		}
		AbstractStaxElementHandler val = cast(obj);
		if (!eq(this.getLocalName(), val.getLocalName())) {
			return false;
		}
		if (!eq(this.getNamespaceURI(), val.getNamespaceURI())) {
			return false;
		}
		if (!eq(this.getClass(), val.getClass())) {
			return false;
		}
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#hashCode()
	 */
	@Override
	public int hashCode() {
		return CommonUtils.hashCode(this.getLocalName(), this.getNamespaceURI());
	}

	@Override
	public String toString() {
		ToStringBuilder builder = new ToStringBuilder(this.getClass());
		builder.add("localName", this.getLocalName());
		return builder.toString();
	}
}
