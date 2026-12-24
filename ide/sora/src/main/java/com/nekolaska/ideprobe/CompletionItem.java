package com.nekolaska.ideprobe;

/** Presentation only. Insertions and identity checks stay in the owner of the snapshot. */
public record CompletionItem(String label, String kind, boolean selectable, String detail,
                             int index, String active, String valueType, String source,
                             String origin, String action) {
    public boolean inspection() { return "local".equals(kind) && !selectable; }
}
