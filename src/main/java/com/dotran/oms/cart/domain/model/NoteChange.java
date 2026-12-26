package com.dotran.oms.cart.domain.model;

/** What a call does with the note of a line: nothing, or give it this one; {@code null} removes it. */
public record NoteChange(boolean keep, Note note) {

    public static final NoteChange KEEP = new NoteChange(true, null);

    public static NoteChange to(Note note) {
        return new NoteChange(false, note);
    }

    Note appliedTo(Note old) {
        return keep ? old : note;
    }
}
