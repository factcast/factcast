# PetClinic use cases

Clinic staff use PetClinic to find owners, maintain pet records, manage visits and look up veterinarians. See [Run locally](README.md#run-locally) to start the sample clinic. The [glossary](GLOSSARY.md) defines the terms used below.

[PetClinicQueries](src/main/java/org/factcast/example/petclinic/service/PetClinicQueries.java) reads clinic records from projections. [PetClinicCommands](src/main/java/org/factcast/example/petclinic/service/PetClinicCommands.java) coordinates changes and publishes domain events. Registration, booking and catalog additions return the ID of the new record.

## A first tour through the code

Follow one owner from a form to a fact and back to the screen. The [use case tables](#use-case-reference) below list the other commands and queries.

### 1. Publish one event

Start with `registerOwner` in [PetClinicCommands](src/main/java/org/factcast/example/petclinic/service/PetClinicCommands.java). It generates a UUID, asks [Owner.register](src/main/java/org/factcast/example/petclinic/projections/aggregates/Owner.java) to validate the details and build an [OwnerRegisteredV1](../factcast-example-petclinic-events/src/main/java/org/factcast/example/petclinic/events/OwnerRegisteredV1.java), and calls `factus.publish`. The new owner has no prior state to load.

### 2. Read a snapshot projection

Open the owner in the UI and follow `findOwner` in [PetClinicQueries](src/main/java/org/factcast/example/petclinic/service/PetClinicQueries.java). Factus restores the latest available snapshot of [OwnerIndex](src/main/java/org/factcast/example/petclinic/projections/OwnerIndex.java) and applies subsequent events. The handler for `OwnerRegisteredV1` adds the details to a map. The query combines them with the owner's pets from [PetIndex](src/main/java/org/factcast/example/petclinic/projections/PetIndex.java). A newly registered owner has an empty list.

#### Event versions, snapshot revisions and fact IDs

Suppose you reschedule Pip's annual checkup twice. Both changes refer to the same visit UUID. Each change produces a separate fact.

| Identifier | What it tells you |
| --- | --- |
| Event version | Both facts use version `1` of the [VisitRescheduled](../factcast-example-petclinic-events/src/main/java/org/factcast/example/petclinic/events/VisitRescheduledV1.java) event schema. |
| Snapshot revision | The [Visit aggregate](src/main/java/org/factcast/example/petclinic/projections/aggregates/Visit.java) declares `@ProjectionMetaData(revisionId = "5")`. This identifies the snapshot format and stays the same when the appointment moves. |
| Fact ID | Each rescheduling has its own UUID. The [optimistic form locking example](src/test/java/org/factcast/example/petclinic/examples/OptimisticFormLockingExampleTest.java) uses the ID of the fact that set the displayed date to detect a later change. |

PetClinic keeps snapshots in memory. Restarting the web application clears them, so Factus replays the visit's facts the next time a command loads that aggregate. With a persistent cache, choose a new `revisionId` when the aggregate can no longer use older snapshots safely.

### 3. Lock on one aggregate

Compare `registerOwner` with `recordPetDeath`. The second command needs the history of one pet. With `factus.withLockOn(Pet.class, petId)`, Factus derives the lock from the handlers on the [Pet aggregate](src/main/java/org/factcast/example/petclinic/projections/aggregates/Pet.java) and supplies the current pet to each attempt. The pet rejects a death date before a completed visit. If the date is valid, the service calls `tx.publish` with the resulting `PetDeceased` event. Only event handlers update the aggregate's state.

Which concurrent writes trigger a retry? A `VisitCompleted` for this pet does, because `Pet` tracks attendance. Compare that with `editOwner`. A `VisitBooked` carries the owner ID, but `Owner` has no handler for bookings, so the edit can proceed. If someone deletes the owner during the edit, `OwnerDeleted` triggers a retry and the edit fails.

### 4. Lock on a snapshot projection to enforce uniqueness

User creation exists to demonstrate username uniqueness. Try **Setup → Create User** twice with the same name. The clinic has no user sign-in. A successful command publishes `UserCreated` with a user UUID and a unique username. It grants no event store access.

Two requests can both see that `alex` is available. Each generates a different user UUID, so locking on either UUID would miss the conflict. In `createUser`, `factus.withLockOn(UserIndex.class)` covers the facts tracked by [UserIndex](src/main/java/org/factcast/example/petclinic/projections/UserIndex.java). Each attempt checks the shared set of usernames before publishing.

If another registration commits during the attempt, Factus refreshes the index and repeats the check. The [integration tests](src/test/java/org/factcast/example/petclinic/service/PetClinicUseCasesIntegrationTest.java) demonstrate both outcomes.

- If the other request claimed `alex`, the retry reports “Username already exists”. Only one `UserCreated` event is stored.
- If the other request claimed a different name, the retry succeeds with the original user UUID.

#### Run a callback after a successful attempt

[OnSuccessExampleTest](src/test/java/org/factcast/example/petclinic/examples/OnSuccessExampleTest.java) registers `robin` while a second request registers `jamie`. The first request takes two attempts. Only the second attempt's `tx.onSuccess` callback runs, and the store contains one registration for `robin`. Submitting the same name again aborts without running the callback.

The callback runs in the application after publication. If it throws, the fact stays published. A process crash can prevent the callback from running, so use it only for work that can tolerate missed delivery.

### 5. Compare projection types

| Example | When it updates | What to try |
| --- | --- | --- |
| [PetIndex](src/main/java/org/factcast/example/petclinic/projections/PetIndex.java) | Factus catches up a snapshot projection when it is fetched. | Transfer a pet and look up its new owner. |
| [VisitIndex](src/main/java/org/factcast/example/petclinic/projections/VisitIndex.java) | A subscription catches up at startup and follows the stream in the background. | Add a visit. The list can briefly lag behind the detail page. |
| [VisitHistory](src/main/java/org/factcast/example/petclinic/projections/VisitHistory.java) | Each request creates a fresh managed projection and replays events for one visit ID or a set of pet IDs. | Open a pet's history after a transfer. The earlier visits follow the pet. |
| [VetIndex](src/main/java/org/factcast/example/petclinic/projections/VetIndex.java) | One shared managed projection catches up before each directory lookup and each optimistic lock attempt. | Assign a specialty and open the vet again. |
| [PetTypeCatalog](src/main/java/org/factcast/example/petclinic/projections/PetTypeCatalog.java) | Spring updates one shared managed projection at startup and waits 30 seconds between updates by default. | Rename a type. The pet page can show the new name before the selection list refreshes. Both use the same UUID. |

`VisitIndex` and `VisitHistory` share [VisitRecords](src/main/java/org/factcast/example/petclinic/projections/VisitRecords.java) to apply events to independent sets of immutable views. The owner page requests all its pets' visits in one update. The clinic-wide visit list checks the pet snapshot to omit deleted visits while the subscription catches up.

#### How long does a managed projection live?

PetClinic decides when to update a managed projection and how long to keep it. On each update, Factus applies matching facts after the instance's last stream position.

Open the same visit twice and follow `findVisit` in [PetClinicQueries](src/main/java/org/factcast/example/petclinic/service/PetClinicQueries.java). Each call creates a new `VisitHistory`, so Factus replays that visit's history both times. Spring keeps one `VetIndex` and one `PetTypeCatalog` for the life of the application. Each update resumes where the previous one stopped.

Both shared projections use `onComplete()` to replace the previous view with a new immutable one once Factus finishes applying the events. While an update runs, readers can still use the previous view. For example, when you register a vet with two specialties, the vet first appears in the directory with both specialties already assigned.

Follow `assignSpecialtyToVet` into `changeDirectory`. Calling `factus.withLockOn(vetIndex)` updates the shared managed projection before each attempt. The command checks the selected specialty against that directory. If an assignment races with deletion, the retry sees either an unavailable specialty or an assignment that prevents deletion.

### 6. Coordinate multiple aggregates

Look at `transferOwnership`. The pet checks that it still belongs to the expected owner, and the service checks the receiving owner and pet name. The command uses an explicit `FactSpec` for each of the pet and receiving owner IDs so that changes to either can trigger a retry. A request to transfer Max from John to Peter cannot silently become a transfer from Mary to Peter.

Every visit event carries the pet ID. For a visit change the service locks on that ID, checks that the visit belongs to the pet and loads both aggregates inside the attempt. A concurrent transfer or death triggers a retry. For a batch example, follow `deleteOwner`, which publishes all associated visit, pet and owner deletions together.

#### How one transfer updates three aggregates

When John transfers Max to Peter, PetClinic publishes one [PetOwnershipTransferredV1](../factcast-example-petclinic-events/src/main/java/org/factcast/example/petclinic/events/PetOwnershipTransferredV1.java). The fact header lists all three UUIDs. The payload tells each aggregate which role its ID plays.

| Aggregate | Matching payload field | What the handler does |
| --- | --- | --- |
| John, the previous owner | `previousOwnerId` | Removes Max from John's pets. |
| Peter, the new owner | `newOwnerId` | Adds Max to Peter's pets. |
| Max, the pet | `petId` | Records Peter as the current owner. |

The [Pet](src/main/java/org/factcast/example/petclinic/projections/aggregates/Pet.java) handler uses `@FilterByAggIdProperty("petId")`. The [Owner](src/main/java/org/factcast/example/petclinic/projections/aggregates/Owner.java) handler needs two ways to match. Its annotation selects `previousOwnerId`, and `Owner.postprocess()` adds a separate `FactSpec` for `newOwnerId`. Either specification can match, so the same handler runs for both owners. Looking up an owner with Max's UUID matches neither role.

Run `oneTransferUpdatesBothOwnerAggregatesAndThePet` in [PetClinicUseCasesIntegrationTest](src/test/java/org/factcast/example/petclinic/service/PetClinicUseCasesIntegrationTest.java) to see all three aggregates before and after the transfer.

### 7. Explore optional editing policies

Factus checks for concurrent writes during a lock attempt. What happens when two people have had a form open for several minutes is an application decision.

PetClinic uses **last successful edit wins** for ordinary changes. Saving a full owner form can overwrite another user's address correction. A vet rename leaves specialty assignments intact. Correcting a visit description leaves its schedule intact because the two tasks publish different events. A second reschedule can replace the first. Cancellation and completion apply to the current open appointment, even if it moved. A closed visit still cannot be rescheduled or closed again.

Two executable examples show alternatives. They use the clinic's events and a test event store. The regular forms need neither policy.

- [ThreeWayMergeExampleTest](src/test/java/org/factcast/example/petclinic/examples/ThreeWayMergeExampleTest.java) compares the original owner, the proposed edit and the latest record. Alice's phone correction can coexist with Bob's address change. Competing phone corrections fail.
- [OptimisticFormLockingExampleTest](src/test/java/org/factcast/example/petclinic/examples/OptimisticFormLockingExampleTest.java) uses the [fact ID](#event-versions-snapshot-revisions-and-fact-ids) to detect a move away and back to the same date, then accepts a fresh submission after review.

The integration tests use PostgreSQL in Testcontainers. With Docker available, run both editing examples and the callback example from the repository root.

```sh
./mvnw -pl :factcast-example-petclinic-application -am \
  -Dtest=PetClinicArchitectureTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=OnSuccessExampleTest,ThreeWayMergeExampleTest,OptimisticFormLockingExampleTest \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
```

## Use case reference

### Owners, pets and new visits

These workflows follow [Spring PetClinic](https://github.com/spring-projects/spring-petclinic). Each successful change produces the corresponding [domain event](../factcast-example-petclinic-events/src/main/java/org/factcast/example/petclinic/events).

| Use case | Intended outcome | Event | Command method |
| --- | --- | --- | --- |
| Register an owner | Open one record for a new owner. Staff can add pets now or later. | `OwnerRegistered` | `registerOwner` |
| Edit an owner | Update the owner's details while keeping their pets linked to the same record. | `OwnerDetailsChanged` | `editOwner` |
| Register a pet | Add a pet to an existing owner, choose its type and record its name and birth date. | `PetRegistered` | `registerPet` |
| Edit a pet | Rename a pet or correct its details while preserving its owner and visit history. | `PetDetailsChanged` | `editPet` |
| Add a visit | Choose a registered pet, enter a past, current or future date and record the reason for the visit. Confirm attendance separately. | `VisitBooked` | `addVisit` |

A pet's birth date cannot be in the future. Pet names must be unique within an owner's record, including after a rename. Two different owners can each have a pet named Max.

Choose a pet from **Visits → Add Visit** or open the visit form from its owner's page. Both paths use the same form. On every lock attempt, the pet checks that it still belongs to the owner in the URL. If ownership changes while the form is open, review the new owner before saving the proposed date and description.

### Existing visits and changes in a pet's life

These workflows extend the original Spring PetClinic application.

| Use case | Intended outcome | Event | Command method |
| --- | --- | --- | --- |
| Change a visit description | Correct the reason for an open or closed visit while preserving its dates and status. | `VisitDescriptionChanged` | `changeVisitDescription` |
| Reschedule a visit | Move the same booking to another date and retain its previous date in the history. | `VisitRescheduled` | `rescheduleVisit` |
| Cancel a visit | Remove the booking from the active schedule while retaining the cancellation and its date in the pet's history. | `VisitCancelled` | `cancelVisit` |
| Complete a visit | Confirm that the pet attended and record when the visit took place. Passing the scheduled date alone does not complete a visit. | `VisitCompleted` | `completeVisit` |
| Transfer ownership | Move a pet from one registered owner to another. Both owners' histories reflect the transfer, and the pet keeps its identity and visit history. | `PetOwnershipTransferred` | `transferOwnership` |
| Record a pet's death | Mark the pet as deceased while preserving its history. Record the date of death even if the clinic learns of it later. | `PetDeceased` | `recordPetDeath` |

#### Keeping visits within a pet's lifetime

The clinic can confirm attendance on the day a pet was born or died. It rejects attendance outside that range. The same rule applies when staff correct a birth date or report a death after recording visits.

Both `Visit` and [`Pet`](src/main/java/org/factcast/example/petclinic/projections/aggregates/Pet.java) handle `VisitCompleted`. The visit closes, and the pet remembers the date of attendance by visit ID. Deleting a visit removes that date from the check. A scheduled appointment alone places no constraint on the date of death.

Inside each optimistic lock attempt, `PetClinicCommands` loads the pet and asks it to decide whether the change is valid. For example, `Pet.recordDeath` returns a `PetDeceased` event. The service publishes it. If a completion is recorded concurrently, Factus retries the decision using the updated history.

### Delete clinic records

| Use case | Intended outcome | Events | Command method |
| --- | --- | --- | --- |
| Delete a visit | Remove the visit from the pet's history. Cancel it instead to keep a record of the booking. | `VisitDeleted` | `deleteVisit` |
| Delete a pet | Remove the pet and its visits from the clinic's current records. | `VisitDeleted` for each visit, then `PetDeleted` | `deletePet` |
| Delete an owner | Remove the owner, their current pets and those pets' visits. Pets already transferred to another owner keep their histories. | `VisitDeleted` and `PetDeleted` as above for each pet, then `OwnerDeleted` | `deleteOwner` |

#### Atomic publication across aggregates

One call to `factus.publish(List.of(owner, pet))` stores both registrations or neither. In [`storesNeitherRegistrationWhenThePetNameViolatesTheSchema`](src/test/java/org/factcast/example/petclinic/service/PetClinicUseCasesIntegrationTest.java), the pet's blank name causes the store to reject the whole list. This guarantee requires no optimistic lock.

Suppose an owner has one pet with two visits. In a single lock attempt, `deleteOwner` calls the same helper as `deletePet` to queue two `VisitDeleted` events followed by `PetDeleted`. It then queues `OwnerDeleted`. FactCast stores all four facts together or none of them. The original facts remain in the event store.

### Set up the pet type catalog and vet directory

Spring PetClinic [preloads these records](https://github.com/spring-projects/spring-petclinic/blob/main/src/main/resources/db/h2/data.sql). In this application, replaying the following events should rebuild the catalog and directory.

| Use case | Intended outcome | Event | Command method |
| --- | --- | --- | --- |
| Add a pet type | Make a category such as dog or cat available for pet registration and editing. | `PetTypeAdded` | `addPetType` |
| Rename a pet type | Change the label for every pet of that type with a single catalog event. | `PetTypeRenamed` | `renamePetType` |
| Delete a pet type | Remove a category only when no pet uses it. | `PetTypeDeleted` | `deletePetType` |
| Register a veterinarian | Add a vet and any initial specialty assignments to the directory together. | `VetRegistered`, then one `SpecialtyAssignedToVet` per selected specialty | `registerVet` |
| Rename a veterinarian | Correct a vet's name. Preserve all specialty assignments. | `VetRenamed` | `renameVet` |
| Delete a veterinarian | Remove the vet from the directory and keep their specialties available to other vets. | `VetDeleted` | `deleteVet` |
| Add a specialty | Make an area of practice such as surgery available for assignment to multiple vets. | `SpecialtyAdded` | `addSpecialty` |
| Rename a specialty | Update the label wherever the specialty is assigned. | `SpecialtyRenamed` | `renameSpecialty` |
| Delete a specialty | Remove a specialty only when no vet has it. | `SpecialtyDeleted` | `deleteSpecialty` |
| Assign a specialty to a vet | List an existing specialty for a vet while retaining their other specialties. | `SpecialtyAssignedToVet` | `assignSpecialtyToVet` |
| Remove a specialty from a vet | Remove one existing assignment and keep the specialty available in the catalog. | `SpecialtyRemovedFromVet` | `removeSpecialtyFromVet` |

Pet type and specialty names must be unique within their respective catalogs. The clinic strips surrounding whitespace and keeps the chosen capitalization. For example, staff can rename `dog` to `Dog`, but they cannot add `DOG` as a second pet type.

#### Atomic publication when registering a vet

When staff register Dana King with nephrology and urology, [`registerVet`](src/main/java/org/factcast/example/petclinic/service/PetClinicCommands.java) calls `tx.publish` three times. Each call queues an event for the current attempt. FactCast stores all three facts atomically when the attempt succeeds.

If another request deletes a selected specialty during the attempt, Factus retries with an updated `VetIndex`. The specialty check then fails. Even though the command already queued `VetRegistered`, the store records neither the registration nor any assignments. The [integration tests](src/test/java/org/factcast/example/petclinic/service/PetClinicUseCasesIntegrationTest.java) show both outcomes.

#### Optimistic locking for pet types

When adding or renaming a type, the command checks name uniqueness against a fresh `PetIndex` snapshot. Only catalog additions, renames and deletions can trigger a retry of that check.

When deleting a type, the command locks on its UUID and checks whether any pet still uses it. Both `PetRegistered` and `PetDetailsChanged` include the selected type UUID in their aggregate IDs. If a pet is assigned that type concurrently, the delete retries and sees the assignment. If deletion wins, the pet command retries and rejects the missing type. A rename leaves the reference valid.

### Demonstrate optimistic locking

| Use case | Intended outcome | Event | Command method |
| --- | --- | --- | --- |
| Create a user | [Enforce username uniqueness](#4-lock-on-a-snapshot-projection-to-enforce-uniqueness) even when two requests try to register the same name. This example grants no sign-in or event store access. | `UserCreated` | `createUser` |

### Find and review records

The [lookup projections](src/main/java/org/factcast/example/petclinic/projections) handle events and build immutable [query results](src/main/java/org/factcast/example/petclinic/service/views). For example, `VisitHistory` handles a rescheduling event and replaces the affected `VisitView` record. Queries return these records without loading aggregates or publishing events. Visit history follows the pet ID across ownership changes.

Commands, aggregates and query results share the [domain values](src/main/java/org/factcast/example/petclinic/domain) `OwnerDetails` and `PetDetails`. The web controllers translate form submissions into these values and pass them to the application services.

Aggregates validate proposed changes before returning events. For example, `Pet` rejects a blank name, and the command service checks for duplicate names under the same owner inside the optimistic lock. The [event schemas](../factcast-example-petclinic-schema-registry/src/main/resources/petclinic) also reject blank required text from other publishers. When rebuilding a projection, handlers copy recorded values without applying today's command rules, so an older pet record with a blank name can still be read and corrected.

| Use case | What clinic staff can do | Query method |
| --- | --- | --- |
| Find an owner | Search by the beginning of a last name or leave the search blank to browse all owners. Open a single match directly, choose from multiple matches or refine a search that found none. | `findOwners` |
| View an owner | Review contact details, current pets and each pet's visit history. | `findOwner`, `petHistories` |
| Look up owner details | Open an owner's details for editing or choose a new owner for a pet. | `ownerDetails` |
| Browse pets | See each pet with its current owner, type and visit count. | `listPetSummaries` |
| Look up a pet | Find the current owner from a visit, or check that a pet still belongs to the owner in an edit or new visit link. | `findPet`, `findPetForOwner` |
| Review a pet's history | Check the pet's details, upcoming appointments and past visits. Distinguish completed visits from cancelled bookings and bookings whose date has passed without confirmation. | `petHistory` |
| Browse visits | See visits in date order with the pet and its current owner. Recent changes may take a moment to appear. | `listVisitSummaries` |
| Open a visit | See the latest scheduling history, the pet and its current owner, even if the pet changed owners after booking. | `findVisit` |
| Look up pet types | See the available types when registering or editing a pet, including types no pet has used yet. | `petTypes` |
| Browse veterinarians | See each vet and all their specialties, including vets with no listed specialty. | `listVets` |
| View a veterinarian | See the vet's assigned specialties and the remaining specialties available to assign. | `vetDetails` |
| Look up a veterinarian's name | Check the current name before correcting it. | `findVet` |
| Look up specialties | Browse the full catalog in Setup or choose initial specialties when registering a vet. | `specialties` |

## Thymeleaf interface

Start the event store and application with the same `FACTCAST_ACCESS_SECRETS_PETCLINIC` value. Open [Spring PetClinic](http://127.0.0.1:9966/) on the local machine. The [web controllers](src/main/java/org/factcast/example/petclinic/web) call `PetClinicQueries` for lookups and `PetClinicCommands` for changes. Links and selections use UUIDs. Forms submit a session-bound CSRF token. The local demo does not require sign-in.

| Where | Available actions |
| --- | --- |
| Owners | Search by last name or leave the field blank to browse all owners. Open an owner to edit their details, add a pet or delete the owner. |
| Pets | Browse all pets. Open a pet to edit it, add a visit, transfer ownership, record a death or delete the pet. |
| Visits | Browse all visits or add a visit. Open the date or description to see the history, change the description, reschedule, cancel, complete or delete. |
| Vets | Browse, register, rename and delete veterinarians. Select initial specialties at registration or assign and remove individual specialties on the vet’s page. |
| Setup | Add, rename or delete pet types and specialties. Try registering a unique username. |

If a selected specialty disappears before registration succeeds, the form explains what happened, refreshes the choices and keeps the vet's name and remaining selections. For an existing vet, the same conflict returns staff to the vet's page with a message.

Recording a visit does not confirm attendance. Cancellation and completion both close the visit. `VisitHistory` keeps the full schedule, description and outcome dates. `VisitView` uses today's date to display an overdue booking as unconfirmed while the visit remains open.

[Deleting an owner or pet](#delete-clinic-records) also removes the associated visits from current views. Only unused pet types and unassigned specialties can be deleted.
