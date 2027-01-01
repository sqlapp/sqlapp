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

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import dev.sqlapp.data.db.command.generator.testdata.TestDataContext;
import dev.sqlapp.data.db.command.generator.testdata.TestDataFilter;
import dev.sqlapp.data.db.command.generator.testdata.TestDataProvider;

/**
 * Test data for mainland China ({@code zh-CN}).
 */
public class ChineseTestDataProvider extends AbstractTestDataProvider<ChineseTestDataProvider.Row> {
	private static final String BASE = "zh-CN/";

	/** Loaded on first use and shared by all instances. */
	private static final class Data {
		static final Lists ALL = new Lists(TsvResource.weighted(TsvResource.read(BASE + "last-names.tsv")),
				TsvResource.read(BASE + "first-names.tsv"), TsvResource.read(BASE + "addresses.tsv"),
				TsvResource.read(BASE + "company-industries.tsv"), TsvResource.weighted(TsvResource.read(BASE + "banks.tsv")),
				TsvResource.read(BASE + "products.tsv"));
		static final List<String[]> STREETS = TsvResource.read(BASE + "streets.tsv");
		static final List<String> BRANDS = TsvResource.read(BASE + "company-words.tsv", "brand");
		static final List<String> LEGAL_FORMS = TsvResource.read(BASE + "company-words.tsv", "legalForm");
		static final List<String> DEPARTMENTS = TsvResource.read(BASE + "jobs.tsv", "department");
		/** part, text, minimum age, weight */
		static final List<String[]> JOB_TITLES = TsvResource.weighted(TsvResource.read(BASE + "jobs.tsv").stream()
				.filter(r -> r[0].equals("jobTitle")).toList());
	}

	private record Lists(List<String[]> lastNames, List<String[]> firstNames, List<String[]> addresses,
			List<String[]> industries, List<String[]> banks, List<String[]> products) {
		Lists filter(final TestDataFilter filter) {
			return new Lists(filter.apply(lastNames, LAST_NAME_FIELDS), filter.apply(firstNames, FIRST_NAME_FIELDS),
					filter.apply(addresses, ADDRESS_FIELDS), filter.apply(industries, INDUSTRY_FIELDS),
					filter.apply(banks, BANK_FIELDS), filter.apply(products, PRODUCT_FIELDS));
		}
	}

	private static final Map<String, Function<String[], String>> LAST_NAME_FIELDS = Map.of("person.lastName",
			TsvResource.column(0));
	private static final Map<String, Function<String[], String>> FIRST_NAME_FIELDS = Map.of("person.firstName",
			TsvResource.column(0), "person.gender", TsvResource.column(2));
	private static final Map<String, Function<String[], String>> ADDRESS_FIELDS = Map.of("address.postalCode", TsvResource.column(0),
			"address.regionCode", TsvResource.column(1),
			"address.region", TsvResource.column(2),
			"address.city", TsvResource.column(3),
			"address.district", TsvResource.column(4),
			"address.town", TsvResource.column(5));

	private static final Map<String, Function<String[], String>> INDUSTRY_FIELDS = Map.of("company.industryCode",
			TsvResource.column(0), "company.industry", TsvResource.column(1));

	private static final Map<String, Function<String[], String>> BANK_FIELDS = Map.of("bank.name", TsvResource.column(0));
	private static final Map<String, Function<String[], String>> PRODUCT_FIELDS = Map.of("product.category",
			TsvResource.column(0), "product.name", TsvResource.column(1));

	/** Null until the first row, so that suggesting generators does not load the data. */
	private volatile Lists lists;

	public ChineseTestDataProvider() {
		this(null);
	}

	private ChineseTestDataProvider(final TestDataFilter filter) {
		super(Locale.CHINA, filter);
		if (filter != null) {
			this.lists = Data.ALL.filter(filter);
		}
		define("person.fullName", Row::fullName, 4);
		define("person.lastName", r -> r.lastName[0], 2);
		define("person.firstName", r -> r.firstName[0], 2);
		define("person.fullNameRoman", r -> capitalize(r.lastName[1]) + " " + capitalize(r.firstName[1]), 20);
		define("person.gender", r -> r.firstName[2], 6);
		define("phone.number", r -> r.phone("-"), 12);
		define("phone.digits", r -> r.phone(""), 11);
		define("phone.mobile", Row::mobile, 11);
		define("phone.mobileDigits", Row::mobile, 11);
		define("address.postalCode", r -> r.address[0], 6);
		define("address.regionCode", r -> r.address[1], 2);
		define("address.region", r -> r.address[2], 8);
		define("address.city", r -> r.address[3], 11);
		define("address.district", r -> r.address[4], 15);
		define("address.town", r -> r.address[5], 9);
		define("address.houseNumber", Row::houseNumber, 4);
		define("address.street", Row::street, 8);
		define("address.full", Row::fullAddress, 51);
		define("address.building", Row::building, 11);
		define("address.latitude", r -> new BigDecimal(r.address[7]), 7);
		define("address.longitude", r -> new BigDecimal(r.address[8]), 8);
		define("address.countryCode", r -> "CN", 2);
		define("company.name", Row::company, 17);
		define("company.department", Row::department, 10);
		define("company.industry", r -> r.industry[1], 16);
		define("company.industryCode", r -> r.industry[0], 1);
		define("person.jobTitle", r -> r.jobTitle(Data.JOB_TITLES), 6);
		define("bank.name", r -> r.bank[0], 8);
		define("bank.accountType", Row::accountType, 2);
		define("bank.accountNumber", Row::accountNumber, 19);
		define("bank.accountHolder", Row::fullName, 4);
		define("product.category", r -> r.product[0], 4);
		define("product.name", r -> r.product[1], 8);
		define("product.price", r -> new BigDecimal(r.product[2]), 7);
		define("product.eanCode", r -> r.product[3], 13);
	}

	private static String capitalize(final String text) {
		return Character.toUpperCase(text.charAt(0)) + text.substring(1);
	}

	@Override
	protected Row newRow(final TestDataContext context) {
		if (lists == null) {
			lists = Data.ALL;
		}
		return new Row(context, common, lists);
	}

	@Override
	protected Set<String> getLocaleFilterNames() {
		final Set<String> names = new TreeSet<>(ADDRESS_FIELDS.keySet());
		names.addAll(LAST_NAME_FIELDS.keySet());
		names.addAll(FIRST_NAME_FIELDS.keySet());
		names.addAll(INDUSTRY_FIELDS.keySet());
		names.addAll(BANK_FIELDS.keySet());
		names.addAll(PRODUCT_FIELDS.keySet());
		return names;
	}

	@Override
	public TestDataProvider filter(final TestDataFilter filter) {
		return new ChineseTestDataProvider(filter);
	}

	static final class Row extends AbstractRow {
		/** name, pinyin, weight */
		private final String[] lastName;
		/** name, pinyin, gender */
		private final String[] firstName;
		/** postalCode, regionCode, region, city, district, town, areaCode, latitude, longitude */
		private final String[] address;
		/** code, industry, word in the company name */
		private final String[] industry;
		/** name, weight */
		private final String[] bank;
		/** category, name, price, code */
		private final String[] product;

		private Row(final TestDataContext context, final Common common, final Lists lists) {
			super(context, common);
			final Random person = context.random("person");
			this.lastName = TsvResource.pick(lists.lastNames(), person);
			this.firstName = TsvResource.pick(lists.firstNames(), person);
			this.address = TsvResource.pick(lists.addresses(), context.random("address"));
			this.industry = TsvResource.pick(lists.industries(), context.random("industry"));
			this.bank = TsvResource.pick(lists.banks(), context.random("bank"));
			this.product = TsvResource.pick(lists.products(), context.random("product"));
		}

		private String fullName() {
			return lastName[0] + firstName[0];
		}

		@Override
		protected String asciiName() {
			return firstName[1] + "." + lastName[1];
		}

		@Override
		protected String cardHolder() {
			return (lastName[1] + " " + firstName[1]).toUpperCase(Locale.ROOT);
		}

		/** No local number starts with 0, so the number cannot belong to a real person. */
		private String phone(final String separator) {
			final String area = address[6];
			return area + separator + "0" + randomDigits(context.random("phone"), area.length() == 3 ? 7 : 6);
		}

		/** The prefix 154 is not assigned to an operator. */
		private String mobile() {
			return "154" + randomDigits(context.random("mobile"), 8);
		}

		private String houseNumber() {
			return (context.random("houseNumber").nextInt(999) + 1) + "号";
		}

		private String street() {
			return TsvResource.pick(Data.STREETS, context.random("street"))[0] + houseNumber();
		}

		/** Beijing is a region and a city, and some cities have no districts. */
		private String fullAddress() {
			final String city = address[3].equals(address[2]) ? "" : address[3];
			final String district = address[4].equals(address[3]) ? "" : address[4];
			return address[2] + city + district + address[5] + street();
		}

		private String building() {
			final Random random = context.random("building");
			return (random.nextInt(30) + 1) + "号楼" + (random.nextInt(6) + 1) + "单元" + (random.nextInt(9) + 1) + "0"
					+ (random.nextInt(4) + 1) + "室";
		}

		private String company() {
			final Random random = context.random("company");
			return TsvResource.pick(Data.BRANDS, random) + industry[2] + TsvResource.pick(Data.LEGAL_FORMS, random);
		}

		private String department() {
			return TsvResource.pick(Data.DEPARTMENTS, context.random("department"));
		}

		private String accountType() {
			return context.random("accountType").nextInt(10) < 8 ? "活期" : "定期";
		}

		/**
		 * Accounts have the number of a bank card. The check digit is valid, but 9999 is
		 * no issuer prefix, so the number belongs to no bank.
		 */
		private String accountNumber() {
			final String body = "9999" + randomDigits(context.random("bankAccount"), 14);
			return body + luhnCheckDigit(body);
		}
	}
}
