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

package dev.sqlapp.jdbc.sql.node;

import static dev.sqlapp.util.CommonUtils.map;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.util.AbstractIterator;
import dev.sqlapp.util.SimpleBeanUtils;

/**
 * SQLコメントのFor要素
 * <p>
 * Loop variables shadow variables with the same name in the input context. The
 * input context is not modified.
 */
public class ForNode extends NeedsEndNode {

	/**
	 * 変数名
	 */
	private String variableName;

	/** Local writes with the original Map's lookup behavior for other names. */
	private static final class LoopContext extends AbstractMap<Object, Object> {
		private final Map<?, ?> source;
		private final Map<Object, Object> locals = new LinkedHashMap<>();
		private final Set<Object> removed = new HashSet<>();
		private boolean cleared;

		LoopContext(final Map<?, ?> source) {
			this.source = source;
		}

		@Override
		public Object get(final Object key) {
			if (locals.containsKey(key)) {
				return locals.get(key);
			}
			return cleared || removed.contains(key) ? null : source.get(key);
		}

		@Override
		public boolean containsKey(final Object key) {
			return locals.containsKey(key) || (!cleared && !removed.contains(key) && source.containsKey(key));
		}

		@Override
		public Object put(final Object key, final Object value) {
			final Object previous = get(key);
			removed.remove(key);
			locals.put(key, value);
			return previous;
		}

		@Override
		public Object remove(final Object key) {
			final Object previous = get(key);
			locals.remove(key);
			removed.add(key);
			return previous;
		}

		@Override
		public void clear() {
			locals.clear();
			removed.clear();
			cleared = true;
		}

		private Set<Object> visibleKeys() {
			final Set<Object> keys = new LinkedHashSet<>();
			if (!cleared) {
				keys.addAll(source.keySet());
			}
			keys.removeAll(removed);
			keys.addAll(locals.keySet());
			return keys;
		}

		@Override
		public Set<Entry<Object, Object>> entrySet() {
			return new AbstractSet<>() {
				@Override
				public int size() {
					return visibleKeys().size();
				}

				@Override
				public void clear() {
					LoopContext.this.clear();
				}

				@Override
				public Iterator<Entry<Object, Object>> iterator() {
					final Iterator<Object> keys = new ArrayList<>(visibleKeys()).iterator();
					return new Iterator<>() {
						private Object current;
						private boolean canRemove;

						@Override
						public boolean hasNext() {
							return keys.hasNext();
						}

						@Override
						public Entry<Object, Object> next() {
							final Object key = keys.next();
							current = key;
							canRemove = true;
							return new SimpleEntry<>(key, LoopContext.this.get(key)) {
								@Override
								public Object setValue(final Object value) {
									final Object previous = LoopContext.this.put(key, value);
									super.setValue(value);
									return previous;
								}
							};
						}

						@Override
						public void remove() {
							if (!canRemove) {
								throw new IllegalStateException();
							}
							LoopContext.this.remove(current);
							canRemove = false;
						}
					};
				}
			};
		}
	}

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		sqlParameters.markDirectiveBoundary();
		final Object val = evalExpression(this.getExpression(), context, state);
		if (context instanceof ParametersContext paramsContext) {
			execLoop(paramsContext, sqlParameters, val, state);
		} else if (context instanceof Map<?, ?> mapContext) {
			execLoop(mapContext, sqlParameters, val, state);
		} else if (context != null) {
			final Map<String, Object> map = SimpleBeanUtils.getInstance(context.getClass()).toMap(context);
			execLoop(map, sqlParameters, val, state);
		} else {
			final Map<String, Object> map = map();
			execLoop(map, sqlParameters, val, state);
		}
		sqlParameters.markDirectiveBoundary();
		return true;
	}

	@Override
	void collectParameters(final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		ExpressionParameterExtractor.extract(this.getExpression(), loopLocals, out);
		final String local = this.getVariableName();
		final String indexLocal = this.getIndexName();
		final boolean addedLocal = local != null && loopLocals.add(local);
		final boolean addedIndex = indexLocal != null && loopLocals.add(indexLocal);
		try {
			final List<Node> children = getChildNodes();
			for (int i = 0; i < children.size(); i++) {
				children.get(i).collectParameters(loopLocals, out);
			}
		} finally {
			if (addedLocal) {
				loopLocals.remove(local);
			}
			if (addedIndex) {
				loopLocals.remove(indexLocal);
			}
		}
	}

	private void execLoop(final ParametersContext context, final SqlParameterCollection sqlParameters, final Object val,
			final EvaluationState state) {
		final String variableName = this.getVariableName();
		final String indexName = getIndexName();
		final ParametersContext copyContext = context.clone();
		final AbstractIterator<Object> itr = new AbstractIterator<Object>(state.evaluator()) {
			@Override
			protected void handle(final Object obj, final int index) {
				copyContext.put(indexName, index);
				copyContext.put(variableName, obj);
				evalChildren(copyContext, sqlParameters, state);
			}

			@Override
			protected void executeFinally() {
				copyContext.remove(variableName);
				copyContext.remove(indexName);
			}
		};
		state.enterRowScope();
		try {
			itr.execute(val);
		} catch (final RuntimeException e) {
			throw e;
		} catch (final Exception e) {
			throw new RuntimeException(e);
		} finally {
			state.exitRowScope();
		}
	}

	private void execLoop(final Map<?, ?> context, final SqlParameterCollection sqlParameters, final Object val,
			final EvaluationState state) {
		final String variableName = this.getVariableName();
		final String indexName = getIndexName();
		final Map<Object, Object> copyContext = new LoopContext(context);
		final AbstractIterator<Object> itr = new AbstractIterator<Object>(state.evaluator()) {
			@Override
			protected void handle(final Object obj, final int index) {
				copyContext.put(indexName, index);
				copyContext.put(variableName, obj);
				evalChildren(copyContext, sqlParameters, state);
			}

			@Override
			protected void executeFinally() {
				copyContext.remove(variableName);
				copyContext.remove(indexName);
			}
		};
		state.enterRowScope();
		try {
			itr.execute(val);
		} catch (final RuntimeException e) {
			throw e;
		} catch (final Exception e) {
			throw new RuntimeException(e);
		} finally {
			state.exitRowScope();
		}
	}

	protected String getIndexName() {
		return this.getVariableName() + "_index";
	}

	public String getVariableName() {
		return variableName;
	}

	void setVariableName(final String variableName) {
		ensureMutable();
		this.variableName = variableName;
		this.setParameterDefinition(new ParameterDefinition(variableName));
	}
}
