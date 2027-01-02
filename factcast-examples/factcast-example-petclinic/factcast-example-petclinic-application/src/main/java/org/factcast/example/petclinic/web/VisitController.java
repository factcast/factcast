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

import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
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
    var details = queries.findVisit(id);
    model.addAttribute("visit", details.visit());
    model.addAttribute("pet", details.pet());
    model.addAttribute("owner", details.owner());
    model.addAttribute("today", LocalDate.now(clock));
    return "visits/visitDetails";
  }

  @PostMapping("/{visitId}/description")
  String changeDescription(
      @PathVariable("visitId") UUID id,
      @RequestParam("petId") UUID petId,
      @RequestParam("description") @Size(max = 255) String description,
      RedirectAttributes redirect) {
    try {
      commands.changeVisitDescription(petId, id, description);
      redirect.addFlashAttribute("message", "Visit description updated.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/visits/" + id;
  }

  @PostMapping("/{visitId}/reschedule")
  String reschedule(
      @PathVariable("visitId") UUID id,
      @RequestParam("petId") UUID petId,
      @RequestParam("newDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      RedirectAttributes redirect) {
    try {
      commands.rescheduleVisit(petId, id, date);
      redirect.addFlashAttribute("message", "Visit rescheduled.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/visits/" + id;
  }

  @PostMapping("/{visitId}/complete")
  String complete(
      @PathVariable("visitId") UUID id,
      @RequestParam("petId") UUID petId,
      @RequestParam("completedOn") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      RedirectAttributes redirect) {
    try {
      commands.completeVisit(petId, id, date);
      redirect.addFlashAttribute("message", "Visit completed.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/visits/" + id;
  }

  @PostMapping("/{visitId}/cancel")
  String cancel(
      @PathVariable("visitId") UUID id,
      @RequestParam("petId") UUID petId,
      RedirectAttributes redirect) {
    try {
      commands.cancelVisit(petId, id);
      redirect.addFlashAttribute("message", "Visit cancelled.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/visits/" + id;
  }

  @PostMapping("/{visitId}/delete")
  String delete(
      @PathVariable("visitId") UUID id,
      @RequestParam("petId") UUID petId,
      RedirectAttributes redirect) {
    commands.deleteVisit(petId, id);
    redirect.addFlashAttribute("message", "Visit deleted.");
    return "redirect:/visits";
  }
}
