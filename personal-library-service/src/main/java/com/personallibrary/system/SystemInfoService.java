package com.personallibrary.system;

import java.util.Arrays;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.info.BuildProperties;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class SystemInfoService {

    private final JdbcClient jdbc;
    private final BuildProperties build;
    private final Environment environment;
    private final String modelProfile;

    SystemInfoService(JdbcClient jdbc, BuildProperties build, Environment environment,
            @Value("${personal-library.model-profile}") String modelProfile) {
        this.jdbc = jdbc;
        this.build = build;
        this.environment = environment;
        this.modelProfile = modelProfile;
    }

    public SystemInfo info() {
        // server_version looks like "18.7 (Debian 18.7-1.pgdg12+2)"; keep only the version number.
        String databaseVersion = jdbc.sql("SHOW server_version").query(String.class).single().split(" ")[0];
        String pgvectorVersion = jdbc.sql("SELECT extversion FROM pg_extension WHERE extname = 'vector'")
                .query(String.class).optional().orElse("not installed");
        return new SystemInfo(build.getName(), build.getVersion(), databaseVersion, pgvectorVersion, modelProfile,
                Arrays.asList(environment.getActiveProfiles()));
    }
}