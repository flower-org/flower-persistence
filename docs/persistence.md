# Flower Persistence - Design

Status: draft, partially implemented. Done: most [Flower](https://github.com/flower-org/flower) core hooks
this module needs (see [Core hooks](#core-hooks); open: H13 for the `@EventBus` check, H5-H7 for later
phases); in this module the annotations, `Checkpoint`, `FlowCheckpoint`, the JSON serializers,
`FlowPersistenceException`, the state codec (`PersistentStateMapping`), a minimal `FlowStore` SPI (an in-memory
implementation is in the tests), saving (`PersistenceProfile`), and startup validation (`PersistenceValidator`),
both registered by `FlowerPersistence.install`. Not yet: the `@EventBus` check, the `MissingPersistenceProfile`
option, resume, ownership, cluster. See also the
"Persistence" section in Flower's [todo.txt](https://github.com/flower-org/flower/blob/master/docs/todo.txt).

## Goals

1. **Automatic persistence.** A Flow's state is persisted at well-defined points of execution (checkpoints),
   without code in Step Functions. If the executor running it goes down, the Flow resumes from its last
   checkpoint, on the same or on another executor.
2. **Flow ownership.** At any time a persisted Flow is owned by at most one executor, and only the owner
   can advance it.
3. **Self-managing cluster.** Executors watch each other's records, evict executors that stopped
   heartbeating, which frees their Flows, and pick up Flows that have no live owner.

## Non-goals

- Persistence in the core. The core only gets the minimal extension points (see [Core hooks](#core-hooks));
  stores, leases, and eviction live in this module (`flower-persistence`), and Flows that don't
  opt in behave exactly as today.
- Exactly-once execution of Steps. Steps run at least once (see [Semantics](#execution-semantics)).
- Mid-Step persistence: in-flight futures can't be persisted, a Step that was running when the executor
  died runs again.
- Cross-language execution, remote Flow creation, and moving a *running* Flow between live executors
  (only orphaned Flows move).

## Execution semantics

### Checkpoints

A Flow is saved at checkpoints, defined by `com.flower.persistence.Checkpoint`. **Each checkpoint follows
an Event, and mirrors `EventType`**: same names, `Checkpoint.eventType()` / `Checkpoint.of(EventType)`, except
`BEFORE_EXEC`, `AFTER_EXEC` and `BEFORE_TRANSIT` (see [Not checkpoints](#not-checkpoints)). The Flow is saved
once that Event is fully done: all its blocking Event Functions, of all EventProfiles, have completed.
Resuming continues with what follows that Event in the Flow lifecycle (see
[events.md](https://github.com/flower-org/flower/blob/master/docs/events.md)), so the Event itself never
fires again. All but the final checkpoints (`AFTER_FLOW`, `FLOW_EXCEPTION`) can be
resumed from.

Besides the Flow's state, a checkpoint holds what resuming from it needs, which is what `FlowResume` needs
after that Event:

| `Checkpoint` | Data, besides the [common fields](#checkpoint-data) | Resume continues with |
|---|---|---|
| `BEFORE_FLOW` | - | `BEFORE_STEP` of the first Step → … |
| `BEFORE_STEP` | `step`: the Step just entered | `BEFORE_STEP_ITERATION` |
| `BEFORE_STEP_ITERATION` | `step`: the Step about to run | `BEFORE_EXEC`, then the Step Function (or Simple Step Function) of `step` |
| `AFTER_TRANSIT` | `step`, and the decided Transition: `nextStep` (possibly `step` itself, null if terminal), `executeAt` | `AFTER_STEP_ITERATION` → … |
| `AFTER_STEP_ITERATION` | as `AFTER_TRANSIT` | [`AFTER_STEP` of `step`] → the remaining delay → `BEFORE_STEP` of a different `nextStep` / `BEFORE_STEP_ITERATION` of the same Step / `AFTER_FLOW` if terminal |
| `AFTER_STEP` | as `AFTER_TRANSIT`, but `nextStep` is never `step`: the Flow leaves the Step | the remaining delay → `BEFORE_STEP` of `nextStep` / `AFTER_FLOW` if terminal |
| `AFTER_FLOW` | - (the Flow's final state) | nothing: the Flow has finished |
| `FLOW_EXCEPTION` | `error` | nothing: the Flow has failed |

```
BEFORE_FLOW            [BEFORE_FLOW]
BEFORE_STEP            [BEFORE_STEP]
BEFORE_STEP_ITERATION  [BEFORE_STEP_ITERATION]  <------+
BEFORE_EXEC            (no checkpoint)                 |
  -- Step Function --                                  |
AFTER_EXEC             (no checkpoint)                 |  same Step again
BEFORE_TRANSIT         (no checkpoint)                 |  (after the delay)
  -- Transit Function --                               |
AFTER_TRANSIT          [AFTER_TRANSIT]                 |
AFTER_STEP_ITERATION   [AFTER_STEP_ITERATION]  --------+
AFTER_STEP             [AFTER_STEP]   (leaving the Step: a different Step, or terminal)
  -- delay --
BEFORE_STEP of the next Step ...  /  AFTER_FLOW [AFTER_FLOW]

FLOW_EXCEPTION         [FLOW_EXCEPTION]   (anywhere)
```

#### Not checkpoints

Three Events around the Step Function aren't checkpoints:

- **`AFTER_EXEC` and `BEFORE_TRANSIT`**, between a Step Function and its Transit Function. Resuming there
  needs the Step's return value (`@InRet`), or the exception a Transit Function catches
  (`@InRetOrException`). They aren't part of the Flow state, and how to serialize them is undefined: the
  rules for persisting them are intentionally not declared. A Flow that stops there resumes from its
  previous save and runs the Step again. (A Simple Step would only need its Transition there, but
  `AFTER_TRANSIT` follows right after, so nothing is lost.)
- **`BEFORE_EXEC`**, right before the Step Function. It runs inside the Step's catching scope: like the Step
  Function itself (and `AFTER_EXEC`), an exception there is passed to a Transit Function that catches
  exceptions (`@InRetOrException`, see
  [events.md](https://github.com/flower-org/flower/blob/master/docs/events.md)). So a failed save there
  wouldn't stop the Flow: it would reach business error handling as if the Step had failed, and the Transit
  Function could retry, take an error path or compensate, for an infrastructure error, with the Step never
  run. A failed save must stop the Flow (see [Failed saves](#failed-saves)), which it does at every other
  Event. `BEFORE_STEP_ITERATION`, right before it (only `BEFORE_EXEC`'s Event Functions run in between), is
  the checkpoint to use instead.

Notes:
- **The iteration checkpoints are reached for every iteration**, including a Step that transitions to
  itself; `BEFORE_STEP` / `AFTER_STEP` only when the Flow enters / leaves a Step.
- **The Transition's delay hasn't started** at `AFTER_TRANSIT`, `AFTER_STEP_ITERATION` and `AFTER_STEP`:
  `AFTER_STEP` fires before the delay (see
  [events.md](https://github.com/flower-org/flower/blob/master/docs/events.md)). So these hold `executeAt`,
  and resume waits for what's left of it.
- **Resuming before `AFTER_STEP` may fire it**: from `AFTER_TRANSIT` or `AFTER_STEP_ITERATION`, the
  `AFTER_STEP` Event fires if the Transition leaves the Step; `FlowCheckpoint.leavesStep()` tells whether
  it does. That's why these checkpoints hold `step` (for the Event's `@StepInfo`) as well as `nextStep`.
- **`AFTER_FLOW` and `FLOW_EXCEPTION` are final**: they are the Flow's final record (its outcome, for
  `@FlowRepo` lookups and parents waiting on child Flows), not something to resume. Final records are removed
  by a TTL cleanup.
- A Flow that stops before `BEFORE_FLOW` is done hasn't been saved, and is lost.

#### Which checkpoints are saved

Any checkpoint can be saved; which ones are is set per engine (the `checkpoints` argument of
`FlowerPersistence.install`). A save
closer to the next side effect means less work repeated on resume, at the cost of one more write. Default
(`FlowerPersistence.DEFAULT_CHECKPOINTS`):

| `Checkpoint` | Saved | Why |
|---|---|---|
| `BEFORE_FLOW` | always | the Flow survives a crash before its first Step completes |
| `AFTER_STEP_ITERATION` | always | the main save: the iteration's outcome and the decided Transition, before the delay |
| `BEFORE_STEP_ITERATION` | per policy | records that the delay is over |
| `BEFORE_STEP`, `AFTER_TRANSIT`, `AFTER_STEP` | per policy, off by default | close to a neighbouring default save; saving them only spares re-running the Event Functions in between |
| `AFTER_FLOW`, `FLOW_EXCEPTION` | always | final records; attempted always, but not guaranteed, see [Saving](#saving-the-persistence-eventprofile) |

#### Checkpoint data

A checkpoint stores:

| Field | Source |
|---|---|
| `flowId`, `parentFlowId` | `FlowerId` (`FlowerIdSerializer` already round-trips it) |
| `flowTypeName` | `@FlowType(name)` |
| `at` | `Checkpoint` |
| `step` | Step-level checkpoints (`Checkpoint.hasStep()`): the current Step |
| `nextStep` | checkpoints with a Transition (`Checkpoint.hasTransition()`): the next Step, possibly `step` itself (not at `AFTER_STEP`); null for a terminal Transition |
| `executeAt` | checkpoints with a Transition: save time + `Transition.delay()`, null - immediately |
| `error` | `FLOW_EXCEPTION` only: the Flow's exception as text |
| `flowState` | Flow state: its `@Persist` fields, each serialized with its `FieldSerializer` |
| `eventProfileStates` | `Map<EventProfileName, fields>` for all EventProfiles with `@Persist` fields |
| `version` | store bookkeeping: save sequence number, +1 on every write |

These are implemented by `FlowCheckpoint` (see [Serialization](#serialization)), except `version` and other
store bookkeeping, kept next to it.

### Resume

Resuming a checkpoint replays exactly what a live run would do next. The engine side is in place:
`Flower.getFlowResumer(flowType).resume(FlowResume...)` starts a Flow right after any `EventType`, with
the given state, EventProfile states, step, Transition and FlowId (see [Flower's README](https://github.com/flower-org/flower/blob/master/README.md), "Resuming a Flow from
an Event boundary"). The persistence layer then:

1. Restores Flow state and EventProfile states. Saved EventProfile states are serialized and keyed by
   EventProfile name, while `FlowResume.eventProfileState(...)` takes live instances, so before deserializing
   any of them the layer matches the saved names against the names of the EventProfiles attached to the Flow
   now (`FlowerEngine.getEventProfiles(flowType)`). A saved name that matches none, e.g. the EventProfile was
   removed from the Flow by an `@EventProfiles` or default EventProfile change (and, registered only through
   `registerFlowWithDependencies`, isn't registered anymore), or its class was deleted, is never deserialized:
   there may be no class to resolve, and its bytes may not fit the class's current schema. The layer applies
   the engine's setting, `FlowerEngine.getUnattachedEventProfileStates()`, to it: with `FAIL` (default) the
   resume fails, and the Flow is left orphaned and reported, like an unknown `step`; with `WARN` the saved
   state is skipped, with a warning on `UnattachedEventProfileStates.LOGGER`, and the Flow resumes. Only states
   of attached EventProfiles are deserialized and passed to `resume`, so the engine's own check (for
   hand-made `FlowResume`s) never fires for them. EventProfiles that aren't `@Persistent`, or have no
   `@Persist` fields, get fresh instances (the engine does that for EventProfile states not given), and so
   do EventProfiles attached now but not in the record.
2. Calls `resume` with `FlowResume.after(checkpoint.at().eventType(), state)`, the restored `FlowId`, `step`,
   and for checkpoints with a Transition, the Transition to `nextStep` (or terminal) with the remaining delay
   `max(0, executeAt - now)`.
3. Possibly fires a `FLOW_RESUMED` Event first, so profiles can re-create transient resources. Not in the
   engine yet: `resume` is a pure continuation. Instead, every execution, fresh or resumed, starts with no
   runtime state set up: its Step and Transit Functions set it up with `@RuntimeStateSetup`
   (`RuntimeStateSetupPrm.ensure(...)`, optionally per key), which runs once per execution and is retried
   after a failure, the same way after a resume as in a normal run; `wasResumed()` tells them which one it is
   (see [Flower's README](https://github.com/flower-org/flower/blob/master/README.md), "Flower engine
   parameters"). EventProfiles don't get it.

### At-least-once

Everything between two checkpoints can run more than once: the Step iteration, its Event Functions, and
any external side effects. So:

- Steps with external side effects must be idempotent. The engine exposes a stable idempotency key,
  `flowId + version` of the checkpoint the Step started from (e.g. a new `@CheckpointInfo` parameter), so
  a Step can deduplicate calls to external systems;
- fencing (below) prevents a zombie executor from *persisting* stale progress, but not from making
  external calls before it notices it lost ownership.

### Failures

- A Step exception caught by a Transit Function (`@InRetOrException`) is a normal Transition, and is
  checkpointed as usual.
- A Flow failure is checkpointed as final `FLOW_EXCEPTION`; once that record is saved, the Flow isn't retried
  by other executors (if it isn't, see [Saving](#saving-the-persistence-eventprofile)).
- **Persistence being unavailable is not a Flow failure**, including a write rejected because another
  executor owns the Flow (see [Fencing](#fencing)). It fails the Flow locally with `FlowPersistenceException`,
  but isn't saved at `FLOW_EXCEPTION`: the Flow continues from its last record. State that can't be
  serialized is a bug, though, and a Flow failure (`FlowSerializationException`). See
  [Failed saves](#failed-saves).

### Failed saves

A save can fail in two different ways, and they're handled differently:

| | Store failure | Serialization failure |
|---|---|---|
| E.g. | the store is down, or rejects the write (another executor owns the Flow, see [Fencing](#fencing)) | a saved field holds a value its serializer can't handle; invalid persistence annotations |
| Means | persistence is unavailable; the Flow itself is fine | a bug in the application |
| Can a retry succeed? | yes, once the store is back | no: the same code reaches the same state and fails again, re-running every Step since the last checkpoint (and their side effects) each time |
| Fails the Flow with | `FlowPersistenceException` | `FlowSerializationException` |
| Then | the Flow continues from its last checkpoint, see below | a Flow failure like any other: at `FLOW_EXCEPTION` the Flow is marked failed in the store (`FlowStore.fail`, no serializer involved), so it's final and never resumed |

Either way the save, a FINALIZER Event Function, fails the Flow through the normal path: `FLOW_EXCEPTION`
fires, and the local `FlowFuture` fails with the exception. There's no special engine outcome that stops a
Flow without `FLOW_EXCEPTION`: its Event Functions may need to release resources, and skipping them would leak
those.

The rest of this section is about store failures. The Flow itself hasn't failed in that case. The store keeps its last good record, and the Flow is resumed from
it, here after a restart or on another executor. This holds for a failed save at any point:

| Failed save | The store keeps | Resume |
|---|---|---|
| `BEFORE_FLOW` | nothing | nothing to resume: the Flow was never persisted, and the caller sees its future fail |
| any Step-level checkpoint | the previous record | from it, repeating the work since then |
| `AFTER_FLOW` | the last record, e.g. `AFTER_STEP_ITERATION` with a terminal Transition | runs what follows it again (e.g. `AFTER_STEP`, the rest of the delay, `AFTER_FLOW`), then saves `AFTER_FLOW` |
| `FLOW_EXCEPTION` | the previous record | from it: the Flow re-runs the work since then, like any at-least-once retry, and most likely fails again |

`FLOW_EXCEPTION` Event Functions tell the two cases apart with
`FlowPersistenceException.isCause(flowException)`, which also checks causes and suppressed exceptions:

- **local cleanup** (connections, subscriptions, caches) runs anyway: this executor's resources must be
  released either way, and the executor that resumes the Flow sets up its own (see `@RuntimeStateSetup`);
- **business compensation** (e.g. cancelling orders) **and outcome reporting** ("Flow failed" alerts,
  failure metrics) are skipped: the Flow continues elsewhere;
- **the persistence layer doesn't save `FLOW_EXCEPTION`.** A `FLOW_EXCEPTION` record would end a Flow that's
  fine. The store error may be transient, so that save could succeed, and versions don't prevent it: the
  failed save didn't advance the version.

As a guard that doesn't depend on how the exception is wrapped, once a store write fails the persistence layer
marks the Flow as not savable on this executor, in memory, until its `FlowFuture` completes: any later save
of it throws `FlowPersistenceException` without writing.

A serialization failure doesn't mark the Flow as not savable, so its `FLOW_EXCEPTION` save still runs. Its
state can't be serialized, so instead of a checkpoint it calls `FlowStore.fail(flowId, flowTypeName,
expectedVersion, error)`: the store records the Flow as failed, with the error text, without any serializer.
That works whatever broke: a value, invalid annotations, or the checkpoint serializer itself, which may have
worked at earlier checkpoints. A failed Flow is final, like one saved at `FLOW_EXCEPTION`, and isn't resumed.
If the store is down at that moment too, nothing is recorded, and the Flow's last checkpoint stays: that's a
store failure, retried once the store is back (see "Attempt limit" in
[Watching, eviction, and pick-up](#watching-eviction-and-pick-up)). Startup validation catches invalid
annotations earlier (unless persistence is wired by hand, without `FlowerPersistence.install`), but not values (e.g. an `Object` field holding something unserializable), so this runtime
path stays.

### Entry point: `FlowerPersistence.install`

Persistence is installed on an engine, not wrapped around it: there's no persistence-specific engine, no
delegation, and no persistence-specific engine lifecycle. Flows are registered, initialized and run on the engine
itself, as usual:

```java
Flower flower = new Flower();
FlowerPersistence persistence = FlowerPersistence.install(flower, store);   // DEFAULT_CHECKPOINTS
// or: FlowerPersistence.install(flower, store, EnumSet.allOf(Checkpoint.class));
flower.registerFlow(OrderFlow.class);
flower.initialize();
```

The returned `FlowerPersistence` is a handle for persistence-specific operations: `dependencies()` (the store
and checkpoints) now, resuming saved Flows later. Ordinary execution stays on the engine
(`flower.getFlowExec(...)`).

Persistence is built from core Flower features, which `install` registers on the engine with its own API:

1. `PersistenceDependencies`, a [Dependency Injection](#dependency-injection-and-restored-state) profile
   (not a default one), providing `flowStore` (the `FlowStore`) and `checkpoints` (which `Checkpoint`s to
   save);
2. `PersistenceProfile`, a default EventProfile (see [Saving](#saving-the-persistence-eventprofile)), which
   `@Inject`s them;
3. `PersistenceValidator`, a `FlowerConfigurationValidator`: the startup validation of the persistence
   annotations.

So install it before calling `initialize()`: an initialized engine rejects registrations (its configuration is
frozen), and its Flows would run without being saved. Installing twice on one engine fails too. The
registrations are separate calls, so install it before the engine is shared with whatever initializes it.

All checks (see [Restrictions](#restrictions-on-persistent-flows)) run once, in that validator. They're
independent, so one failing doesn't hide the others (only the codec's own annotation rules stop at a type's
first violation), and all errors are reported together, sorted, in one `IllegalStateException`, with the
exceptions behind them (e.g. a failing serializer constructor) attached as suppressed. Flower runs it inside its own `initialize()`,
after it has validated `@FlowType` and `@State`, and before the engine can run any Flow: if it fails, the engine
stays unavailable. It covers every registered Flow (`FlowerConfiguration.getFlowTypes()`, including Flows
registered as dependencies, or before persistence was installed) and each Flow's effective EventProfiles
(`FlowerConfiguration.getEventProfiles(flowType)`: defaults, minus `@DisableDefaultEventProfiles`, plus
listed).

The persistence EventProfile reaches the store through Dependency Injection: `@Inject(PersistenceDependencies.class)`
fills its `@State(init = Init.INJECTED)` `flowStore` and `checkpoints` fields, read with `@In`. It also has
`@DisableDefaultDependencyInjection(all = true)`, so the application's default DI profiles can't collide with
its fields (e.g. one also providing a `flowStore`). DI profiles are per engine, so several engines with persistence
can run in one JVM (e.g. cluster tests), each with its own store, without static globals. Flows may
`@Inject(PersistenceDependencies.class)` too, e.g. to read the store. On resume, the layer creates the profile
state itself (`newEventProfileState`, injected fields left null), restores its bookkeeping, and passes it with
`FlowResume.eventProfileState(...)`; DI injects supplied states too, so the store is filled in as for a new
Flow. Profiles it doesn't pass get a fresh state from the engine, through their factory if they have one. For a `@Persistent` profile, the layer creates the state it restores the saved
fields into with `FlowerEngine.newEventProfileState(type)`, the way the engine does for a new Flow (its
factory, or else its no-arg constructor), so the engine stays the only place that knows how to construct
profile states, wherever the profile was registered.

### Dependency Injection and restored state

Flower's [Dependency Injection](https://github.com/flower-org/flower/blob/master/docs/dependency-injection.md)
keeps application-managed dependencies separate from saved data. Register DI instances on the engine
(`registerDependencyInjectionProfile`, and `setPresetInjectedFields` if needed) before registering the Flows
and EventProfiles that use them, on every engine that may resume them.

`@State(init = Init.INJECTED)` fields of Flows and EventProfiles can't be saved with `@Persist` or
`@Persistent(persist)`. The standard state mapping doesn't write or clear them during restoration.
Construct restored states with these fields null, restore the saved data, then pass the states to
`FlowResume`: execution-time injection supplies dependencies from the receiving engine.
`newEventProfileState(type)` only constructs a profile state; it doesn't inject it.

A constructor, state factory or custom state-restoration code that sets an injected field leaves a preset
value (`StateSerializer` converts `StateRecord` / `FlowCheckpoint` data to and from bytes; it doesn't construct
Flow or EventProfile instances).
The default `PresetInjectedFields.FAIL` rejects it; `PREFER_PRESET` keeps it and `PREFER_INJECTED` replaces it.
These policies don't bypass registration-time provider validation. Core resumes after `AFTER_FLOW` or
`FLOW_EXCEPTION` run no execution or injection; they represent already finished Flows.

If injection fails while a Flow is being created, its future fails before any Events run. In particular,
`PersistenceProfile` can't record a new checkpoint or failure in that attempt. DI getters must return
externally managed dependencies, not acquire per-Flow resources requiring cleanup.

### Restrictions on persistent Flows

Validated by the persistence layer at startup (see [Annotations](#annotations)):

- stray `@Persist`, i.e. in a class that isn't `@Persistent`: checked on every registered Flow and every
  EventProfile attached to one, persistent or not, and in all their Java superclasses, since that's what a
  forgotten `@Persistent` looks like;
- `@Persist` or `@Persistent` on a Java superclass outside Flower's `@State` inheritance is an error: for a
  Flow, a superclass that isn't on its `@FlowType(extendz)` chain (e.g. a forgotten `extendz`); for an
  EventProfile, any superclass, since EventProfiles inherit no `@State`. Flower ignores such fields, so they
  would silently not be saved;
- the other annotation rules below (those of `PersistentStateMapping`): on `@Persistent` Flow types, and
  `@Persistent` EventProfiles attached to any Flow;
- non-abstract `@Persistent` Flows need a no-arg constructor (see [Annotations](#annotations)). EventProfiles
  aren't checked: one registered with a state factory doesn't need it;
- saved fields follow Flower's `@State` inheritance, not Java's: a Flow inherits `@State` fields only
  through `@FlowType(extendz = ...)`, and an EventProfile inherits none (Flower reads only its declared
  fields). On a `@Persistent` Flow, a `@State` name that shadows a parent's is an error, since records are
  keyed by `@State` name (the codec itself lets the child's win, as Flower does);
- `abstract` Flow types (e.g. a base Flow registered through `extendz`) are never instantiated or run, so
  they skip the no-arg constructor and missing-persistence-EventProfile checks;
- a `@Persistent` Flow without the persistence EventProfile attached (e.g. disabled with
  `@DisableDefaultEventProfiles`) wouldn't be saved: `initialize()` fails. Planned: a
  `MissingPersistenceProfile` option of `FlowerPersistence.install` (`FAIL` by default, or `WARN`) to turn it
  into a warning, e.g. for a library Flow that can't be changed, which then runs without being saved;
- no `@EventBus` parameters (not checked yet): `FlowEventBus` holds futures, which can't survive a restart.
  Checking it needs an engine hook (e.g. `FlowerConfiguration.usesEventBus(flowType)`): the engine already
  resolves this, including Steps, Transit Functions, inherited Steps and Global Function calls, and the
  validator shouldn't repeat it;
- the state must not hold futures or other live objects between Steps; this can't be fully validated, so
  it's the serializer's responsibility to fail on them;
- `@State(init = Init.INJECTED)` fields (Flower's Dependency Injection) can't be saved, with `@Persist` or
  `@Persistent(persist)`: they're resources, not state, and are injected again on resume. Constructors, state
  factories and any custom state-restoration code must leave them null, unless a non-default
  `PresetInjectedFields` policy is configured;
- every executor that may pick the Flow up must run compatible code: Step names, state, and serializers.
  Unknown `flowTypeName` / `step` on resume fails the resume, and the Flow is left orphaned and reported.
  `@Persistent(version)` lets the layer detect records written by other code versions.

## Annotations

Persistence is configured with annotations of the persistence package (`com.flower.persistence`), placed
next to Flower's own annotations. The engine doesn't know about them: the persistence layer reads them by
reflection and validates them on its own, during `flower.initialize()`, with a `FlowerConfigurationValidator`.

```java
@FlowType(firstStep = "PLACE_ORDER")
@EventProfiles({Metrics.class})
@Persistent
class OrderFlow {
  @State @Persist final String symbol;                              // saved as JSON (default)
  @State @Persist(serializer = MoneySerializer.class) BigDecimal qty;
  @State @Nullable QuoteCache cache;                                // not saved
}

@EventProfileContainer(name = "Metrics")                             // not @Persistent: not saved,
class Metrics { ... }                                                // fresh on resume
```

- **`@Persistent(int version = 1, serializer = <inherited, else JsonStateSerializer>)`** (`com.flower.persistence.anno`)
  on a Flow or EventProfile type, `@Inherited`. A Flow without it can't be persisted, and persisting it
  throws. EventProfiles are optional: one without it (e.g. a metrics profile, or a profile from a library)
  isn't saved, and gets fresh state on resume; `@Persistent` is needed only to save its `@Persist` fields.
  `serializer` is the type's `StateSerializer`, see [Serialization](#serialization); when not set, it's
  inherited from the closest `@Persistent` superclass that sets one, or `JsonStateSerializer`.
- **`@Persist(serializer = ...)`** on a `@State` field: the field is saved, with the given `FieldSerializer`
  (default: `JsonFieldSerializer`). `@Persist` on a field without `@State` is an error, and so is `@Persist`
  in a class that isn't `@Persistent` (directly, or inherited from a superclass): that catches a forgotten
  `@Persistent`.
- **`@Persistent(persist = {@PersistField(name = ..., serializer = ...)})`**: more fields to save, by
  `@State` name, of the type or inherited through `@FlowType(extendz)`; non-static only; same effect as
  `@Persist` on the field. For fields
  of a superclass that isn't `@Persistent`, so can't use `@Persist`: e.g. an abstract base Flow with both
  persistent and non-persistent subclasses, or a base class from a library. A field named twice (in one
  `persist`, across the class chain, or also `@Persist`) is an error.

  ```java
  @FlowType(firstStep = "PLACE_ORDER")
  abstract class OrderFlowBase {                                    // not @Persistent, no @Persist
    @State String symbol;
  }

  @FlowType(extendz = OrderFlowBase.class)
  @Persistent(persist = {@PersistField(name = "symbol")})
  class PersistentOrderFlow extends OrderFlowBase { ... }

  @FlowType(extendz = OrderFlowBase.class)
  class TransientOrderFlow extends OrderFlowBase { ... }            // not saved
  ```
- **A subclass can declare its own `@Persistent`**, e.g. to bump `version`: `version` comes from the closest
  `@Persistent` class in the chain, `serializer` from the closest one that sets it, and `persist` is merged
  across all of them (Java's `@Inherited` alone would drop the parent's `persist` and `serializer`).

  ```java
  @FlowType(extendz = PersistentOrderFlow.class)
  @Persistent(version = 2)                                          // still saves symbol, from the parent
  class LimitOrderFlow extends PersistentOrderFlow {
    @State @Persist BigDecimal limitPrice;
  }
  ```
- **Fields without `@Persist` (and not listed in `persist`) are not saved.** After resume they hold whatever
  the type's no-arg constructor (or state factory) sets — except `@State(init = Init.INJECTED)` fields, which
  constructors and factories should leave `null` for DI to fill when execution resumes. Preset values require
  an explicit non-default policy (see
  [Dependency Injection and restored state](#dependency-injection-and-restored-state)). Unsaved fields must
  therefore be `@Nullable`, primitive, `@State(init = Init.INJECTED)`, or initialized on creation (e.g. a
  `final Runtime runtime = new Runtime();` holder of per-Flow runtime state, set up with `@RuntimeStateSetup`, see
  [Flower's README](https://github.com/flower-org/flower/blob/master/README.md)). An EventProfile that isn't
  `@Persistent`, or has no `@Persist` fields, is simply re-created on resume.
- **`final` saved fields** are restored by reflection too, unless initialized with a compile-time constant
  (e.g. `final String symbol = "BTC";`): Java inlines those where they're read, so code would keep seeing the
  constant after a resume. Set them in a constructor instead.
- **No-arg constructor.** The layer creates state objects itself and sets the saved fields by reflection,
  so `@Persistent` types need a no-arg constructor (it may be private), except EventProfiles registered with a
  state factory: they're created with `FlowerEngine.newEventProfileState(type)`, which uses the factory.
- **Record keys:** `@FlowType(name)` / `@EventProfileContainer(name)` for types, `@State(name)` for fields,
  so renaming Java classes and fields doesn't break saved records. Since records are keyed by field,
  adding or removing fields needs no migration.
- **Versions:** `version` is stored in each record, per Flow and per EventProfile. Migrations from one
  version to the next rewrite a record's field map before objects are created; records with a newer
  version than the code are rejected. Migrations aren't designed yet.

### Serialization

Serialization works with bytes, so any format can be used: JSON, protobuf, compression, encryption.

| Interface (`com.flower.persistence`) | Configured by | Does | Default (`com.flower.persistence.json`) |
|---|---|---|---|
| `FieldSerializer` | `@Persist(serializer)` | one field value ↔ `byte[]`; deserializing gets the field's generic `Type` (e.g. `List<Order>`); never sees null | `JsonFieldSerializer`: Jackson, `java.time` as ISO-8601 strings |
| `StateSerializer` | `@Persistent(serializer)` | `serializeState`: one state object's `StateRecord` (`StateRecordHeader` + `Map<fieldName, byte[]>`) ↔ `byte[]`; `serializeCheckpoint`: a Flow's `FlowCheckpoint` ↔ `byte[]` (only on Flow types) | `JsonStateSerializer`: JSON objects, see below |

Both must be stateless (instances are shared) and have a no-arg constructor.

`StateRecord` distinguishes a null field (key mapped to `null`) from a missing one (no key, e.g. a field
added in a later version), which keeps its constructor value.

`FlowCheckpoint` is a saved Flow: `flowId`, `at` (its `Checkpoint`), `step`, `nextStep`, `executeAt` (an `Instant`,
since time passes while a checkpoint is stored), `error`, the Flow's `StateRecord`, and the EventProfile states by
EventProfile name. Each EventProfile state is serialized by **that EventProfile's** `StateSerializer`
first, and embedded in the checkpoint as bytes. It's created with a factory per `Checkpoint`
(`beforeFlow`, `atStep`, `withTransition`, `afterFlow`, `flowException`). Ownership and
other store bookkeeping are not part of it.

`JsonStateSerializer` keeps states and checkpoints readable: bytes that are JSON (fields, EventProfile
states) are embedded as JSON, other bytes are stored as base64. JSON is embedded only if writing it back
reproduces the exact bytes, so deserializing always returns the original bytes:

```json
{"flowId":"...","at":"AFTER_STEP_ITERATION","step":"PLACE_ORDER","nextStep":"WAIT_FILL",
 "executeAt":"2026-12-01T10:15:30Z",
 "flowState":{"type":"OrderFlow","version":1,"fields":{
   "symbol":{"json":"BTC-USDT"},
   "key":{"base64":"AAEC/w=="},
   "cache":null}},
 "eventProfileStates":{
   "Metrics":{"json":{"type":"Metrics","version":1,"fields":{"steps":{"json":5}}}},
   "Audit":{"base64":"CQgH"}}}
```

Compression or encryption: wrap a `StateSerializer` (whole state) or a `FieldSerializer` (single field).

These replace the old whole-object `StateSerializer` and the unused core stubs (`@SerializableState`,
`serializer()` on `@FlowType` / `@EventProfileContainer`, `Flower.override*StateSerializer`,
`FlowExec.getStateSerializer`), which were removed.

## Core hooks

What `flower` provides that this module builds on. Each is a general engine feature, not a persistence one:
persistence concepts (checkpoints, stores, ownership) stay in this module.

| # | Hook | Status |
|---|---|---|
| H1 | ~~State serializers~~: not a core hook, serialization belongs to the persistence layer | removed from the core; see [Serialization](#serialization) |
| H2 | ~~Engine checkpoint hook (`FlowCheckpointer`)~~: replaced by the persistence EventProfile, see [Saving](#saving-the-persistence-eventprofile) | not needed |
| H3 | ~~Abandon outcome: stop the Flow without `FLOW_EXCEPTION` events~~: skipping `FLOW_EXCEPTION` would leak resources | not needed: a failed save throws `FlowPersistenceException`, see [Failed saves](#failed-saves) |
| H4 | Resume a Flow right after any Event | done: `FlowerEngine.getFlowResumer(...).resume(FlowResume)`; runtime state is set up with `@RuntimeStateSetup` (`wasResumed()` is true); no `FLOW_RESUMED` Event |
| H5 | `runFlow(flow, startupDelay)` / `runChildFlow(..., delay)` | throw `UnsupportedOperationException` |
| H6 | Deterministic child `FlowId`s and `FlowRepoPrm.getFlowFuture` fallback to the store (see [Child Flows](#child-flows)) | random ids, in-memory futures only |
| H7 | `Flower.shutdown(graceful)`: stop starting new Step iterations, let running ones reach their checkpoint | none |
| H8 | Read the whole Flow in an Event Function | done: `@FlowState` (the Flow's state object) and `@EventProfileStates` (all EventProfile states by class), `FINALIZER`-only |
| H9 | The decided Transition at checkpoints | done: `@TransitionInfo` at `AFTER_TRANSIT`, `AFTER_STEP_ITERATION` and `AFTER_STEP`; `Transition.stepName()`, `isTerminal()`, `delay()` |
| H10 | Introspection for startup checks and resume | done: `FlowerEngine.getFlowTypes()`, `getEventProfiles(flowType)` |
| H11 | Per-engine dependencies of EventProfiles | done: Dependency Injection (`registerDependencyInjectionProfile`, `@Inject`), used by `PersistenceProfile`; also `registerEventProfile(type, isDefault, stateFactory)`, `newEventProfileState(type)` |
| H12 | Adding persistence to an engine | done: the `FlowerEngine` interface; persistence is installed on it with `FlowerPersistence.install` (no wrapper, thanks to H14) |
| H13 | Whether a Flow type uses `@EventBus`, for the "no `@EventBus`" restriction (see [Restrictions](#restrictions-on-persistent-flows)) | needed, not done: e.g. `FlowerConfiguration.usesEventBus(flowType)` |
| H14 | Startup validation before the engine can run Flows | done: `FlowerEngine.registerConfigurationValidator(FlowerConfigurationValidator)`, run inside `initialize()` with a read-only `FlowerConfiguration` |

### Saving: the persistence EventProfile

Flows are saved by a persistence EventProfile, attached to every Flow as a default EventProfile and doing
nothing for Flows that aren't `@Persistent`. Its saves are `FINALIZER` Event Functions with
`finalizerPriority = EventFunction.LAST`, one per kind of checkpoint data (none, Step, Transition, error),
since `@StepInfo`, `@TransitionInfo` and `@FlowException` are each allowed only in some Events. A save:

1. runs once all other blocking Event Functions of its Event are done, including the other `FINALIZER`s, so
   it sees all their state updates. Except `FINALIZER`s with the same `finalizerPriority = LAST`: ties run in
   order of EventProfile name, so one may run after the save, and its updates wouldn't be saved. So EventProfiles
   update their `@Persist` fields in `SYNCHRONIZED` Event Functions, or in `FINALIZER`s with a priority below
   `LAST` (not validated: the engine doesn't list Event Functions);
2. reads the Flow with `@FlowState`, `@EventProfileStates`, `@FlowInfo`, and `@StepInfo` / `@TransitionInfo`
   / `@FlowException` depending on the checkpoint;
3. serializes it to a `FlowCheckpoint` synchronously, in the function's body, so the snapshot is taken
   before the Flow moves on to later Events and Steps. It isn't atomic against `NON_BLOCKING` Event
   Functions, which may still be running: persisted data (`@Persist` fields, and whatever they refer to) must
   not be changed by `NON_BLOCKING` Event Functions;
4. returns the store's write as a future, which the Flow waits for; the write must not block Flower's
   scheduler threads;
5. fails with `FlowPersistenceException` if the store fails (persistence unavailable: the Flow continues
   from its last checkpoint), or with `FlowSerializationException` if the state can't be serialized (a bug:
   the Flow fails, and is marked failed in the store), see [Failed saves](#failed-saves).

**A failing earlier `FINALIZER` skips the save.** An Event's `FINALIZER`s run one after another and stop at
the first failure, so the save doesn't run if another `FINALIZER` of the same Event throws first. At most
Events that failure fails the Flow, and the `FLOW_EXCEPTION` save then records it. But at `FLOW_EXCEPTION`
itself, the Flow's failure isn't saved: the store keeps the previous checkpoint, and the Flow can be resumed
and run again from there, as after a failed `FLOW_EXCEPTION` save. So `FLOW_EXCEPTION` cleanup and
compensation belong in `BLOCKING` or `SYNCHRONIZED` Event Functions, whose failures are reported and don't skip
`FINALIZER`s; not in `FINALIZER`s. Final records are therefore not guaranteed.

It reaches the store through Dependency Injection (`PersistenceDependencies`), see
[Entry point](#entry-point-persistentflower).

An engine-level checkpoint hook (H2) was the original design. It was dropped once the engine could provide
what an EventProfile lacked: `FINALIZER` ordering (`finalizerPriority`), the whole Flow (H8), the Transition
at the checkpoint Events (H9), and a per-engine context (H11); and once a failed save failing the Flow
through `FLOW_EXCEPTION` was accepted as the intended outcome (H3).

## Store SPI

Implemented so far: a minimal `FlowStore` SPI, without ownership, implemented by the application (an
in-memory one, `InMemoryFlowStore`, is in the tests):

```java
public interface FlowStore {
  /** Saves the Flow's latest checkpoint if the stored version is expectedVersion (0: not saved yet). */
  CompletableFuture<Long> save(String flowId, String flowTypeName, long expectedVersion, byte[] checkpoint);

  /** Marks the Flow failed, for good, without a checkpoint: when its state can't be serialized. */
  CompletableFuture<Long> fail(String flowId, String flowTypeName, long expectedVersion, String error);
}
```

Reading Flows back is added with resume.

The full SPI below, with executors and ownership, is the plan for the next phases. Implemented by the
persistence module, with an in-memory implementation for tests. All methods are async:
Flower Functions must not block the scheduler ([Flower's README](https://github.com/flower-org/flower/blob/master/README.md), "Blocked thread detection"). All time comparisons
use the **store's clock** (e.g. database `now()`), never the executors' clocks.

```java
public interface FlowStore {
  // ---- Executors ----
  /** Registers a new incarnation of the executor: epoch = previous epoch + 1, status ACTIVE. */
  CompletableFuture<ExecutorRecord> register(String executorId, Duration leaseDuration);

  /** Extends the lease. Fails (returns false) if this incarnation was evicted or superseded. */
  CompletableFuture<Boolean> heartbeat(String executorId, long epoch);

  CompletableFuture<List<ExecutorRecord>> listExecutors();

  /** ACTIVE -> EVICTED if the record still has this epoch and its lease has expired by the store's clock. */
  CompletableFuture<Boolean> evict(String executorId, long epoch, String evictedBy);

  // ---- Flows ----
  /** Inserts the Flow's first checkpoint (`BEFORE_FLOW`), owned by the caller. Fails if the FlowId exists. */
  CompletableFuture<Void> create(FlowRecord record);

  /** Conditional write: succeeds only if owner == (executorId, epoch) and version == expectedVersion. */
  CompletableFuture<Boolean> checkpoint(Owner owner, long expectedVersion, FlowCheckpoint checkpoint);

  CompletableFuture<Optional<FlowRecord>> get(FlowId flowId);

  /**
   * Atomically takes ownership of up to `limit` orphaned RUNNING Flows of the given types, with
   * executeAt <= now + lookahead. A Flow is orphaned if it has no owner, or its owner's executor record
   * is EVICTED or has a different epoch.
   */
  CompletableFuture<List<FlowRecord>> claimOrphans(Owner newOwner, Set<String> flowTypeNames, Duration lookahead, int limit);

  /** Sets owner = null, conditional on the current owner. Used by graceful shutdown and parking. */
  CompletableFuture<Boolean> release(Owner owner, FlowId flowId);
}
```

Records:

- `ExecutorRecord`: `executorId`, `epoch`, `status` (`ACTIVE` / `EVICTED`), `lastHeartbeat`,
  `leaseDuration`, `evictedBy`, `flowTypeNames` it can run.
- `FlowRecord`: the serialized `FlowCheckpoint` + `flowTypeName`, `ownerExecutorId`, `ownerEpoch`,
  `flowTypeVersion`, `createdAt`, `updatedAt`.

**The Flow type name must be stored outside the serialized checkpoint**, as its own column: decoding the
checkpoint needs the Flow's `@Persistent(serializer)`, which is found by the Flow type, so the type can't
come from inside the bytes. EventProfile states have the same need, already met: their names are the keys
of `eventProfileStates`, outside their bytes.

The repository has no database yet. Candidates for the first real implementation: JDBC (PostgreSQL /
SQLite, conditional `UPDATE ... WHERE owner = ? AND owner_epoch = ? AND version = ?`), or a key-value
store with compare-and-set.

## Ownership

- On start, an executor `register`s and gets an **epoch**: a fencing token, incremented on every
  registration, including restarts with the same `executorId`.
- A Flow is owned by `(ownerExecutorId, ownerEpoch)`. `runFlow` creates it owned by the caller;
  `claimOrphans` transfers it.
- Each owner keeps the last `version` it wrote, in memory, per Flow.

### Fencing

Every checkpoint is a conditional write on `(owner, epoch, version)`. A rejected write means another
executor took the Flow over, so the local copy is stale: the save fails with `FlowPersistenceException`
(see [Failed saves](#failed-saves)), and the Flow continues on the new owner. This makes the
store the single source of truth even if a "dead" executor is actually alive (GC pause, network
partition).

### Self-fencing

Fencing only catches a zombie on its next checkpoint, which can be far away (long Steps, long delays).
Additionally, if an executor can't heartbeat successfully for `leaseDuration - safetyMargin` (measured with
its local monotonic clock, from the start of the last successful heartbeat), it assumes it's being evicted
and marks all its Flows as not savable (see [Failed saves](#failed-saves)). If a heartbeat returns
`false`, it marks them immediately, then `register`s again with a new epoch and starts fresh. A marked Flow
isn't stopped in the middle of a Step: it fails with `FlowPersistenceException` at its next save, and
nothing it did after the mark is persisted.

## Watching, eviction, and pick-up

Every executor runs the same loops, on a separate executor from Flower's scheduler:

1. **Heartbeat**, every `heartbeatInterval` (e.g. `leaseDuration / 3`).
2. **Watch**: every `watchInterval`, `listExecutors()`; for each `ACTIVE` executor whose lease expired by
   the store's clock, `evict(executorId, epoch)`. Several executors may race to evict the same one;
   the conditional update makes exactly one succeed, and the others are no-ops.
3. **Pick-up**: every `pickupInterval` (with jitter), if below capacity,
   `claimOrphans(me, myFlowTypes, lookahead, freeCapacity)`, and `resumeFlow` each claimed record.

Notes:

- Eviction is a single executor-record update. Its Flows aren't rewritten: they become orphaned because
  their owner's record is `EVICTED`, or has a newer epoch after a restart. This makes eviction O(1), and
  frees them atomically.
- An executor restarting with the same `executorId` gets a new epoch, so its own previous Flows are
  orphaned, and are picked up by any executor, including itself.
- `claimOrphans` only takes Flows whose `executeAt` is within `lookahead`, so long-delayed Flows aren't
  held in memory by whoever happened to claim them.
- **Parking** (later): an owner can `release` a Flow waiting for a long delay instead of keeping a timer;
  pick-up claims it again when it's due. This is the "delayed Transitions the persistence layer can take
  over" item in Flower's `todo.txt`.
- Load balancing is just "claim up to free capacity, with jitter"; running Flows aren't rebalanced.
- **`executeAt` and clocks.** Today `executeAt` is the saving executor's `now()` plus the Transition's delay.
  With several executors, it should follow the store's clock like every other time comparison: e.g. save
  the remaining delay, and let the store stamp the save time, so `executeAt` = store's save time + delay.
- **Attempt limit.** Each claim of a Flow counts as an attempt, stored with it, with backoff between attempts.
  After N attempts without progress, the Flow is parked for a human instead of claimed again. A safety net
  for deterministic failures the save can't recognise (e.g. a Step that always crashes the executor): each
  attempt re-runs the work since the last checkpoint, side effects included. Serialization bugs don't need it:
  they end the Flow as failed (see [Failed saves](#failed-saves)).

## Child Flows

Today a parent waits for a child via an in-memory `CompletableFuture` (`FlowRunner.activeFlows` /
`flowsCache`). After a restart:

- if the parent re-runs the Step that started the child, it would start a duplicate child. Child
  `FlowId`s therefore become deterministic: `parentFlowId + Step name + checkpoint version + ordinal of
  the child within the Step iteration`. `runChildFlow` with an existing id attaches to the existing child
  instead of creating a new one;
- the child may be running on another executor: `FlowRepoPrm.getFlowFuture` falls back to the store, and
  returns a future completed when the child's final record appears (the pick-up loop polls watched
  FlowIds, or the store notifies);
- the child's result is read from its final record and deserialized with the child's serializer.

This is the most invasive part, and can be shipped last: until then, persistent Flows can't start or
wait for child Flows (validated in `initialize()`).

## Phases

1. **Core hooks**: done (H4, H8-H12, H14), except H5 and H13 (`usesEventBus`, for the `@EventBus` check).
2. **Persistence module, single executor**: done: state codec, minimal `FlowStore` SPI (in-memory in tests),
   the persistence EventProfile, startup validation (except `@EventBus`). Next: resume on restart, with tests that resume Flows
   from each saved checkpoint and compare the outcome with an uninterrupted run. Then ownership and fencing.
   For resume, the layer sets the restored `PersistenceProfile` state's store version before passing it to
   `FlowResume` (DI then injects the store): the resumed Flow's next save is accepted.
3. **Cluster**: heartbeats, watching, eviction, pick-up, self-fencing, graceful shutdown (H7).
   Tests with several `Flower` instances sharing an in-memory store, killing executors, and simulating
   pauses (zombie executors).
4. **Real store** (JDBC).
5. **Child Flows (H6)** and parking.

## Open questions

1. Checkpoint frequency: every Step iteration (simple, safest), only on Step change, or configurable per
   Flow / Step (e.g. skip checkpoints for cheap, idempotent loops)?
2. ~~Opt-in mechanism~~: decided, `@Persistent` / `@Persist` in the persistence package (see
   [Annotations](#annotations)).
3. Code upgrades: `@Persistent(version)` is stored in records; how migrations are written and when old
   records are rejected is still open.
4. ~~What should a `FlowFuture` returned by `runFlow` do when the Flow continues elsewhere~~: decided, it
   fails with `FlowPersistenceException` (see [Failed saves](#failed-saves)).
5. Store backend for Poplavok: which database, if any, is acceptable to run alongside the bots?
