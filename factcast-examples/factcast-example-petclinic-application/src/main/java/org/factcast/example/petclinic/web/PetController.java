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
import jakarta.validation.constraints.*;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.factcast.example.petclinic.service.views.OwnerView;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/owners/{ownerId}/pets")
@RequiredArgsConstructor
class PetController {
  private final PetClinicCommands commands;
  private final PetClinicQueries queries;
  private final Clock clock;

  record PetForm(
      @NotBlank @Size(max = 30) String name,
      @NotNull @PastOrPresent @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate birthDate,
      @NotNull UUID type) {}

  @ModelAttribute("owner")
  OwnerView owner(@PathVariable("ownerId") UUID id) {
    return queries.findOwner(id).orElseThrow();
  }

  @ModelAttribute("today")
  LocalDate today() {
    return LocalDate.now(clock);
  }

  @GetMapping({"/new", "/{petId}/edit"})
  String petForm(
      @PathVariable("ownerId") UUID ownerId,
      @PathVariable(name = "petId", required = false) UUID petId,
      Model model) {
    model.addAttribute("petId", petId);
    var types = types(model);
    var form = new PetForm("", null, null);
    if (petId != null) {
      var details = queries.findPet(ownerId, petId).details();
      var type =
          types.entrySet().stream()
              .filter(entry -> entry.getValue().equals(details.petType()))
              .findFirst()
              .orElseThrow();
      form = new PetForm(details.name(), details.birthDate(), type.getKey());
    }
    model.addAttribute("form", form);
    return "pets/petForm";
  }

  @PostMapping({"/new", "/{petId}/edit"})
  String savePet(
      @PathVariable("ownerId") UUID ownerId,
      @PathVariable(name = "petId", required = false) UUID petId,
      @Valid @ModelAttribute("form") PetForm form,
      BindingResult errors,
      Model model,
      RedirectAttributes redirect) {
    model.addAttribute("petId", petId);
    var types = types(model);
    if (!errors.hasFieldErrors("type") && !types.containsKey(form.type())) {
      errors.rejectValue("type", "unknown", "Choose a pet type from the list.");
    }
    if (errors.hasErrors()) return "pets/petForm";
    var details = new PetDetails(form.name(), form.birthDate(), types.get(form.type()));
    try {
      if (petId == null) {
        commands.registerPet(ownerId, form.type(), details);
      } else {
        commands.editPet(ownerId, petId, form.type(), details);
      }
    } catch (IllegalArgumentException invalid) {
      errors.reject("invalid", invalid.getMessage());
      return "pets/petForm";
    }
    redirect.addFlashAttribute("message", petId == null ? "Pet added." : "Pet updated.");
    return "redirect:/owners/" + ownerId;
  }

  private Map<UUID, String> types(Model model) {
    var types = queries.petTypes();
    model.addAttribute(
        "types", types.entrySet().stream().sorted(Map.Entry.comparingByValue()).toList());
    return types;
  }

  @GetMapping("/{petId}/visits/new")
  String visitForm(
      @PathVariable("ownerId") UUID ownerId, @PathVariable("petId") UUID petId, Model model) {
    model.addAttribute("form", new VisitForm(today(), ""));
    return visitPage(ownerId, petId, model);
  }

  @PostMapping("/{petId}/visits/new")
  String addVisit(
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
    return visitPage(ownerId, petId, model);
  }

  private String visitPage(UUID ownerId, UUID petId, Model model) {
    var history =
        queries.petHistory(petId).filter(h -> h.pet().ownerId().equals(ownerId)).orElseThrow();
    model.addAttribute("pet", history.pet());
    model.addAttribute("visits", history.visits());
    return "pets/visitForm";
  }
}
