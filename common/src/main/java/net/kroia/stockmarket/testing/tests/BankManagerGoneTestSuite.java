package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.BankSystemAPI;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.util.MultiServerUtils;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.lang.reflect.Proxy;

/**
 * SM-509: BankSystem nulls its server bank manager at server stop. The null-safe helpers must then
 * report "no bank manager / not a slave" instead of throwing an NPE.
 */
public class BankManagerGoneTestSuite extends TestSuite {
    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.USER;
    }

    @Override
    public boolean needsGame() {
        return false; // pure logic, runs offline
    }

    @Override
    public void registerTests() {
        addTest("no_bank_manager_is_not_slave_and_unavailable", this::noBankManager);
    }

    private TestResult noBankManager() {
        // API whose getServerBankManager() returns null, as after BankSystem's server stop
        BankSystemAPI gone = (BankSystemAPI) Proxy.newProxyInstance(BankSystemAPI.class.getClassLoader(),
                new Class<?>[]{BankSystemAPI.class}, (proxy, method, args) -> null);
        TestResult r = assertFalse("available with null manager", MultiServerUtils.isBankManagerAvailable(gone));
        if (!r.passed()) return r;
        r = assertFalse("slave with null manager", MultiServerUtils.isSlave(gone));
        if (!r.passed()) return r;
        r = assertFalse("available with null api", MultiServerUtils.isBankManagerAvailable(null));
        if (!r.passed()) return r;
        return assertFalse("slave with null api", MultiServerUtils.isSlave(null));
    }
}
