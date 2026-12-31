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

import static org.assertj.core.api.Assertions.assertThat;

import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.factcast.core.Fact;
import org.factcast.core.FactCast;
import org.factcast.core.spec.FactSpec;
import org.factcast.core.subscription.SubscriptionRequest;
import org.factcast.example.petclinic.PetClinicTestApplication;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.projections.VetIndex;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.factcast.factus.Factus;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.*;
import org.springframework.context.ConfigurableApplicationContext;

@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PetClinicWebIntegrationTest {
  private static final Duration VET_REFRESH_DELAY = Duration.ofDays(1);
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
    // Keep scheduled updates outside the test so an accidental directory refresh is visible.
    context = PetClinicTestApplication.start(VET_REFRESH_DELAY);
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
        .contains("Subscribed projection", "PetIndex");
    assertThat(page("/visits").select(".projection").text())
        .contains("Managed projection", "On demand", "VisitHistory");
    assertThat(page("/vets").select(".projection").text())
        .contains(
            "Managed projection",
            "Scheduled",
            "VetIndex",
            VET_REFRESH_DELAY.toSeconds() + " seconds");
    assertThat(page("/pettypes").select(".projection").text()).contains("PetTypeCatalog");
    assertThat(page("/specialties").select(".projection").text()).contains("SpecialtyCatalog");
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
            "/visits/new",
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
    assertThat(queries.findOwner(id).orElseThrow().details().city()).isEqualTo("York");

    String create = owner + "/pets/new";
    assertThat(page(create).select("option:contains(dog)").val()).isEqualTo(type.toString());
    String petData = "name=Pip&birthDate=2020-03-04&type=" + type;
    assertThat(redirect(submit(create, petData))).isEqualTo(owner);
    assertThat(html(submit(create, petData)).text()).contains("already has a pet");
    UUID petId = queries.findOwner(id).orElseThrow().pets().getFirst().petId();
    String pet = owner + "/pets/" + petId;
    var links = page(owner).select("article a").eachAttr("href");
    assertThat(links).contains(pet + "/edit", pet + "/visits/new");
    var edit = page(pet + "/edit");
    assertThat(edit.select(".projection").text()).contains("Aggregate", "Pet");
    assertThat(edit.select("option[selected]").val()).isEqualTo(type.toString());
    assertThat(edit.select("#birthDate").val()).isEqualTo("2020-03-04");
    assertThat(redirect(submit(pet + "/edit", petData.replace("Pip", "Poppy")))).isEqualTo(owner);
    assertThat(redirect(submit(pet + "/visits/new", "date=2025-01-02&description=Checkup")))
        .isEqualTo(owner);
    assertThat(page(owner).text()).contains("Poppy", "2025-01-02", "Checkup");
    assertThat(page(pet + "/visits/new").text()).contains("Checkup");

    String other = "/owners/" + register("Moon") + "/pets/" + petId;
    assertThat(get(other + "/edit").statusCode()).isEqualTo(404);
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
  void vetDetailsAndDirectoryShareTheSameRefreshCycle() throws Exception {
    UUID id = commands.registerVet("Jill", "Young");
    assertThat(get("/vets/" + id).statusCode()).isEqualTo(404);
    assertThat(page("/vets.html").text()).doesNotContain("Jill Young");
    refreshDirectory();
    assertThat(page("/vets/" + id).text()).contains("Jill Young");
    assertThat(page("/vets.html").text()).contains("Jill Young");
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
    commands.addPetType("rabbit");
    var petId =
        commands.registerPet(
            previous, new PetDetails("Snowball", LocalDate.of(2020, 1, 1), "rabbit"));
    var visitId = commands.addVisit(previous, petId, LocalDate.now(), "Exam");
    String pet = "/pets/" + petId;
    assertThat(page("/pets").select("a").eachAttr("href")).contains(pet);
    assertThat(page(pet).select("#newOwnerId option").eachAttr("value"))
        .contains(current.toString())
        .doesNotContain(previous.toString());
    assertThat(action(pet, "/transfer", "newOwnerId=" + previous).text())
        .contains("different owner");
    assertThat(action(pet, "/transfer", "newOwnerId=" + current).text())
        .contains("May Rose", "Exam");
    assertThat(page("/owners/" + previous).text()).doesNotContain("Snowball");
    assertThat(action(pet, "/death", "diedOn=2019-01-01").text()).contains("Date of death");
    var deceased = action(pet, "/death", "diedOn=" + LocalDate.now());
    assertThat(deceased.text())
        .contains("Deceased", "Exam")
        .doesNotContain("Transfer Ownership", "Add Visit");
    action(pet, "/delete", "");
    assertThat(get(pet).statusCode()).isEqualTo(404);
    assertThat(get("/visits/" + visitId).statusCode()).isEqualTo(404);
    assertThat(page("/owners/" + current).text()).contains("May Rose");
  }

  @Test
  void managesAppointmentsAndCascadesOwnerDeletion() throws Exception {
    UUID owner = register("Gray");
    commands.addPetType("cat");
    UUID pet =
        commands.registerPet(owner, new PetDetails("Misty", LocalDate.of(2020, 1, 1), "cat"));
    var today = LocalDate.now();
    String fields = "petId=" + pet + "&description=Checkup&date=";
    assertThat(page("/visits/new").select("#petId option").eachAttr("value"))
        .contains(pet.toString());
    String visit = redirect(submit("/visits/new", fields + today.plusDays(2)));
    assertThat(page("/visits").select("a").eachAttr("href")).contains(visit);
    assertThat(page(visit).text()).contains("Misty", "scheduled");
    assertThat(action(visit, "/reschedule", "newDate=" + today).text()).contains("future");
    assertThat(action(visit, "/reschedule", "newDate=" + today.plusDays(4)).text())
        .contains(today.plusDays(2) + " → " + today.plusDays(4));
    assertThat(redirect(submit(visit + "/edit", "date=" + today + "&description=Vaccination")))
        .isEqualTo(visit);
    assertThat(action(visit, "/complete", "completedOn=" + today).text())
        .contains("Vaccination", "Completed On")
        .doesNotContain("Reschedule Visit", "Cancel Visit");
    var token = page(visit).selectFirst("input[name=_csrf]").val();
    var closed = post(visit + "/cancel", "_csrf=" + token);
    assertThat(page(redirect(closed)).text()).contains("already closed", "Completed On");
    var cancelled = redirect(submit("/visits/new", fields + today.minusDays(1)));
    assertThat(action(cancelled, "/cancel", "").text())
        .contains("Cancelled On")
        .doesNotContain("Complete Visit");
    action(cancelled, "/delete", "");
    assertThat(get(cancelled).statusCode()).isEqualTo(404);
    action("/owners/" + owner, "/delete", "");
    for (String path : List.of("/owners/" + owner, "/pets/" + pet, visit))
      assertThat(get(path).statusCode()).isEqualTo(404);
  }

  @Test
  void maintainsTypesAndProtectsUsedEntries() throws Exception {
    String item = addEntry("/pettypes", "Lizard");
    assertThat(redirect(submit(item, "name=Gecko"))).isEqualTo("/pettypes");
    UUID owner = register("Black");
    var pet = commands.registerPet(owner, new PetDetails("Dot", LocalDate.of(2021, 3, 4), "Gecko"));
    assertThat(action(item, "/delete", "").text()).contains("in use");
    redirect(submit(item, "name=Reptile"));
    assertThat(page("/pets/" + pet).text()).contains("Reptile");
    action("/pets/" + pet, "/delete", "");
    assertThat(action(item, "/delete", "").text()).doesNotContain("Reptile");
  }

  @Test
  void maintainsVetsAndSpecialties() throws Exception {
    String eye = addEntry("/specialties", "Ophthalmology");
    String dental = addEntry("/specialties", "Dentistry");
    String directory =
        redirect(
            submit(
                "/vets/new",
                "firstName=Tom&lastName=Hill&specialties="
                    + eye.substring(eye.lastIndexOf('/') + 1)));
    assertThat(directory).isEqualTo("/vets");
    assertThat(page(directory).text())
        .contains("next directory refresh")
        .doesNotContain("Tom Hill");
    assertThat(action(eye, "/delete", "").text()).contains("in use");
    refreshDirectory();
    String vet = page(directory).select("a:contains(Tom Hill)").attr("href");
    assertThat(page(vet).text()).contains("Tom Hill", "Ophthalmology");
    var option = page(vet).select("option:contains(Dentistry)").val();
    assertThat(action(vet, "/specialties", "specialtyId=" + option).select(".tag").eachText())
        .containsExactly("Ophthalmology");
    refreshDirectory();
    assertThat(page(vet).select(".tag").eachText())
        .containsExactlyInAnyOrder("Dentistry", "Ophthalmology");
    redirect(submit(eye, "name=Vision"));
    refreshDirectory();
    assertThat(page(vet + "/edit").select("input[checked]")).hasSize(2);
    assertThat(redirect(submit(vet + "/edit", "firstName=Sam&lastName=Hill"))).isEqualTo(vet);
    assertThat(page(vet).text()).contains("Tom Hill");
    action(eye, "/delete", "");
    action(dental, "/delete", "");
    refreshDirectory();
    assertThat(page(vet).text()).contains("Sam Hill", "No specialties assigned");
    action(vet, "/delete", "");
    refreshDirectory();
    assertThat(get(vet).statusCode()).isEqualTo(404);
  }

  // Advance one refresh explicitly so web assertions can cover both sides of the scheduled update.
  private void refreshDirectory() {
    context.getBean(Factus.class).update(context.getBean(VetIndex.class));
  }

  @Test
  void createsUsersWithoutRepublishingOrEchoingPasswords() throws Exception {
    String password = UUID.randomUUID().toString();
    String path = "/users/new";
    String fields = "username=alex&enabled=true&password=" + password + "&roles=";
    assertThat(html(submit(path, fields + "bad")).text()).contains("ROLE_STAFF");
    String valid = fields + "ROLE_STAFF,ROLE_VET";
    assertThat(redirect(submit(path, valid))).isEqualTo(path);
    assertThat(page(path).text()).contains("User created.");
    assertThat(html(submit(path, valid)).html())
        .contains("Username already exists")
        .doesNotContain(password);
    var facts = new ArrayList<Fact>();
    context
        .getBean(FactCast.class)
        .subscribe(
            SubscriptionRequest.catchup(FactSpec.ns("petclinic").type("UserCreated")).fromScratch(),
            facts::add)
        .awaitComplete();
    assertThat(facts)
        .singleElement()
        .satisfies(
            fact ->
                assertThat(fact.jsonPayload())
                    .contains("{pbkdf2}", "ROLE_STAFF", "ROLE_VET")
                    .doesNotContain(password));
    assertThat(redirect(submit(path, "username=disabled&_enabled=on&roles=&password=")))
        .isEqualTo(path);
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
    var form = page(source).select("form[method=post][action='" + path + "']");
    assertThat(form.attr("action")).isEqualTo(path);
    var token = form.select("input[name=_csrf]").val();
    assertThat(token).isNotBlank();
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
