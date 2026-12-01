package org.remus.giteabot.database;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

/**
 * Counts the JDBC statements Hibernate prepares while a read runs, for tests that pin a page or
 * listing to a fixed number of queries whatever the number of rows.
 */
public final class PreparedStatementCounter {

    private final EntityManagerFactory entityManagerFactory;

    public PreparedStatementCounter(EntityManagerFactory entityManagerFactory) {
        this.entityManagerFactory = entityManagerFactory;
    }

    /** The number of statements prepared while {@code read} ran; statistics are off again afterwards. */
    public long count(Runnable read) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        try {
            read.run();
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }
}
