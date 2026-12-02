package com.meteorite.unsuspiciousblock.platform.loot;

import org.jetbrains.annotations.NotNull;

import java.util.regex.Pattern;

/** 在有限注册表字符串上保留 Java 正则语义，同时限制回溯工作量。 */
final class BoundedLootPattern {
    private static final int MAX_LENGTH = 512;
    private static final int MAX_CHAR_READS = 4096;

    private BoundedLootPattern() {}

    static boolean matches(Pattern pattern, String value) {
        if (pattern.pattern().length() > MAX_LENGTH || value.length() > MAX_LENGTH) throw Limit.INSTANCE;
        return pattern.matcher(new Input(value, new Budget())).matches();
    }

    private record Input(String value, Budget budget) implements CharSequence {
        @Override
        public int length() {
            return value.length();
        }

        @Override
        public char charAt(int index) {
            if (budget.remaining-- <= 0) throw Limit.INSTANCE;
            return value.charAt(index);
        }

        @Override
        public @NotNull CharSequence subSequence(int start, int end) {
            return new Input(value.substring(start, end), budget);
        }
    }

    private static final class Budget {
        private int remaining = MAX_CHAR_READS;
    }

    static final class Limit extends RuntimeException {
        private static final Limit INSTANCE = new Limit();

        private Limit() {
            super(null, null, false, false);
        }
    }
}
