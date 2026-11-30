# Contract: `SagaRuntimeCustomizer`

**Module**: `saga-forge-spring-boot-starter` | **Package**: `io.github.gkosharovdev.sagaforge.spring.runtime` |
**Spec**: FR-014, FR-015 (research R8, R11)

```java
@FunctionalInterface
public interface SagaRuntimeCustomizer {
  void customize(SagaRuntime.Builder builder);
}
```

- **When it runs.** `SagaRuntimeConfiguration` applies every `SagaRuntimeCustomizer` bean, in `@Order`/`Ordered`
  order, after it has set storage, transactions, delivery, host SPIs, telemetry, metadata and properties, and before
  `build()`.
- **What it may do.** A customizer may override any builder setting. The startup checks that `build()` and `start()`
  run still apply to the result.
- **Failures.** A customizer that throws fails startup. The exception reaches the starter's
  `SagaRuntimeStartupFailureAnalyzer` unchanged, or the configuration analyzer when it is a
  `SagaForgeConfigurationException`.
- **No customizer.** Nothing changes. Every existing starter test passes as before.
- **Documentation.** The starter README documents the customizer under "Overrides", next to `EventReceiverCustomizer`.
