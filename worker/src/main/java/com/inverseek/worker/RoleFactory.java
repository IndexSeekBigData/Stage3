package com.inverseek.worker;

import io.javalin.Javalin;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;

/** Replacement boundary for shared document/coordinator/index services in later designs. */
@FunctionalInterface
public interface RoleFactory {
    Javalin create(Role role, NodeConfig config) throws Exception;

    static RoleFactory localBaseline() {
        return (role, config) -> {
            var lake = config.dataDirectory().resolve("datalake");
            var database = config.dataDirectory().resolve("index/datamart.db");
            int port = config.ports().get(role), threads = config.threads().get(role);
            return switch (role) {
                case INGESTION -> {
                    var source = new com.inverseek.ingestion.HttpBookSource(config.sourceBaseUrl().toString(), Duration.ofSeconds(60), 32L * 1024 * 1024);
                    yield com.inverseek.ingestion.App.create(new com.inverseek.ingestion.Config(port, lake, config.sourceBaseUrl().toString(),
                            Duration.ofSeconds(60), 32L * 1024 * 1024, ZoneId.of("UTC"), threads), source);
                }
                case INDEXING -> com.inverseek.indexing.App.create(new com.inverseek.indexing.Config(port, lake, database, threads));
                case SEARCH -> com.inverseek.search.App.create(new com.inverseek.search.Config(port, database, 20, 100, List.of("*"), 5000, threads));
            };
        };
    }
}
