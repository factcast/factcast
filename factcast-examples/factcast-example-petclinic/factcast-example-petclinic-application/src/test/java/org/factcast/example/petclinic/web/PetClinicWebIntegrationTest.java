/*
 * Copyright © 2017-2026 factcast.org
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.factcast.example.petclinic.web;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.factcast.example.petclinic.PetClinicTestApplication;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.projections.PetTypeCatalog;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.factcast.factus.Factus;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;

@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PetClinicWebIntegrationTest {
  private static final Duration PET_TYPE_REFRESH_DELAY = Duration.ofDays(1);
  private final HttpClient client =
      HttpClient.newBuilder()
          .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
          .build();
  private ConfigurableApplicationContext context;
  private PetClinicCommands commands;
  private PetClinicQueries queries;
  private URI base;

  @BeforeAll
  void start() {
    // Keep scheduled updates outside the test so an accidental catalog refresh is visible.
    context = PetClinicTestApplication.start(PET_TYPE_REFRESH_DELAY);
    commands = context.getBean(PetClinicCommands.class);
    queries = context.getBean(PetClinicQueries.class);
    base =
        URI.create(
            "http://127.0.0.1:"
                + context.getEnvironment().getRequiredProperty("local.server.port"));
  }

  @AfterAll
  void stop() {
    client.close();
    if (context != null) context.close();
  }

  @Test
  void explainsHowEachProjectionUpdatesItsView() throws Exception {
    assertThat(page("/owners/find").select(".projection").text())
        .contains("Snapshot projection", "OwnerIndex");
    assertThat(page("/pets").select(".projection").text())
        .contains("Snapshot projection", "PetIndex");
    assertThat(page("/visits").select(".projection").text())
        .contains("Subscribed projection", "VisitIndex", "Reload this page");
    assertThat(page("/vets").select(".projection").text())
        .contains("Managed projection", "On demand", "VetIndex");
    assertThat(page("/pettypes").select(".projection").text())
        .contains(
            "Managed projection",
            "Scheduled",
            "PetTypeCatalog",
            PET_TYPE_REFRESH_DELAY.toSeconds() + " seconds");
    for (String path : List.of("/specialties", "/specialties/new")) {
      assertThat(page(path).select(".projection").text())
          .contains("Managed projection", "On demand", "VetIndex", "optimistic lock attempt");
    }
    assertThat(page("/users/new").select(".projection").text()).contains("UserIndex");
  }

  @Test
  void autofocusesOnlyTheFirstTextFieldOnEachForm() throws Exception {
    String owner = "/owners/" + register("Brown");
    for (String path :
        List.of(
            "/",
            "/owners/find",
            "/owners/new",
            owner + "/edit",
            owner + "/pets/new",
            "/vets/new",
            "/pettypes/new",
            "/specialties/new",
            "/users/new")) {
      var document = page(path);
      var first =
          document.selectFirst("form input:not([type]), form input[type=text], form textarea");
      assertThat(document.select("[autofocus]")).as("Autofocus on %s", path).containsExactly(first);
    }
  }

  @Test
  void ownerPetAndVisitFormsUseTheSameUuidsAsTheDomain() throws Exception {
    UUID type = commands.addPetType("dog");
    String details =
        "firstName=Jo&lastName=Linden&address=2+Main+St&city=London&telephone=1234567890";
    String owner = redirect(submit("/owners/new", details));
    UUID id = UUID.fromString(owner.substring("/owners/".length()));
    assertThat(page(owner).text()).contains("Jo Linden", "Owner added.");
    assertThat(redirect(get("/owners?lastName=Lin"))).isEqualTo(owner);
    assertThat(page(owner + "/edit").select("#city").val()).isEqualTo("London");
    assertThat(redirect(submit(owner + "/edit", details.replace("London", "York"))))
        .isEqualTo(owner);
    assertThat(page(owner).text()).contains("Owner updated.", "York");

    String create = owner + "/pets/new";
    assertThat(page(create).select("option:contains(dog)")).isEmpty();
    refreshPetTypes();
    assertThat(page(create).select("option:contains(dog)").val()).isEqualTo(type.toString());
    String petData = "name=Pip&birthDate=2020-03-04&type=" + type;
    assertThat(redirect(submit(create, petData))).isEqualTo(owner);
    assertThat(page(owner).text()).contains("Pet added.", "Pip");
    var duplicate = html(submit(create, petData));
    assertThat(duplicate.text()).contains("already has a pet");
    assertThat(duplicate.select(".back").attr("href")).isEqualTo(owner);
    assertThat(duplicate.select(".back").text()).contains("Jo Linden");
    assertThat(duplicate.select("#pet-form").attr("action")).isEqualTo(create);
    UUID petId = queries.findOwner(id).orElseThrow().pets().getFirst().petId();
    String pet = owner + "/pets/" + petId;
    var links = page(owner).select("article a").eachAttr("href");
    assertThat(links).contains(pet + "/edit", pet + "/visits/new");
    var edit = page(pet + "/edit");
    assertThat(edit.select(".back").attr("href")).isEqualTo(owner);
    assertThat(edit.select(".back").text()).contains("Jo Linden");
    assertThat(edit.select(".projection").text()).contains("Aggregate", "Pet");
    assertThat(edit.select("option[selected]").val()).isEqualTo(type.toString());
    assertThat(edit.select("#birthDate").val()).isEqualTo("2020-03-04");
    assertThat(redirect(submit(pet + "/edit", petData.replace("Pip", "Poppy")))).isEqualTo(owner);
    assertThat(page(owner).text()).contains("Pet updated.", "Poppy");
    assertThat(redirect(submit(pet + "/visits/new", "date=2025-01-02&description=Checkup")))
        .isEqualTo(owner);
    var updatedOwner = page(owner);
    assertThat(updatedOwner.text()).contains("Poppy", "2025-01-02", "Checkup");
    assertThat(updatedOwner.select(".projection").text())
        .contains("VisitHistory", "single request");
    assertThat(page(pet + "/visits/new").text()).contains("Checkup");

    String other = "/owners/" + register("Moon") + "/pets/" + petId;
    assertThat(get(other + "/edit").statusCode()).isEqualTo(404);
    String csrf = edit.select("#pet-form input[name=_csrf]").val();
    assertThat(post(other + "/edit", petData + "&_csrf=" + csrf).statusCode()).isEqualTo(404);
    assertThat(get(other + "/visits/new").statusCode()).isEqualTo(404);
  }

  @Test
  void listsAndSearchesRecords() throws Exception {
    for (int i = 0; i < 6; i++) register("Parker");
    assertThat(page("/").select("#owners tbody tr")).hasSize(5);
    assertThat(page("/owners/find").select("form").attr("action")).isEqualTo("/owners");
    assertThat(page("/owners?lastName=Unknown").text()).contains("No owners found");
    var next = page("/owners?lastName=Park").select(".pages a").attr("href");
    assertThat(next).startsWith("/owners?").contains("page=2", "lastName=Park");
    assertThat(page(next).select("#owners tbody tr")).hasSize(1);
  }

  @Test
  void vetDetailsAndDirectoryShowChangesOnTheNextRead() throws Exception {
    UUID id = commands.registerVet("Jill", "Young");
    assertThat(page("/vets/" + id).text()).contains("Jill Young");
    assertThat(page("/vets.html").text()).contains("Jill Young");
    commands.deleteVet(id);
    assertThat(page("/vets.html").text()).doesNotContain("Jill Young");
    assertThat(get("/vets/" + id).statusCode()).isEqualTo(404);
  }

  @Test
  void rejectsInvalidInputAndUnprotectedPosts() throws Exception {
    var missing = get("/owners/123");
    assertThat(missing.statusCode()).isEqualTo(404);
    assertThat(missing.body()).contains("Record not found");
    assertThat(post("/owners/new", "").statusCode()).isEqualTo(403);
    var invalid = html(submit("/owners/new", "firstName=Jo&telephone=123"));
    assertThat(invalid.select("#firstName").val()).isEqualTo("Jo");
    assertThat(invalid.select(".feedback").text()).contains("10-digit");
    var pet =
        html(
            submit(
                "/owners/" + register("White") + "/pets/new",
                "name=Max&birthDate=2021-02-01&type=7"));
    assertThat(pet.select("select.invalid")).hasSize(1);
  }

  @Test
  void transfersPetsAndRetainsHistoryUntilDeletion() throws Exception {
    var previous = register("Snow");
    var current = register("Rose");
    UUID rabbit = commands.addPetType("rabbit");
    var petId =
        commands.registerPet(
            previous, new PetDetails("Snowball", LocalDate.of(2020, 1, 1), rabbit));
    var visitId = commands.addVisit(previous, petId, LocalDate.now(), "Exam");
    String pet = "/pets/" + petId;
    assertThat(listRow("/pets", pet).text()).contains("Snowball", "May Snow");
    var details = page(pet);
    assertThat(details.select(".projection").text()).contains("VisitHistory", "this pet’s ID");
    assertThat(details.select("#newOwnerId option").eachAttr("value"))
        .contains(current.toString())
        .doesNotContain(previous.toString());
    assertThat(action(pet, "/transfer", "newOwnerId=" + previous).text())
        .contains("different owner");
    assertThat(action(pet, "/transfer", "newOwnerId=" + current).text())
        .contains("Ownership transferred.", "May Rose", "Exam");
    var petRow = listRow("/pets", pet);
    assertThat(petRow.select("a[href='/owners/" + current + "']").text()).isEqualTo("May Rose");
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () -> {
              var visitRow = listRow("/visits", "/visits/" + visitId);
              assertThat(visitRow.select("a[href='" + pet + "']").text()).isEqualTo("Snowball");
              assertThat(visitRow.text()).contains("May Rose", "Exam").doesNotContain("May Snow");
            });
    assertThat(page("/owners/" + previous).text()).doesNotContain("Snowball");
    assertThat(action(pet, "/death", "diedOn=2019-01-01").text()).contains("Date of death");
    var deceased = action(pet, "/death", "diedOn=" + LocalDate.now());
    assertThat(deceased.text())
        .contains("Death recorded.", "Deceased", "Exam")
        .doesNotContain("Transfer Ownership", "Add Visit");
    action(pet, "/delete", "");
    assertThat(get(pet).statusCode()).isEqualTo(404);
    assertThat(get("/visits/" + visitId).statusCode()).isEqualTo(404);
    assertThat(page("/owners/" + current).text()).contains("May Rose");
  }

  @Test
  void rejectsATransferWhenThePetNoLongerBelongsToTheOwnerShownOnTheForm() throws Exception {
    UUID previous = register("Hill");
    UUID current = register("West");
    UUID proposed = register("Baker");
    UUID type = commands.addPetType("hamster");
    UUID pet =
        commands.registerPet(previous, new PetDetails("Ollie", LocalDate.of(2020, 1, 1), type));
    String path = "/pets/" + pet;
    var original = page(path);
    var transfer = original.select("form[action$='/transfer']");
    assertThat(transfer.select("input[type=hidden][name=previousOwnerId]").val())
        .isEqualTo(previous.toString());
    String fields = "newOwnerId=" + proposed;
    String token = transfer.select("input[name=_csrf]").val();
    assertThat(post(path + "/transfer", fields + "&_csrf=" + token).statusCode()).isEqualTo(400);

    commands.transferOwnership(pet, previous, current);
    var conflict = page(redirect(submit(original, path + "/transfer", fields)));
    assertThat(conflict.select("[role=alert]").text())
        .contains("Ownership has changed since you opened this page.");
    assertThat(conflict.select(".details a").attr("href")).isEqualTo("/owners/" + current);
    assertThat(conflict.select("input[name=previousOwnerId]").val()).isEqualTo(current.toString());
    assertThat(queries.findPet(pet).ownerId()).isEqualTo(current);
  }

  @Test
  void choosingAPetLinksToTheSameVisitFormAsTheOwnerPage() throws Exception {
    UUID owner = register("Archer");
    UUID type = commands.addPetType("Terrier");
    UUID pet = commands.registerPet(owner, new PetDetails("Juno", LocalDate.of(2020, 1, 1), type));
    String path = "/owners/" + owner + "/pets/" + pet + "/visits/new";
    var choice = page("/visits/new").select("tr:contains(Juno)");
    assertThat(choice.text()).contains("May Archer", "Terrier");
    assertThat(choice.select("a").attr("href")).isEqualTo(path);
    var form = page(path);
    assertThat(form.select("#visit-form").attr("action")).isEqualTo(path);
    assertThat(form.select("[autofocus]").attr("name")).isEqualTo("description");
    commands.recordPetDeath(pet, LocalDate.now());
    assertThat(page("/visits/new").select("a[href='" + path + "']")).isEmpty();
    commands.deleteOwner(owner);
  }

  @Test
  void preservesThePetVisitDraftAndRequiresConfirmationOfTheNewOwner() throws Exception {
    UUID original = register("Reed");
    UUID current = register("Cole");
    UUID type = commands.addPetType("Spaniel");
    UUID pet =
        commands.registerPet(original, new PetDetails("Bess", LocalDate.of(2020, 1, 1), type));
    String path = "/owners/" + original + "/pets/" + pet + "/visits/new";
    var form = page(path);
    var date = LocalDate.now().minusDays(1);
    String fields = "date=" + date + "&description=Checkup";
    commands.transferOwnership(pet, original, current);
    commands.deleteOwner(original);

    var review = html(submit(form, path, fields));

    assertThat(review.select("[role=alert]").text()).contains("Ownership has changed");
    assertThat(review.select("#visit-form").text())
        .contains("May Cole", "Confirm Owner and Add Visit");
    assertThat(review.select("#date").val()).isEqualTo(date.toString());
    assertThat(review.select("#description").val()).isEqualTo("Checkup");
    String updated = review.select("#visit-form").attr("action");
    assertThat(updated).isEqualTo("/owners/" + current + "/pets/" + pet + "/visits/new");
    assertThat(queries.findPetForOwner(current, pet).visitIds()).isEmpty();

    assertThat(redirect(submit(review, updated, fields))).isEqualTo("/owners/" + current);
    assertThat(queries.findPetForOwner(current, pet).visitIds()).hasSize(1);
  }

  @Test
  void managesAppointmentsAndCascadesOwnerDeletion() throws Exception {
    UUID owner = register("Gray");
    UUID cat = commands.addPetType("cat");
    UUID pet = commands.registerPet(owner, new PetDetails("Misty", LocalDate.of(2020, 1, 1), cat));
    var today = LocalDate.now();
    String path = "/owners/" + owner + "/pets/" + pet + "/visits/new";
    String fields = "description=Checkup&date=";
    assertThat(redirect(submit(path, fields + today.plusDays(2)))).isEqualTo("/owners/" + owner);
    String visit = "/visits/" + queries.findPetForOwner(owner, pet).visitIds().getFirst();
    var details = page(visit);
    assertThat(details.text()).contains("Misty", "scheduled");
    assertThat(details.select(".projection").text())
        .contains("Managed projection", "On demand", "VisitHistory", "this visit’s ID");
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(visitLinks()).contains(visit));
    assertThat(action(visit, "/reschedule", "newDate=" + today).text()).contains("future");
    assertThat(action(visit, "/reschedule", "newDate=" + today.plusDays(4)).text())
        .contains(today.plusDays(2) + " → " + today.plusDays(4));
    var beforeCompletion = action(visit, "/description", "description=Vaccination");
    assertThat(beforeCompletion.select(".details").text())
        .contains("Vaccination", today.plusDays(4).toString());
    assertThat(action(visit, "/complete", "completedOn=" + today).text())
        .contains("Vaccination", "Completed On")
        .doesNotContain("Reschedule Visit", "Cancel Visit");
    var stale = page(redirect(submit(beforeCompletion, visit + "/cancel", "")));
    assertThat(stale.text()).contains("already closed", "Completed On");
    assertThat(redirect(submit(path, fields + today.minusDays(1)))).isEqualTo("/owners/" + owner);
    String cancelled = "/visits/" + queries.findPetForOwner(owner, pet).visitIds().getLast();
    assertThat(action(cancelled, "/cancel", "").text())
        .contains("Cancelled On")
        .doesNotContain("Complete Visit");
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(visitLinks()).contains(cancelled));
    var afterDelete = action(cancelled, "/delete", "");
    assertThat(afterDelete.text()).contains("Visit deleted.", "VisitIndex");
    assertThat(afterDelete.select(".visit-list .reason a").eachAttr("href"))
        .doesNotContain(cancelled);
    assertThat(get(cancelled).statusCode()).isEqualTo(404);
    action("/owners/" + owner, "/delete", "");
    for (String deleted : List.of("/owners/" + owner, "/pets/" + pet, visit))
      assertThat(get(deleted).statusCode()).isEqualTo(404);
  }

  @Test
  void visitChangesRequireTheCorrectPetId() throws Exception {
    UUID owner = register("Hayes");
    UUID type = commands.addPetType("Chinchilla");
    var born = LocalDate.of(2020, 1, 1);
    UUID pet = commands.registerPet(owner, new PetDetails("Milo", born, type));
    UUID other = commands.registerPet(owner, new PetDetails("Luna", born, type));
    UUID visit = commands.addVisit(owner, pet, LocalDate.now().plusDays(1), "Exam");
    var before = queries.findVisit(visit);
    String path = "/visits/" + visit;
    var details = page(path);

    for (String task : List.of("description", "reschedule", "cancel", "complete", "delete")) {
      var field = details.select("form[action$='/" + task + "'] input[type=hidden][name=petId]");
      assertThat(field.val()).as(task).isEqualTo(pet.toString());
    }
    var field = details.select("form[action$='/cancel'] input[name=petId]");
    field.val(other.toString());
    assertThat(submit(details, path + "/cancel", "").statusCode()).isEqualTo(404);
    field.remove();
    assertThat(submit(details, path + "/cancel", "").statusCode()).isEqualTo(400);
    assertThat(queries.findVisit(visit)).isEqualTo(before);
    commands.deleteOwner(owner);
  }

  @Test
  void visitFormsOnlyChangeTheirOwnFields() throws Exception {
    UUID owner = register("Wren");
    UUID type = commands.addPetType("guinea pig");
    UUID pet = commands.registerPet(owner, new PetDetails("Pip", LocalDate.of(2020, 1, 1), type));
    var booked = LocalDate.now().plusDays(2);
    String visit = "/visits/" + commands.addVisit(owner, pet, booked, "Exam");
    var original = page(visit);
    assertThat(get(visit + "/edit").statusCode()).isEqualTo(404);
    assertThat(original.select("form[action$='/description'] [name]").eachAttr("name"))
        .containsExactlyInAnyOrder("_csrf", "petId", "description");
    assertThat(original.select("form[action$='/reschedule'] [name]").eachAttr("name"))
        .containsExactlyInAnyOrder("_csrf", "petId", "newDate");
    var moved = booked.plusDays(1);
    action(visit, "/reschedule", "newDate=" + moved);
    var corrected = page(redirect(submit(original, visit + "/description", "description=Vaccine")));
    assertThat(corrected.select(".details").text()).contains("Vaccine", moved.toString());

    var later = booked.plusDays(2);
    var rescheduled = page(redirect(submit(original, visit + "/reschedule", "newDate=" + later)));
    assertThat(rescheduled.select(".details").text()).contains("Vaccine", later.toString());
    commands.deleteOwner(owner);
  }

  @Test
  void keepsAnExistingPetsTypeSelectableUntilTheCatalogCatchesUp() throws Exception {
    UUID type = commands.addPetType("Ferret");
    UUID owner = register("Wood");
    UUID pet = commands.registerPet(owner, new PetDetails("Ash", LocalDate.of(2021, 3, 4), type));
    String edit = "/owners/" + owner + "/pets/" + pet + "/edit";

    assertThat(page("/owners/" + owner + "/pets/new").select("option:contains(Ferret)")).isEmpty();
    assertThat(page(edit).select("option[selected]").val()).isEqualTo(type.toString());
    assertThat(redirect(submit(edit, "name=Amber&birthDate=2021-03-04&type=" + type)))
        .isEqualTo("/owners/" + owner);
    assertThat(page("/pets/" + pet).text()).contains("Amber", "Ferret");
    assertThat(queries.petTypes()).doesNotContainKey(type);
  }

  @Test
  void validatesPetTypesAgainstCurrentStateWhileCatalogWaitsForRefresh() throws Exception {
    assertThat(redirect(submit("/pettypes/new", "name=Lizard"))).isEqualTo("/pettypes");
    var pending = page("/pettypes");
    assertThat(pending.text()).contains("next catalog refresh");
    assertThat(pending.select("tbody").text()).doesNotContain("Lizard");
    assertThat(html(submit("/pettypes/new", "name=Lizard")).text()).contains("already exists");
    assertThat(queries.petTypes()).doesNotContainValue("Lizard");

    refreshPetTypes();
    var catalog = page("/pettypes");
    assertThat(catalog.select("tbody td:first-child").eachText()).isSorted().contains("Lizard");
    String item = catalog.select("tr:contains(Lizard) a").attr("href");
    assertThat(item).startsWith("/pettypes/");
    assertThat(page(redirect(submit(item, "name=Gecko"))).select("tbody").text())
        .contains("Lizard")
        .doesNotContain("Gecko");
    UUID owner = register("Black");
    String create = "/owners/" + owner + "/pets/new";
    String type = item.substring(item.lastIndexOf('/') + 1);
    assertThat(page(create).select("option:contains(Lizard)").val()).isEqualTo(type);
    assertThat(redirect(submit(create, "name=Dot&birthDate=2021-03-04&type=" + type)))
        .isEqualTo("/owners/" + owner);
    var pet = queries.findOwner(owner).orElseThrow().pets().getFirst().petId();
    assertThat(page("/owners/" + owner).select("article .type").text()).isEqualTo("Gecko");
    assertThat(action(item, "/delete", "").text()).contains("in use");
    assertThat(queries.petTypes())
        .containsEntry(UUID.fromString(type), "Lizard")
        .doesNotContainValue("Gecko");
    String edit = "/owners/" + owner + "/pets/" + pet + "/edit";
    assertThat(page(edit).select("option[selected]").val()).isEqualTo(type);
    assertThat(redirect(submit(edit, "name=Sky&birthDate=2021-03-04&type=" + type)))
        .isEqualTo("/owners/" + owner);
    assertThat(page("/pets/" + pet).text()).contains("Sky", "Gecko");
    refreshPetTypes();
    assertThat(page(edit).select("option[selected]").text()).isEqualTo("Gecko");

    assertThat(page(redirect(submit(item, "name=Reptile"))).select("tbody").text())
        .contains("Gecko")
        .doesNotContain("Reptile");
    assertThat(page("/pets/" + pet).text()).contains("Reptile");
    refreshPetTypes();
    action("/pets/" + pet, "/delete", "");
    assertThat(action(item, "/delete", "").text()).contains("next catalog refresh", "Reptile");
    assertThat(html(submit(create, "name=Ray&birthDate=2021-03-04&type=" + type)).text())
        .contains("Unknown pet type");
    assertThat(queries.findOwner(owner).orElseThrow().pets()).isEmpty();
    assertThat(action(item, "/delete", "").text()).contains("already deleted");
    assertThat(page(redirect(submit(item, "name=Snake"))).text()).contains("already deleted");
    refreshPetTypes();
    assertThat(page("/pettypes").text()).doesNotContain("Reptile");
  }

  @Test
  void maintainsVetsAndSpecialties() throws Exception {
    String eye = addEntry("/specialties", "Ophthalmology");
    String dental = addEntry("/specialties", "Dentistry");
    String eyeId = eye.substring(eye.lastIndexOf('/') + 1);
    String dentalId = dental.substring(dental.lastIndexOf('/') + 1);
    String directory =
        redirect(submit("/vets/new", "firstName=Tom&lastName=Hill&specialties=" + eyeId));
    assertThat(directory).isEqualTo("/vets");
    assertThat(page(directory).text()).contains("Tom Hill");
    assertThat(action(eye, "/delete", "").text()).contains("in use");
    String vet = page(directory).select("a:contains(Tom Hill)").attr("href");
    assertThat(page(vet).text()).contains("Tom Hill", "Ophthalmology");
    redirect(submit(eye, "name=Vision"));
    var details = page(vet);
    assertThat(details.select(".tag").eachText()).containsExactly("Vision");
    var choices = details.select("#specialtyId option:gt(0)");
    assertThat(choices.eachAttr("value")).containsExactly(dentalId);
    assertThat(choices.eachText()).containsExactly("Dentistry");
    String renamePath = vet + "/rename";
    assertThat(details.select("a:contains(Rename Vet)").attr("href")).isEqualTo(renamePath);
    assertThat(get(vet + "/edit").statusCode()).isEqualTo(404);
    var rename = page(renamePath);
    assertThat(rename.select("[autofocus]").attr("name")).isEqualTo("firstName");
    assertThat(rename.select("form [name]").eachAttr("name"))
        .containsExactlyInAnyOrder("_csrf", "firstName", "lastName");

    // Another user assigns dentistry while the name correction form is open.
    assertThat(action(vet, "/specialties", "specialtyId=" + dentalId).select(".tag").eachText())
        .containsExactly("Dentistry", "Vision");
    assertThat(
            page(redirect(submit(details, vet + "/specialties", "specialtyId=" + dentalId))).text())
        .contains("Specialty already assigned");
    assertThat(page(directory).select("#vets tr:contains(Tom Hill) .tag").eachText())
        .containsExactly("Dentistry", "Vision");
    assertThat(redirect(submit(rename, renamePath, "firstName=Sam&lastName=Hill"))).isEqualTo(vet);
    var renamed = page(vet);
    assertThat(renamed.select("h1").text()).isEqualTo("Sam Hill");
    assertThat(renamed.select(".tag").eachText()).containsExactly("Dentistry", "Vision");

    String removeEye = vet + "/specialties/" + eyeId + "/remove";
    var removed = page(redirect(submit(renamed, removeEye, "")));
    assertThat(removed.select(".tag").eachText()).containsExactly("Dentistry");
    assertThat(removed.select("#specialtyId option:gt(0)").val()).isEqualTo(eyeId);
    assertThat(page(redirect(submit(renamed, removeEye, ""))).text())
        .contains("Specialty is not assigned");
    assertThat(action(vet, "/specialties/" + dentalId + "/remove", "").text())
        .contains("No specialties assigned");
    action(eye, "/delete", "");
    action(dental, "/delete", "");
    action(vet, "/delete", "");
    assertThat(get(vet).statusCode()).isEqualTo(404);
  }

  @Test
  void keepsVetRegistrationDetailsWhenASelectedSpecialtyDisappears() throws Exception {
    UUID available = commands.addSpecialty("Radiology");
    UUID removed = commands.addSpecialty("Pathology");
    String path = "/vets/new";
    var form = page(path);
    assertThat(form.select("input[name=specialties]").eachAttr("value"))
        .contains(available.toString(), removed.toString());
    commands.deleteSpecialty(removed);

    String fields =
        "firstName=Jo&lastName=Lane&specialties=" + available + "&specialties=" + removed;
    var review = html(submit(form, path, fields));

    assertThat(review.select("fieldset [role=alert]").text())
        .contains("This specialty is no longer available.");
    assertThat(review.select("input[name=firstName]").val()).isEqualTo("Jo");
    assertThat(review.select("input[name=lastName]").val()).isEqualTo("Lane");
    assertThat(review.select("input[name=specialties][checked]").eachAttr("value"))
        .containsExactly(available.toString());
    assertThat(review.select("input[name=specialties]").eachAttr("value"))
        .doesNotContain(removed.toString());
    commands.deleteSpecialty(available);
  }

  @Test
  void returnsToTheVetWhenASpecialtyDisappearsBeforeAssignment() throws Exception {
    UUID specialty = commands.addSpecialty("Neurology");
    UUID id = commands.registerVet("Jan", "Reed");
    String vet = "/vets/" + id;
    var details = page(vet);
    assertThat(details.select("#specialtyId option").eachAttr("value"))
        .contains(specialty.toString());
    commands.deleteSpecialty(specialty);

    String target = redirect(submit(details, vet + "/specialties", "specialtyId=" + specialty));

    assertThat(target).isEqualTo(vet);
    assertThat(page(target).select("[role=alert]").text())
        .contains("This specialty is no longer available.");
    assertThat(queries.findVet(id).specialtyIds()).isEmpty();
    commands.deleteVet(id);
    assertThat(submit(details, vet + "/specialties", "specialtyId=" + specialty).statusCode())
        .isEqualTo(404);
  }

  // Advance one refresh explicitly so web assertions can cover both sides of the scheduled update.
  private void refreshPetTypes() {
    context.getBean(Factus.class).update(context.getBean(PetTypeCatalog.class));
  }

  @Test
  void creatingAUserRequiresOnlyAUniqueUsername() throws Exception {
    String path = "/users/new";
    assertThat(page(path).select("form input:not([type=hidden])").eachAttr("name"))
        .containsExactly("username");
    assertThat(html(submit(path, "username=+")).select("input.invalid")).hasSize(1);
    assertThat(redirect(submit(path, "username=alex"))).isEqualTo(path);
    assertThat(page(path).text()).contains("User created.");
    assertThat(html(submit(path, "username=+alex+")).text()).contains("Username already exists");
  }

  @Test
  void protectsAllFormsAndRetiresJsonEndpoints() throws Exception {
    for (String path :
        List.of(
            "/vets/new",
            "/visits/new",
            "/pets/" + UUID.randomUUID() + "/delete",
            "/pettypes/new",
            "/specialties/new",
            "/users/new")) assertThat(post(path, "").statusCode()).isEqualTo(403);
    assertThat(get("/petclinic/api/owners").statusCode()).isEqualTo(404);
    assertThat(get("/petclinic/api/openapi.yml").statusCode()).isEqualTo(404);
  }

  private Element listRow(String path, String recordPath) throws Exception {
    String next = path;
    while (!next.isEmpty()) {
      var document = page(next);
      var row = document.selectFirst("tbody tr:has(a[href='" + recordPath + "'])");
      if (row != null) return row;
      next = document.select(".pages a:contains(Next)").attr("href");
    }
    throw new AssertionError("Missing row for " + recordPath + " in " + path);
  }

  private List<String> visitLinks() throws Exception {
    return page("/visits").select(".visit-list .reason a").eachAttr("href");
  }

  private String addEntry(String catalog, String name) throws Exception {
    assertThat(redirect(submit(catalog + "/new", "name=" + name))).isEqualTo(catalog);
    String path = page(catalog).select("tr:contains(" + name + ") a").attr("href");
    assertThat(path).startsWith(catalog + "/");
    return path;
  }

  private Document action(String path, String suffix, String fields) throws Exception {
    return page(redirect(submit(path, path + suffix, fields)));
  }

  private UUID register(String lastName) {
    return commands.registerOwner(
        new OwnerDetails("May", lastName, "1 Main St", "York", "1234567890"));
  }

  private HttpResponse<String> get(String path) throws Exception {
    assertThat(base.resolve(path).getAuthority()).isEqualTo(base.getAuthority());
    return client.send(
        HttpRequest.newBuilder(base.resolve(path)).GET().build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private Document page(String path) throws Exception {
    return html(get(path));
  }

  private Document html(HttpResponse<String> response) {
    assertThat(response.statusCode()).as("%s", response.uri()).isEqualTo(200);
    return Jsoup.parse(response.body());
  }

  private String redirect(HttpResponse<String> response) {
    assertThat(response.statusCode()).as("%s", response.uri()).isIn(302, 303);
    return URI.create(response.headers().firstValue("Location").orElseThrow()).getPath();
  }

  private HttpResponse<String> submit(String path, String fields) throws Exception {
    return submit(path, path, fields);
  }

  private HttpResponse<String> submit(String source, String path, String fields) throws Exception {
    return submit(page(source), path, fields);
  }

  private HttpResponse<String> submit(Document source, String path, String fields)
      throws Exception {
    var form = source.select("form[method=post][action='" + path + "']");
    assertThat(form.attr("action")).isEqualTo(path);
    var token = form.select("input[name=_csrf]").val();
    assertThat(token).isNotBlank();
    for (var hidden : form.select("input[type=hidden][name]:not([name^=_])")) {
      fields += "&" + hidden.attr("name") + "=" + URLEncoder.encode(hidden.val(), UTF_8);
    }
    return post(path, fields + "&_csrf=" + token);
  }

  private HttpResponse<String> post(String path, String fields) throws Exception {
    return client.send(
        HttpRequest.newBuilder(base.resolve(path))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(fields))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
