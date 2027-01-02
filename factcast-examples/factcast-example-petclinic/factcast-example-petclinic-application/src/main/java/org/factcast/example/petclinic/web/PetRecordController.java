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
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/pets/{petId}")
@RequiredArgsConstructor
class PetRecordController {
  private final PetClinicCommands commands;
  private final PetClinicQueries queries;
  private final Clock clock;

  @GetMapping
  String details(@PathVariable("petId") UUID id, Model model) {
    var history = queries.petHistory(id).orElseThrow();
    var pet = history.pet();
    model.addAttribute("pet", pet);
    model.addAttribute("visits", history.visits());
    model.addAttribute("today", LocalDate.now(clock));
    var owners = queries.ownerDetails();
    model.addAttribute("owner", Optional.ofNullable(owners.get(pet.ownerId())).orElseThrow());
    if (!pet.deceased()) {
      model.addAttribute(
          "candidates",
          owners.entrySet().stream()
              .filter(owner -> !owner.getKey().equals(pet.ownerId()))
              .sorted(
                  Map.Entry.comparingByValue(
                      Comparator.comparing(OwnerDetails::lastName)
                          .thenComparing(OwnerDetails::firstName)))
              .toList());
    }
    return "pets/petDetails";
  }

  @PostMapping("/transfer")
  String transfer(
      @PathVariable("petId") UUID id,
      @RequestParam("previousOwnerId") UUID previousOwnerId,
      @RequestParam("newOwnerId") UUID newOwnerId,
      RedirectAttributes redirect) {
    try {
      commands.transferOwnership(id, previousOwnerId, newOwnerId);
      redirect.addFlashAttribute("message", "Ownership transferred.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/pets/" + id;
  }

  @PostMapping("/death")
  String death(
      @PathVariable("petId") UUID id,
      @RequestParam("diedOn") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate diedOn,
      RedirectAttributes redirect) {
    try {
      commands.recordPetDeath(id, diedOn);
      redirect.addFlashAttribute("message", "Death recorded. The pet’s history is preserved.");
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
    }
    return "redirect:/pets/" + id;
  }

  @PostMapping("/delete")
  String delete(@PathVariable("petId") UUID id, RedirectAttributes redirect) {
    commands.deletePet(id);
    redirect.addFlashAttribute("message", "Pet and associated visits deleted.");
    return "redirect:/pets";
  }
}
