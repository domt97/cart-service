package com.dotran.oms.cart.infrastructure.scheduling;

import com.dotran.oms.cart.application.repository.HousekeepingRepository;
import com.dotran.oms.cart.application.usecase.HousekeepingUseCase;
import com.dotran.oms.cart.application.usecase.HousekeepingUseCase.Step;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("The jobs and the gauge that watches them")
class HousekeepingJobTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CartMetrics metrics = new CartMetrics(registry);

    @Test
    @DisplayName("a step that fails is counted and does not stop the next ones")
    void independentSteps() {
        HousekeepingUseCase housekeeping = mock(HousekeepingUseCase.class);
        when(housekeeping.run(any(), any())).thenThrow(new IllegalStateException("broken"));
        new HousekeepingJob(housekeeping, metrics).run();
        for (Step step : Step.values()) {
            verify(housekeeping).run(eq(step), any());
            assertThat(registry.counter("cart.job.failures", "step", step.name()).count()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("the gauge is unknown before the first read and after a failed one, never 0")
    void gauge() {
        HousekeepingRepository repository = mock(HousekeepingRepository.class);
        when(repository.oldestOverdueSeconds()).thenReturn(7200.0).thenThrow(new IllegalStateException("broken"));
        OldestOverdueGauge gauge = new OldestOverdueGauge(repository, metrics);
        assertThat(value()).isNaN();
        gauge.read();
        assertThat(value()).isEqualTo(7200);
        gauge.read();
        assertThat(value()).isNaN();
    }

    private double value() {
        return registry.get("cart.overdue.oldest.seconds").gauge().value();
    }

    @Test
    @DisplayName("enabled=false switches the jobs off, and only them")
    void switchedOff() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(HousekeepingJob.class, OldestOverdueGauge.class)
                .withBean(CartMetrics.class, () -> metrics)
                .withBean(HousekeepingUseCase.class, () -> mock(HousekeepingUseCase.class))
                .withBean(HousekeepingRepository.class, () -> mock(HousekeepingRepository.class));
        runner.withPropertyValues("app.housekeeping.enabled=true").run(context ->
                assertThat(context).hasSingleBean(HousekeepingJob.class));
        runner.withPropertyValues("app.housekeeping.enabled=false").run(context ->
                assertThat(context).doesNotHaveBean(HousekeepingJob.class).hasSingleBean(OldestOverdueGauge.class));
    }

    @Test
    @DisplayName("both run on schedule: the gauge is read while a step hangs, and the step hears of the shutdown")
    void scheduled() throws Exception {
        HousekeepingUseCase housekeeping = mock(HousekeepingUseCase.class);
        HousekeepingRepository repository = mock(HousekeepingRepository.class);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch read = new CountDownLatch(3);
        CountDownLatch stopped = new CountDownLatch(1);
        when(housekeeping.run(any(), any())).thenAnswer(call -> {
            started.countDown();
            BooleanSupplier stop = call.getArgument(1);
            while (!stop.getAsBoolean()) {
                Thread.sleep(10);
            }
            stopped.countDown();
            return 0;
        });
        when(repository.oldestOverdueSeconds()).thenAnswer(call -> {
            if (started.getCount() == 0) {
                read.countDown();
            }
            return 7200.0;
        });
        new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
                .withUserConfiguration(SchedulingConfig.class, HousekeepingJob.class, OldestOverdueGauge.class)
                .withBean(CartMetrics.class, () -> metrics)
                .withBean(HousekeepingUseCase.class, () -> housekeeping)
                .withBean(HousekeepingRepository.class, () -> repository)
                .withPropertyValues("app.housekeeping.interval=PT0.02S", "app.housekeeping.gauge-interval=PT0.02S")
                .run(context -> {
                    assertThat(started.await(5, TimeUnit.SECONDS)).as("the job runs").isTrue();
                    assertThat(read.await(5, TimeUnit.SECONDS)).as("the gauge is read meanwhile").isTrue();
                    assertThat(value()).isEqualTo(7200);
                });
        assertThat(stopped.await(5, TimeUnit.SECONDS)).isTrue();
    }
}
