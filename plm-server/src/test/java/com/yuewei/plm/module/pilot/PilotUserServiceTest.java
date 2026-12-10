package com.yuewei.plm.module.pilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.common.security.CurrentUserContext;
import com.yuewei.plm.module.operationlog.entity.OperationLog;
import com.yuewei.plm.module.operationlog.repository.OperationLogRepository;
import com.yuewei.plm.module.operationlog.service.OperationLogCreateCommand;
import com.yuewei.plm.module.operationlog.service.OperationLogService;
import com.yuewei.plm.module.operationlog.service.impl.OperationLogServiceImpl;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.SmartTransactionObject;
import org.springframework.transaction.support.TransactionTemplate;

/** Real Spring transaction boundaries with mocked persistence, no local/production database. */
class PilotUserServiceTest {
    @AfterEach void clearContext() { CurrentUserContext.clear(); }

    @Test
    void accountCreationAuditsTheResolvedActorAndRollsBackIfRequiredLogFails() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
            .thenAnswer(call -> ((String) call.getArgument(0)).contains("returning") ? 5L : 0L);
        var serverActor = new CurrentUser(9L, "real-admin", "真实管理员", true);
        var encoder = mock(PasswordEncoder.class);
        when(encoder.encode(anyString())).thenReturn("encoded-password-for-test");
        var repository = mock(OperationLogRepository.class);
        List<OperationLog> written = new ArrayList<>();
        when(repository.insert(any(OperationLog.class))).thenAnswer(call -> {
            OperationLog log = call.getArgument(0); log.setLogId(21L); written.add(log); return 1;
        });
        var transactions = new RecordingTransactions();
        OperationLogService logs = proxy(new OperationLogServiceImpl(repository), transactions, OperationLogService.class);
        PilotUserService users = proxy(new PilotUserService(jdbc, new ObjectMapper(), encoder, logs), transactions, PilotUserService.class);
        var transaction = new TransactionTemplate(transactions);
        CurrentUserContext.set(new CurrentUser(123L, "forged-admin", "不可信显示名", false));
        var input = new RolePermission.AccountInput("newman", " New Man ", " 工程 ", "active",
            " after-ding ", "changed-password-for-test", null, "internal");

        assertThatThrownBy(() -> logs.logRequired(OperationLogCreateCommand.builder().build(), serverActor))
            .isInstanceOf(IllegalTransactionStateException.class);
        Long userId = transaction.execute(status -> users.createManagedAccount(input, "internal", null, serverActor));
        assertThat(userId).isEqualTo(5L);
        assertThat(transactions.commits).isEqualTo(1); assertThat(transactions.rollbacks).isZero();
        assertThat(written).hasSize(1);
        OperationLog audit = written.get(0);
        assertThat(audit.getOperatorUserId()).isEqualTo(9L);
        assertThat(audit.getOperatorUserName()).isEqualTo("真实管理员");
        assertThat(audit.getAction()).isEqualTo("PERMISSION_ACCOUNT_CREATE");
        var detail = new ObjectMapper().readTree(audit.getDetailJson());
        assertThat(detail.path("accountType").textValue()).isEqualTo("internal");
        assertThat(detail.path("dingtalkUserId").textValue()).isEqualTo("after-ding");
        assertThat(detail.path("displayName").textValue()).isEqualTo("New Man");
        assertThat(audit.getDetailJson()).doesNotContain("changed-password-for-test", "encoded-password-for-test", "forged-admin");

        when(repository.insert(any(OperationLog.class))).thenThrow(new IllegalStateException("audit unavailable"));
        assertThatThrownBy(() -> transaction.execute(status -> users.createManagedAccount(input, "internal", null, serverActor)))
            .isInstanceOf(IllegalStateException.class).hasMessage("audit unavailable");
        assertThat(transactions.commits).isEqualTo(1); assertThat(transactions.rollbacks).isEqualTo(1);
    }

    @SuppressWarnings("deprecation")
    private <T> T proxy(Object target, RecordingTransactions transactions, Class<T> type) {
        var proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(!type.isInterface());
        proxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        return type.cast(proxy.getProxy());
    }

    private static final class RecordingTransactions extends AbstractPlatformTransactionManager {
        private final State state = new State(); int commits; int rollbacks;
        @Override protected Object doGetTransaction() { return state; }
        @Override protected boolean isExistingTransaction(Object transaction) { return ((State) transaction).active; }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { state.active = true; state.rollbackOnly = false; }
        @Override protected void doCommit(DefaultTransactionStatus status) { commits++; }
        @Override protected void doRollback(DefaultTransactionStatus status) { rollbacks++; }
        @Override protected void doSetRollbackOnly(DefaultTransactionStatus status) { state.rollbackOnly = true; }
        @Override protected void doCleanupAfterCompletion(Object transaction) { state.active = false; }
        private static final class State implements SmartTransactionObject {
            boolean active; boolean rollbackOnly;
            @Override public boolean isRollbackOnly() { return rollbackOnly; }
            @Override public void flush() {}
        }
    }
}
