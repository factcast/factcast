# PetClinic use cases

Clinic staff use PetClinic to find owners, maintain pet records, manage visits and look up veterinarians. This document describes the intended behavior of the application. The [glossary](GLOSSARY.md) defines the terms used below.

[PetClinicQueries](src/main/java/org/factcast/example/petclinic/service/PetClinicQueries.java) reads clinic records from projections. [PetClinicCommands](src/main/java/org/factcast/example/petclinic/service/PetClinicCommands.java) validates changes and publishes domain events. Registration, booking and catalog additions return the ID of the new record.

Each [Factus aggregate](src/main/java/org/factcast/example/petclinic/projections/aggregates) handles events for its own ID. For example, booking a visit adds the visit ID to the pet's history and creates a visit with its own schedule. Rescheduling changes only the visit.

## Find and review records

The [lookup projections](src/main/java/org/factcast/example/petclinic/projections) handle events and build immutable [query results](src/main/java/org/factcast/example/petclinic/service/views). For example, `VisitHistory` handles a rescheduling event and replaces the affected `VisitView` record. Queries return these records without loading aggregates or publishing events. Visit history follows the pet ID across ownership changes.

Commands, aggregates and query results share the [domain values](src/main/java/org/factcast/example/petclinic/domain) `OwnerDetails` and `PetDetails`. The web controllers translate form submissions into these values and pass them to the application services.

| Use case | What clinic staff can do | Query method |
| --- | --- | --- |
| Find an owner | Search by the beginning of a last name or leave the search blank to browse all owners. Open a single match directly, choose from multiple matches or refine a search that found none. | `findOwners` |
| View an owner | Review contact details and see the pets currently registered to that owner. | `findOwner` |
| Review a pet's history | Check the pet's details, upcoming appointments and past visits. Distinguish completed visits from cancelled bookings and bookings whose date has passed without confirmation. | `petHistory` |
| Look up pet types | See the available types when registering or editing a pet, including types no pet has used yet. | `listPetTypes` |
| Browse veterinarians | See each vet and all their specialties, including vets with no listed specialty. | `listVets` |

### How the veterinarian directory stays current

Staff browse the directory more often than vets or their specialties change. Spring keeps one [VetIndex](src/main/java/org/factcast/example/petclinic/projections/VetIndex.java) per application instance. This Factus managed projection catches up at startup and then waits 30 seconds between refreshes by default (`petclinic.vet-index.refresh-delay=PT30S`). Each update resumes from the last processed position. While it runs, readers see the previous complete directory.

The directory, detail pages and edit forms all read the same scheduled view. Local and remote changes appear on the next refresh. Registering a vet returns staff to the directory because the new record may not be visible yet. The specialty catalog tracks assignment IDs so deletion checks can protect newly assigned specialties without refreshing the directory.

## Register owners and pets and book visits

These workflows follow [Spring PetClinic](https://github.com/spring-projects/spring-petclinic). Each successful change produces the corresponding [domain event](../factcast-example-petclinic-events/src/main/java/org/factcast/example/petclinic/events).

| Use case | Intended outcome | Event | Command method |
| --- | --- | --- | --- |
| Register an owner | Open one record for a new owner. Staff can add pets now or later. | `OwnerRegistered` | `registerOwner` |
| Edit an owner | Update or correct the owner's personal or contact details while keeping their pets linked to the same record. | `OwnerDetailsChanged` | `editOwner` |
| Register a pet | Add a pet to an existing owner, choose its type and record its name and birth date. | `PetRegistered` | `registerPet` |
| Edit a pet | Rename a pet or correct its details while preserving its owner and visit history. | `PetDetailsChanged` | `editPet` |
| Book a visit | Choose a registered pet, schedule a future date and record the reason for the visit. | `VisitBooked` | `bookVisit` |

A pet's birth date cannot be in the future. Pet names must be unique within an owner's record, including after a rename. Two different owners can each have a pet named Max.

## Manage existing visits and changes in a pet's life

These workflows extend the original Spring PetClinic application.

| Use case | Intended outcome | Event | Command method |
| --- | --- | --- | --- |
| Reschedule a visit | Move the same booking to another date and retain its previous date in the history. | `VisitRescheduled` | `rescheduleVisit` |
| Cancel a visit | Remove the booking from the active schedule while retaining the cancellation and its date in the pet's history. | `VisitCancelled` | `cancelVisit` |
| Complete a visit | Confirm that the pet attended and record when the visit took place. Passing the scheduled date alone does not complete a visit. | `VisitCompleted` | `completeVisit` |
| Transfer ownership | Move a pet from one registered owner to another. Both owners' histories reflect the transfer, and the pet keeps its identity and visit history. | `PetOwnershipTransferred` | `transferOwnership` |
| Record a pet's death | Mark the pet as deceased while preserving its history. Record the date of death even if the clinic learns of it later. | `PetDeceased` | `recordPetDeath` |

## Set up the pet type catalog and vet directory

Spring PetClinic [preloads these records](https://github.com/spring-projects/spring-petclinic/blob/main/src/main/resources/db/h2/data.sql). In this application, replaying the following events should rebuild the catalog and directory.

| Use case | Intended outcome | Event | Command method |
| --- | --- | --- | --- |
| Add a pet type | Make a category such as dog or cat available for pet registration and editing. | `PetTypeAdded` | `addPetType` |
| Register a veterinarian | List a vet in the directory even before any specialties are assigned. | `VetRegistered` | `registerVet` |
| Add a specialty | Make an area of practice such as surgery available for assignment to multiple vets. | `SpecialtyAdded` | `addSpecialty` |
| Assign a specialty to a vet | List an existing specialty for a vet while retaining their other specialties. | `SpecialtyAssignedToVet` | `assignSpecialtyToVet` |

## Thymeleaf interface

Start the event store and application with the same `FACTCAST_ACCESS_SECRETS_PETCLINIC` value. Open [Spring PetClinic](http://127.0.0.1:9966/) on the local machine. The [web controllers](src/main/java/org/factcast/example/petclinic/web) call `PetClinicQueries` for lookups and `PetClinicCommands` for changes. Links and selections use UUIDs. Forms submit a session-bound CSRF token. The local demo does not require sign-in.

| Where | Available actions |
| --- | --- |
| Owners | Search by last name or leave the field blank to browse all owners. Open an owner to edit their details, add a pet or delete the owner. |
| Pets | Browse all pets. Open a pet to edit it, add a visit, transfer ownership, record a death or delete the pet. |
| Visits | Browse all visits, book a future appointment or enter a past visit. Open the date or description to see the history, correct details, reschedule, cancel, complete or delete. |
| Vets | Browse, register, edit and delete veterinarians. Assign an additional specialty from the vet’s page or change the full selection when editing. |
| Setup | Add, rename or delete pet types and specialties. Create a clinic user with optional roles and password. |

Recording a visit does not confirm attendance. Correcting a mistake publishes `VisitDetailsChanged`. Moving an open appointment publishes `VisitRescheduled`. The visit retains its date history.

Deletion removes records from current views and preserves past facts. Deleting an owner also deletes their current pets and those pets’ visits. Deleting a pet deletes its visits. Only unused pet types and unassigned specialties can be deleted.

## Optimistic locking during user creation

Creating a clinic user publishes `UserCreated` with a unique username, an optional salted password hash, an enabled flag and roles. It does not grant event store access.

Two requests can both see that `alex` is available. Each generates a different user UUID, so locking on either UUID would miss the conflict. [PetClinicCommands.createUser](src/main/java/org/factcast/example/petclinic/service/PetClinicCommands.java) uses `factus.withLockOn(UserIndex.class)` to check the shared set of usernames instead.

Factus publishes only if the events tracked by `UserIndex` have stayed unchanged since the attempt began. If another registration commits first, Factus refreshes the index and repeats the check. The [integration tests](src/test/java/org/factcast/example/petclinic/service/PetClinicUseCasesIntegrationTest.java) demonstrate both outcomes.

- If the other request claimed `alex`, the retry reports “Username already exists”. Only one `UserCreated` event is stored.
- If the other request claimed a different name, the retry succeeds with the original user UUID and password hash.
