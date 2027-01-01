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
package org.factcast.properties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * Reads all tables with a "Property" column, and all key=value listings, from the documentation.
 */
class PropertyDocs {

  private static final String KEY_VALUE = "(factcast|spring|grpc|vaadin)\\.[\\w.-]+=.*";

  /**
   * @param defaultValue null if the property was not taken from a table with a "Default" column
   */
  record Entry(String page, int line, String name, String defaultValue, boolean reference) {
    @Override
    public String toString() {
      return page + ":" + line + " " + name;
    }
  }

  static List<Entry> read(Path pages) throws IOException {
    List<Entry> entries = new ArrayList<>();
    try (Stream<Path> files = Files.walk(pages)) {
      for (Path file : files.filter(f -> f.toString().endsWith(".adoc")).sorted().toList()) {
        String page = pages.relativize(file).toString().replace('\\', '/');
        entries.addAll(parse(page, Files.readAllLines(file)));
      }
    }
    return entries;
  }

  private static List<Entry> parse(String page, List<String> lines) {
    // Migration guides show obsolete settings alongside their replacements.
    if (lines.contains(":page-role: migration-guide")) {
      return List.of();
    }
    List<Entry> entries = new ArrayList<>();
    boolean reference = lines.contains(":page-role: property-reference");
    List<String> header = null;
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i).trim();
      if (line.startsWith("|===")) {
        header = null;
      } else if (line.startsWith("|Property ")) {
        header = cells(line);
      } else if (header != null && !line.isEmpty()) {
        List<String> cells = cells(line);
        if (!line.startsWith("|") || cells.size() != header.size()) {
          throw new IllegalStateException(
              page + ":" + (i + 1) + " expected one row per line with the columns " + header);
        }
        int column = header.indexOf("Default");
        entries.add(
            new Entry(
                page,
                i + 1,
                cells.get(0).replace("`", ""),
                column < 0 ? null : cells.get(column),
                reference));
      } else if (line.matches(KEY_VALUE)) {
        entries.add(new Entry(page, i + 1, line.substring(0, line.indexOf('=')), null, reference));
      }
    }
    return entries;
  }

  private static List<String> cells(String line) {
    return Arrays.stream(line.substring(1).split("\\|", -1)).map(String::trim).toList();
  }
}
