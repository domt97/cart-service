package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.repository.HousekeepingRepository;
import com.dotran.oms.cart.application.usecase.HousekeepingUseCase.Step;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Housekeeping in batches")
class HousekeepingServiceTest {

    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final HousekeepingRepository repository = mock(HousekeepingRepository.class);
    private final HousekeepingService service = new HousekeepingService(new CartTransactions(manager), repository);

    HousekeepingServiceTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    @Test
    @DisplayName("goes on while a batch is full, each in its own transaction")
    void untilNotFull() {
        when(repository.closeOverdueCarts(500)).thenReturn(500, 500, 7);
        assertThat(service.run(Step.CLOSE_OVERDUE_CARTS, () -> false)).isEqualTo(1007);
        verify(manager, times(3)).commit(any());
        when(repository.deleteClosedCarts(100)).thenReturn(99);
        assertThat(service.run(Step.DELETE_CLOSED_CARTS, () -> false)).isEqualTo(99);
    }

    @Test
    @DisplayName("stops after 20 full batches; the next run goes on")
    void bounded() {
        when(repository.deleteAddKeys(500)).thenReturn(500);
        assertThat(service.run(Step.DELETE_ADD_KEYS, () -> false)).isEqualTo(10_000);
        verify(repository, times(20)).deleteAddKeys(500);
    }

    @Test
    @DisplayName("starts no batch once the service shuts down")
    void stops() {
        AtomicBoolean closing = new AtomicBoolean();
        when(repository.closeOverdueCarts(500)).thenAnswer(call -> {
            closing.set(true);
            return 500;
        });
        assertThat(service.run(Step.CLOSE_OVERDUE_CARTS, closing::get)).isEqualTo(500);
        assertThat(service.run(Step.DELETE_ADD_KEYS, closing::get)).isZero();
        verify(repository, never()).deleteAddKeys(500);
    }
}
