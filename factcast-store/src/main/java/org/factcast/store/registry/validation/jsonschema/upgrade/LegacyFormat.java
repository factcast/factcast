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
package org.factcast.store.registry.validation.jsonschema.upgrade;

import com.damnhandy.uri.template.UriTemplate;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import lombok.NonNull;
import org.apache.commons.validator.routines.DomainValidator;
import org.apache.commons.validator.routines.EmailValidator;
import org.apache.commons.validator.routines.InetAddressValidator;

/**
 * A string format everit-json-schema 1.14.6 validates. It knows different formats for each draft,
 * and ignores all others.
 *
 * <p>Libraries for draft 2020-12 differ from that: some validate "uuid" and "duration" (everit does
 * not), lack "hostname", "json-pointer" or "uri-reference", or are more lenient for "date-time". So
 * these implementations have to be used, no matter what the library offers.
 *
 * <p>They are ported from everit-json-schema (https://github.com/everit-org/json-schema, Apache
 * License 2.0), so that we do not need it for this purpose.
 *
 * @param draft the same name can have a different meaning in another draft
 */
public record LegacyFormat(
    @NonNull LegacyDraft draft, @NonNull String name, @NonNull Predicate<String> validator) {

  private static final DateTimeFormatter SECONDS_FRACTION =
      new DateTimeFormatterBuilder()
          .appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
          .toFormatter();

  private static final DateTimeFormatter DATE_TIME =
      new DateTimeFormatterBuilder()
          .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
          .appendOptional(SECONDS_FRACTION)
          .appendPattern("XXX")
          .toFormatter();

  private static final DateTimeFormatter TIME =
      new DateTimeFormatterBuilder()
          .appendPattern("HH:mm:ss")
          .appendOptional(SECONDS_FRACTION)
          .appendPattern("XXX")
          .toFormatter();

  private static final Map<LegacyDraft, Map<String, LegacyFormat>> FORMATS =
      new EnumMap<>(LegacyDraft.class);

  static {
    Map<String, Predicate<String>> validators = new HashMap<>();
    validators.put("date-time", s -> parses(DATE_TIME, s));
    validators.put("uri", LegacyFormat::isUriReference);
    validators.put("email", s -> EmailValidator.getInstance(false, true).isValid(s));
    validators.put("ipv4", s -> InetAddressValidator.getInstance().isValidInet4Address(s));
    validators.put("ipv6", s -> InetAddressValidator.getInstance().isValidInet6Address(s));
    validators.put("hostname", LegacyFormat::isHostname);
    register(LegacyDraft.DRAFT_4, validators);

    validators.put("json-pointer", LegacyFormat::isJsonPointer);
    validators.put("uri", s -> isUri(s, true));
    validators.put("uri-reference", LegacyFormat::isUriReference);
    validators.put("uri-template", LegacyFormat::isUriTemplate);
    register(LegacyDraft.DRAFT_6, validators);

    validators.put("date", s -> parses(DateTimeFormatter.ISO_LOCAL_DATE, s));
    validators.put("uri", s -> isUri(s, false));
    validators.put("time", s -> parses(TIME, s));
    validators.put("regex", LegacyFormat::isRegex);
    validators.put("relative-json-pointer", RelativeJsonPointerParser::isValid);
    register(LegacyDraft.DRAFT_7, validators);
  }

  private static void register(LegacyDraft draft, Map<String, Predicate<String>> validators) {
    Map<String, LegacyFormat> formats = new HashMap<>();
    validators.forEach(
        (name, validator) -> formats.put(name, new LegacyFormat(draft, name, validator)));
    FORMATS.put(draft, Map.copyOf(formats));
  }

  /**
   * @return the formats to be validated by name
   */
  public static Map<String, LegacyFormat> forDraft(@NonNull LegacyDraft draft) {
    return FORMATS.get(draft);
  }

  public boolean isValid(@NonNull String value) {
    return validator.test(value);
  }

  private static boolean parses(DateTimeFormatter formatter, String s) {
    try {
      formatter.parse(s);
      return true;
    } catch (DateTimeParseException e) {
      return false;
    }
  }

  private static boolean isUriReference(String s) {
    try {
      new URI(s);
      return true;
    } catch (URISyntaxException e) {
      return false;
    }
  }

  private static boolean isUri(String s, boolean protocolRelativeUriPermitted) {
    try {
      URI uri = new URI(s);
      return uri.getScheme() != null || (protocolRelativeUriPermitted && s.startsWith("//"));
    } catch (URISyntaxException e) {
      return false;
    }
  }

  private static boolean isUriTemplate(String s) {
    try {
      UriTemplate.fromTemplate(s);
      return true;
    } catch (RuntimeException e) {
      // MalformedUriTemplateException, but also StringIndexOutOfBoundsException for "{}"
      return false;
    }
  }

  private static boolean isHostname(String s) {
    return DomainValidator.getInstance(true).isValid(s) && !s.contains("_");
  }

  private static boolean isRegex(String s) {
    try {
      Pattern.compile(s);
      return true;
    } catch (PatternSyntaxException e) {
      return false;
    }
  }

  /**
   * everit accepted the empty string and anything that starts with '/' and contains only valid '~0'
   * / '~1' escapes.
   */
  static boolean isJsonPointer(String s) {
    if (s.isEmpty()) {
      return true;
    }
    if (!s.startsWith("/")) {
      return false;
    }
    for (int i = 0; i < s.length(); i++) {
      if (s.charAt(i) == '~') {
        if (i == s.length() - 1) {
          return false;
        }
        char next = s.charAt(i + 1);
        if (next != '0' && next != '1') {
          return false;
        }
      }
    }
    return true;
  }

  /** Port of everit's RelativeJsonPointerFormatValidator.Parser. */
  static final class RelativeJsonPointerParser {
    private static final char EOF = 26;
    private final String input;
    private int pos = 0;

    private RelativeJsonPointerParser(String input) {
      this.input = input;
    }

    static boolean isValid(String s) {
      try {
        new RelativeJsonPointerParser(s).parse();
        return true;
      } catch (IllegalArgumentException e) {
        return false;
      }
    }

    private static boolean isDigit(char c) {
      return '0' <= c && c <= '9';
    }

    private void parse() {
      parseUpwardsStepCount();
      parseJsonPointer();
      parseTrailingHashmark();
    }

    private void parseTrailingHashmark() {
      if (pos == input.length()) {
        return;
      }
      if (pos == input.length() - 1 && input.charAt(pos) == '#') {
        return;
      }
      fail();
    }

    private char next() {
      ++pos;
      if (pos == input.length()) {
        return EOF;
      }
      return curr();
    }

    private char curr() {
      if (pos == input.length()) {
        return EOF;
      }
      return input.charAt(pos);
    }

    private void parseUpwardsStepCount() {
      if (!isDigit(curr())) {
        fail();
      } else if (curr() == '0') {
        next();
        if (curr() == '/' || curr() == '#' || curr() == EOF) {
          pos--;
        } else {
          fail();
        }
      }
      //noinspection StatementWithEmptyBody
      for (char current = next(); isDigit(current) && pos < input.length(); current = next()) {
        // consume digits
      }
    }

    private void parseJsonPointer() {
      StringBuilder sb = new StringBuilder();
      char current = curr();
      while (pos < input.length() && current != '#') {
        sb.append(current);
        current = next();
      }
      String pointer = sb.toString();
      // everit's JSONPointer constructor accepts "" or anything starting with '/' here
      // (pointers starting with '#' are rejected explicitly).
      if (!pointer.isEmpty() && !pointer.startsWith("/")) {
        fail();
      }
    }

    private void fail() {
      throw new IllegalArgumentException("[" + input + "] is not a valid relative JSON Pointer");
    }
  }
}
