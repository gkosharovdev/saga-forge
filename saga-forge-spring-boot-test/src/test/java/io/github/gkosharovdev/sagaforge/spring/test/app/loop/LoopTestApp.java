package io.github.gkosharovdev.sagaforge.spring.test.app.loop;

import io.github.gkosharovdev.sagaforge.core.annotation.Aggregate;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;
import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.event.DomainEvents;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.stereotype.Service;

/**
 * Sagas that keep triggering each other ({@code specs/020-spring-context-tests} FR-013): every
 * {@code Ping} starts a saga that sends {@code Bounce} through the outbox, whose handler records
 * the next {@code Ping}.
 */
@SpringBootApplication
public class LoopTestApp {

  @Aggregate
  public static final class Ball {
    @AggregateIdentifier private String ballId;
  }

  @DomainEvent(aggregate = Ball.class)
  public record Ping(@AggregateIdentifier String ballId) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  public record Bounce(String ballId) {}

  @Saga
  public static class PingSaga {

    @SagaId private String sagaId;
    private CommandGateway commandGateway;

    @StartSaga
    @EndSaga
    @SagaStep(associationProperty = "ballId")
    public void ping(Ping event) {
      commandGateway.send(new Bounce(event.ballId()));
    }
  }

  @Service
  public static class Bouncer {

    @CommandHandler
    public void bounce(Bounce command) {
      DomainEvents.record(new Ping(command.ballId() + "+"));
    }
  }
}
