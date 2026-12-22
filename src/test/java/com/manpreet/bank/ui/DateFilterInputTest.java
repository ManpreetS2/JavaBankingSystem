package com.manpreet.bank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.chrono.IsoChronology;
import java.time.format.FormatStyle;
import java.util.Locale;
import javafx.util.StringConverter;
import javafx.util.converter.LocalDateStringConverter;
import org.junit.jupiter.api.Test;

class DateFilterInputTest {

    private final StringConverter<LocalDate> converter = new LocalDateStringConverter(
            FormatStyle.SHORT, Locale.US, IsoChronology.INSTANCE);

    @Test
    void blankTextMeansNoDateFilter() {
        assertTrue(DateFilterInput.parse(null, converter).isEmpty());
        assertTrue(DateFilterInput.parse("  ", converter).isEmpty());
    }

    @Test
    void readsATypedDate() {
        assertEquals(LocalDate.of(2026, 12, 22),
                DateFilterInput.parse(" 12/22/2026 ", converter).orElseThrow());
    }

    @Test
    void rejectsTextThatIsNotADateInsteadOfIgnoringIt() {
        for (String text : new String[] {"junk", "2026-12-22", "13/45/2026"}) {
            assertThrows(DateTimeException.class, () -> DateFilterInput.parse(text, converter), text);
        }
    }
}
