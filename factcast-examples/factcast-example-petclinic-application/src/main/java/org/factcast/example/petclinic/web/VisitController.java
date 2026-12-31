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
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/visits")
@RequiredArgsConstructor
class VisitController {
  private final PetClinicCommands commands;
  private final PetClinicQueries queries;
  private final Clock clock;

  @GetMapping("/{visitId}")
  String details(@PathVariable("visitId") UUID id, Model model) {
    var visit = queries.findVisit(id);
    var pet = queries.findPet(null, visit.petId());
    model.addAttribute("visit", visit);
    model.addAttribute("pet", pet);
    model.addAttribute("owner", queries.findOwner(pet.ownerId()).orElseThrow().details());
    model.addAttribute("today", LocalDate.now(clock));
    return "visits/visitDetails";
  }

  @GetMapping("/new")
  String create(Model model) {
    model.addAttribute("form", new VisitForm(LocalDate.now(clock).plusDays(1), ""));
    model.addAttribute("owners", queries.findOwners(""));
    return "visits/visitForm";
  }

  @GetMapping("/{visitId}/edit")
  String edit(@PathVariable("visitId") UUID id, Model model) {
    var visit = queries.findVisit(id);
    model.addAttribute("form", new VisitForm(visit.visitDate(), visit.description()));
    model.addAttribute("visitId", id);
    model.addAttribute("pet", queries.findPet(null, visit.petId()));
    return "visits/visitForm";
  }

  @PostMapping({"/new", "/{visitId}/edit"})
  String save(
      @PathVariable(name = "visitId", required = false) UUID id,
      @RequestParam(name = "petId", required = false) UUID petId,
      @Valid @ModelAttribute("form") VisitForm form,
      BindingResult errors,
      Model model,
      RedirectAttributes redirect) {
    if (id == null && petId == null) errors.reject("missingPet", "Choose a pet.");
    if (!errors.hasErrors()) {
      try {
        if (id == null) {
          // A new appointment has to be in the future. Past visits can be entered retrospectively.
          if (form.date().isAfter(LocalDate.now(clock))) {
            id = commands.bookVisit(petId, form.date(), form.description());
          } else {
            id = commands.addVisit(null, petId, form.date(), form.description());
          }
          redirect.addFlashAttribute("message", "Visit added.");
        } else {
          commands.editVisit(id, form.date(), form.description());
          redirect.addFlashAttribute("message", "Visit corrected.");
        }
        return "redirect:/visits/" + id;
      } catch (IllegalArgumentException invalid) {
        errors.reject("invalid", invalid.getMessage());
      }
    }

    model.addAttribute("visitId", id);
    if (id == null) {
      model.addAttribute("owners", queries.findOwners(""));
      model.addAttribute("selectedPet", petId);
    } else {
      model.addAttribute("pet", queries.findPet(null, queries.findVisit(id).petId()));
    }
    return "visits/visitForm";
  }

  @PostMapping("/{visitId}/reschedule")
  String reschedule(
      @PathVariable("visitId") UUID id,
      @RequestParam("newDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      RedirectAttributes redirect) {
    try {
      commands.rescheduleVisit(id, date);
      redirect.addFlashAttribute("message", "Visit rescheduled.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/visits/" + id;
  }

  @PostMapping("/{visitId}/complete")
  String complete(
      @PathVariable("visitId") UUID id,
      @RequestParam("completedOn") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      RedirectAttributes redirect) {
    try {
      commands.completeVisit(id, date);
      redirect.addFlashAttribute("message", "Visit completed.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/visits/" + id;
  }

  @PostMapping("/{visitId}/cancel")
  String cancel(@PathVariable("visitId") UUID id, RedirectAttributes redirect) {
    try {
      commands.cancelVisit(id);
      redirect.addFlashAttribute("message", "Visit cancelled.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/visits/" + id;
  }

  @PostMapping("/{visitId}/delete")
  String delete(@PathVariable("visitId") UUID id, RedirectAttributes redirect) {
    commands.deleteVisit(id);
    redirect.addFlashAttribute("message", "Visit deleted.");
    return "redirect:/visits";
  }
}
