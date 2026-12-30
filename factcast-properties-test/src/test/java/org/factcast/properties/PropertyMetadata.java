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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.beans.PropertyDescriptor;
import java.io.IOException;
import java.net.URL;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.BeanUtils;

/** The configuration metadata of all modules and libraries on the classpath. */
class PropertyMetadata {

  private static final Pattern MAP =
      Pattern.compile("java\\.util\\.Map<java\\.lang\\.String,(?<value>[^<>]+)>");

  private final Map<String, JsonNode> properties = new TreeMap<>();
  private final Set<String> configurationTypes = new HashSet<>();

  static PropertyMetadata load() throws IOException {
    PropertyMetadata metadata = new PropertyMetadata();
    ObjectMapper mapper = new ObjectMapper();
    for (URL url :
        Collections.list(
            PropertyMetadata.class
                .getClassLoader()
                .getResources("META-INF/spring-configuration-metadata.json"))) {
      JsonNode json = mapper.readTree(url);
      json.path("properties").forEach(p -> metadata.properties.put(p.path("name").asText(), p));
      for (JsonNode group : json.path("groups")) {
        metadata.configurationTypes.add(group.path("type").asText());
        metadata.configurationTypes.add(group.path("sourceType").asText());
      }
    }
    return metadata;
  }

  /** Names of all types that are, or that declare, configuration properties. */
  Set<String> configurationTypes() {
    return configurationTypes;
  }

  /** All supported properties with the given prefix. */
  List<String> names(String prefix) {
    return properties.keySet().stream()
        .filter(n -> n.startsWith(prefix) && isSupported(properties.get(n)))
        .toList();
  }

  /** True, even if the property is deprecated and has been replaced. */
  boolean isDeclared(String name) {
    return properties.containsKey(name);
  }

  boolean exists(String name) {
    JsonNode property = properties.get(name);
    return property != null ? isSupported(property) : mapEntry(name).isPresent();
  }

  /**
   * The value the property has if it is not configured. Prefers the actual value of the
   * configuration object, as the metadata only contains defaults the annotation processor is able
   * to evaluate.
   */
  Object defaultValue(String name) {
    JsonNode property = properties.get(name);
    if (property == null) {
      return mapEntry(name).map(MapEntry::defaultValue).orElse(null);
    }
    if (property.hasNonNull("sourceType")) {
      Object source = instantiate(property.path("sourceType").asText());
      Optional<PropertyDescriptor> descriptor =
          descriptor(source.getClass(), name.substring(name.lastIndexOf('.') + 1));
      if (descriptor.isPresent() && descriptor.get().getReadMethod() != null) {
        return read(source, descriptor.get());
      }
    }
    return property.hasNonNull("defaultValue") ? property.get("defaultValue").asText() : null;
  }

  private static boolean isSupported(JsonNode property) {
    return !"error".equals(property.path("deprecation").path("level").asText());
  }

  private record MapEntry(Object defaultValue) {}

  /** Resolves keys like 'some.map.anyKey' or 'some.map.anyKey.property.of.the.value'. */
  private Optional<MapEntry> mapEntry(String name) {
    for (int dot = name.lastIndexOf('.'); dot > 0; dot = name.lastIndexOf('.', dot - 1)) {
      JsonNode property = properties.get(name.substring(0, dot));
      if (property != null) {
        Matcher map = MAP.matcher(property.path("type").asText());
        if (!map.matches()) {
          return Optional.empty();
        }
        List<String> path = List.of(name.substring(dot + 1).split("\\."));
        if (map.group("value").startsWith("java.")) {
          return path.size() == 1 ? Optional.of(new MapEntry(null)) : Optional.empty();
        }
        return resolve(instantiate(map.group("value")), path.subList(1, path.size()));
      }
    }
    return Optional.empty();
  }

  private static Optional<MapEntry> resolve(Object bean, List<String> path) {
    Object value = bean;
    for (String segment : path) {
      Optional<PropertyDescriptor> descriptor =
          value == null ? Optional.empty() : descriptor(value.getClass(), segment);
      if (descriptor.isEmpty()) {
        return Optional.empty();
      }
      value = read(value, descriptor.get());
    }
    return Optional.of(new MapEntry(value));
  }

  private static Optional<PropertyDescriptor> descriptor(Class<?> type, String kebabCaseName) {
    return Arrays.stream(BeanUtils.getPropertyDescriptors(type))
        .filter(d -> d.getName().equalsIgnoreCase(kebabCaseName.replace("-", "")))
        .findFirst();
  }

  private static Object read(Object bean, PropertyDescriptor descriptor) {
    try {
      descriptor.getReadMethod().setAccessible(true);
      return descriptor.getReadMethod().invoke(bean);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Cannot read " + descriptor, e);
    }
  }

  private static Object instantiate(String type) {
    try {
      return BeanUtils.instantiateClass(Class.forName(type).getDeclaredConstructor());
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Cannot instantiate " + type, e);
    }
  }
}
