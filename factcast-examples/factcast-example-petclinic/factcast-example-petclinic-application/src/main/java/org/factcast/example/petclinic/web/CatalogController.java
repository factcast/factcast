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
@RequestMapping("/{catalog:pettypes|specialties}")
@RequiredArgsConstructor
class CatalogController {
  private static final String REFRESH_NOTICE =
      " Changes will appear after the next catalog refresh.";
  private final PetClinicCommands commands;
  private final PetClinicQueries queries;

  record NameForm(@NotBlank @Size(max = 80) String name) {}

  @ModelAttribute
  void labels(@PathVariable("catalog") String catalog, Model model) {
    model.addAttribute("catalog", catalog);
    model.addAttribute("label", catalog.equals("pettypes") ? "Pet Type" : "Specialty");
  }

  private Map<UUID, String> entries(String catalog) {
    return catalog.equals("pettypes") ? queries.petTypes() : queries.specialties();
  }

  @GetMapping
  String list(@PathVariable("catalog") String catalog, Model model) {
    model.addAttribute(
        "entries",
        entries(catalog).entrySet().stream().sorted(Map.Entry.comparingByValue()).toList());
    return "setup/catalog";
  }

  @GetMapping({"/new", "/{id}"})
  String form(
      @PathVariable("catalog") String catalog,
      @PathVariable(name = "id", required = false) UUID id,
      Model model) {
    var name = id == null ? "" : Optional.ofNullable(entries(catalog).get(id)).orElseThrow();
    model.addAttribute("id", id);
    model.addAttribute("form", new NameForm(name));
    return "setup/catalogForm";
  }

  @PostMapping({"/new", "/{id}"})
  String save(
      @PathVariable("catalog") String catalog,
      @PathVariable(name = "id", required = false) UUID id,
      @Valid @ModelAttribute("form") NameForm form,
      BindingResult errors,
      Model model,
      RedirectAttributes redirect) {
    model.addAttribute("id", id);
    boolean petType = catalog.equals("pettypes");
    String pattern = petType ? "^[\\p{L}][\\p{L} '-]*$" : "^[\\p{L}][\\p{L} &/-]*$";
    if (!errors.hasErrors() && !form.name().strip().matches(pattern))
      errors.rejectValue("name", "invalid", "Enter a valid name starting with a letter.");
    if (errors.hasErrors()) return "setup/catalogForm";
    var name = form.name().strip();
    try {
      if (petType) {
        if (id == null) commands.addPetType(name);
        else commands.renamePetType(id, name);
      } else {
        if (id == null) commands.addSpecialty(name);
        else commands.renameSpecialty(id, name);
      }
    } catch (IllegalArgumentException invalid) {
      errors.rejectValue("name", "invalid", invalid.getMessage());
      return "setup/catalogForm";
    } catch (NoSuchElementException missing) {
      if (!petType) throw missing;
      return missingPetType(redirect);
    }
    redirect.addFlashAttribute("message", "Saved " + name + "." + (petType ? REFRESH_NOTICE : ""));
    return "redirect:/" + catalog;
  }

  @PostMapping("/{id}/delete")
  String delete(
      @PathVariable("catalog") String catalog,
      @PathVariable("id") UUID id,
      RedirectAttributes redirect) {
    boolean petType = catalog.equals("pettypes");
    try {
      if (petType) commands.deletePetType(id);
      else commands.deleteSpecialty(id);
      redirect.addFlashAttribute(
          "message", "Catalog entry deleted." + (petType ? REFRESH_NOTICE : ""));
      return "redirect:/" + catalog;
    } catch (IllegalArgumentException invalid) {
      redirect.addFlashAttribute("problem", invalid.getMessage());
      return "redirect:/" + catalog + "/" + id;
    } catch (NoSuchElementException missing) {
      if (!petType) throw missing;
      return missingPetType(redirect);
    }
  }

  private String missingPetType(RedirectAttributes redirect) {
    redirect.addFlashAttribute(
        "problem", "This pet type was already deleted. Reload after the next catalog refresh.");
    return "redirect:/pettypes";
  }
}
