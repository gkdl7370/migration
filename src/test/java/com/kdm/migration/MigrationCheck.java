package com.kdm.migration;

import com.kdm.migration.config.MigrationBatchConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import org.springframework.batch.core.*;
import org.springframework.batch.core.configuration.annotation.EnableBatchProcessing;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import javax.sql.DataSource;
import static org.junit.jupiter.api.Assertions.*;

@SpringJUnitConfig(MigrationCheck.Config.class)
class MigrationCheck {
    static final String DB = System.getenv("MIG_TEST_DB");

    @Configuration
    @EnableBatchProcessing
    static class Config {
        @Bean
        HikariDataSource dataSource() {
            var ds = new HikariDataSource();
            if (DB == null) {
                ds.setJdbcUrl("jdbc:h2:mem:target");
            } else {
                if (!DB.matches("migtest[0-9]+")) throw new IllegalArgumentException("Use a fresh migtest database");
                ds.setJdbcUrl("jdbc:postgresql://127.0.0.1:55483/" + DB);
                ds.setUsername(System.getenv("PGUSER"));
                ds.setPassword(System.getenv("PGPASSWORD"));
            }
            String dialect = DB == null ? "h2" : "postgresql";
            new ResourceDatabasePopulator(new ClassPathResource(
                    "org/springframework/batch/core/schema-" + dialect + ".sql")).execute(ds);
            return ds;
        }

        @Bean
        JdbcTransactionManager transactionManager(DataSource ds) {
            return new JdbcTransactionManager(ds);
        }
    }

    @TempDir Path temp;

    @Test
    void migrate(@Autowired DataSource target, @Autowired JobLauncher launcher,
                 @Autowired JobRepository repo, @Autowired JdbcTransactionManager tx) throws Exception {
        boolean large = DB != null && !"small".equals(System.getenv("MIG_PROFILE"));
        String url = large ? "jdbc:h2:file:" + temp.resolve("source") + ";MODE=Oracle;CACHE_SIZE=32768"
                : "jdbc:h2:mem:source;MODE=Oracle;DB_CLOSE_DELAY=-1";
        var source = new DriverManagerDataSource(url);
        // Keep the file database open across table reads, then close before TempDir cleanup.
        try (var keepOpen = source.getConnection()) {
            runMigration(source, target, launcher, repo, tx, large);
        }
    }

    private void runMigration(DataSource source, DataSource target, JobLauncher launcher,
                              JobRepository repo, JdbcTransactionManager tx, boolean large) throws Exception {
        var src = new JdbcTemplate(source);
        var dst = new JdbcTemplate(target);
        int tables = DB == null ? 2 : 140;
        int rows = DB == null ? 1001 : large ? 100_000 : 1000;
        src.execute("create schema KDM");
        dst.execute("create schema KDM");
        for (int i = 0; i < tables; i++) {
            String ddl = "create table KDM.T_" + i + "(id integer primary key, amount decimal(12,2), label varchar(50), observed_at timestamp)";
            src.execute(ddl);
            dst.execute(ddl);
            src.execute("insert into KDM.T_" + i + " select x,x+0.25,case when mod(x,7)=0 then null else 'R"
                    + i + "' end, timestamp '2024-11-01 01:02:03' from system_range(1," + rows + ")");
        }
        int[] limits = DB == null ? new int[]{1,5} : large ? new int[]{5} : new int[]{5,1,3,5,3,5,1,5,1,3};
        for (int run = 0; run < limits.length; run++) {
            int limit = limits[run];
            long start = System.nanoTime();
            var job = new MigrationBatchConfig(limit).masterMigrationJob(repo, tx, source, target);
            var result = launcher.run(job, new JobParametersBuilder().addLong("trial", (long) run).toJobParameters());
            long millis = (System.nanoTime() - start) / 1_000_000;
            assertEquals(BatchStatus.COMPLETED, result.getStatus(), () -> result.getAllFailureExceptions().toString());
            assertEquals(tables, result.getStepExecutions().size());
            for (int i = 0; i < tables; i++) {
                String table = "KDM.T_" + i;
                assertEquals(rows, dst.queryForObject("select count(*) from " + table, Integer.class));
                assertEquals(rows, dst.queryForObject("select count(*) from " + table
                        + " where id between 1 and " + rows + " and amount=id+0.25"
                        + " and label is not distinct from (case when mod(id,7)=0 then null else 'R" + i + "' end)"
                        + " and observed_at=timestamp '2024-11-01 01:02:03'", Integer.class));
                if (run + 1 < limits.length) dst.execute("truncate table " + table);
            }
            System.out.printf("verified trial=%d concurrency=%d ms=%d tables=%d rows=%d%n",
                    run, limit, millis, tables, tables * rows);
        }
    }
}
