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

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.factcast.example.petclinic.service.views.OwnerView;
import org.factcast.example.petclinic.service.views.PetView;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@RequiredArgsConstructor
class ClinicController {
  private static final int PAGE_SIZE = 5;
  private final PetClinicQueries queries;
  private final Clock clock;

  @GetMapping("/")
  String welcome(Model model) {
    var owners = queries.findOwners("");
    model.addAttribute("owners", owners.stream().limit(PAGE_SIZE).toList());
    model.addAttribute("ownerCount", owners.size());
    return "welcome";
  }

  @GetMapping("/owners/find")
  String find(Model model) {
    model.addAttribute("lastName", "");
    return "owners/findOwners";
  }

  @GetMapping("/owners")
  String owners(
      @RequestParam(name = "lastName", defaultValue = "") String lastName,
      @RequestParam(name = "page", defaultValue = "1") int page,
      Model model) {
    model.addAttribute("lastName", lastName);
    var matches = queries.findOwners(lastName);
    if (matches.isEmpty()) {
      model.addAttribute("noMatch", true);
      return "owners/findOwners";
    }
    if (matches.size() == 1) {
      return "redirect:/owners/" + matches.getFirst().ownerId();
    }
    model.addAttribute("owners", page(matches, page, model));
    return "owners/ownersList";
  }

  @GetMapping("/pets")
  String pets(@RequestParam(name = "page", defaultValue = "1") int page, Model model) {
    model.addAttribute("pets", page(queries.listPets(), page, model));
    ownerNames(model);
    return "pets/petList";
  }

  @GetMapping("/visits")
  String visits(@RequestParam(name = "page", defaultValue = "1") int page, Model model) {
    model.addAttribute("visits", page(queries.listVisits(), page, model));
    model.addAttribute("today", LocalDate.now(clock));
    model.addAttribute(
        "petsById",
        queries.listPets().stream().collect(Collectors.toMap(PetView::petId, Function.identity())));
    ownerNames(model);
    return "visits/visitList";
  }

  private void ownerNames(Model model) {
    model.addAttribute(
        "ownersById",
        queries.findOwners("").stream()
            .collect(Collectors.toMap(OwnerView::ownerId, OwnerView::details)));
  }

  @GetMapping({"/vets.html", "/vets"})
  String vets(@RequestParam(name = "page", defaultValue = "1") int page, Model model) {
    model.addAttribute("vets", page(queries.listVets(), page, model));
    return "vets/vetList";
  }

  private static <T> List<T> page(List<T> records, int requested, Model model) {
    int pages = Math.max(1, Math.ceilDiv(records.size(), PAGE_SIZE));
    int current = Math.clamp(requested, 1, pages);
    model.addAttribute("page", current);
    model.addAttribute("pages", pages);
    return records.stream().skip((long) (current - 1) * PAGE_SIZE).limit(PAGE_SIZE).toList();
  }
}
