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

import jakarta.validation.Valid;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.factcast.example.petclinic.service.views.PetView;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequiredArgsConstructor
class NewVisitController {
  private static final String PET_VISIT = "/owners/{ownerId}/pets/{petId}/visits/new";
  private final PetClinicCommands commands;
  private final PetClinicQueries queries;
  private final Clock clock;

  @GetMapping("/visits/new")
  String choosePet(Model model) {
    var patients =
        queries.listPetSummaries().stream().filter(summary -> !summary.pet().deceased()).toList();
    model.addAttribute("patients", patients);
    return "visits/choosePet";
  }

  @GetMapping(PET_VISIT)
  String createForPet(
      @PathVariable("ownerId") UUID ownerId, @PathVariable("petId") UUID petId, Model model) {
    model.addAttribute("form", new VisitForm(LocalDate.now(clock), ""));
    return petPage(queries.findPetForOwner(ownerId, petId), model);
  }

  @PostMapping(PET_VISIT)
  String saveForPet(
      @PathVariable("ownerId") UUID ownerId,
      @PathVariable("petId") UUID petId,
      @Valid @ModelAttribute("form") VisitForm form,
      BindingResult errors,
      Model model,
      RedirectAttributes redirect) {
    if (!errors.hasErrors()) {
      try {
        commands.addVisit(ownerId, petId, form.date(), form.description());
        redirect.addFlashAttribute("message", "Visit added.");
        return "redirect:/owners/" + ownerId;
      } catch (IllegalArgumentException invalid) {
        errors.reject("invalid", invalid.getMessage());
      }
    }
    var pet = queries.findPet(petId);
    model.addAttribute("ownershipChanged", !ownerId.equals(pet.ownerId()));
    return petPage(pet, model);
  }

  private String petPage(PetView pet, Model model) {
    model.addAttribute("owner", queries.ownerDetails(pet.ownerId()));
    model.addAttribute("pet", pet);
    model.addAttribute("visits", queries.petHistory(pet).visits());
    model.addAttribute("today", LocalDate.now(clock));
    return "pets/visitForm";
  }
}
