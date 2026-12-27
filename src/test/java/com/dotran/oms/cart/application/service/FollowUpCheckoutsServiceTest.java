package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.client.OrderCheckoutsClient;
import com.dotran.oms.cart.application.client.OrderCheckoutsClient.Answer;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase;
import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase.Result;
import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase.Asked;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome.Rejected;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("Following up the checkouts")
class FollowUpCheckoutsServiceTest {

    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final CheckoutRepository checkouts = mock(CheckoutRepository.class);
    private final OrderCheckoutsClient orders = mock(OrderCheckoutsClient.class);
    private final ApplyCheckoutOutcomeUseCase outcomes = mock(ApplyCheckoutOutcomeUseCase.class);
    private final FollowUpCheckoutsService service =
            new FollowUpCheckoutsService(new CartTransactions(manager), checkouts, orders, outcomes);
    private final CheckoutKey key = new CheckoutKey(CustomerId.newCustomerId(), CartId.of(UUID.randomUUID()), 3);

    FollowUpCheckoutsServiceTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    @Test
    @DisplayName("sends while a batch is full, each in its own transaction, 20 at most, none once the service shuts down")
    void batches() {
        when(checkouts.sendDue(50)).thenReturn(50, 50, 7);
        assertThat(service.sendAgain(() -> false)).isEqualTo(107);
        verify(manager, times(3)).commit(any());

        when(checkouts.sendDue(50)).thenReturn(50);
        assertThat(service.sendAgain(() -> false)).isEqualTo(1000);

        AtomicBoolean closing = new AtomicBoolean();
        when(checkouts.sendDue(50)).thenAnswer(call -> {
            closing.set(true);
            return 50;
        });
        assertThat(service.sendAgain(closing::get)).isEqualTo(50);
        assertThat(service.sendAgain(closing::get)).isZero();
    }

    @Test
    @DisplayName("applies only a final outcome, after a call of 5 s at most that runs in no transaction")
    void asks() {
        Rejected expired = new Rejected(UUID.randomUUID(), List.of());
        when(orders.expire(key, Duration.ofSeconds(5))).thenReturn(Answer.PENDING, Answer.NONE, Answer.decided(expired, 2));
        assertThat(service.ask(key)).isEqualTo(new Asked(Answer.PENDING, null));
        assertThat(service.ask(key)).isEqualTo(new Asked(Answer.NONE, null));
        verify(outcomes, never()).apply(any(), any());

        when(outcomes.apply(key, expired)).thenReturn(Result.DUPLICATE);
        assertThat(service.ask(key)).isEqualTo(new Asked(Answer.decided(expired, 2), Result.DUPLICATE));
        verifyNoInteractions(manager);
    }
}
