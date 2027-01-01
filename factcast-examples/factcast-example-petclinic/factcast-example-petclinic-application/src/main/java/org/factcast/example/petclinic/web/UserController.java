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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/users/new")
@RequiredArgsConstructor
class UserController {
  private final PetClinicCommands commands;

  record UserForm(@NotBlank @Size(max = 80) String username) {}

  @GetMapping
  String form(Model model) {
    model.addAttribute("form", new UserForm(""));
    return "setup/userForm";
  }

  @PostMapping
  String create(
      @Valid @ModelAttribute("form") UserForm form,
      BindingResult errors,
      RedirectAttributes redirect) {
    if (errors.hasErrors()) return "setup/userForm";
    try {
      commands.createUser(form.username());
    } catch (IllegalArgumentException invalid) {
      errors.rejectValue("username", "invalid", invalid.getMessage());
      return "setup/userForm";
    }
    redirect.addFlashAttribute("message", "User created.");
    return "redirect:/users/new";
  }
}
