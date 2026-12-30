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

/**
 * A number without a fractional part that is not an integer in terms of everit, because it was
 * written as a decimal (1.0, 1e3) or exceeds the range of a long. JSON Schema would consider it to
 * be an integer since draft-06, and so does sjf4j.
 *
 * <p>sjf4j checks {@link #doubleValue()} to find out if an unknown type of number is an integer,
 * and uses {@link #toString()} for everything else, like comparing it. So NaN is all it takes to
 * tell the difference. This relies on internals of sjf4j, but is covered by EveritComparisonTest.
 */
final class DecimalInteger extends Number {

  private final double value;

  DecimalInteger(double value) {
    this.value = value;
  }

  @Override
  public double doubleValue() {
    return Double.NaN;
  }

  @Override
  public float floatValue() {
    return Float.NaN;
  }

  @Override
  public int intValue() {
    return (int) value;
  }

  @Override
  public long longValue() {
    return (long) value;
  }

  boolean isInfinite() {
    return Double.isInfinite(value);
  }

  /** has to be a valid argument for the constructor of BigDecimal */
  @Override
  public String toString() {
    if (isInfinite()) {
      return value > 0 ? "1E400" : "-1E400";
    }
    return Double.toString(value);
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof DecimalInteger other && Double.compare(value, other.value) == 0;
  }

  @Override
  public int hashCode() {
    return Double.hashCode(value);
  }
}
