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
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.factcast.example.petclinic.service.views.OwnerView;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/owners")
@RequiredArgsConstructor
class OwnerController {
  private final PetClinicCommands commands;
  private final PetClinicQueries queries;
  private final Clock clock;

  record OwnerForm(
      @NotBlank @Size(max = 30) String firstName,
      @NotBlank @Size(max = 30) String lastName,
      @NotBlank @Size(max = 255) String address,
      @NotBlank @Size(max = 80) String city,
      @NotBlank @Pattern(regexp = "[0-9]{10}", message = "Enter a 10-digit telephone number.")
          String telephone) {}

  @GetMapping("/{ownerId}")
  String details(@PathVariable("ownerId") UUID ownerId, Model model) {
    var owner = owner(ownerId);
    model.addAttribute("owner", owner);
    model.addAttribute(
        "histories",
        owner.pets().stream().map(pet -> queries.petHistory(pet.petId()).orElseThrow()).toList());
    model.addAttribute("today", LocalDate.now(clock));
    return "owners/ownerDetails";
  }

  @GetMapping("/new")
  String create(Model model) {
    model.addAttribute("form", new OwnerForm("", "", "", "", ""));
    return "owners/ownerForm";
  }

  @GetMapping("/{ownerId}/edit")
  String edit(@PathVariable("ownerId") UUID ownerId, Model model) {
    model.addAttribute("ownerId", ownerId);
    var details = owner(ownerId).details();
    model.addAttribute(
        "form",
        new OwnerForm(
            details.firstName(),
            details.lastName(),
            details.address(),
            details.city(),
            details.telephone()));
    return "owners/ownerForm";
  }

  @PostMapping({"/new", "/{ownerId}/edit"})
  String save(
      @PathVariable(name = "ownerId", required = false) UUID ownerId,
      @Valid @ModelAttribute("form") OwnerForm form,
      BindingResult errors,
      Model model,
      RedirectAttributes redirect) {
    model.addAttribute("ownerId", ownerId);
    if (errors.hasErrors()) return "owners/ownerForm";
    var details =
        new OwnerDetails(
            form.firstName(), form.lastName(), form.address(), form.city(), form.telephone());
    if (ownerId == null) {
      ownerId = commands.registerOwner(details);
      redirect.addFlashAttribute("message", "Owner added.");
    } else {
      commands.editOwner(ownerId, details);
      redirect.addFlashAttribute("message", "Owner updated.");
    }
    return "redirect:/owners/" + ownerId;
  }

  @PostMapping("/{ownerId}/delete")
  String delete(@PathVariable("ownerId") UUID id, RedirectAttributes redirect) {
    commands.deleteOwner(id);
    redirect.addFlashAttribute("message", "Owner and associated records deleted.");
    return "redirect:/";
  }

  private OwnerView owner(UUID id) {
    return queries.findOwner(id).orElseThrow();
  }
}
