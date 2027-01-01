/**
 * Copyright (C) 2027-2027 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-testdata.
 *
 * sqlapp-testdata is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-testdata is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-testdata.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.testdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import dev.sqlapp.data.db.command.generator.testdata.TestDataContext;
import dev.sqlapp.data.db.command.generator.testdata.TestDataRow;

class TestDataProviderTest {
	private static final int ROWS = 20_000;

	static List<AbstractTestDataProvider<?>> providers() {
		return List.of(new JapaneseTestDataProvider(), new UsEnglishTestDataProvider());
	}

	private static TestDataRow row(final AbstractTestDataProvider<?> provider, final int index) {
		return provider.createRow(new TestDataContext(index * 7919L, index, 42L));
	}

	@ParameterizedTest
	@MethodSource("providers")
	void valuesFitTheDeclaredLengthAndAreUniqueWhereDeclared(final AbstractTestDataProvider<?> provider) {
		provider.getDefinitions().forEach((name, definition) -> {
			final Set<String> values = new HashSet<>();
			for (int i = 0; i < ROWS; i++) {
				final String value = (String) row(provider, i).get(name);
				assertTrue(!value.isBlank() && value.length() <= definition.maxLength(), () -> name + "=" + value);
				values.add(value);
			}
			if (definition.unique()) {
				assertEquals(ROWS, values.size(), name);
			}
		});
	}

	@ParameterizedTest
	@MethodSource("providers")
	void valuesCannotReachRealPeopleOrAccounts(final AbstractTestDataProvider<?> provider) {
		for (int i = 0; i < 2000; i++) {
			final TestDataRow row = row(provider, i);
			assertTrue(row.get("internet.email").toString().matches("[a-z.0-9]+@example\\.(com|net|org)"));
			for (final String name : List.of("payment.cardNumber", "payment.syntheticCardNumber")) {
				final String number = row.get(name).toString();
				final int last = number.length() - 1;
				assertEquals(number.charAt(last) - '0', AbstractRow.luhnCheckDigit(number.substring(0, last)), number);
			}
			assertTrue(row.get("payment.syntheticCardNumber").toString().startsWith("9999"));
		}
	}

	@Test
	void japanesePhoneNumbersUseUnassignedLocalNumbers() {
		for (int i = 0; i < 2000; i++) {
			final TestDataRow row = row(new JapaneseTestDataProvider(), i);
			final String phone = row.get("phone.number").toString();
			assertTrue(phone.matches("0\\d{1,4}-0\\d{0,3}-\\d{4}"), phone);
			assertEquals(10, row.get("phone.digits").toString().length());
			assertEquals(phone.replace("-", ""), row.get("phone.digits"));
			assertTrue(row.get("phone.mobile").toString().matches("0[789]0-0\\d{3}-\\d{4}"));
		}
	}

	@Test
	void usPhoneNumbersUseTheFictionalRange() {
		for (int i = 0; i < 2000; i++) {
			final String phone = row(new UsEnglishTestDataProvider(), i).get("phone.number").toString();
			assertTrue(phone.matches("\\d{3}-555-01\\d{2}"), phone);
		}
	}

	@Test
	void valuesOfOneRowBelongTogether() {
		final JapaneseTestDataProvider provider = new JapaneseTestDataProvider();
		final List<String[]> addresses = TsvResource.read("ja-JP/addresses.tsv");
		assertEquals(47, addresses.stream().map(a -> a[2]).distinct().count());
		for (int i = 0; i < 500; i++) {
			final TestDataRow row = row(provider, i);
			assertEquals(row.get("person.lastName") + " " + row.get("person.firstName"), row.get("person.fullName"));
			assertEquals(row.get("person.lastNameKana") + " " + row.get("person.firstNameKana"),
					row.get("person.fullNameKana"));
			assertTrue(addresses.stream().anyMatch(a -> a[0].equals(row.get("address.postalCode"))
					&& a[2].equals(row.get("address.region")) && a[3].equals(row.get("address.city"))
					&& a[4].equals(row.get("address.town"))));
			assertEquals("" + row.get("address.region") + row.get("address.city") + row.get("address.street"),
					row.get("address.full"));
		}
	}

	@Test
	void listsHaveEnoughValidEntries() {
		for (final String locale : List.of("ja-JP/", "en-US/")) {
			final boolean japan = locale.startsWith("ja");
			final List<String[]> addresses = TsvResource.read(locale + "addresses.tsv");
			assertEquals(10_000, addresses.size());
			assertEquals(10_000, addresses.stream().map(a -> String.join("\t", a)).distinct().count());
			for (final String[] a : addresses) {
				assertTrue(a[0].matches(japan ? "\\d{3}-\\d{4}" : "\\d{5}"), a[0]);
				assertTrue(a[a.length - 1].matches(japan ? "0[1-9]\\d{0,3}" : "[2-9]\\d{2}"), () -> String.join(" ", a));
			}
			for (final String file : List.of("last-names.tsv", "first-names.tsv")) {
				final List<String[]> names = TsvResource.read(locale + file);
				assertEquals(1000, names.size());
				if (japan) {
					names.forEach(n -> assertTrue(n[1].matches("[ァ-ヶー]+") && n[2].matches("[a-z]+"), n[0]));
				}
			}
			final List<String[]> firstNames = TsvResource.read(locale + "first-names.tsv");
			assertEquals(500, firstNames.stream().filter(n -> n[n.length - 1].equals("MALE")).count());
			assertEquals(500, firstNames.stream().filter(n -> n[n.length - 1].equals("FEMALE")).count());
		}
	}

	@Test
	void companyNamesFitTheDeclaredLengthInEveryCombination() {
		for (final AbstractTestDataProvider<?> provider : providers()) {
			final boolean japan = provider instanceof JapaneseTestDataProvider;
			int length = japan ? 0 : 2; // the spaces
			for (final String part : List.of("brand", "industry", "legalForm")) {
				final List<String> words = TsvResource.read((japan ? "ja-JP" : "en-US") + "/company-words.tsv", part);
				assertTrue(words.size() >= 100, part);
				length += words.stream().mapToInt(String::length).max().orElseThrow();
			}
			final int max = provider.getDefinitions().get("company.name").maxLength();
			assertTrue(length <= max, length + " > " + max);
		}
	}

	@Test
	void mostJapaneseCompaniesAreStockCompanies() {
		int stock = 0;
		final Set<String> forms = new HashSet<>();
		for (int i = 0; i < ROWS; i++) {
			final String name = row(new JapaneseTestDataProvider(), i).get("company.name").toString();
			for (final String form : List.of("株式会社", "有限会社", "合同会社", "合資会社", "合名会社")) {
				if (name.startsWith(form) || name.endsWith(form)) {
					forms.add(form);
					stock += form.equals("株式会社") ? 1 : 0;
				}
			}
		}
		assertEquals(5, forms.size());
		assertTrue(stock > ROWS * 0.75 && stock < ROWS * 0.85, "" + stock);
	}

	@Test
	void groupsAreIndependentAndRepeatable() {
		final JapaneseTestDataProvider provider = new JapaneseTestDataProvider();
		final TestDataContext context = new TestDataContext(1, 0, 2);
		final Object email = provider.createRow(context).get("internet.email");
		assertEquals(email, provider.createRow(new TestDataContext(1, 0, 2)).get("internet.email"));
		assertNotEquals(email, provider.createRow(context.group("contact")).get("internet.email"));
	}
}
