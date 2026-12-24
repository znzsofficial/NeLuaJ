package com.nekolaska.language;

import java.util.EnumMap;

/** One diagnostic build only. Never sourced from project configuration or written into a bundle. */
public final class AotProbe {
    public enum Mode { LEAF, GROUP, SHADOW }
    public enum Phase { BIND, PLAN, VM, CLASS, D8, SHADOW }
    public final Mode mode;
    private final EnumMap<Phase, Long> nanos = new EnumMap<>(Phase.class);
    private final StringBuilder advice = new StringBuilder();

    public AotProbe(String mode) {
        this.mode = switch (mode) {
            case "leaf" -> Mode.LEAF;
            case "group" -> Mode.GROUP;
            case "shadow" -> Mode.SHADOW;
            default -> throw new IllegalArgumentException("Unknown AOT probe: " + mode);
        };
    }

    public void elapsed(Phase phase, long start) {
        nanos.merge(phase, System.nanoTime() - start, Long::sum);
    }

    void advise(String path, String summary) {
        advice.append("\nSHADOW  ").append(path).append(" · ").append(summary);
    }

    public String report() {
        var text = new StringBuilder("\nPROBE ").append(mode);
        nanos.forEach((phase, value) -> text.append(' ').append(phase).append("_us=").append(value / 1000));
        return text.append(advice).toString();
    }
}
