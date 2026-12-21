package com.tomato.dispatch.common;

import java.util.UUID;

public final class IdGenerator {

    private IdGenerator() {}

    public static String prefixed(String prefix) {
        String compact = UUID.randomUUID().toString().replace("-", "");
        return prefix + "_" + compact.substring(0, 16);
    }
}
