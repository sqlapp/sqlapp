/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import java.time.Duration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/** Disposable servers without a Testcontainers module. */
final class OtherServers {

	private OtherServers() {
	}

	static GenericContainer<?> firebird() {
		return new GenericContainer<>("jacobalberty/firebird:v5.0").withEnv("ISC_PASSWORD", "masterkey")
				.withEnv("FIREBIRD_DATABASE", "test.fdb").withExposedPorts(3050).waitingFor(Wait.forHealthcheck());
	}

	static DriverManagerDataSource firebirdDataSource(final GenericContainer<?> server) {
		return new DriverManagerDataSource("jdbc:firebirdsql://localhost:" + server.getMappedPort(3050)
				+ "//firebird/data/test.fdb?encoding=UTF8&enableProtocol=12", "SYSDBA", "masterkey");
	}

	static GenericContainer<?> informix() {
		return new GenericContainer<>("icr.io/informix/informix-developer-database:14.10.FC9W1DE")
				.withPrivilegedMode(true).withEnv("LICENSE", "accept").withEnv("STORAGE", "local")
				.withEnv("SIZE", "small").withExposedPorts(9088)
				.waitingFor(Wait.forLogMessage(".*'sysadmin' database built successfully.*\\n", 1)
						.withStartupTimeout(Duration.ofMinutes(3)));
	}

	static DriverManagerDataSource informixDataSource(final GenericContainer<?> server) {
		return new DriverManagerDataSource("jdbc:informix-sqli://localhost:" + server.getMappedPort(9088)
				+ "/sysmaster:INFORMIXSERVER=informix;DELIMIDENT=Y", "informix", "in4mix");
	}

	static GenericContainer<?> sybase() {
		return new GenericContainer<>("blieusong/ase-server:latest")
				.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
						.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))
				.withExposedPorts(5000).waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4)));
	}

	static DriverManagerDataSource sybaseDataSource(final GenericContainer<?> server) {
		return new DriverManagerDataSource("jdbc:jtds:sybase://localhost:" + server.getMappedPort(5000) + "/master",
				"sa", "sybase");
	}
}
