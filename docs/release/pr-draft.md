## Summary

Recover the unpublished December 7 MLOps work that follows the original implementation in PR #10 (`866f462`, merged as `f411c59`). The December 8 commit `01330ea` attached the local checkout as a Gitlink. This branch contains the source changes as 18 individually attributed commits with source references, replayed onto the fetched `main` at `22b01f3`. [Commit mapping](../contributions/NOUR_GAIDA_SMARTCARE.md)

The branch retains main's one WildFly JVM, two separately packaged WARs, Web Push, and current roles, CSS, and MQTT contracts. It adds checksummed dataset preparation, experiment reproducibility, digest-pinned shadow scoring, bounded workers, persistent prediction delivery, authorized prediction history, and private monitoring.

Native TLS startup and certificate reload now verify prerequisites and restore the previous keystore on failure. CI checks both redirect hops and trusted TLS. CD verifies the exact CI bundle and runtime manifest and requires successful public health before activation. The image security gate scans the same application image IDs that passed native smoke and blocks export when the scan fails.

## Validation

Local Maven, Python, frontend, deployment policy, and certificate fixtures passed. The isolated native stack exercised trusted TLS, both WARs, role isolation, a rules-only alert, synthetic MQTT-through-prediction readback, same-SHA verification, and partial WAR rollback. [Validation and release gates](validation.md)

The rebuilt workers clear the two critical OS findings from the previous base. The high-severity OS findings still fail the image gate. The first production rollout also needs its exact hosted CI, a backup and restore rehearsal, verified host access, capacity evidence, and operator approval. Model promotion remains a separate shadow-only decision. The validation report records differences from the academic scope and the remaining evidence.

## Relationship to PR #17

Review the new PR independently. Ask PR #17's opener to link it and compare any still-useful branch-only fixes. Leave PR #17 and its source ref intact during that review. Its existing Gitlink and stale redirect assertion can remain as historical evidence. Closing or superseding it is a team decision.
