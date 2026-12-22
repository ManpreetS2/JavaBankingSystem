package com.manpreet.bank.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.manpreet.bank.AppContext;
import com.manpreet.bank.model.Account;
import com.manpreet.bank.model.Transaction;
import com.manpreet.bank.repository.AccountRepository;
import com.manpreet.bank.repository.TransactionRepository;
import com.manpreet.bank.session.UserSession;
import com.manpreet.bank.support.TestAppContext;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TransactionExportConcurrentWriteTest {

    @TempDir
    Path tempDir;

    /** A deposit made elsewhere between two export pages must not make a row appear twice. */
    @Test
    void depositDuringExportDoesNotDuplicateRows() {
        AppContext context = TestAppContext.create(tempDir.resolve("bank.db"));
        UserSession user = context.getAuthService()
                .register("Ada", "Lovelace", "ada@example.com", "ada", "correct-horse-battery");
        Account checking = context.getAccountService().getAccountsForUser(user.userId()).getFirst();
        int existing = TransactionExportService.EXPORT_PAGE_SIZE + 1;
        for (int i = 0; i < existing; i++) {
            context.getAccountService()
                    .deposit(user.userId(), checking.getId(), new BigDecimal("1.00"), "Deposit " + i);
        }

        AccountRepository accounts = new AccountRepository(context.getDatabaseManager());
        TransactionService depositsAfterFirstPage = new TransactionService(
                accounts, new TransactionRepository(context.getDatabaseManager())) {
            @Override
            public List<Transaction> search(long userId, TransactionFilter filter) {
                List<Transaction> page = super.search(userId, filter);
                if (filter.offset() == 0) {
                    context.getAccountService()
                            .deposit(userId, checking.getId(), new BigDecimal("1.00"), "Arrived mid-export");
                }
                return page;
            }
        };

        List<String> rows = new TransactionExportService(depositsAfterFirstPage, accounts)
                .exportCsv(user.userId(), TransactionFilter.recent(TransactionExportService.EXPORT_PAGE_SIZE))
                .lines()
                .skip(1)
                .toList();

        assertEquals(rows.stream().distinct().count(), rows.size(), "exported rows must be unique");
        assertEquals(existing, rows.size());
    }
}
