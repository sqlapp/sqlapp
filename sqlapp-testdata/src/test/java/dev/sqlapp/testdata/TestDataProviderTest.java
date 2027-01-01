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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import dev.sqlapp.data.db.command.generator.testdata.TestDataContext;
import dev.sqlapp.data.db.command.generator.testdata.TestDataFilter;
import dev.sqlapp.data.db.command.generator.testdata.TestDataProvider;
import dev.sqlapp.data.db.command.generator.testdata.TestDataRow;

class TestDataProviderTest {
	private static final java.time.LocalDate BASE = java.time.LocalDate.of(2026, 12, 31);
	private static final int ROWS = 20_000;

	static List<AbstractTestDataProvider<?>> providers() {
		return List.of(new JapaneseTestDataProvider(), new UsEnglishTestDataProvider(),
				new ChineseTestDataProvider());
	}

	private static String directory(final TestDataProvider provider) {
		return provider.getLocale().toLanguageTag() + "/";
	}

	private static TestDataRow row(final AbstractTestDataProvider<?> provider, final int index) {
		return provider.createRow(new TestDataContext(index * 7919L, index, 42L, BASE));
	}

	@ParameterizedTest
	@MethodSource("providers")
	void valuesFitTheDeclaredLengthAndAreUniqueWhereDeclared(final AbstractTestDataProvider<?> provider) {
		provider.getDefinitions().forEach((name, definition) -> {
			final Set<String> values = new HashSet<>();
			for (int i = 0; i < ROWS; i++) {
				final String value = row(provider, i).get(name).toString();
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
	void chineseValuesAreConsistentAndUseUnassignedNumbers() {
		final List<String[]> addresses = TsvResource.read("zh-CN/addresses.tsv");
		assertEquals(36_123, addresses.size());
		assertEquals(31, addresses.stream().map(a -> a[1]).distinct().count());
		for (final String[] a : addresses) {
			assertTrue(a.length == 9 && a[0].matches("\\d{6}") && a[6].matches("010|02\\d|0[3-9]\\d\\d"),
					() -> String.join(" ", a));
			final double latitude = Double.parseDouble(a[7]);
			final double longitude = Double.parseDouble(a[8]);
			assertTrue(latitude > 3 && latitude < 54 && longitude > 73 && longitude < 136, () -> String.join(" ", a));
		}
		TsvResource.read("zh-CN/last-names.tsv").forEach(n -> assertTrue(n[1].matches("[a-z]+"), n[0]));
		TsvResource.read("zh-CN/first-names.tsv").forEach(n -> assertTrue(n[1].matches("[a-z]+"), n[0]));
		for (int i = 0; i < 2000; i++) {
			final TestDataRow row = row(new ChineseTestDataProvider(), i);
			final String phone = row.get("phone.number").toString();
			assertTrue(phone.matches("0\\d{2}-0\\d{7}|0\\d{3}-0\\d{6}"), phone);
			assertTrue(row.get("phone.mobile").toString().matches("154\\d{8}"));
			final String account = row.get("bank.accountNumber").toString();
			assertTrue(account.startsWith("9999"));
			assertEquals(account.charAt(18) - '0', AbstractRow.luhnCheckDigit(account.substring(0, 18)));
			final String full = row.get("address.full").toString();
			assertTrue(full.startsWith(row.get("address.region").toString())
					&& full.contains(row.get("address.district").toString())
					&& full.endsWith(row.get("address.street").toString()), full);
			assertEquals(row.get("person.lastName").toString() + row.get("person.firstName"), row.get("person.fullName"));
		}
		final TestDataProvider chaoyang = new ChineseTestDataProvider().filter(new TestDataFilter(
				Map.of("address.city", List.of("北京市"), "address.district", List.of("朝阳区"))));
		assertTrue(values(chaoyang, "address.full").stream()
				.allMatch(a -> a.toString().startsWith("北京市朝阳区")));
		assertTrue(values(chaoyang, "phone.number").stream().allMatch(p -> p.toString().startsWith("010-0")));
	}

	@Test
	void usPhoneNumbersUseTheFictionalRange() {
		for (int i = 0; i < 2000; i++) {
			final String phone = row(new UsEnglishTestDataProvider(), i).get("phone.number").toString();
			assertTrue(phone.matches("\\d{3}-555-01\\d{2}"), phone);
		}
	}

	private static Set<Object> values(final TestDataProvider provider, final String name) {
		final Set<Object> values = new HashSet<>();
		for (int i = 0; i < 3000; i++) {
			values.add(provider.createRow(new TestDataContext(i * 7919L, i, 42L, BASE)).get(name));
		}
		return values;
	}

	private static String filterError(final Map<String, List<String>> conditions) {
		return assertThrows(IllegalArgumentException.class,
				() -> new JapaneseTestDataProvider().filter(new TestDataFilter(conditions))).getMessage();
	}

	@Test
	void filtersRestrictTheWholeAddressPersonAndCard() {
		final TestDataProvider provider = new JapaneseTestDataProvider()
				.filter(new TestDataFilter(Map.of("address.region", List.of("東京都", "神奈川県"), "address.city",
						List.of("横浜市*", "新宿区"), "person.gender", List.of("FEMALE"), "payment.cardBrand", List.of("JCB"))));
		assertEquals(Set.of("東京都", "神奈川県"), values(provider, "address.region"));
		final Set<Object> cities = values(provider, "address.city");
		assertEquals(19, cities.size(), cities::toString);
		assertTrue(cities.stream().allMatch(c -> c.equals("新宿区") || c.toString().startsWith("横浜市")));
		assertTrue(values(provider, "phone.number").stream().allMatch(p -> p.toString().matches("(03|045)-.*")));
		assertEquals(Set.of("FEMALE"), values(provider, "person.gender"));
		assertEquals(Set.of("JCB"), values(provider, "payment.cardBrand"));
		assertEquals(Set.of("California"), values(new UsEnglishTestDataProvider()
				.filter(new TestDataFilter(Map.of("address.postalCode", List.of("90*")))), "address.region"));
	}

	@Test
	void filtersThatMatchNothingAreExplained() {
		assertTrue(filterError(Map.of("address.region", List.of("東京"))).contains("東京都"));
		assertTrue(filterError(Map.of("person.gender", List.of("X"))).contains("MALE, FEMALE"));
		final String message = filterError(
				Map.of("address.region", List.of("大阪府"), "address.city", List.of("新宿区")));
		assertTrue(message.contains("whole filter") && message.contains("address.city=新宿区"), message);
		assertTrue(assertThrows(IllegalArgumentException.class,
				() -> new TestDataFilter(Map.of("address.region", List.of()))).getMessage().contains("no value"));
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
			final int count = japan ? 116_040 : 23_188;
			assertEquals(count, addresses.size());
			assertEquals(count, addresses.stream().map(a -> String.join("\t", a)).distinct().count());
			for (final String[] a : addresses) {
				assertTrue(a[0].matches(japan ? "\\d{3}-\\d{4}" : "\\d{5}"), a[0]);
				if (japan) {
					assertEquals(12, a.length);
					assertTrue((a[7] + a[8] + a[9]).matches("[ァ-ヶー・０-９]+"), () -> String.join(" ", a));
				}
				final double latitude = Double.parseDouble(a[a.length - 2]);
				final double longitude = Double.parseDouble(a[a.length - 1]);
				assertTrue(japan ? latitude > 20 && latitude < 46 && longitude > 122 && longitude < 154
						: latitude > 18 && latitude < 72 && (longitude < -66 || longitude > 172), () -> String.join(" ", a));
				assertTrue(a[japan ? 6 : 4].matches(japan ? "0[1-9]\\d{0,3}" : "[2-9]\\d{2}"), () -> String.join(" ", a));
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
			int length = provider instanceof UsEnglishTestDataProvider ? 2 : 0; // the spaces
			for (final String part : List.of("brand", "industry", "legalForm")) {
				final String directory = directory(provider);
				final List<String> words = part.equals("industry")
						? TsvResource.read(directory + "company-industries.tsv").stream().map(r -> r[2]).toList()
						: TsvResource.read(directory + "company-words.tsv", part);
				assertTrue(words.size() >= 100, part);
				length += words.stream().mapToInt(String::length).max().orElseThrow();
			}
			final int max = provider.getDefinitions().get("company.name").maxLength();
			assertTrue(length <= max, length + " > " + max);
		}
	}

	@Test
	void birthDatesMatchTheAge() {
		final java.time.LocalDate leapDay = java.time.LocalDate.of(2028, 2, 29);
		final TestDataProvider adults = new JapaneseTestDataProvider();
		final TestDataProvider filtered = new UsEnglishTestDataProvider()
				.filter(new TestDataFilter(Map.of("person.age", List.of("0-2", "65"))));
		final Set<Object> ages = new HashSet<>();
		for (int i = 0; i < 3000; i++) {
			for (final java.time.LocalDate base : List.of(BASE, leapDay)) {
				final TestDataContext context = new TestDataContext(i * 7919L, i, 42L, base);
				for (final TestDataProvider provider : List.of(adults, filtered)) {
					final TestDataRow row = provider.createRow(context);
					final int age = (int) row.get("person.age");
					assertEquals(age, java.time.Period
							.between((java.time.LocalDate) row.get("person.birthDate"), base).getYears());
					assertTrue(provider == filtered || age >= 18 && age <= 79);
				}
				ages.add(filtered.createRow(context).get("person.age"));
			}
		}
		assertEquals(Set.of(0, 1, 2, 65), ages);
		for (final String value : List.of("39-20", "130", "20s")) {
			assertTrue(filterError(Map.of("person.age", List.of(value))).contains("20-39"));
		}
	}

	@Test
	void kanaBelongsToTheSameCompanyAndAddress() {
		final JapaneseTestDataProvider provider = new JapaneseTestDataProvider();
		final List<String[]> brands = TsvResource.read("ja-JP/company-words.tsv").stream()
				.filter(r -> r[0].equals("brand")).toList();
		final List<String[]> industries = TsvResource.read("ja-JP/company-industries.tsv");
		brands.forEach(r -> assertTrue(r[3].matches("[ァ-ヶー]+"), r[1]));
		industries.forEach(r -> assertTrue(r[3].matches("[ァ-ヶー]+"), r[2]));
		for (int i = 0; i < 300; i++) {
			final TestDataRow row = row(provider, i);
			final String name = row.get("company.name").toString();
			final String kana = row.get("company.nameKana").toString();
			assertTrue(brands.stream().anyMatch(b -> name.contains(b[1]) && industries.stream()
					.anyMatch(w -> name.contains(b[1] + w[2]) && kana.equals(b[3] + w[3]))), name + " " + kana);
		}
		final TestDataProvider shinjuku = provider
				.filter(new TestDataFilter(Map.of("address.city", List.of("新宿区"), "address.town", List.of("西新宿"))));
		assertEquals(Set.of("トウキョウト"), values(shinjuku, "address.regionKana"));
		assertEquals(Set.of("シンジュクク"), values(shinjuku, "address.cityKana"));
		assertEquals(Set.of("ニシシンジュク"), values(shinjuku, "address.townKana"));
	}

	@Test
	void bankAndProductValuesBelongTogether() {
		final List<String[]> banks = TsvResource.read("ja-JP/banks.tsv");
		banks.forEach(b -> assertTrue(b.length == 6 && b[0].matches("\\d{4}") && b[3].matches("\\d{3}"), b[1]));
		assertEquals(banks.size(), banks.stream().map(b -> b[0] + b[3]).distinct().count());
		final JapaneseTestDataProvider japan = new JapaneseTestDataProvider();
		for (int i = 0; i < 300; i++) {
			final TestDataRow row = row(japan, i);
			assertTrue(banks.stream().anyMatch(b -> b[0].equals(row.get("bank.code")) && b[1].equals(row.get("bank.name"))
					&& b[3].equals(row.get("bank.branchCode")) && b[4].equals(row.get("bank.branchName"))));
			assertEquals(row.get("person.fullNameKana"), row.get("bank.accountHolder"));
			assertTrue(row.get("bank.accountNumber").toString().matches("\\d{7}"));
		}
		assertEquals(Set.of("0005"), values(japan.filter(new TestDataFilter(
				Map.of("bank.name", List.of("三菱UFJ銀行"), "product.category", List.of("家具")))), "bank.code"));
		for (final Object number : values(new UsEnglishTestDataProvider(), "bank.routingNumber")) {
			final String text = number.toString();
			int sum = 0;
			for (int i = 0; i < 9; i++) {
				sum += (text.charAt(i) - '0') * List.of(3, 7, 1).get(i % 3);
			}
			assertTrue(text.startsWith("99") && sum % 10 == 0, text);
		}
		for (final AbstractTestDataProvider<?> provider : providers()) {
			assertTrue(values(provider, "product.category").size() >= 14);
			assertTrue(values(provider, "internet.ipAddress").stream()
					.allMatch(a -> a.toString().matches("(192\\.0\\.2|198\\.51\\.100|203\\.0\\.113)\\.\\d{1,3}")));
			assertTrue(values(provider, "internet.url").stream()
					.allMatch(u -> u.toString().matches("https://www\\.example\\.(com|net|org)/\\d{8}")));
		}
	}

	@Test
	void jobTitlesSuitTheAge() {
		final TestDataProvider young = new JapaneseTestDataProvider()
				.filter(new TestDataFilter(Map.of("person.age", List.of("18-25"))));
		assertEquals(Set.of("一般社員"), values(young, "person.jobTitle"));
		final TestDataProvider children = new UsEnglishTestDataProvider()
				.filter(new TestDataFilter(Map.of("person.age", List.of("0"))));
		assertEquals(Set.of("Associate", "Assistant"), values(children, "person.jobTitle"));
		assertEquals(10, values(new JapaneseTestDataProvider(), "person.jobTitle").size());
	}

	@Test
	void productsHaveOnePriceAndAValidCodeForInternalUse() {
		for (final String locale : List.of("ja-JP", "en-US", "zh-CN")) {
			final List<String[]> products = TsvResource.read(locale + "/products.tsv");
			assertEquals(products.size(), products.stream().map(p -> p[3]).distinct().count());
			for (final String[] p : products) {
				assertTrue(p[2].matches(locale.equals("ja-JP") ? "[1-9]\\d+" : "\\d+\\.\\d{2}"), p[2]);
				assertTrue(p[3].matches(!locale.equals("en-US") ? "2\\d{12}" : "4\\d{11}"), p[3]);
				int sum = 0;
				for (int i = 0; i < p[3].length(); i++) {
					sum += (p[3].charAt(p[3].length() - 1 - i) - '0') * (i % 2 == 0 ? 1 : 3);
				}
				assertEquals(0, sum % 10, p[3]);
			}
		}
		final TestDataRow row = row(new JapaneseTestDataProvider(), 1);
		assertTrue(TsvResource.read("ja-JP/products.tsv").stream()
				.anyMatch(p -> p[1].equals(row.get("product.name")) && p[3].equals(row.get("product.janCode"))
						&& p[2].equals(row.get("product.price").toString())));
		assertTrue(row.get("address.building").toString().matches(".+ \\d+(階|号室)"));
	}

	@Test
	void cardValuesBelongTogether() {
		for (final AbstractTestDataProvider<?> provider : providers()) {
			for (int i = 0; i < 1000; i++) {
				final TestDataRow row = row(provider, i);
				final String number = row.get("payment.cardNumber").toString();
				final String last4 = row.get("payment.cardLast4").toString();
				assertEquals(4, last4.length());
				assertTrue(number.endsWith(last4));
				assertEquals(number.replaceAll(".(?=.{4})", "*"), row.get("payment.maskedCardNumber"));
				final java.time.YearMonth expiry = java.time.YearMonth.parse(row.get("payment.cardExpiry").toString(),
						java.time.format.DateTimeFormatter.ofPattern("MM/yy"));
				assertTrue(!expiry.isBefore(java.time.YearMonth.of(2027, 1))
						&& !expiry.isAfter(java.time.YearMonth.of(2031, 12)), expiry.toString());
				assertEquals(row.get(provider instanceof UsEnglishTestDataProvider ? "person.fullName"
						: "person.fullNameRoman").toString().toUpperCase(java.util.Locale.ROOT), row.get("payment.cardHolder"));
			}
		}
	}

	@Test
	void companyNamesMatchTheIndustry() {
		for (final AbstractTestDataProvider<?> provider : providers()) {
			final boolean japan = provider instanceof JapaneseTestDataProvider;
			final List<String[]> industries = TsvResource
					.read(directory(provider) + "company-industries.tsv");
			final int count = japan ? 17 : provider instanceof ChineseTestDataProvider ? 18 : 19;
			assertTrue(industries.stream().allMatch(r -> r.length == (japan ? 4 : 3)));
			assertEquals(count, industries.stream().map(r -> r[0]).distinct().count());
			assertEquals(count, values(provider, "company.industry").size());
			for (int i = 0; i < 500; i++) {
				final TestDataRow row = row(provider, i);
				final String name = row.get("company.name").toString();
				assertTrue(industries.stream().anyMatch(r -> r[0].equals(row.get("company.industryCode"))
						&& r[1].equals(row.get("company.industry")) && name.contains(r[2])), name);
			}
		}
		final TestDataProvider builders = new JapaneseTestDataProvider()
				.filter(new TestDataFilter(Map.of("company.industry", List.of("建設業"))));
		assertEquals(Set.of("D"), values(builders, "company.industryCode"));
	}

	@Test
	void theTextFormOfAFilterSelectsNamesWithCommas() {
		final String retail = "卸売業、小売業";
		assertEquals(Map.of("company.industry", List.of(retail)),
				TestDataFilter.parse("company.industry=" + retail));
		final String farming = "Agriculture, Forestry, Fishing and Hunting";
		final String text = TestDataFilter.format(Map.of("company.industry", List.of(farming)));
		assertEquals(Set.of(farming), values(new UsEnglishTestDataProvider()
				.filter(new TestDataFilter(TestDataFilter.parse(text))), "company.industry"));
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
		final TestDataContext context = new TestDataContext(1, 0, 2, BASE);
		final Object email = provider.createRow(context).get("internet.email");
		assertEquals(email, provider.createRow(new TestDataContext(1, 0, 2, BASE)).get("internet.email"));
		assertNotEquals(email, provider.createRow(context.group("contact")).get("internet.email"));
	}
}
