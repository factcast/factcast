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
package org.factcast.store.registry.validation.jsonschema.sjf4j;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.factcast.store.registry.validation.jsonschema.upgrade.LegacyDraft;
import org.factcast.store.registry.validation.jsonschema.upgrade.LegacyFormat;
import org.sjf4j.regex.Regex;
import org.sjf4j.regex.RegexEngine;

/**
 * Evaluates patterns with java.util.regex, as everit does. Patterns created by {@link #patternFor}
 * are no regular expressions, but refer to a format.
 */
final class FormatRegexEngine implements RegexEngine {

  private static final String PREFIX = "factcast-format:";

  private static final Pattern FORMAT_IN_MESSAGE =
      Pattern.compile("pattern '" + PREFIX + "\\w+:([\\w-]+)'");

  private static final Map<String, Regex> FORMATS = new HashMap<>();

  static {
    for (LegacyDraft draft : LegacyDraft.values()) {
      for (LegacyFormat format : LegacyFormat.forDraft(draft).values()) {
        String pattern = patternFor(format);
        FORMATS.put(pattern, new FormatRegex(pattern, format));
      }
    }
  }

  static String patternFor(LegacyFormat format) {
    return PREFIX + format.draft() + ":" + format.name();
  }

  /** The message mentions a pattern the author of the schema does not know. */
  static String replacePatternByFormat(String message) {
    return FORMAT_IN_MESSAGE.matcher(message).replaceAll("format '$1'");
  }

  @Override
  public Regex create(String expression, int flags) {
    Regex format = FORMATS.get(expression);
    return format != null ? format : JDK_ENGINE.create(expression, flags);
  }

  private record FormatRegex(String expression, LegacyFormat format) implements Regex {

    @Override
    public boolean matches(String input) {
      return format.isValid(input);
    }

    @Override
    public boolean find(String input) {
      return format.isValid(input);
    }
  }
}
