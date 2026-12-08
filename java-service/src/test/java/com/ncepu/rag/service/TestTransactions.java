package com.ncepu.rag.service;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 单元测试用的无操作事务模板。
 *
 * <p>{@code ChatService} 的短事务在单测里不需要真实事务管理器；这里只让
 * {@code executeWithoutResult} 顺序执行回调（异常照常抛出），从而保留
 * “异常 → 回滚 → 重查”的控制流，又不必启动 Spring 上下文。
 */
final class TestTransactions {

    private TestTransactions() {
    }

    static TransactionTemplate template() {
        PlatformTransactionManager manager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                // no-op
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                // no-op
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                // no-op
            }
        };
        return new TransactionTemplate(manager);
    }
}
