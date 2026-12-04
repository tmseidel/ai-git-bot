package org.remus.giteabot.security.report;

/** An uploaded report that cannot be read at all (not JSON, unknown format, broken structure). */
public class ScanReportException extends RuntimeException {

    public ScanReportException(String message) {
        super(message);
    }

    public ScanReportException(String message, Throwable cause) {
        super(message, cause);
    }
}
