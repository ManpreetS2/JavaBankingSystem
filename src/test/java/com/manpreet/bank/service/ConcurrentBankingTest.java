package com.manpreet.bank.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.manpreet.bank.AppContext;
import com.manpreet.bank.model.Account;
import com.manpreet.bank.session.UserSession;
import com.manpreet.bank.support.TestAppContext;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConcurrentBankingTest {

    private static final int DEPOSITS_PER_INSTANCE = 50;

    @TempDir
    Path tempDir;

    /** Two app instances on one database file must wait for each other rather than reject a deposit. */
    @Test
    void depositsFromTwoInstancesAllSucceed() throws InterruptedException {
        Path database = tempDir.resolve("bank.db");
        AppContext first = TestAppContext.create(database);
        AppContext second = TestAppContext.create(database);
        UserSession user = first.getAuthService()
                .register("Ada", "Lovelace", "ada@example.com", "ada", "correct-horse-battery");
        Account checking = first.getAccountService().getAccountsForUser(user.userId()).getFirst();

        Queue<Throwable> failures = new ConcurrentLinkedQueue<>();
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> instances = List.of(first, second).stream()
                .map(context -> new Thread(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        failures.add(e);
                        return;
                    }
                    for (int i = 0; i < DEPOSITS_PER_INSTANCE; i++) {
                        try {
                            context.getAccountService()
                                    .deposit(user.userId(), checking.getId(), new BigDecimal("1.00"), null);
                        } catch (RuntimeException e) {
                            failures.add(e);
                        }
                    }
                }))
                .toList();
        instances.forEach(Thread::start);
        start.countDown();
        for (Thread instance : instances) {
            instance.join(TimeUnit.MINUTES.toMillis(2));
        }

        BigDecimal balance = first.getAccountService().getAccount(user.userId(), checking.getId()).getBalance();
        assertEquals(List.of(), List.copyOf(failures).stream()
                        .map(failure -> failure.getMessage() + " / " + failure.getCause())
                        .toList(),
                "rejected deposits; final balance " + balance);
        assertEquals(new BigDecimal("100.00"), balance);
    }
}
