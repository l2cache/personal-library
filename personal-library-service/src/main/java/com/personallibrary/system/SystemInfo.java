package com.personallibrary.system;

import java.util.List;

/**
 * Facts about the running application and its database.
 *
 * @param databaseVersion plain PostgreSQL version, for example {@code 18.7}
 * @param pgvectorVersion version of the installed {@code vector} extension
 * @param modelProfile    {@code default} or {@code stub}
 */
public record SystemInfo(String applicationName, String applicationVersion, String databaseVersion,
        String pgvectorVersion, String modelProfile, List<String> activeProfiles) {
}