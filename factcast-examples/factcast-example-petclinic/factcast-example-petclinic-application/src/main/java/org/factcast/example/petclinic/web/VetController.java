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
  private final PetClinicCommands commands;
  private final PetClinicQueries queries;

  record RegistrationForm(
      @NotBlank @Size(max = 30) String firstName,
      @NotBlank @Size(max = 30) String lastName,
      Set<UUID> specialties) {
    RegistrationForm {
      if (specialties == null) specialties = Set.of();
    }
  }

  record RenameForm(
      @NotBlank @Size(max = 30) String firstName, @NotBlank @Size(max = 30) String lastName) {}

  @GetMapping("/{vetId}")
  String details(@PathVariable("vetId") UUID id, Model model) {
    var details = queries.vetDetails(id);
    model.addAttribute("vet", details.vet());
    model.addAttribute("available", details.availableSpecialties());
    return "vets/vetDetails";
  }

  @GetMapping("/new")
  String registrationForm(Model model) {
    model.addAttribute("form", new RegistrationForm("", "", Set.of()));
    return registrationPage(model);
  }

  private String registrationPage(Model model) {
    model.addAttribute(
        "choices",
        queries.specialties().entrySet().stream().sorted(Map.Entry.comparingByValue()).toList());
    return "vets/vetForm";
  }

  @PostMapping("/new")
  String register(
      @Valid @ModelAttribute("form") RegistrationForm form,
      BindingResult errors,
      Model model,
      RedirectAttributes redirect) {
    if (!errors.hasErrors()) {
      try {
        commands.registerVet(form.firstName(), form.lastName(), form.specialties());
        redirect.addFlashAttribute("message", "Veterinarian registered.");
        return "redirect:/vets";
      } catch (IllegalArgumentException invalid) {
        errors.rejectValue("specialties", "unavailable", invalid.getMessage());
      }
    }
    return registrationPage(model);
  }

  @GetMapping("/{vetId}/rename")
  String renameForm(@PathVariable("vetId") UUID id, Model model) {
    var vet = queries.findVet(id);
    model.addAttribute("vetId", id);
    model.addAttribute("form", new RenameForm(vet.firstName(), vet.lastName()));
    return "vets/vetForm";
  }

  @PostMapping("/{vetId}/rename")
  String rename(
      @PathVariable("vetId") UUID id,
      @Valid @ModelAttribute("form") RenameForm form,
      BindingResult errors,
      Model model,
      RedirectAttributes redirect) {
    if (errors.hasErrors()) {
      model.addAttribute("vetId", id);
      return "vets/vetForm";
    }
    commands.renameVet(id, form.firstName(), form.lastName());
    redirect.addFlashAttribute("message", "Veterinarian renamed.");
    return "redirect:/vets/" + id;
  }

  @PostMapping("/{vetId}/specialties")
  String assign(
      @PathVariable("vetId") UUID id,
      @RequestParam("specialtyId") UUID specialtyId,
      RedirectAttributes redirect) {
    try {
      commands.assignSpecialtyToVet(id, specialtyId);
      redirect.addFlashAttribute("message", "Specialty assigned.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/vets/" + id;
  }

  @PostMapping("/{vetId}/specialties/{specialtyId}/remove")
  String removeSpecialty(
      @PathVariable("vetId") UUID id,
      @PathVariable("specialtyId") UUID specialtyId,
      RedirectAttributes redirect) {
    try {
      commands.removeSpecialtyFromVet(id, specialtyId);
      redirect.addFlashAttribute("message", "Specialty removed.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/vets/" + id;
  }

  @PostMapping("/{vetId}/delete")
  String delete(@PathVariable("vetId") UUID id, RedirectAttributes redirect) {
    commands.deleteVet(id);
    redirect.addFlashAttribute("message", "Veterinarian deleted.");
    return "redirect:/vets";
  }
}
