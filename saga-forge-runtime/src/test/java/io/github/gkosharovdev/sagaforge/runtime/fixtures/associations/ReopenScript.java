package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.failure.FinalFailure;
import io.github.gkosharovdev.sagaforge.core.failure.TransientFailure;
import java.util.ArrayDeque;
import java.util.Deque;

/** What the next runs of {@link ReopenSaga}'s steps do besides their normal work. */
public final class ReopenScript {

  /** A failure the runtime retries. */
  public static final class Flaky extends RuntimeException implements TransientFailure {

    public Flaky() {
      super("flaky");
    }
  }

  /** A failure the runtime gives up on at once. */
  public static final class Refused extends RuntimeException implements FinalFailure {

    public Refused() {
      super("refused");
    }
  }

  private final Deque<RuntimeException> startFailures = new ArrayDeque<>();
  private final Deque<Runnable> beforeStartFailures = new ArrayDeque<>();
  private final Deque<RuntimeException> claimFailures = new ArrayDeque<>();
  private String secondChangeRequestId;
  private boolean associateInCompensation;
  private String[] onceAssociation;

  /** The next start attempt throws {@code failure} after associating. */
  public ReopenScript failStart(RuntimeException failure) {
    return failStart(failure, () -> {});
  }

  /** As {@link #failStart(RuntimeException)}, running {@code beforeThrowing} first. */
  public ReopenScript failStart(RuntimeException failure, Runnable beforeThrowing) {
    startFailures.add(failure);
    beforeStartFailures.add(beforeThrowing);
    return this;
  }

  /** The next claim step attempt throws {@code failure} after associating. */
  public ReopenScript failClaim(RuntimeException failure) {
    claimFailures.add(failure);
    return this;
  }

  /** The start step also associates {@code changeRequestId} with {@code value}. */
  public ReopenScript associateAgain(String value) {
    secondChangeRequestId = value;
    return this;
  }

  /** Only the next start attempt also associates {@code property} with {@code value}. */
  public ReopenScript associateOnce(String property, String value) {
    onceAssociation = new String[] {property, value};
    return this;
  }

  /** The compensation calls {@code associateWith}. */
  public ReopenScript associateInCompensation() {
    associateInCompensation = true;
    return this;
  }

  void afterStartAssociation() {
    RuntimeException failure = startFailures.poll();
    if (failure != null) {
      beforeStartFailures.remove().run();
      throw failure;
    }
  }

  void afterClaimAssociation() {
    RuntimeException failure = claimFailures.poll();
    if (failure != null) {
      throw failure;
    }
  }

  String[] takeOnceAssociation() {
    String[] taken = onceAssociation;
    onceAssociation = null;
    return taken;
  }

  String secondChangeRequestId() {
    return secondChangeRequestId;
  }

  boolean associatesInCompensation() {
    return associateInCompensation;
  }
}
