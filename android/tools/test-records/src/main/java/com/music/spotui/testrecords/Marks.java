/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.spotui.testrecords;

import java.util.function.BiConsumer;

/**
 * What the instrumented classes call. {@link TestRecords} defines a copy of this class in the package
 * {@code java.lang}, the only one that every class loader of a test, Robolectric's included, takes from the
 * Java runtime. It therefore uses nothing but classes of the runtime.
 */
public final class Marks {
    /** For each class and method of the project the value of {@link #now} when it was last used. */
    public static int[] last = new int[0];

    /** Counts up whenever a test class or the initialisation of a class or a value begins. */
    public static int now = 1;

    /** Receives the events that are rare enough for a call: their name and what they are about. */
    public static BiConsumer<String, Object> events;

    private Marks() {}

    /** The method with this number begins, or a field of the class with this number is used. */
    public static void hit(int id) {
        int[] all = last;
        if (all[id] == 0) events.accept("first", id);
        all[id] = now;
    }

    public static void event(String name, Object subject) {
        BiConsumer<String, Object> receiver = events;
        if (receiver != null) receiver.accept(name, subject);
    }
}
