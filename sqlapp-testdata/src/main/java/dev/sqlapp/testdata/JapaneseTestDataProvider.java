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
 * Test data for Japan ({@code ja-JP}).
 */
public class JapaneseTestDataProvider extends AbstractTestDataProvider<JapaneseTestDataProvider.Row> {
	private static final String BASE = "ja-JP/";

	/** Loaded on first use and shared by all instances. */
	private static final class Data {
		static final Lists ALL = new Lists(TsvResource.read(BASE + "last-names.tsv"),
				TsvResource.read(BASE + "first-names.tsv"), TsvResource.read(BASE + "addresses.tsv"),
				TsvResource.read(BASE + "company-industries.tsv"), TsvResource.read(BASE + "banks.tsv"),
				TsvResource.read(BASE + "products.tsv"));
		/** part, text, weight, kana */
		static final List<String[]> BRANDS = TsvResource.read(BASE + "company-words.tsv").stream()
				.filter(r -> r[0].equals("brand")).toList();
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
			TsvResource.column(0), "person.gender", TsvResource.column(3));
	private static final Map<String, Function<String[], String>> ADDRESS_FIELDS = Map.of("address.postalCode", TsvResource.column(0),
			"address.regionCode", TsvResource.column(1),
			"address.region", TsvResource.column(2),
			"address.city", TsvResource.column(3),
			"address.town", TsvResource.column(4));

	private static final Map<String, Function<String[], String>> INDUSTRY_FIELDS = Map.of("company.industryCode",
			TsvResource.column(0), "company.industry", TsvResource.column(1));

	private static final Map<String, Function<String[], String>> BANK_FIELDS = Map.of("bank.code", TsvResource.column(0), "bank.name",
			TsvResource.column(1), "bank.branchCode", TsvResource.column(3), "bank.branchName", TsvResource.column(4));
	private static final Map<String, Function<String[], String>> PRODUCT_FIELDS = Map.of("product.category",
			TsvResource.column(0), "product.name", TsvResource.column(1));

	/** Null until the first row, so that suggesting generators does not load the data. */
	private volatile Lists lists;

	public JapaneseTestDataProvider() {
		this(null);
	}

	private JapaneseTestDataProvider(final TestDataFilter filter) {
		super(Locale.JAPAN, filter);
		if (filter != null) {
			this.lists = Data.ALL.filter(filter);
		}
		define("person.fullName", r -> r.lastName[0] + " " + r.firstName[0], 8);
		define("person.lastName", r -> r.lastName[0], 4);
		define("person.firstName", r -> r.firstName[0], 4);
		define("person.fullNameKana", r -> r.lastName[1] + " " + r.firstName[1], 12);
		define("person.lastNameKana", r -> r.lastName[1], 6);
		define("person.firstNameKana", r -> r.firstName[1], 6);
		define("person.fullNameRoman", r -> capitalize(r.firstName[2]) + " " + capitalize(r.lastName[2]), 24);
		define("person.gender", r -> r.firstName[3], 6);
		define("phone.number", r -> r.phone("-"), 12);
		define("phone.digits", r -> r.phone(""), 10);
		define("phone.mobile", r -> r.mobile("-"), 13);
		define("phone.mobileDigits", r -> r.mobile(""), 11);
		define("address.postalCode", r -> r.address[0], 8);
		define("address.postalCodeDigits", r -> r.address[0].replace("-", ""), 7);
		define("address.regionCode", r -> r.address[1], 2);
		define("address.region", r -> r.address[2], 4);
		define("address.city", r -> r.address[3], 10);
		define("address.town", r -> r.address[4], 8);
		define("address.houseNumber", Row::houseNumber, 8);
		define("address.street", r -> r.address[4] + r.houseNumber(), 16);
		define("address.full", r -> r.address[2] + r.address[3] + r.address[4] + r.houseNumber(), 30);
		define("address.countryCode", r -> "JP", 2);
		define("company.name", Row::company, 17);
		define("company.nameKana", r -> r.brand()[3] + r.industry[3], 17);
		define("company.department", Row::department, 11);
		define("person.jobTitle", r -> r.jobTitle(Data.JOB_TITLES), 5);
		define("address.regionKana", r -> r.address[7], 6);
		define("address.cityKana", r -> r.address[8], 19);
		define("address.townKana", r -> r.address[9], 19);
		define("address.building", Row::building, 18);
		define("address.latitude", r -> new BigDecimal(r.address[10]), 8);
		define("address.longitude", r -> new BigDecimal(r.address[11]), 9);
		define("bank.code", r -> r.bank[0], 4);
		define("bank.name", r -> r.bank[1], 14);
		define("bank.nameKana", r -> r.bank[2], 15);
		define("bank.branchCode", r -> r.bank[3], 3);
		define("bank.branchName", r -> r.bank[4], 15);
		define("bank.branchNameKana", r -> r.bank[5], 15);
		define("bank.accountType", Row::accountType, 2);
		define("bank.accountNumber", r -> AbstractRow.randomDigits(r.context.random("bankAccount"), 7), 7);
		define("bank.accountHolder", r -> r.lastName[1] + " " + r.firstName[1], 12);
		define("product.category", r -> r.product[0], 11);
		define("product.name", r -> r.product[1], 17);
		define("product.price", r -> new BigDecimal(r.product[2]), 5);
		define("product.janCode", r -> r.product[3], 13);
		define("company.industry", r -> r.industry[1], 17);
		define("company.industryCode", r -> r.industry[0], 1);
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
		return new JapaneseTestDataProvider(filter);
	}

	private static String capitalize(final String text) {
		return Character.toUpperCase(text.charAt(0)) + text.substring(1);
	}

	static final class Row extends AbstractRow {
		private static final List<String> BUILDINGS = List.of("マンション", "ハイツ", "コーポ", "レジデンス", "パレス", "メゾン", "ビル");
		/** name, kana, roman */
		private final String[] lastName;
		/** name, kana, roman, gender */
		private final String[] firstName;
		/** postalCode, regionCode, region, city, town, hasChome, areaCode, regionKana, cityKana, townKana, latitude, longitude */
		private final String[] address;
		/** code, industry, word in the company name, kana of the word */
		private final String[] industry;
		/** code, name, nameKana, branchCode, branchName, branchNameKana */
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

		@Override
		protected String asciiName() {
			return firstName[2] + "." + lastName[2];
		}

		/** 普通 is an ordinary account and 当座 a checking account, which few people have. */
		private String accountType() {
			return context.random("accountType").nextInt(10) == 0 ? "当座" : "普通";
		}

		private String department() {
			return TsvResource.pick(Data.DEPARTMENTS, context.random("department"));
		}

		/** The name uses other words than the company of the row. */
		private String building() {
			final Random random = context.random("building");
			final String type = TsvResource.pick(BUILDINGS, random);
			final String name = TsvResource.pick(Data.BRANDS, random)[1] + type + " ";
			final int floor = random.nextInt(type.equals("ビル") ? 10 : 5) + 1;
			return name + (type.equals("ビル") ? floor + "階" : floor + "0" + (random.nextInt(9) + 1) + "号室");
		}

		@Override
		protected String cardHolder() {
			return (firstName[2] + " " + lastName[2]).toUpperCase(Locale.ROOT);
		}

		private String houseNumber() {
			final Random random = context.random("houseNumber");
			if ("1".equals(address[5])) {
				return (random.nextInt(3) + 1) + "-" + (random.nextInt(20) + 1) + "-" + (random.nextInt(15) + 1);
			}
			return (random.nextInt(300) + 1) + "-" + (random.nextInt(9) + 1);
		}

		/**
		 * The local part starts with 0. The Japanese numbering plan assigns no such
		 * number, so it cannot belong to a real person.
		 */
		private String phone(final String separator) {
			final Random random = context.random("phone");
			final String area = address[6];
			return area + separator + "0" + randomDigits(random, 5 - area.length()) + separator
					+ randomDigits(random, 4);
		}

		private String mobile(final String separator) {
			final Random random = context.random("mobile");
			return "0" + (random.nextInt(3) + 7) + "0" + separator + "0" + randomDigits(random, 3) + separator
					+ randomDigits(random, 4);
		}

		private String[] brand() {
			return TsvResource.pick(Data.BRANDS, context.random("brand"));
		}

		private String company() {
			final Random random = context.random("company");
			final String name = brand()[1] + industry[2];
			final String legalForm = TsvResource.pick(Data.LEGAL_FORMS, random);
			return random.nextBoolean() ? legalForm + name : name + legalForm;
		}
	}
}
