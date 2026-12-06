# flower-persistence

Flow state persistence for [Flower](https://github.com/flower-org/flower): the `com.flower.persistence`
package (`@Persistent` / `@Persist` annotations, `ResumePoint`, `FlowCheckpoint`, state serializers and
their default JSON implementations).

Depends on `flower`; the `flower` core never references this module.

Design: [flower/docs/persistence.md](https://github.com/flower-org/flower/blob/master/docs/persistence.md).
