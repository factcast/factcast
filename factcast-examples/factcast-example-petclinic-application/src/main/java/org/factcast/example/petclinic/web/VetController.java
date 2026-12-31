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
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/vets")
@RequiredArgsConstructor
class VetController {
  private static final String REFRESH_NOTICE =
      " Changes will appear after the next directory refresh.";
  private final PetClinicCommands commands;
  private final PetClinicQueries queries;

  record VetForm(
      @NotBlank @Size(max = 30) String firstName,
      @NotBlank @Size(max = 30) String lastName,
      Set<UUID> specialties) {
    VetForm {
      if (specialties == null) specialties = Set.of();
    }
  }

  @GetMapping("/{vetId}")
  String details(@PathVariable("vetId") UUID id, Model model) {
    var vet = queries.findVet(id);
    model.addAttribute("vet", vet);
    model.addAttribute(
        "available",
        queries.specialties().entrySet().stream()
            .filter(entry -> !vet.specialties().contains(entry.getValue()))
            .sorted(Map.Entry.comparingByValue())
            .toList());
    return "vets/vetDetails";
  }

  @GetMapping({"/new", "/{vetId}/edit"})
  String form(@PathVariable(name = "vetId", required = false) UUID id, Model model) {
    var catalog = choices(id, model);
    var form = new VetForm("", "", Set.of());
    if (id != null) {
      var vet = queries.findVet(id);
      var selected =
          catalog.entrySet().stream()
              .filter(entry -> vet.specialties().contains(entry.getValue()))
              .map(Map.Entry::getKey)
              .collect(Collectors.toSet());
      form = new VetForm(vet.firstName(), vet.lastName(), selected);
    }
    model.addAttribute("form", form);
    return "vets/vetForm";
  }

  private Map<UUID, String> choices(UUID id, Model model) {
    model.addAttribute("vetId", id);
    var catalog = queries.specialties();
    model.addAttribute(
        "choices", catalog.entrySet().stream().sorted(Map.Entry.comparingByValue()).toList());
    return catalog;
  }

  @PostMapping({"/new", "/{vetId}/edit"})
  String save(
      @PathVariable(name = "vetId", required = false) UUID id,
      @Valid @ModelAttribute("form") VetForm form,
      BindingResult errors,
      Model model,
      RedirectAttributes redirect) {
    var catalog = choices(id, model);
    if (!errors.hasErrors() && !catalog.keySet().containsAll(form.specialties()))
      errors.rejectValue("specialties", "unknown", "Choose specialties from the list.");
    if (errors.hasErrors()) return "vets/vetForm";
    if (id == null) commands.registerVet(form.firstName(), form.lastName(), form.specialties());
    else commands.editVet(id, form.firstName(), form.lastName(), form.specialties());
    redirect.addFlashAttribute("message", "Veterinarian saved." + REFRESH_NOTICE);
    return id == null ? "redirect:/vets" : "redirect:/vets/" + id;
  }

  @PostMapping("/{vetId}/specialties")
  String assign(
      @PathVariable("vetId") UUID id,
      @RequestParam("specialtyId") UUID specialtyId,
      RedirectAttributes redirect) {
    try {
      commands.assignSpecialtyToVet(id, specialtyId);
      redirect.addFlashAttribute("message", "Specialty assigned." + REFRESH_NOTICE);
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/vets/" + id;
  }

  @PostMapping("/{vetId}/delete")
  String delete(@PathVariable("vetId") UUID id, RedirectAttributes redirect) {
    commands.deleteVet(id);
    redirect.addFlashAttribute("message", "Veterinarian deleted." + REFRESH_NOTICE);
    return "redirect:/vets";
  }
}
