package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.dto.StoredCheckout;
import com.dotran.oms.cart.application.dto.StoredCheckout.Status;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase.Result;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.cart.domain.model.PlacedOrder;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.StoreId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Applying an outcome")
class ApplyCheckoutOutcomeServiceTest {

    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final CheckoutRepository checkouts = mock(CheckoutRepository.class);
    private final ApplyCheckoutOutcomeService service = new ApplyCheckoutOutcomeService(new CartTransactions(manager), checkouts);

    private final CheckoutKey key = new CheckoutKey(CustomerId.of(UUID.randomUUID()), CartId.of(UUID.randomUUID()), 3);
    private final UUID checkoutId = UUID.randomUUID();
    private final CheckoutOutcome placed = new CheckoutOutcome.Placed(checkoutId, List.of(new PlacedOrder(
            OrderId.of(UUID.randomUUID()), MerchantId.of(UUID.randomUUID()), StoreId.of(UUID.randomUUID()), "A-1")));
    private final CheckoutOutcome rejected = new CheckoutOutcome.Rejected(checkoutId, List.of());

    ApplyCheckoutOutcomeServiceTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    private void stored(Status status, UUID id) {
        when(checkouts.find(key)).thenReturn(Optional.of(new StoredCheckout(status, id)));
    }

    @Test
    @DisplayName("what was applied before is a duplicate only when it is the same outcome of the same checkout")
    void before() {
        assertThat(service.apply(key, placed)).isEqualTo(Result.UNKNOWN);
        stored(Status.PLACED, checkoutId);
        assertThat(service.apply(key, placed)).isEqualTo(Result.DUPLICATE);
        assertThat(service.apply(key, rejected)).isEqualTo(Result.CONTRADICTION);
        stored(Status.REJECTED, checkoutId);
        assertThat(service.apply(key, rejected)).isEqualTo(Result.DUPLICATE);
        assertThat(service.apply(key, placed)).isEqualTo(Result.CONTRADICTION);
        stored(Status.REJECTED, UUID.randomUUID());
        assertThat(service.apply(key, rejected)).isEqualTo(Result.CONTRADICTION);
        verify(checkouts, never()).decide(any(), any());
    }

    @Test
    @DisplayName("a cart and a checkout that disagree fail, and nothing is committed")
    void disagree() {
        when(checkouts.reopen(key)).thenReturn(true);
        assertThatThrownBy(() -> service.apply(key, rejected)).isInstanceOf(IllegalStateException.class);
        when(checkouts.reopen(key)).thenReturn(false);
        stored(Status.PLACING, null);
        assertThatThrownBy(() -> service.apply(key, rejected)).isInstanceOf(IllegalStateException.class);
        verify(manager, never()).commit(any());
    }
}
