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

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import lombok.NonNull;

/**
 * A value within a {@link SchemaDocument}.
 *
 * @param dialect defines how the value is to be interpreted
 * @param pointer JSON pointer to the value, for error messages
 * @param scope the URI references are resolved against, null if unknown. The canonical constructor
 *     expects that of the surrounding schema, and considers the identifier of this one.
 */
record SchemaLocation(
    @NonNull JsonNode node,
    @NonNull SchemaDocument document,
    @NonNull Dialect dialect,
    @NonNull String pointer,
    URI scope) {

  SchemaLocation(
      @NonNull JsonNode node,
      @NonNull SchemaDocument document,
      @NonNull Dialect dialect,
      @NonNull String pointer,
      URI scope) {
    this.node = node;
    this.document = document;
    this.dialect = dialect;
    this.pointer = pointer;
    JsonNode id = node.get(dialect.draft().idKeyword());
    this.scope = id != null && id.isTextual() ? URI.create(resolve(scope, id.textValue())) : scope;
  }

  LegacyDraft draft() {
    return dialect.draft();
  }

  /** like URI.resolve, but the scope is optional */
  static String resolve(URI scope, @NonNull String reference) {
    return scope == null ? reference : scope.resolve(reference).toString();
  }

  boolean has(String name) {
    return node.has(name);
  }

  List<String> names() {
    List<String> names = new ArrayList<>(node.size());
    node.fieldNames().forEachRemaining(names::add);
    return names;
  }

  /**
   * @param key name of a property or index of an array element
   */
  SchemaLocation child(@NonNull String key) {
    JsonNode child = node.isArray() ? node.get(Integer.parseInt(key)) : node.get(key);
    if (child == null) {
      throw new IllegalArgumentException(pointer + " has no element '" + key + "'");
    }
    return new SchemaLocation(child, document, dialect, pointer + "/" + key, scope);
  }

  SchemaLocation child(int index) {
    return child(String.valueOf(index));
  }

  /**
   * @return null if there is no such keyword
   */
  SchemaLocation optional(@NonNull String keyword) {
    return has(keyword) ? child(keyword) : null;
  }

  void require(boolean condition, String expected) {
    if (!condition) {
      throw new IllegalArgumentException(pointer + " must be " + expected + ", but is " + node);
    }
  }

  SchemaLocation object() {
    require(node.isObject(), "an object");
    return this;
  }

  SchemaLocation array() {
    require(node.isArray(), "an array");
    return this;
  }

  String string() {
    require(node.isTextual(), "a string");
    return node.textValue();
  }

  int integer() {
    require(node.isInt(), "an integer");
    return node.intValue();
  }

  /**
   * @return the value of a boolean keyword, false if it does not exist
   */
  boolean optionalBoolean(String name) {
    SchemaLocation child = optional(name);
    if (child == null) {
      return false;
    }
    child.require(child.node().isBoolean(), "a boolean");
    return child.node().booleanValue();
  }
}
