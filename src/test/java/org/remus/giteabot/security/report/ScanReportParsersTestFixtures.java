package org.remus.giteabot.security.report;

import java.io.IOException;

/** Access to the report fixtures under {@code src/test/resources/security/reports} for other packages. */
public final class ScanReportParsersTestFixtures {

    private ScanReportParsersTestFixtures() {
    }

    public static byte[] fixture(String name) throws IOException {
        return ScanReportParsersTest.fixture(name);
    }
}
