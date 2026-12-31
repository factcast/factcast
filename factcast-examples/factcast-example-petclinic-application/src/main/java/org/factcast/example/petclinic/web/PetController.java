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
import org.factcast.example.petclinic.service.views.PetView;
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

  @ModelAttribute
  void formContext(@PathVariable("ownerId") UUID ownerId, Model model) {
    model.addAttribute("ownerId", ownerId);
    model.addAttribute("owner", queries.ownerDetails(ownerId));
    model.addAttribute("today", LocalDate.now(clock));
  }

  @GetMapping({"/new", "/{petId}/edit"})
  String petForm(
      @PathVariable("ownerId") UUID ownerId,
      @PathVariable(name = "petId", required = false) UUID petId,
      Model model) {
    var pet = petId == null ? null : queries.findPetForOwner(ownerId, petId);
    types(model, pet);
    var form = new PetForm("", null, null);
    if (pet != null) {
      var details = pet.details();
      form = new PetForm(details.name(), details.birthDate(), details.petTypeId());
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
    var pet = petId == null ? null : queries.findPetForOwner(ownerId, petId);
    var types = types(model, pet);
    if (!errors.hasFieldErrors("type") && !types.containsKey(form.type())) {
      errors.rejectValue("type", "unknown", "Choose a pet type from the list.");
    }
    if (errors.hasErrors()) return "pets/petForm";
    var details = new PetDetails(form.name(), form.birthDate(), form.type());
    try {
      if (petId == null) {
        commands.registerPet(ownerId, details);
      } else {
        commands.editPet(ownerId, petId, details);
      }
    } catch (IllegalArgumentException invalid) {
      errors.reject("invalid", invalid.getMessage());
      return "pets/petForm";
    }
    redirect.addFlashAttribute("message", petId == null ? "Pet added." : "Pet updated.");
    return "redirect:/owners/" + ownerId;
  }

  private Map<UUID, String> types(Model model, PetView pet) {
    var types = new HashMap<>(queries.petTypes());
    if (pet != null) {
      model.addAttribute("petId", pet.petId());
      // Keep the current selection even if the scheduled catalog has yet to see this type.
      types.putIfAbsent(pet.details().petTypeId(), pet.petTypeName());
    }
    model.addAttribute(
        "types", types.entrySet().stream().sorted(Map.Entry.comparingByValue()).toList());
    return types;
  }
}
