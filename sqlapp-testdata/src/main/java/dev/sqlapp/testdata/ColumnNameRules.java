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

import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.testdata.AbstractTestDataProvider.Definition;

/**
 * Suggests generators from column names. A wrong suggestion costs the user more
 * than a missing one, so ambiguous names such as NAME or STATE need support
 * from the table.
 */
final class ColumnNameRules {
	/** Candidates in order of preference; the first that fits the column is used. */
	private static final Map<String, List<String>> ENGLISH = new HashMap<>();
	/** Matched at the end of a Japanese name. */
	private static final Map<String, List<String>> JAPANESE_SUFFIX = new HashMap<>();
	/** Matched against the whole Japanese name. */
	private static final Map<String, List<String>> JAPANESE_EXACT = new HashMap<>();

	private static final Set<String> NEEDS_PERSON_TABLE = Set.of("name", "namekana", "kananame", "kana", "furigana",
			"名前", "名前カナ", "フリガナ", "カナ");
	/** Companies have branches and accounts too, so these need a bank in the table. */
	private static final Set<String> NEEDS_BANK = Set.of("branchname", "branchcode", "accountnumber", "accountno",
			"支店名", "支店名カナ", "支店コード");
	/** An order line has a price too, but it must be the one of its product. */
	private static final Set<String> NEEDS_PRODUCT = Set.of("price", "unitprice", "単価", "価格");
	private static final int PRICE_DIGITS = 5;
	private static final Set<String> COORDINATES = Set.of("address.latitude", "address.longitude");
	private static final Set<DataType> FRACTIONS = Set.of(DataType.DECIMAL, DataType.NUMERIC, DataType.DOUBLE,
			DataType.FLOAT, DataType.REAL);
	private static final Set<DataType> DATE_TYPES = Set.of(DataType.DATE, DataType.DATETIME, DataType.TIMESTAMP);
	private static final Set<String> NEEDS_POSTAL_CODE = Set.of("state", "pref");

	private static final Set<String> PERSON_TABLES = Set.of("customer", "customers", "user", "users", "person",
			"persons", "people", "employee", "employees", "member", "members", "contact", "contacts", "staff",
			"patient", "patients", "student", "students", "teacher", "teachers", "applicant", "applicants");
	private static final Set<String> TABLE_AFFIXES = Set.of("m", "mst", "master", "t", "tbl", "table");
	private static final Pattern JAPANESE_PERSON_TABLE = Pattern
			.compile("(顧客|会員|社員|従業員|職員|担当者|ユーザー?|患者|生徒|学生)(マスタ[ー]?|情報|テーブル)?$");
	/** IP_ADDRESS and similar names are no postal addresses. */
	private static final Set<String> TECHNICAL = Set.of("ip", "ipv4", "ipv6", "mac", "web", "url", "host", "server",
			"network", "memory", "remote", "client", "source", "src", "destination", "dest");

	private static final Pattern WORDS = Pattern.compile("[^A-Za-z0-9]+|(?<=[a-z0-9])(?=[A-Z])");

	static {
		english("internet.email", "email", "mail", "emailaddress", "mailaddress", "emailaddr", "mailaddr");
		english("person.fullName,internet.userName", "username");
		english("person.fullName", "fullname", "personname", "customername", "employeename", "membername",
				"contactname", "name");
		english("person.lastName", "lastname", "familyname", "surname");
		english("person.firstName", "firstname", "givenname");
		english("person.fullNameKana", "fullnamekana", "namekana", "kananame", "kana", "furigana");
		english("person.lastNameKana", "lastnamekana", "familynamekana");
		english("person.firstNameKana", "firstnamekana", "givennamekana");
		english("person.birthDate", "birthdate", "birthday", "dateofbirth", "dob");
		english("person.jobTitle", "jobtitle");
		english("internet.url", "url", "website", "homepage");
		english("internet.ipAddress", "ipaddress", "ipaddr", "clientip", "remoteip");
		english("address.latitude", "latitude", "lat");
		english("address.longitude", "longitude", "lng", "lon");
		english("bank.name", "bankname");
		english("bank.code", "bankcode");
		english("bank.branchName", "bankbranchname", "branchname");
		english("bank.branchCode", "bankbranchcode", "branchcode");
		english("bank.routingNumber", "routingnumber", "bankroutingnumber");
		english("bank.accountNumber", "bankaccountnumber", "bankaccountno", "accountnumber", "accountno");
		english("bank.accountHolder", "accountholder", "accountholdername");
		english("product.name", "productname", "itemname");
		english("product.category", "productcategory");
		english("product.price", "price", "unitprice", "productprice");
		english("product.janCode,product.upcCode,product.eanCode", "jancode", "upc", "upccode", "ean", "eancode",
				"barcode");
		english("address.region", "province", "provincename");
		english("address.regionCode", "provincecode");
		english("address.district", "district", "districtname");
		english("address.building", "address2", "addressline2", "building", "buildingname");
		english("company.department", "department", "departmentname", "deptname");
		english("company.nameKana", "companynamekana", "companykana");
		english("address.regionKana", "prefecturekana", "prefkana", "prefecturenamekana");
		english("address.cityKana", "citykana", "citynamekana");
		english("address.townKana", "townkana", "townnamekana");
		english("address.postalCode,address.postalCodeDigits", "zip", "zipcode", "zipcd", "postalcode", "postcode",
				"postalcd", "postcd");
		english("address.region,address.regionCode", "prefecture", "prefecturename", "prefname", "pref", "state",
				"statename");
		english("address.regionCode", "prefecturecode", "prefcode", "prefcd", "statecode");
		english("address.city", "city", "cityname");
		english("address.street", "street", "streetaddress", "address1", "addressline1");
		english("address.full", "address", "addr", "fulladdress");
		english("phone.number,phone.digits", "phone", "phoneno", "phonenumber", "tel", "telno", "telephone",
				"telephonenumber", "fax", "faxno", "faxnumber");
		english("phone.mobile,phone.mobileDigits,phone.number,phone.digits", "mobile", "mobileno", "mobilenumber",
				"mobilephone", "cellphone");
		english("company.name", "company", "companyname", "corporatename");
		english("company.industry,company.industryCode", "industry", "industryname");
		english("company.industryCode", "industrycode", "industrycd");
		english("payment.cardNumber,payment.syntheticCardNumber", "cardnumber", "cardno", "creditcard",
				"creditcardnumber", "creditcardno");
		english("payment.maskedCardNumber", "maskedcardnumber", "maskedcardno", "cardnumbermasked");
		english("payment.cardLast4", "cardlast4", "cardlastfour", "cardnumberlast4");
		english("payment.cardHolder", "cardholder", "cardholdername");
		english("payment.cardExpiry", "cardexpiry", "cardexpiration", "cardexpirydate", "cardexpirationdate");

		japanese(JAPANESE_SUFFIX, "internet.email", "メールアドレス", "Eメール", "電子メール");
		japanese(JAPANESE_SUFFIX, "person.fullName", "氏名", "顧客名", "会員名", "社員名", "従業員名", "担当者名");
		japanese(JAPANESE_SUFFIX, "person.fullNameKana", "氏名カナ", "氏名フリガナ", "氏名かな", "氏名ふりがな", "顧客名カナ", "会員名カナ",
				"社員名カナ");
		japanese(JAPANESE_SUFFIX, "person.birthDate", "生年月日", "誕生日");
		japanese(JAPANESE_SUFFIX, "internet.ipAddress", "IPアドレス");
		japanese(JAPANESE_SUFFIX, "address.latitude", "緯度");
		japanese(JAPANESE_SUFFIX, "address.longitude", "経度");
		japanese(JAPANESE_SUFFIX, "bank.name", "銀行名", "金融機関名");
		japanese(JAPANESE_SUFFIX, "bank.nameKana", "銀行名カナ", "金融機関名カナ");
		japanese(JAPANESE_SUFFIX, "bank.code", "銀行コード", "金融機関コード");
		japanese(JAPANESE_SUFFIX, "bank.branchName", "支店名");
		japanese(JAPANESE_SUFFIX, "bank.branchNameKana", "支店名カナ");
		japanese(JAPANESE_SUFFIX, "bank.branchCode", "支店コード");
		japanese(JAPANESE_SUFFIX, "bank.accountType", "口座種別", "預金種目");
		japanese(JAPANESE_SUFFIX, "bank.accountNumber", "口座番号");
		japanese(JAPANESE_SUFFIX, "bank.accountHolder", "口座名義", "口座名義人", "口座名義カナ");
		japanese(JAPANESE_SUFFIX, "product.name", "商品名", "品名");
		japanese(JAPANESE_SUFFIX, "product.price", "単価", "価格", "商品価格");
		japanese(JAPANESE_SUFFIX, "product.janCode", "JANコード", "バーコード");
		japanese(JAPANESE_SUFFIX, "address.building", "建物名", "住所2");
		japanese(JAPANESE_SUFFIX, "product.category", "商品カテゴリ", "商品分類");
		japanese(JAPANESE_SUFFIX, "person.jobTitle", "役職", "役職名");
		japanese(JAPANESE_SUFFIX, "company.department", "部署", "部署名", "部門名");
		japanese(JAPANESE_SUFFIX, "company.nameKana", "会社名カナ", "企業名カナ", "法人名カナ", "会社名フリガナ");
		japanese(JAPANESE_SUFFIX, "address.regionKana", "都道府県カナ", "都道府県名カナ");
		japanese(JAPANESE_SUFFIX, "address.cityKana", "市区町村カナ", "市区町村名カナ");
		japanese(JAPANESE_SUFFIX, "address.townKana", "町域カナ", "町域名カナ");
		japanese(JAPANESE_SUFFIX, "address.postalCode,address.postalCodeDigits", "郵便番号");
		japanese(JAPANESE_SUFFIX, "address.region,address.regionCode", "都道府県", "都道府県名");
		japanese(JAPANESE_SUFFIX, "address.regionCode", "都道府県コード");
		japanese(JAPANESE_SUFFIX, "address.city", "市区町村", "市区町村名");
		japanese(JAPANESE_SUFFIX, "address.town", "町域", "町域名");
		japanese(JAPANESE_SUFFIX, "address.houseNumber", "番地");
		japanese(JAPANESE_SUFFIX, "address.street", "町名番地", "町域番地");
		japanese(JAPANESE_SUFFIX, "address.full", "住所");
		japanese(JAPANESE_SUFFIX, "phone.number,phone.digits", "電話番号", "FAX番号");
		japanese(JAPANESE_SUFFIX, "phone.mobile,phone.mobileDigits", "携帯電話番号", "携帯番号", "携帯電話");
		japanese(JAPANESE_SUFFIX, "company.name", "会社名", "企業名", "法人名");
		japanese(JAPANESE_SUFFIX, "company.industry,company.industryCode", "業種", "業種名");
		japanese(JAPANESE_SUFFIX, "company.industryCode", "業種コード");
		japanese(JAPANESE_SUFFIX, "payment.cardNumber,payment.syntheticCardNumber", "カード番号");
		japanese(JAPANESE_SUFFIX, "payment.maskedCardNumber", "マスク済みカード番号");
		japanese(JAPANESE_SUFFIX, "payment.cardLast4", "カード番号下4桁");
		japanese(JAPANESE_SUFFIX, "payment.cardHolder", "カード名義", "カード名義人");
		japanese(JAPANESE_SUFFIX, "payment.cardExpiry", "カード有効期限");
		japanese(JAPANESE_EXACT, "person.fullName", "名前");
		// Simplified Chinese. A name without candidates blocks the shorter name in it.
		japanese(JAPANESE_SUFFIX, "person.fullName", "姓名");
		japanese(JAPANESE_SUFFIX, "person.birthDate", "出生日期", "生日");
		japanese(JAPANESE_SUFFIX, "person.jobTitle", "职位", "职务");
		japanese(JAPANESE_SUFFIX, "internet.email", "邮箱", "邮箱地址", "电子邮件");
		japanese(JAPANESE_SUFFIX, "internet.url", "网址");
		japanese(JAPANESE_SUFFIX, "internet.ipAddress", "IP地址");
		japanese(JAPANESE_SUFFIX, "none", "MAC地址", "网络地址");
		japanese(JAPANESE_SUFFIX, "phone.mobile", "手机号", "手机号码", "手机");
		japanese(JAPANESE_SUFFIX, "phone.number,phone.digits", "电话", "电话号码", "联系电话");
		japanese(JAPANESE_SUFFIX, "address.postalCode", "邮政编码", "邮编");
		japanese(JAPANESE_SUFFIX, "address.region", "省份");
		japanese(JAPANESE_SUFFIX, "address.city", "城市");
		japanese(JAPANESE_SUFFIX, "address.district", "区县");
		japanese(JAPANESE_SUFFIX, "address.full", "地址");
		japanese(JAPANESE_SUFFIX, "address.latitude", "纬度");
		japanese(JAPANESE_SUFFIX, "address.longitude", "经度");
		japanese(JAPANESE_SUFFIX, "company.name", "公司名称", "企业名称");
		japanese(JAPANESE_SUFFIX, "company.industry,company.industryCode", "行业");
		japanese(JAPANESE_SUFFIX, "company.department", "部门", "部门名称");
		japanese(JAPANESE_SUFFIX, "bank.name", "银行名称", "开户银行", "开户行");
		japanese(JAPANESE_SUFFIX, "bank.accountNumber", "银行账号", "银行卡号");
		japanese(JAPANESE_SUFFIX, "bank.accountHolder", "开户名", "账户名");
		japanese(JAPANESE_SUFFIX, "product.name", "商品名称");
		japanese(JAPANESE_SUFFIX, "product.category", "商品类别", "商品分类");
		japanese(JAPANESE_EXACT, "person.fullNameKana", "名前カナ", "フリガナ", "カナ");
		japanese(JAPANESE_EXACT, "person.lastName", "姓", "名字", "苗字");
		japanese(JAPANESE_EXACT, "person.firstName", "名");
		japanese(JAPANESE_EXACT, "person.lastNameKana", "姓カナ");
		japanese(JAPANESE_EXACT, "person.firstNameKana", "名カナ");
	}

	private record Match(String key, List<String> candidates) {
	}

	private ColumnNameRules() {
	}

	private static void english(final String candidates, final String... names) {
		japanese(ENGLISH, candidates, names);
	}

	private static void japanese(final Map<String, List<String>> map, final String candidates,
			final String... names) {
		for (final String name : names) {
			map.put(name, List.of(candidates.split(",")));
		}
	}

	static <R> Optional<String> infer(final Column column, final Map<String, Definition<R>> definitions,
			final Locale locale) {
		final DataType type = column.getDataType();
		if (type == null) {
			return Optional.empty();
		}
		final Match match = match(column);
		if (match == null || !type.isCharacter() && !suits(column, match.candidates().get(0), locale)) {
			return Optional.empty();
		}
		final Table table = column.getTable();
		if (NEEDS_PERSON_TABLE.contains(match.key()) && !isPersonTable(table)) {
			return Optional.empty();
		}
		if (NEEDS_POSTAL_CODE.contains(match.key()) && !hasColumn(table, "address.postalCode")) {
			return Optional.empty();
		}
		if (NEEDS_BANK.contains(match.key()) && !hasColumn(table, "bank.name") && !hasColumn(table, "bank.code")
				&& !hasColumn(table, "bank.routingNumber")) {
			return Optional.empty();
		}
		if (NEEDS_PRODUCT.contains(match.key()) && !hasColumn(table, "product.name")) {
			return Optional.empty();
		}
		final List<String> candidates = "address.full".equals(match.candidates().get(0))
				&& hasColumn(table, "address.city") ? List.of("address.street") : match.candidates();
		final boolean unique = isUnique(table, column);
		final Long length = column.getLength();
		return candidates.stream().filter(name -> {
			final Definition<R> definition = definitions.get(name);
			return definition != null && (!unique || definition.unique())
					&& (!type.isCharacter() || length == null || length <= 0 || definition.maxLength() <= length);
		}).findFirst();
	}

	/** Whether a column that holds no text can hold the value. */
	private static boolean suits(final Column column, final String generator, final Locale locale) {
		final DataType type = column.getDataType();
		final boolean exact = type == DataType.DECIMAL || type == DataType.NUMERIC;
		final int scale = column.getScale() == null ? 0 : column.getScale();
		final boolean fraction = FRACTIONS.contains(type) && (!exact || scale > 0);
		if (COORDINATES.contains(generator)) {
			return fraction;
		}
		if ("product.price".equals(generator)) {
			// Yen have no fraction, so a column for whole numbers is enough.
			final boolean whole = Currency.getInstance(locale).getDefaultFractionDigits() == 0;
			return (whole ? type.isNumeric() : fraction)
					&& (!exact || column.getLength() == null || column.getLength() - scale >= PRICE_DIGITS);
		}
		return "person.birthDate".equals(generator) && DATE_TYPES.contains(type);
	}

	private static Match match(final Column column) {
		final Match match = match(column.getName());
		return match != null ? match : match(column.getDisplayName());
	}

	private static Match match(final String name) {
		if (name == null || name.isBlank()) {
			return null;
		}
		return name.chars().allMatch(c -> c < 0x80) ? matchEnglish(name) : matchJapanese(name);
	}

	/** Looks up the last words of the name, the longest combination first. */
	private static Match matchEnglish(final String name) {
		final List<String> words = words(name);
		for (int i = 0; i < words.size(); i++) {
			final String key = String.join("", words.subList(i, words.size()));
			final List<String> candidates = ENGLISH.get(key);
			if (candidates == null) {
				continue;
			}
			if ("address.full".equals(candidates.get(0)) && i > 0 && TECHNICAL.contains(words.get(i - 1))) {
				return null;
			}
			// PRODUCT_NAME is no person, even in a table of customers.
			return NEEDS_PERSON_TABLE.contains(key) && i > 0 ? null : new Match(key, candidates);
		}
		return null;
	}

	private static Match matchJapanese(final String name) {
		final String text = name.replaceAll("[\\s　()（）・_]", "");
		final List<String> exact = JAPANESE_EXACT.get(text);
		if (exact != null) {
			return new Match(text, exact);
		}
		for (int i = 0; i < text.length(); i++) {
			final String key = text.substring(i);
			final List<String> candidates = JAPANESE_SUFFIX.get(key);
			if (candidates != null) {
				return new Match(key, candidates);
			}
		}
		return null;
	}

	private static List<String> words(final String name) {
		final List<String> words = new ArrayList<>();
		for (final String word : WORDS.split(name)) {
			if (!word.isEmpty()) {
				words.add(word.toLowerCase(Locale.ROOT));
			}
		}
		return words;
	}

	private static boolean isPersonTable(final Table table) {
		if (table == null) {
			return false;
		}
		final List<String> words = words(table.getName() == null ? "" : table.getName());
		words.removeIf(TABLE_AFFIXES::contains);
		return !words.isEmpty() && PERSON_TABLES.contains(words.get(words.size() - 1))
				|| isJapanesePersonTable(table.getName()) || isJapanesePersonTable(table.getDisplayName());
	}

	private static boolean isJapanesePersonTable(final String name) {
		return name != null && JAPANESE_PERSON_TABLE.matcher(name).find();
	}

	private static boolean hasColumn(final Table table, final String generator) {
		if (table == null) {
			return false;
		}
		return table.getColumns().stream().map(ColumnNameRules::match)
				.anyMatch(match -> match != null && match.candidates().contains(generator));
	}

	/** Whether the column alone must be unique. */
	private static boolean isUnique(final Table table, final Column column) {
		if (table == null) {
			return false;
		}
		for (final UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
			if (constraint.getColumns().size() == 1 && constraint.getColumns().contains(column.getName())) {
				return true;
			}
		}
		for (final Index index : table.getIndexes()) {
			if (index.isUnique() && index.getColumns().size() == 1 && index.getColumns().contains(column.getName())) {
				return true;
			}
		}
		return false;
	}
}
