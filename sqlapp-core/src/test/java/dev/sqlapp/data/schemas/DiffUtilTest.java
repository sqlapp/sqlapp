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

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.InputStream;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.github.difflib.DiffUtils;
import com.github.difflib.patch.AbstractDelta;
import com.github.difflib.patch.Patch;

import dev.sqlapp.util.FileUtils;

/**
 * Diffクラステスト
 *
 * @author 竜夫
 *
 */
class DiffUtilTest {

	@Test
	void testDelta() {
		final List<String> original = getResource("originalFile.txt");
		final List<String> revised = getResource("revisedFile.txt");

		final Patch<String> patch = DiffUtils.diff(original, revised);
		assertFalse(patch.getDeltas().isEmpty());
	}

	@Test
	void testDelta2() {
		final List<String> original = getResource("originalFile.txt");
		final List<String> revised = getResource("revisedFile.txt");

		final Patch<String> patch = DiffUtils.diff(original, revised);
		assertFalse(patch.getDeltas().isEmpty());
		for (final AbstractDelta<?> delta : patch.getDeltas()) {
			assertFalse(DeltaUtils.toString(delta).isEmpty());
		}
	}

	protected List<String> getResource(final String fileName) {
		final InputStream is = FileUtils.getInputStream(FileUtils.class, fileName);
		return FileUtils.readTextList(is, "utf8");
	}
}
