# cart-service

The shopping cart of a signed-in customer of the OMS marketplace: one cart per customer, with items of several stores
(ADR 0011).

```bash
./gradlew test                                      # unit and config tests
./gradlew integrationTest                           # real servers, Postgres and Kafka (Docker)
SPRING_PROFILES_ACTIVE=localdev ./gradlew bootRun   # against the local Postgres, Kafka and Keycloak (development repo)
(cd ../development/docker && ./apps.sh up cart-service)   # as a container (development repo, docs/local-apps.md)
```

Port 8108, actuator on 9108. Details for contributors: `CLAUDE.md`; system map: `domt97/oms-workspace`.
