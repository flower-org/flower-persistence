# flower-persistence

Flow state persistence for [Flower](https://github.com/flower-org/flower): saves `@Persistent` Flows to a
`FlowStore` at their checkpoints.

```java
Flower flower = new Flower();
FlowerPersistence.install(flower, store);   // store: your FlowStore implementation
flower.registerFlow(OrderFlow.class);
flower.initialize();
```

```java
@FlowType(firstStep = "PLACE_ORDER")
@Persistent
class OrderFlow {
  @State @Persist String symbol;        // saved
  @State @Nullable QuoteCache cache;    // not saved
  ...
}
```

For shared application dependencies, use Flower's
[Dependency Injection](https://github.com/flower-org/flower/blob/master/docs/dependency-injection.md).
Register DI profile instances before the Flows and EventProfiles that use them, and mark dependency fields
`@State(init = Init.INJECTED)`, without `@Persist`. See
[Dependency Injection and restored state](docs/persistence.md#dependency-injection-and-restored-state)
for registration, restoration and preset-value policies.

The `com.flower.persistence` package: `@Persistent` / `@Persist` / `@PersistField` annotations, `Checkpoint`,
`FlowCheckpoint`, state serializers and their default JSON implementations, `FlowerPersistence` (installs
persistence on an engine), `PersistenceProfile` (the saving EventProfile), `PersistenceDependencies` (its
Dependency Injection profile: store and checkpoints), and the `FlowStore` SPI (implemented by the application;
an in-memory one is in the tests). `FlowerPersistence.install` also validates the persistence annotations of
every registered Flow and its EventProfiles in `initialize()`, before any Flow can run. Resume and ownership
aren't implemented yet.

Depends on `flower`; the `flower` core never references this module.

Design: [docs/persistence.md](docs/persistence.md).
