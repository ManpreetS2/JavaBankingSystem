package com.manpreet.bank.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.manpreet.bank.AppContext;
import com.manpreet.bank.database.DatabaseManager;
import com.manpreet.bank.exception.BankingOperationException;
import com.manpreet.bank.model.Account;
import com.manpreet.bank.session.UserSession;
import com.manpreet.bank.support.TestAppContext;
import com.manpreet.bank.util.PasswordHasher;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.ProgressHandler;
import org.sqlite.SQLiteCommitListener;
import org.sqlite.SQLiteConnection;

/** Where a banking transaction begins and ends, with a second connection competing for the database. */
class TransactionBoundaryTest {

    @TempDir
    Path tempDir;

    private Path database;
    private AppContext context;
    private UserSession user;
    private Account checking;
    private Account savings;

    @BeforeEach
    void setUp() {
        database = tempDir.resolve("bank.db");
        context = TestAppContext.create(database);
        user = context.getAuthService()
                .register("Ada", "Lovelace", "ada@example.com", "ada", "correct-horse-battery");
        List<Account> accounts = context.getAccountService().getAccountsForUser(user.userId());
        checking = accounts.get(0);
        savings = accounts.get(1);
    }

    /**
     * Another writer takes the lock as soon as a deposit has committed. The deposit is saved, so it
     * must be reported as successful; reporting a failure would invite a second deposit.
     */
    @Test
    void savedDepositSucceedsWhenAnotherWriterTakesTheLockRightAfterCommit() throws SQLException {
        try (Connection other = openOtherConnection();
             Statement otherStatement = other.createStatement()) {
            otherStatement.execute("PRAGMA busy_timeout = 0");
            AtomicBoolean committed = new AtomicBoolean();
            AtomicBoolean otherHoldsLock = new AtomicBoolean();
            DatabaseManager observed = new DatabaseManager(database) {
                @Override
                public Connection getConnection() throws SQLException {
                    Connection connection = super.getConnection();
                    ((SQLiteConnection) connection).addCommitListener(new SQLiteCommitListener() {
                        @Override
                        public void onCommit() {
                            committed.set(true);
                        }

                        @Override
                        public void onRollback() {
                        }
                    });
                    // Runs between SQLite instructions, so the other writer can get in before
                    // any statement the driver issues after the commit.
                    ProgressHandler.setHandler(connection, 1, new ProgressHandler() {
                        @Override
                        protected int progress() {
                            if (committed.get() && !otherHoldsLock.get()) {
                                try {
                                    otherStatement.execute("BEGIN IMMEDIATE");
                                    otherHoldsLock.set(true);
                                } catch (SQLException stillLocked) {
                                    // The commit has not released the lock yet.
                                }
                            }
                            return 0;
                        }
                    });
                    return connection;
                }
            };
            AppContext observedContext =
                    new AppContext(observed, new PasswordHasher(TestAppContext.TEST_PBKDF2_ITERATIONS));

            assertDoesNotThrow(() -> observedContext.getAccountService()
                    .deposit(user.userId(), checking.getId(), new BigDecimal("1.00"), null));

            assertTrue(otherHoldsLock.get(), "the other writer never got the lock, so nothing was tested");
            otherStatement.execute("ROLLBACK");
        }
        assertEquals(new BigDecimal("1.00"), balanceOf(checking));
        assertEquals(1, ledgerRows());
    }

    /** Opening an up-to-date database needs no write, so it must not depend on the write lock. */
    @Test
    void startupSucceedsWhileAnotherWriterHoldsTheWriteLock() throws SQLException {
        try (Connection other = openOtherConnection();
             Statement otherStatement = other.createStatement()) {
            otherStatement.execute("BEGIN IMMEDIATE");

            assertDoesNotThrow(() -> TestAppContext.create(database));

            otherStatement.execute("ROLLBACK");
        }
    }

    /** A transfer that fails on its last insert leaves no balance change or ledger row behind. */
    @Test
    void failedTransferRollsBackCompletely() throws SQLException {
        context.getAccountService().deposit(user.userId(), checking.getId(), new BigDecimal("10.00"), null);
        try (Connection other = openOtherConnection();
             Statement statement = other.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER reject_transfer_in BEFORE INSERT ON transactions
                    WHEN NEW.transaction_type = 'TRANSFER_IN'
                    BEGIN SELECT RAISE(ABORT, 'rejected by test'); END
                    """);
        }

        assertThrows(BankingOperationException.class, () -> context.getAccountService()
                .transfer(user.userId(), checking.getId(), savings.getId(), new BigDecimal("4.00"), null));

        assertEquals(new BigDecimal("10.00"), balanceOf(checking));
        assertEquals(new BigDecimal("0.00"), balanceOf(savings));
        assertEquals(1, ledgerRows());
    }

    @Test
    void runtimeExceptionInsideTransactionRollsBackCompletely() {
        IllegalStateException failure = new IllegalStateException("failed after writing");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> context.getDatabaseManager().executeInTransaction(connection -> {
                    context.getAccountRepository()
                            .updateBalance(connection, checking.getId(), new BigDecimal("99.00"));
                    throw failure;
                }));

        assertEquals(failure, thrown);
        assertEquals(List.of(), List.of(thrown.getSuppressed()));
        assertEquals(new BigDecimal("0.00"), balanceOf(checking));
    }

    /** A reader that outlasts the busy timeout makes COMMIT itself fail; nothing may be saved. */
    @Test
    void depositIsNotSavedWhenCommitFails() throws SQLException {
        try (Connection other = openOtherConnection();
             Statement otherStatement = other.createStatement()) {
            otherStatement.execute("BEGIN");
            try (ResultSet rows = otherStatement.executeQuery("SELECT COUNT(*) FROM accounts")) {
                rows.next();
            }

            assertThrows(BankingOperationException.class, () -> context.getAccountService()
                    .deposit(user.userId(), checking.getId(), new BigDecimal("1.00"), null));

            otherStatement.execute("ROLLBACK");
        }
        assertEquals(new BigDecimal("0.00"), balanceOf(checking));
        assertEquals(0, ledgerRows());
    }

    private Connection openOtherConnection() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + database.toAbsolutePath());
    }

    private BigDecimal balanceOf(Account account) {
        return context.getAccountService().getAccount(user.userId(), account.getId()).getBalance();
    }

    private int ledgerRows() throws SQLException {
        try (Connection connection = openOtherConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM transactions")) {
            rows.next();
            return rows.getInt(1);
        }
    }
}
