package com.alleycrm.seed;

import static org.assertj.core.api.Assertions.assertThat;

import com.alleycrm.BackendApplication;
import java.sql.DriverManager;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class SeedRunnerDryRunTest {

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4.13"));

    @Test
    void dry_run은_시드를_적재하거나_일반_Runner를_실행하지_않고_종료한다() throws Exception {
        AtomicBoolean runnerCalled = new AtomicBoolean();
        SpringApplication app = new SpringApplication(BackendApplication.class);
        app.addInitializers(context -> context.getBeanFactory().registerSingleton(
                "dryRunProbe", (CommandLineRunner) args -> runnerCalled.set(true)));

        try (var context = app.run("--spring.profiles.active=seed", "--seed.confirm=",
                "--spring.datasource.url=" + MYSQL.getJdbcUrl(),
                "--spring.datasource.username=" + MYSQL.getUsername(),
                "--spring.datasource.password=" + MYSQL.getPassword())) {
            assertThat(context.isActive()).isFalse();
        }
        assertThat(runnerCalled).isFalse();

        try (var connection = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT COUNT(*) FROM region")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt(1)).isZero();
        }
    }
}
