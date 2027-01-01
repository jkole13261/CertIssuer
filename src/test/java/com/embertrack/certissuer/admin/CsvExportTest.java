package com.embertrack.certissuer.admin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CsvExportTest {
    @Test void neutralizesFormulaPrefixesAndQuotesCsvValues() {
        assertEquals("\"'=1+1\"", AdminServlet.csv("=1+1"));
        assertEquals("\"'  @sum(1)\"", AdminServlet.csv("  @sum(1)"));
        assertEquals("\"'\tcmd\"", AdminServlet.csv("\tcmd"));
        assertEquals("\"Smith, \"\"Jane\"\"\"", AdminServlet.csv("Smith, \"Jane\""));
    }
}
