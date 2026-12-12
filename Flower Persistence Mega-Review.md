The refactor moves store and checkpoint selection into Flower DI. I’ll compare it with the previous factory wiring and trace what happens on startup, resume, and failed saves.

## Overall assessment

**I like the architectural direction, and I would keep the refactoring.** The new design is substantially closer to what I think PersistentFlower should be: a composition of standard Flower features rather than a specialized execution engine.

In particular, replacing `PersistenceRuntime` and its custom EventProfile state factory with a proper Dependency Injection profile is the right decision.

There are still some correctness gaps, though, particularly around initialization-time validation, checkpoint configuration, and eventual resume support. Most of those predate this refactoring rather than being introduced by it.

I reviewed the working-tree changes in `flower-persistence` against the previous implementation, as well as the relevant Flower core mechanisms. This is a static review; I couldn't run the test suite because Java and Gradle aren't available in the current environment.

| Area | Assessment |
|---|---|
| Architectural direction | Excellent |
| Use of EventProfiles | Excellent |
| Use of Dependency Injection | Very good |
| Separation from Flower core | Excellent |
| Correctness of the DI refactoring | Good |
| Initialization-time validation | Incomplete |
| Persistence and resume integration | Incomplete |
| Backward compatibility | Breaking API change |
| Practicality | Good, with some improvements |

## 1. Architecture: what you've achieved

The current architecture is essentially:

```text
PersistentFlower
│
├── FlowerEngine                          Standard Flower
│   │
│   ├── Dependency Injection
│   │   └── PersistenceDependencies
│   │       ├── FlowStore
│   │       └── Set<Checkpoint>
│   │
│   ├── EventProfiles
│   │   └── PersistenceProfile
│   │       ├── BEFORE_FLOW
│   │       ├── BEFORE_STEP
│   │       ├── BEFORE_STEP_ITERATION
│   │       ├── AFTER_TRANSIT
│   │       ├── AFTER_STEP_ITERATION
│   │       ├── AFTER_STEP
│   │       ├── AFTER_FLOW
│   │       └── FLOW_EXCEPTION
│   │
│   └── FlowResumer                       Standard Flower
│
└── Persistence annotation validation     Persistence-specific
                                          (planned)
```

This is a very good separation of responsibilities.

The important architectural distinction is that **persistence-specific logic is not inherently a problem. Persistence-specific execution semantics inside Flower core would be a problem.**

You will inevitably need persistence-specific code for:

- Mapping persistent fields.
- Serialization and deserialization.
- Storage version management.
- Checkpoint construction.
- Storage failure semantics.
- Restoring saved records.
- Validating persistence annotations.

But none of those require Flower's execution engine to know that persistence exists.

The current architecture demonstrates that quite well.

### A useful architectural litmus test

An application should be able to assemble the persistence functionality manually:

```java
Flower flower = new Flower();

flower.registerDependencyInjectionProfile(
    PersistenceDependencies.class,
    new PersistenceDependencies(
        store,
        PersistentFlower.DEFAULT_CHECKPOINTS));

flower.registerEventProfile(PersistenceProfile.class, true);

flower.registerFlow(MyPersistentFlow.class);
flower.initialize();
```

And, excluding the additional persistence validation and future convenience APIs, obtain the same execution behavior as with `PersistentFlower`.

**Your current implementation passes this test by construction.**

That is probably the strongest indication that the architecture is moving in the right direction.

---

## 2. Dependency Injection refactoring

### Previous design

```java
PersistenceRuntime runtime =
    new PersistenceRuntime(store, checkpoints);

engine.registerEventProfile(
    PersistenceProfile.class,
    true,
    () -> new PersistenceProfile(runtime));
```

With:

```java
@State final PersistenceRuntime runtime;
```

This wasn't technically wrong. The EventProfile state factory is a legitimate Flower feature.

But it was effectively being used as a second mechanism for dependency injection.

### Current design

```java
engine.registerDependencyInjectionProfile(
    PersistenceDependencies.class, dependencies);

engine.registerEventProfile(
    PersistenceProfile.class, true);
```

With:

```java
@EventProfileContainer(name = PersistenceProfile.NAME)
@Inject(PersistenceDependencies.class)
@DisableDefaultDependencyInjection(all = true)
public final class PersistenceProfile {

  @State(init = Init.INJECTED)
  FlowStore flowStore;

  @State(init = Init.INJECTED)
  Set<Checkpoint> checkpoints;

  @State final AtomicLong storeVersion = new AtomicLong();

  @State final AtomicBoolean notSavable = new AtomicBoolean();
}
```

This is better.

### What I particularly like

**A. The dependencies profile is not a default DI profile.**

This is important. Persistence infrastructure should not pollute the dependency namespace of every application Flow and EventProfile.

An application Flow that needs access to the store explicitly opts into it:

```java
@Inject(PersistenceDependencies.class)
```

That is exactly how I would want this feature to work.

**B. PersistenceProfile disables application default dependencies.**

```java
@DisableDefaultDependencyInjection(all = true)
```

Excellent decision.

A library-supplied EventProfile should not accidentally depend on the application's DI configuration. An application may independently define a `flowStore` or `checkpoints` dependency.

The added test in `PersistentFlowerTest` specifically exercises this collision scenario.

**C. Registration order is correct.**

Flower resolves DI bindings at registration time, not initialization time. Registering the DI profile before the EventProfile is therefore necessary.

I checked this against `FlowConfigurationRepo.registerDependencyInjectionProfile()` and `registerEventProfileContainer()`.

**D. The removal of `isInitialized()` is an improvement.**

The previous implementation inferred initialization state by calling `getFlowTypes()` and catching `IllegalStateException`.

That was somewhat brittle.

The new implementation relies on the existing contractual guarantee that DI registration is forbidden after initialization. This is preferable to independently probing engine state.

**E. Per-engine and per-execution state are separated correctly.**

| Data | Lifetime | Mechanism |
|---|---|---|
| `FlowStore` | Engine | DI |
| `checkpoints` | Engine | DI |
| `storeVersion` | Flow execution | EventProfile state |
| `notSavable` | Flow execution | EventProfile state |

I would retain this separation.

---

## 3. Bugs, regressions and correctness risks

### 🟠 HIGH — Persistent Flows can silently execute without persistence

**Location:** `PersistentFlower.java:161–163`

The current implementation is:

```java
@Override
public void initialize() {
  engine.initialize();
}
```

There is no persistence validation yet.

Consider:

```java
@Persistent
@FlowType(firstStep = "first")
@DisableDefaultEventProfiles(all = true)
class ImportantOrderFlow {
  // ...
}
```

This is a perfectly legitimate Flower configuration.

However, `PersistenceProfile` is a default EventProfile. Consequently, this Flow will execute without saving anything.

There will be:

- No initialization error.
- No runtime persistence error.
- No checkpoint.
- No indication that the persistence guarantee has been lost.

For a persistence library, this is arguably the most dangerous remaining behavior: the application appears to work normally.

This is **not a new regression**, but it is the most important outstanding part of the proposed architecture.

#### Recommendation

Implement the planned validation using Flower's effective configuration:

```java
@Override
public void initialize() {
  engine.initialize();

  for (Class<?> flowType : engine.getFlowTypes()) {
    validatePersistence(flowType);
  }
}
```

The effective attachment check should use:

```java
engine.getEventProfiles(flowType)
    .contains(PersistenceProfile.class)
```

Do not reconstruct Flower's EventProfile resolution rules by independently inspecting annotations.

Also, skip the attachment requirement for abstract Flows. Flower deliberately gives them no EventProfiles.

I agree with the documented proposal:

```java
MissingPersistenceProfile.FAIL
MissingPersistenceProfile.WARN
```

With `FAIL` as the default.

---

### 🟠 HIGH — Invalid persistence annotations currently fail during execution

**Locations:**

- `PersistentStateMapping.java:77–79`
- `PersistenceProfile.java:222–265`

The mapping is currently constructed lazily:

```java
flowMapping = PersistentStateMapping.of(flow.flowType());
```

And that happens as part of saving a checkpoint.

For example:

```java
@Persistent
@FlowType(firstStep = "first")
class InvalidFlow {

  @State(init = Init.INJECTED)
  @Persist
  FlowStore flowStore;
}
```

The mapping correctly rejects this configuration.

However, the rejection happens when persistence first attempts to save the Flow.

Depending on configured checkpoints, application code may have already performed external side effects before the configuration error is detected.

The existing test:

```java
invalidFlowAnnotationsFailTheFlowAndMarkItFailed()
```

actually documents this current behavior.

I would distinguish two categories:

| Error | When it should be detected |
|---|---|
| Invalid `@Persistent` declaration | Initialization |
| Invalid `@Persist` field | Initialization |
| Persisting an injected dependency | Initialization |
| Missing persistence EventProfile | Initialization |
| Invalid custom serializer configuration detectable statically | Initialization |
| Actual field value cannot be serialized | Runtime |
| Store unavailable | Runtime |

The first group should never become failed business Flow executions.

#### Recommendation

Reuse `PersistentStateMapping.of()` during initialization. Do not create an independent annotation validation implementation.

You already have most of the relevant validation logic there.

The additional checks should primarily cover:

- Stray `@Persist` annotations on nonpersistent types.
- Effective EventProfile attachment.
- Persistent EventProfile mappings.
- Any cross-type consistency constraints.

One subtlety: `PersistentStateMapping.create()` immediately returns `null` for a nonpersistent type, so calling `of()` alone will not detect every stray `@Persist`.

Another subtlety: account for intentionally referenced fields of nonpersistent base classes, which the mapping implementation already supports.

---

### 🟠 HIGH — Custom checkpoint sets can leave completed Flows looking resumable

**Location:** `PersistenceProfile.java:219–221`

```java
if (!checkpoints.contains(at)) {
  return CompletableFuture.completedFuture(null);
}
```

This applies to *every* checkpoint, including `AFTER_FLOW` and `FLOW_EXCEPTION`.

Consider:

```java
new PersistentFlower(
    flower,
    store,
    EnumSet.of(Checkpoint.AFTER_STEP_ITERATION));
```

A Flow executes:

```text
Step 1
  ↓
AFTER_STEP_ITERATION → saved
  ↓
Step 2
  ↓
AFTER_STEP_ITERATION → saved
  ↓
AFTER_FLOW → not saved
```

The durable record is still a non-final checkpoint even though the Flow has completed.

A recovery mechanism examining that record could resume a completed Flow and repeat the remaining lifecycle work.

The failure case is potentially worse:

```text
Step 1 → checkpoint saved
Step 2 → business exception
FLOW_EXCEPTION → not saved
```

The latest durable record still describes a runnable Flow.

This also undermines the documented semantics that a serialization failure is marked permanently failed rather than retried.

Again, this issue predates the DI refactoring.

#### Recommendation

Separate the concept of **optional recovery checkpoints** from **terminal outcome records**.

I would consider enforcing:

```java
if (!checkpoints.isEmpty()
    && (!checkpoints.contains(Checkpoint.AFTER_FLOW)
        || !checkpoints.contains(Checkpoint.FLOW_EXCEPTION))) {
  throw new IllegalArgumentException(...);
}
```

Alternatively, always save terminal outcomes whenever checkpoint persistence is enabled.

The empty-set configuration could remain an explicit way of disabling persistence.

If arbitrary subsets are intentionally supported for snapshot-only use cases, make that a separate, clearly documented policy. The current API allows configurations whose recovery semantics are easy to misunderstand.

---

### 🟡 MEDIUM — Registration is no longer atomic as a whole

**Location:** `PersistentFlower.java:75–76`

```java
engine.registerDependencyInjectionProfile(
    PersistenceDependencies.class, dependencies);

engine.registerEventProfile(PersistenceProfile.class, true);
```

These are two independent registrations.

Suppose the engine already contains another EventProfile with the reserved name:

```java
@EventProfileContainer(name = "flower.Persistence")
class ConflictingProfile {
}
```

Then:

1. DI registration succeeds.
2. EventProfile registration fails.
3. The `PersistentFlower` constructor throws.
4. The underlying Flower engine retains the registered persistence DI profile.

A subsequent attempt to construct the wrapper around the same engine will fail with a duplicate DI profile error.

Flower makes the individual DI registration transactional, but not the composition of these two calls.

This is a small but real regression relative to the previous single-registration implementation.

I **would not introduce a custom rollback mechanism into PersistentFlower** to solve this.

For now, document that the wrapped engine should be discarded after failed installation. If other Flower extensions encounter the same need, a generic configuration transaction or module registration mechanism could be justified in core.

---

### 🟡 MEDIUM — Public API compatibility is broken

The refactoring removes:

```java
PersistenceRuntime
```

And:

```java
persistentFlower.runtime()
```

Along with:

```java
runtime.store()
runtime.checkpoints()
runtime.saves(checkpoint)
```

The replacements are:

```java
persistentFlower.dependencies().getFlowStore()
persistentFlower.dependencies().getCheckpoints()
persistentFlower.dependencies().getCheckpoints().contains(checkpoint)
```

I found no remaining Java usages of the old persistence API in the checked-out repository.

Nevertheless, this is a source and binary compatibility break for external consumers.

If the library hasn't been released or doesn't promise compatibility yet, I would accept it. I would not preserve `PersistenceRuntime` purely for architectural nostalgia.

---

### 🟡 MEDIUM — Restoring execution state requires careful handling of injected fields

The DI refactoring changes an important property of:

```java
engine.newEventProfileState(PersistenceProfile.class)
```

Previously, the registered factory constructed the profile with its runtime dependency already available.

Now it constructs approximately:

```java
PersistenceProfile profile = new PersistenceProfile();

profile.flowStore == null;
profile.checkpoints == null;
```

This is **correct according to Flower's DI contract**.

I checked `FlowCallContext.createFlow()`. Flower injects EventProfile dependencies into both:

- Newly constructed EventProfile states.
- EventProfile states supplied through `FlowResume`.

Consequently, the proper restoration pattern is:

```java
PersistenceProfile profile =
    engine.newEventProfileState(PersistenceProfile.class);

profile.storeVersion.set(storedVersion);

// Supply the profile as part of FlowResume.
// Flower injects flowStore and checkpoints.
```

Do not restore the old store reference. Do not manually inject the new store.

The engine should do that.

The main risk is accidentally reusing an already injected profile instance from a previous execution. Under the default `PresetInjectedFields.FAIL` policy, that will fail. Under a policy preferring preset values, it could retain the previous engine's store.

The persistence restoration code should therefore always construct fresh profile state and restore only durable bookkeeping.

---

## 4. EventProfile utilization

I think this is the strongest part of the design.

### FINALIZER is the correct mechanism

```java
@EventFunction(
    types = ...,
    concurrency = Concurrency.FINALIZER,
    finalizerPriority = EventFunction.LAST)
```

This is exactly the right abstraction for persistence.

The persistence profile needs to:

1. Observe the updated state.
2. Capture a consistent snapshot relative to preceding blocking event handlers.
3. Prevent the Flow from advancing until the write completes.
4. Propagate persistence failures through normal Flow failure handling.

Flower already provides these mechanisms.

There is no reason to introduce something like:

```java
FlowRunner.setPersistenceHandler(...)
```

or:

```java
FlowExecutionInterceptor
```

specifically for persistence.

### The asynchronous write design is good

The current implementation essentially does:

```java
byte[] bytes = serializeCurrentState();

return flowStore.save(..., bytes)
    .handle(...);
```

I would retain this.

The synchronous capture is important. It avoids passing live mutable Flow objects to an asynchronous serializer while execution progresses.

And returning a `CompletableFuture` allows Flower to manage the execution dependency without requiring persistence-specific scheduler logic.

### The four Event Functions are justified

The current implementation has:

```java
saveFlow(...)
saveAtStep(...)
saveWithTransition(...)
saveFailure(...)
```

At first glance there is duplication.

However, this is a consequence of Flower's event parameter contracts:

- `@StepInfo`
- `@TransitionInfo`
- `@FlowException`

These parameters are not available at every Event.

I would **not** weaken Flower's parameter validation, make all these parameters nullable, or introduce a persistence-specific universal Event context merely to reduce this duplication.

The shared `save()` implementation already consolidates the actual persistence logic.

### Remaining limitation: LAST isn't exclusively last

Another EventProfile can also register:

```java
finalizerPriority = EventFunction.LAST
```

Consequently, persistence cannot guarantee that it observes every other finalizer's updates.

The documentation already acknowledges this.

I would treat it as a known Flower-level ordering limitation rather than a reason to add special persistence behavior.

If this becomes a practical problem across extensions, a generic EventProfile ordering or dependency mechanism would be more appropriate.

### Remaining limitation: non-blocking handlers

A finalizer cannot make concurrent, non-blocking application code magically safe to snapshot.

If an application modifies persistent objects asynchronously outside the blocking event sequence, the snapshot may observe intermediate or inconsistent state.

That is an application-level consistency requirement worth documenting explicitly.

---

## 5. Can we use Dependency Injection even more effectively?

Yes, but I would avoid maximizing DI usage for its own sake.

There are a few promising opportunities.

### A. Consider grouping the persistence configuration

The previous implementation passed one runtime object:

```java
@In PersistenceRuntime runtime
```

The new implementation passes:

```java
@In FlowStore flowStore,
@In Set<Checkpoint> checkpoints
```

This is fine today.

But imagine future configuration:

```java
@In FlowStore flowStore,
@In Set<Checkpoint> checkpoints,
@In PersistenceMetrics metrics,
@In RetryPolicy retryPolicy,
@In Clock clock,
@In SerializerRegistry serializers,
@In OwnershipPolicy ownershipPolicy
```

Repeated across every persistence Event Function, this will become unwieldy.

One option is:

```java
@DependencyInjectionProfile
public final class PersistenceDependencies {

  @DependencyInjectionState
  public FlowStore getFlowStore() {
    return flowStore;
  }

  @DependencyInjectionState
  public PersistenceSettings getPersistenceSettings() {
    return settings;
  }
}
```

Where:

```java
public final class PersistenceSettings {
  private final Set<Checkpoint> checkpoints;

  public boolean saves(Checkpoint checkpoint) {
    return checkpoints.contains(checkpoint);
  }
}
```

This preserves direct injection of `FlowStore` for application Flows while preventing configuration details from spreading across the EventProfile.

I wouldn't introduce it yet unless more configuration is imminent.

### B. Consider injecting a persistence service

This is the more interesting architectural opportunity.

At present, `PersistenceProfile` is both:

- A Flower lifecycle adapter.
- The implementation of the checkpoint-saving transaction.

You could eventually separate them:

```java
@DependencyInjectionProfile
public final class PersistenceDependencies {

  @DependencyInjectionState
  public FlowStore getFlowStore() {
    return flowStore;
  }

  @DependencyInjectionState
  public CheckpointWriter getCheckpointWriter() {
    return checkpointWriter;
  }
}
```

Then:

```java
@EventProfileContainer(name = PersistenceProfile.NAME)
@Inject(PersistenceDependencies.class)
@DisableDefaultDependencyInjection(all = true)
public final class PersistenceProfile {

  @State(init = Init.INJECTED)
  CheckpointWriter checkpointWriter;

  @State final AtomicLong storeVersion = new AtomicLong();

  @State final AtomicBoolean notSavable = new AtomicBoolean();
}
```

The Event Functions would become thin adapters from Flower's typed event parameters to the persistence service.

The service could handle:

- Mapping.
- Serialization.
- Conditional store writes.
- Version validation.
- Failure classification.
- Metrics.
- Future ownership checks.

This would make persistence behavior independently testable without a running Flower engine.

It would also reduce the Event Function parameter duplication.

**However, this is an optional internal organization improvement, not a requirement for achieving your architectural goal.** The existing static `save()` method is reasonable at its current complexity.

### C. Consider injecting `Clock`

Currently:

```java
static Instant executeAt(@Nullable Duration delay) {
  return delay == null ? null : Instant.now().plus(delay);
}
```

A `Clock` would make this deterministic and easier to test.

There is also a subtle semantic issue here: the persisted deadline is calculated when persistence captures the checkpoint, whereas Flower may begin its relative delay only after blocking Event Functions and the storage write complete.

With slow persistence, those two deadlines can differ materially.

If exact scheduling semantics matter, the better long-term solution is for Flower to expose the actual scheduling deadline as generic transition metadata, rather than have persistence approximate it from a relative duration.

That would be a legitimate reusable core enhancement.

### D. Do not inject per-Flow bookkeeping through DI

I would explicitly keep these out of the dependencies profile:

```java
storeVersion
notSavable
```

These belong to an individual execution.

Even though DI getters could theoretically create fresh objects, EventProfile state is already the correct mechanism for representing and restoring per-execution bookkeeping.

---

## 6. Can we use `@RuntimeStateSetup` for persistence?

I reviewed the role of the newer runtime setup mechanism in this architecture.

My recommendation is **not to use it for the current persistence wiring**.

It is useful to distinguish:

| Mechanism | Responsibility |
|---|---|
| `Init.INJECTED` | Obtain engine-provided dependencies |
| EventProfile state | Maintain execution-local state |
| `@RuntimeStateSetup` | Establish runtime resources on first use within an execution |
| `FlowResume` | Restore an execution position and supplied state |
| `@Persistent` | Select durable application data |

For example, an application Flow rebuilding a subscription or opening an execution-specific connection after restart is a good use of runtime state setup.

The store itself is an engine dependency. Inject it.

The stored version is restored bookkeeping. Restore it.

The execution position is a resume concern. Supply it to `FlowResume`.

I would not introduce a runtime setup callback to compensate for missing restoration or injection logic. That would make lifecycle ordering harder to reason about.

---

## 7. The remaining architectural question: do we even need PersistentFlower?

This is where I think the design could evolve further.

`PersistentFlower.java` is now approximately 190 lines, of which the overwhelming majority are delegation:

```java
@Override
public void registerFlow(Class<?>... flowTypes) {
  engine.registerFlow(flowTypes);
}
```

```java
@Override
public <T> FlowExec<T> getFlowExec(Class<T> flowType) {
  return engine.getFlowExec(flowType);
}
```

```java
@Override
public void shutdownScheduler() {
  engine.shutdownScheduler();
}
```

The wrapper now has almost no execution responsibilities.

That is a success, but it raises the question of whether it should remain a wrapper at all.

### Option A — Keep PersistentFlower as a decorator

This is the most pragmatic immediate solution.

```java
PersistentFlower flower =
    new PersistentFlower(new Flower(), store);

flower.registerFlow(MyFlow.class);
flower.initialize();
```

Advantages:

- Familiar API.
- No additional core changes.
- Natural place for validation.
- Convenient future persistence-specific operations.

Disadvantages:

- Repetitive delegation.
- Every new abstract `FlowerEngine` method requires updating the wrapper.
- Multiple independently developed engine decorators become awkward to compose.
- Calling `engine().initialize()` directly bypasses the wrapper's future validation.

If retaining this approach, consider a generic:

```java
abstract class ForwardingFlowerEngine implements FlowerEngine
```

That could live in Flower core if other decorators need it.

Then `PersistentFlower` would become approximately:

```java
public final class PersistentFlower extends ForwardingFlowerEngine {

  public PersistentFlower(FlowerEngine engine, FlowStore store) {
    super(engine);

    registerDependencyInjectionProfile(
        PersistenceDependencies.class,
        new PersistenceDependencies(store, DEFAULT_CHECKPOINTS));

    registerEventProfile(PersistenceProfile.class, true);
  }

  @Override
  public void initialize() {
    super.initialize();
    validatePersistenceConfiguration();
  }
}
```

This makes the actual responsibilities exceptionally clear.

### Option B — Introduce a generic Flower configuration validator

This is architecturally my preferred long-term approach, assuming there are other plausible extensions besides persistence.

Something conceptually like:

```java
public interface FlowerConfigurationValidator {
  void validate(FlowerConfiguration configuration);
}
```

An extension would register:

```java
flower.registerConfigurationValidator(
    new PersistenceValidator());
```

The read-only configuration would expose effective, resolved metadata:

```java
configuration.getFlowTypes();
configuration.getEventProfiles(flowType);
```

Ideally validation would execute after core configuration resolution but **before the engine becomes available for execution**.

This addresses another subtle problem with the current planned implementation:

```java
engine.initialize();

validatePersistenceConfiguration();
```

If the second call fails, the wrapped engine has already initialized successfully. A caller retaining the original engine reference may still execute Flows despite failed persistence validation.

A generic validation phase would avoid that lifecycle gap.

It could also support other libraries implementing:

- Auditing.
- Application-specific annotation conventions.
- Mandatory monitoring profiles.
- Distributed execution constraints.

Crucially, Flower would still know absolutely nothing about persistence.

### Option C — Persistence as an installable module

With a generic validation mechanism, the ultimate API could be:

```java
Flower flower = new Flower();

FlowerPersistence persistence =
    FlowerPersistence.install(flower, store);

flower.registerFlow(MyFlow.class);
flower.initialize();
```

Internally:

```java
public final class FlowerPersistence {

  public static FlowerPersistence install(
      FlowerEngine engine,
      FlowStore store) {

    PersistenceDependencies dependencies =
        new PersistenceDependencies(store, DEFAULT_CHECKPOINTS);

    engine.registerDependencyInjectionProfile(
        PersistenceDependencies.class, dependencies);

    engine.registerEventProfile(
        PersistenceProfile.class, true);

    engine.registerConfigurationValidator(
        new PersistenceValidator());

    return new FlowerPersistence(engine, dependencies);
  }
}
```

The returned object would provide persistence-specific operations, for example:

```java
persistence.resume(flowId);
```

Whereas ordinary Flow execution remains:

```java
flower.getFlowExec(MyFlow.class);
```

No engine wrapper. No delegation. No persistence-specific engine lifecycle.

**This would be the most complete realization of your original objective.**

I would not introduce a full module framework merely for persistence, though. A small generic configuration validation hook may be sufficient.

---

## 8. Resume functionality: how to keep it out of PersistentFlower core

The future resume implementation is where I would be especially careful not to reintroduce custom execution logic.

The persistence layer should be a translator:

```text
FlowStore
    ↓
Stored record
    ↓
Deserialize checkpoint
    ↓
Restore Flow state
    ↓
Restore EventProfile states
    ↓
Restore persistence bookkeeping
    ↓
Construct FlowResume
    ↓
FlowerEngine.getFlowResumer()
    ↓
Normal Flower execution
```

Something conceptually like:

```java
public final class PersistenceRestorer {

  public <T> FlowFuture<T> resume(
      Class<T> flowType,
      StoredCheckpoint stored) {

    T flow = restoreFlowState(stored);

    FlowResume<T> resume =
        buildResume(flow, stored);

    return engine.getFlowResumer(flowType)
        .resume(resume);
  }
}
```

Flower should remain responsible for:

- Determining where execution continues.
- Validating the resume position.
- Handling transition delays.
- Applying DI.
- Initializing runtime execution state.
- Validating supplied EventProfile states.
- Dispatching lifecycle Events.
- Executing subsequent Steps.

Persistence should not reimplement any of these.

I would place the restoration service outside `PersistentFlower`, even if the latter exposes a convenient facade method for calling it.

---

## 9. Test coverage I would add

The new DI test is useful, and the existing checkpoint tests provide a good foundation.

The highest-value missing tests are:

| Priority | Test | What it protects |
|---|---|---|
| P0 | Persistent Flow disables all default EventProfiles | Silent loss of persistence |
| P0 | Persistent Flow disables only PersistenceProfile | Silent loss of persistence |
| P0 | Invalid annotations fail initialization | Prevents configuration errors after business execution starts |
| P0 | Injected field explicitly marked persistent | Initialization-time validation |
| P0 | Resume existing record with nonzero store version | Correct optimistic concurrency |
| P0 | Resume against a different engine and store instance | Correct DI rebinding |
| P1 | Two engines with different stores and checkpoint sets | Engine isolation |
| P1 | Concurrent executions with independent versions | EventProfile state isolation |
| P1 | Serialization failure with terminal checkpoint disabled | Recovery correctness |
| P1 | Abstract persistent Flow with concrete children | Correct attachment validation |
| P1 | Manually assembled profiles versus PersistentFlower | Architectural equivalence |
| P1 | Application default DI registered before wrapping | Registration-order independence |
| P2 | Non-blocking or equally ranked finalizer | Documented ordering limitations |
| P2 | Failed construction due to conflicting profile name | Partial registration behavior |

One existing integration test deserves particular attention:

`PersistenceDependencyInjectionTest.injectedFieldsAreNotSaved_andAreInjectedAgainOnResume()`

It correctly verifies that application dependencies are reinjected on another engine.

However, it resumes using a **new recording store**, without restoring the saved persistence profile version into a real existing record.

That means it does not yet demonstrate that persistence itself can correctly continue writing an existing checkpoint sequence.

I would add a separate test that verifies:

```text
Engine A:
    save version 1
    save version 2

Restart

Engine B:
    restore version 2
    inject Engine B's store
    save expectedVersion = 2
    obtain version 3
```

That will be one of the most important integration tests once restoration is implemented.

---

## 10. Recommended implementation priorities

| Priority | Change | Requires Flower core changes? |
|---|---|---|
| 1 | Implement initialization-time persistence validation | No |
| 2 | Validate effective persistence profile attachment | No |
| 3 | Resolve terminal checkpoint configuration semantics | No |
| 4 | Add DI isolation and version-continuity tests | No |
| 5 | Implement restoration through existing `FlowResume` | No |
| 6 | Extract a checkpoint writer service if complexity grows | No |
| 7 | Consider a generic configuration validation hook | Yes, generic |
| 8 | Consider replacing the decorator with installable persistence | Potentially |

## Final verdict

**I would approve the DI refactoring as an architectural improvement.** I would not revert to the state factory implementation, introduce persistence-specific hooks into FlowRunner, or add a separate persistence execution model.

The important outcome is that Flower's existing abstractions now map naturally onto the persistence requirements:

| Persistence requirement | Flower mechanism |
|---|---|
| When to save | EventProfiles |
| Observe complete state | `@FlowState`, `@EventProfileStates` |
| Observe execution position | Event metadata parameters |
| Wait for durable storage | FINALIZER returning `CompletableFuture` |
| Propagate storage failures | Normal Flow exception processing |
| Obtain persistence infrastructure | Dependency Injection profiles |
| Maintain execution bookkeeping | EventProfile state |
| Reconstruct runtime dependencies | DI on execution creation |
| Continue interrupted execution | `FlowResume` / `FlowResumer` |
| Validate persistence annotations | Persistence-specific validator |

The largest remaining gap isn't that you are insufficiently utilizing Flower's execution features. You are already utilizing them quite well.

It is that **Flower has no generic extension point for validating the fully resolved engine configuration before making it executable**. That is the one reusable core capability I would seriously consider adding to support your longer-term goal.

With that capability, PersistentFlower could eventually cease to be an engine decorator altogether and become an ordinary library installed on an otherwise completely standard Flower engine.