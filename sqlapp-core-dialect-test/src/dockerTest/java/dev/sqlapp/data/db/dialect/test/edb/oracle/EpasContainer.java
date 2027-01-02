/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.edb.oracle;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;

import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * A disposable EDB Postgres Advanced Server in Oracle compatibility mode, the
 * default of its initdb. The images are made for a Kubernetes operator and have
 * no entry point, so the command creates the cluster. They are under the
 * EnterpriseDB Limited Use License.
 */
class EpasContainer extends GenericContainer<EpasContainer> {

	static final String EPAS14 = "quay.io/enterprisedb/edb-postgres-advanced:14.18.0-4-ubi9";
	static final String EPAS15 = "quay.io/enterprisedb/edb-postgres-advanced:15.13.0-4-ubi9";
	static final String EPAS16 = "quay.io/enterprisedb/edb-postgres-advanced:16.9.0-4-ubi9";
	static final String EPAS17 = "quay.io/enterprisedb/edb-postgres-advanced:17.5.0-4-ubi9";

	/** The libraries that initdb configures. */
	static final String DEFAULT_LIBRARIES = "$libdir/dbms_pipe,$libdir/edb_gen,$libdir/dbms_aq";

	EpasContainer(String image) {
		this(image, DEFAULT_LIBRARIES);
	}

	EpasContainer(String image, String libraries) {
		super(DockerImageName.parse(image));
		withExposedPorts(5432);
		withSharedMemorySize(256L * 1024 * 1024);
		withCommand("bash", "-c", "echo test > /tmp/pw && initdb -D /tmp/data -U enterprisedb --pwfile=/tmp/pw"
				+ " --auth-host=scram-sha-256 --auth-local=trust -E UTF8 --locale=C.UTF-8"
				+ " && echo 'host all all all scram-sha-256' >> /tmp/data/pg_hba.conf"
				+ " && exec edb-postgres -D /tmp/data -c listen_addresses='*' -c port=5432"
				+ " -c unix_socket_directories=/tmp -c shared_preload_libraries='" + libraries + "'");
		waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)));
	}

	@Override
	public void start() {
		super.start();
		for (int attempt = 0;; attempt++) {
			try (Connection connection = admin().getConnection()) {
				return;
			} catch (SQLException e) {
				if (attempt == 60) {
					throw new IllegalStateException(e);
				}
				try {
					Thread.sleep(500);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(interrupted);
				}
			}
		}
	}

	PGSimpleDataSource admin() {
		return dataSource("enterprisedb", "test");
	}

	PGSimpleDataSource dataSource(String user, String password) {
		PGSimpleDataSource ds = new PGSimpleDataSource();
		ds.setUrl("jdbc:postgresql://" + getHost() + ":" + getMappedPort(5432) + "/edb");
		ds.setUser(user);
		ds.setPassword(password);
		return ds;
	}
}
