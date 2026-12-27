package com.dotran.oms.cart.infrastructure.scheduling;

import com.dotran.oms.cart.application.client.OrderCheckoutsClient.Answer;
import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase;
import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase.Result;
import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase;
import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase.Asked;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome.Rejected;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomes;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.MDC;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("The checkout job")
class CheckoutJobTest {

    private static final Asked PENDING = new Asked(Answer.PENDING, null);
    private static final Asked NONE = new Asked(Answer.NONE, null);

    private final FollowUpCheckoutsUseCase checkouts = mock(FollowUpCheckoutsUseCase.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CartMetrics metrics = new CartMetrics(registry);
    private final Clock clock = mock(Clock.class);
    private final Instant start = Instant.parse("2026-12-27T03:00:00Z");
    private final CheckoutJob job = new CheckoutJob(checkouts, new CheckoutOutcomes(mock(ApplyCheckoutOutcomeUseCase.class), metrics),
            metrics, clock);
    private final CheckoutKey key = new CheckoutKey(CustomerId.newCustomerId(), CartId.of(UUID.randomUUID()), 3);

    CheckoutJobTest() {
        when(clock.instant()).thenReturn(start);
        when(checkouts.nextToAsk()).thenReturn(Optional.of(key));
    }

    private double count(String name, String... tags) {
        return registry.counter(name, tags).count();
    }

    @Test
    @DisplayName("asks for one after the other, also after one that is still pending, until none is due; an outcome is counted as asked for")
    void untilNoneIsDue() {
        when(checkouts.nextToAsk()).thenReturn(Optional.of(key), Optional.of(key), Optional.of(key), Optional.empty());
        Asked expired = new Asked(Answer.decided(new Rejected(UUID.randomUUID(), List.of()), 1), Result.REJECTED);
        when(checkouts.ask(key)).thenReturn(PENDING, expired, PENDING);
        job.run();
        verify(checkouts, times(3)).ask(key);
        assertThat(count("cart.checkout.outcomes", "result", "REJECTED", "via", "ASKED")).isEqualTo(1);
        assertThat(count("cart.checkout.unknown.reasons", "what", "DETAIL")).isEqualTo(1);
    }

    @Test
    @DisplayName("ends the run at the first one without an answer")
    void orderServiceIsDown() {
        when(checkouts.ask(key)).thenReturn(PENDING, NONE);
        job.run();
        verify(checkouts, times(2)).ask(key);
        assertThat(count("cart.job.failures", "step", "ASK")).as("no fault of the job").isZero();
    }

    @Test
    @DisplayName("asks also when sending fails; each failure is counted and ends only its own step, and no message is logged")
    void independent(CapturedOutput output) {
        when(checkouts.sendAgain(any())).thenThrow(new IllegalStateException("ZQSECRET"));
        when(checkouts.ask(key)).thenReturn(PENDING).thenThrow(new IllegalStateException("ZQSECRET"));
        job.run();
        verify(checkouts, times(2)).ask(key);
        assertThat(count("cart.job.failures", "step", "SEND_AGAIN")).isEqualTo(1);
        assertThat(count("cart.job.failures", "step", "ASK")).isEqualTo(1);
        assertThat(output).contains("Checkouts SEND_AGAIN failed").contains("Checkouts ASK failed").doesNotContain("ZQSECRET");
    }

    @Test
    @DisplayName("starts no question 30 s after the first")
    void bounded() {
        when(checkouts.ask(key)).thenAnswer(call -> {
            Instant before = clock.instant();
            when(clock.instant()).thenReturn(before.plusSeconds(5));
            return PENDING;
        });
        job.run();
        verify(checkouts, times(6)).ask(key);
    }

    @Test
    @DisplayName("at shutdown the running question is the last one, and its answer still counts")
    void shutdown() {
        Asked expired = new Asked(Answer.decided(new Rejected(UUID.randomUUID(), List.of()), 0), Result.REJECTED);
        when(checkouts.ask(key)).thenAnswer(call -> {
            job.close();
            return expired;
        });
        job.run();
        verify(checkouts).ask(key);
        assertThat(count("cart.checkout.outcomes", "result", "REJECTED", "via", "ASKED")).isEqualTo(1);
        job.run();
        verify(checkouts, times(1)).nextToAsk();
    }

    @Test
    @DisplayName("each run has a requestId of its own, for both steps, and leaves none behind")
    void requestId() {
        Set<String> ids = new HashSet<>();
        when(checkouts.sendAgain(any())).thenAnswer(call -> {
            ids.add(MDC.get("requestId"));
            return 1;
        });
        when(checkouts.ask(key)).thenAnswer(call -> {
            assertThat(ids).contains(MDC.get("requestId"));
            return NONE;
        });
        job.run();
        job.run();
        assertThat(ids).hasSize(2).doesNotContainNull();
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    @DisplayName("anything but true switches it off, and the start says so")
    void switchedOff(CapturedOutput output) {
        ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(CheckoutJob.class, SchedulingConfig.class)
                .withPropertyValues("app.checkout.job.interval=PT1H")
                .withBean(FollowUpCheckoutsUseCase.class, () -> checkouts).withBean(CartMetrics.class, () -> metrics)
                .withBean(CheckoutOutcomes.class, () -> mock(CheckoutOutcomes.class)).withBean(Clock.class, () -> clock);
        runner.withPropertyValues("app.checkout.job.enabled=true").run(context -> assertThat(context).hasSingleBean(CheckoutJob.class));
        assertThat(output).doesNotContain("CHECKOUT_JOB_ENABLED");
        runner.withPropertyValues("app.checkout.job.enabled=yes").run(context -> assertThat(context).doesNotHaveBean(CheckoutJob.class));
        assertThat(output).contains("CHECKOUT_JOB_ENABLED is not true");
        verify(checkouts, never()).nextToAsk();
    }
}
