/*
 *
 *  * Copyright 2025 Victor Denisov
 *  *
 *  * Licensed under the Apache License, Version 2.0 (the "License");
 *  * you may not use this file except in compliance with the License.
 *  * You may obtain a copy of the License at
 *  *
 *  *     http://www.apache.org/licenses/LICENSE-2.0
 *  *
 *  * Unless required by applicable law or agreed to in writing, software
 *  * distributed under the License is distributed on an "AS IS" BASIS,
 *  * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  * See the License for the specific language governing permissions and
 *  * limitations under the License.
 *
 */

package org.transflux.yaml;

import java.math.BigDecimal;

/**
 * Contexts an {@code input:} block builds, written in Java: records, which the Groovy test sources
 * compile to too old a class version for, and the shapes only javac produces - a bridge method, a
 * public member of a class that is not.
 */
public final class InputRecords {

    private InputRecords() {
    }

    public record Charge(String note, int cents) {
    }

    public record Empty() {
    }

    public record Positive(int cents) {
        public Positive {
            if (cents < 0) {
                throw new IllegalArgumentException("negative");
            }
        }
    }

    public static class Base<V> {
        public void setValue(V value) {
        }
    }

    /** Overrides a generic setter, so the class also carries the compiler's bridge to {@code setValue(Object)}. */
    public static class StringValued extends Base<String> {
        private String value;

        @Override
        public void setValue(String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }
    }

    public static class Overloaded {
        public void setAmount(String amount) {
        }

        public void setAmount(BigDecimal amount) {
        }
    }

    static class Hidden {
        public String note;
    }

    /** Inherits a public field from a class code outside this package cannot reach. */
    public static class Exposed extends Hidden {
    }

    static class HiddenOuter {

        /** Public itself, which is what reflection checks, though its enclosing class is not. */
        public static class Visible {
            public String note;
        }
    }
}
