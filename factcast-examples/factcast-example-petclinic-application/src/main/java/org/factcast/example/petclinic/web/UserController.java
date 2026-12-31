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

  record UserForm(@NotBlank @Size(max = 80) String username, boolean enabled, String roles) {}

  @GetMapping
  String form(Model model) {
    model.addAttribute("form", new UserForm("", false, ""));
    return "setup/userForm";
  }

  @PostMapping
  String create(
      @Valid @ModelAttribute("form") UserForm form,
      BindingResult errors,
      @RequestParam(name = "password", defaultValue = "") String password,
      RedirectAttributes redirect) {
    // Keep the password out of the model, including on validation failures.
    if (password.length() > 80)
      errors.reject("password", "Use at most 80 characters for the password.");
    Set<String> roles = new LinkedHashSet<>();
    if (form.roles() != null && !form.roles().isBlank()) {
      for (String role : form.roles().strip().split("[,\\s]+")) {
        if (!role.matches("ROLE_[A-Z][A-Z0-9_]{1,74}")) {
          errors.rejectValue("roles", "invalid", "Use role names such as ROLE_STAFF.");
          break;
        }
        roles.add(role);
      }
    }
    if (errors.hasErrors()) return "setup/userForm";
    try {
      commands.createUser(
          form.username().strip(), password.isEmpty() ? null : password, form.enabled(), roles);
    } catch (IllegalArgumentException invalid) {
      errors.rejectValue("username", "invalid", invalid.getMessage());
      return "setup/userForm";
    }
    redirect.addFlashAttribute("message", "User created.");
    return "redirect:/users/new";
  }
}
