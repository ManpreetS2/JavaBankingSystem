package com.manpreet.bank.ui;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import javafx.util.StringConverter;

/**
 * Reads what is typed in a date filter. A {@code DatePicker} keeps its previous value when the typed
 * text is not a date, so filtering on the value alone would silently ignore what is on screen.
 */
public final class DateFilterInput {

    private DateFilterInput() {
    }

    /**
     * @return the typed date, or empty when the field is blank
     * @throws DateTimeException when the text is not a date the converter understands
     */
    public static Optional<LocalDate> parse(String text, StringConverter<LocalDate> converter) {
        Objects.requireNonNull(converter, "converter must not be null");
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(converter.fromString(text.trim()));
    }
}
