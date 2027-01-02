# Spring PetClinic with FactCast and Factus

What happens when you reschedule a pet's checkup? In this version of [Spring PetClinic](https://github.com/spring-projects/spring-petclinic), the application publishes a `VisitRescheduled` event. FactCast stores it as a fact. Factus applies the fact to projections so the clinic can show both the new appointment and its date history.

## Run locally

Use JDK 21, a running Docker engine and two Bash terminals at the **repository root**. Keep ports `8080` (FactCast Server UI), `9090` (gRPC) and `9966` (PetClinic) free. The first run downloads a PostgreSQL 15 image.

**Terminal 1** — Build both Spring Boot applications and their dependencies with the repository's [Maven wrapper](../../../mvnw).

```bash
./mvnw -pl :factcast-example-petclinic-event-store,:factcast-example-petclinic-application -am -DskipTests package
```

Choose a nonempty password for this run. Enter it at the prompt in each terminal. The application uses it to authenticate as the [`petclinic` account](../factcast-example-petclinic-event-store/src/main/resources/factcast-access.json) over gRPC. Both processes listen only on localhost.

```bash
read -rsp 'Event store password: ' FACTCAST_ACCESS_SECRETS_PETCLINIC
echo
export FACTCAST_ACCESS_SECRETS_PETCLINIC
java -jar factcast-examples/factcast-example-petclinic/factcast-example-petclinic-event-store/target/petclinic-event-store.jar
```

**Terminal 2** — Wait for `Started PetClinicEventStore` in the first terminal. Start the web application with the same password.

```bash
read -rsp 'Event store password: ' FACTCAST_ACCESS_SECRETS_PETCLINIC
echo
export FACTCAST_ACCESS_SECRETS_PETCLINIC
java -jar factcast-examples/factcast-example-petclinic/factcast-example-petclinic-application/target/petclinic-application.jar
```

Open [PetClinic](http://127.0.0.1:9966/). The [sample data](../factcast-example-petclinic-event-store/src/main/java/org/factcast/example/petclinic/eventstore/TestData.java) gives you three owners, five pets and three vets.

**Try it** — Open **Pip** under **Maya Ortiz**, then select **Annual checkup**. Check **Date History**, choose **Reschedule Visit** and pick a different future date. The new date joins the previous two. The **Visits** list follows a background subscription and may take a moment to catch up.

### Inspect the facts

Click **FactCast Server UI** in the footer of any PetClinic page. A new tab opens with the `viewer` username and password filled in. Click **Log in** to inspect the clinic's facts.

The Server UI disables demo mode by default. This local example explicitly sets `factcast.ui.demo-mode=true` and supplies a read-only `viewer` account with a password generated at startup. Anyone who can reach the demo can use that account, so keep the example on localhost and use sample data only.

The [direct Server UI link](http://127.0.0.1:8080/) still offers an ordinary login. The footer adds only `demo=true` to the login URL. Start the event store with `--factcast.ui.demo-mode=false` to leave the form blank even when following the footer link.

1. Select `petclinic` under **Namespace** and `VisitRescheduled` under **Types**.
2. Click **Starting Serial**, choose **From scratch** and press **Query**.
3. Compare `previousVisitDate` and `newVisitDate` in the latest payload with Pip's date history. The header's `aggIds` link the fact to the owner, pet and visit.

The [PetNamePlugin](../factcast-example-petclinic-event-store/src/main/java/org/factcast/example/petclinic/eventstore/PetNamePlugin.java) displays Pip's name beside `petId`. Rename Pip and repeat the query after the subscription catches up. The name changes while the stored visit stays the same.

Stop the web application with Ctrl+C, then stop the event store. Restarting just the web application preserves your changes. Restarting the event store creates a fresh database and restores the sample clinic. Reports you explicitly save in the Server UI remain in `~/.factcast/petclinic/reports`.

## How the four modules fit together

```mermaid
flowchart LR
    app["Application · Thymeleaf and Factus"] <-->|gRPC on port 9090| store["Event store · FactCast and Server UI"]
    app -->|publishes and handles| events["Events · Java records"]
    store -->|seeds sample data with| events
    store -->|validates payloads against| registry["Schema registry · JSON Schemas"]
```

The [application](src/main/java/org/factcast/example/petclinic) and the [event store](../factcast-example-petclinic-event-store) are the two running processes. They share the [event records](../factcast-example-petclinic-events/src/main/java/org/factcast/example/petclinic/events). The [schema registry build](../factcast-example-petclinic-schema-registry/pom.xml) generates the registry from versioned schemas and examples. The store loads it from its classpath.

During Maven's `verify` phase, [PetClinicSmokeTest](src/test/java/org/factcast/example/petclinic/PetClinicSmokeTest.java) starts both packaged JARs on local ports with a fresh shared password. It checks Server UI sign-in, finds Pip's annual checkup, registers an owner through the web form and looks up the new owner in a separate session.

## Follow the code

| Question | Where to look |
| --- | --- |
| Who decides whether Pip's visit can move? | Follow `rescheduleVisit` in [PetClinicCommands](src/main/java/org/factcast/example/petclinic/service/PetClinicCommands.java) to the [Visit aggregate](src/main/java/org/factcast/example/petclinic/projections/aggregates/Visit.java). |
| What gets stored? | Compare [VisitRescheduledV1](../factcast-example-petclinic-events/src/main/java/org/factcast/example/petclinic/events/VisitRescheduledV1.java) with its [JSON Schema](../factcast-example-petclinic-schema-registry/src/main/resources/petclinic/VisitRescheduled/versions/1/schema.json). |
| Why can two pages update at different times? | Compare the snapshot, managed and subscribed projections in the [projection tour](use-cases.md#5-compare-projection-types). |
| What if two people make changes at once? | Compare [locking on one aggregate](use-cases.md#3-lock-on-one-aggregate) with [enforcing username uniqueness](use-cases.md#4-lock-on-a-snapshot-projection-to-enforce-uniqueness). |
| What happens to a callback when Factus retries? | Follow the [`tx.onSuccess` example](use-cases.md#run-a-callback-after-a-successful-attempt) through a retry and an abort. |

The [full walkthrough and use case reference](use-cases.md) connects each clinic task to its service method. The [glossary](GLOSSARY.md) explains the clinic's terminology.

## Deliberate simplifications

- **Local storage.** Testcontainers manages a disposable PostgreSQL database. Use sample data only.
- **Ordinary edits.** The last successful edit wins. Factus retries conflicts during a command. Detecting edits made while a form was open is a separate application policy. Two [executable examples](use-cases.md#7-explore-optional-editing-policies) explore alternatives.
- **User creation.** The clinic itself has no sign-in. **Setup → Create User** demonstrates optimistic locking on a shared index. Creating a clinic user grants no access to the event store or its Server UI.
