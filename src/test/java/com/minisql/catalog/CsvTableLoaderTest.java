package com.minisql.catalog;

import com.minisql.error.CsvFormatException;
import com.minisql.types.DataType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CsvTableLoaderTest {

    private static Table load(String csv) throws IOException {
        return CsvTableLoader.load("t", new StringReader(csv), "t.csv");
    }

    private static DataType typeOf(String csv) throws IOException {
        return load(csv).schema().column(0).type();
    }

    @Test
    void infersEachType() throws IOException {
        Table t = load("id,price,name,active\n1,9.99,pen,true\n2,10,book,FALSE\n");
        assertEquals(List.of(
                new Column("id", DataType.INT),
                new Column("price", DataType.DOUBLE),
                new Column("name", DataType.TEXT),
                new Column("active", DataType.BOOL)), t.schema().columns());
        assertArrayEquals(new Object[]{1L, 9.99, "pen", true}, t.rows().get(0));
        assertArrayEquals(new Object[]{2L, 10.0, "book", false}, t.rows().get(1));
    }

    @Test
    void mixedIntAndDecimalIsDouble() throws IOException {
        assertEquals(DataType.DOUBLE, typeOf("x\n1\n2.5\n3\n"));
    }

    @Test
    void anyTextMakesColumnText() throws IOException {
        assertEquals(DataType.TEXT, typeOf("x\n1\n2\nthree\n"));
        assertEquals(DataType.TEXT, typeOf("x\ntrue\n1\n"));
    }

    @Test
    void leadingZerosStayText() throws IOException {
        Table t = load("pin\n007\n400001\n");
        assertEquals(DataType.TEXT, t.schema().column(0).type());
        assertEquals("007", t.rows().get(0)[0]);
        assertEquals(DataType.INT, typeOf("x\n0\n10\n-5\n"));
        assertEquals(DataType.DOUBLE, typeOf("x\n0.5\n-0.25\n"));
    }

    @Test
    void emptyCellsAreNullAndDoNotAffectType() throws IOException {
        Table t = load("a,b\n1,\n,x\n3,y\n");
        assertEquals(DataType.INT, t.schema().column(0).type());
        assertArrayEquals(new Object[]{1L, null}, t.rows().get(0));
        assertArrayEquals(new Object[]{null, "x"}, t.rows().get(1));
    }

    @Test
    void columnWithNoValuesIsText() throws IOException {
        assertEquals(DataType.TEXT, typeOf("x,y\n,1\n,2\n"));
    }

    @Test
    void quotedEmptyStringIsTextNotNull() throws IOException {
        Table t = load("x\n\"\"\n1\n");
        assertEquals(DataType.TEXT, t.schema().column(0).type());
        assertEquals("", t.rows().get(0)[0]);
    }

    @Test
    void numbersSurroundedBySpacesStillInfer() throws IOException {
        Table t = load("x\n 1 \n2\n");
        assertEquals(DataType.INT, t.schema().column(0).type());
        assertEquals(1L, t.rows().get(0)[0]);
    }

    @Test
    void headerTypeOverridesInference() throws IOException {
        Table t = load("pin:int,code:text,ratio : double\n400001,42,1\n");
        assertEquals(List.of(
                new Column("pin", DataType.INT),
                new Column("code", DataType.TEXT),
                new Column("ratio", DataType.DOUBLE)), t.schema().columns());
        assertArrayEquals(new Object[]{400001L, "42", 1.0}, t.rows().get(0));
    }

    @Test
    void declaredTypeTreatsBlankAsNull() throws IOException {
        Table t = load("n:int,s:text\n\" \",\" \"\n");
        assertArrayEquals(new Object[]{null, " "}, t.rows().get(0));
    }

    @Test
    void valueThatDoesNotFitDeclaredTypeIsAnError() {
        CsvFormatException e = assertThrows(CsvFormatException.class, () -> load("id:int\n1\nabc\n"));
        assertEquals("t.csv, line 3: Column 'id': 'abc' is not an int", e.getMessage());
    }

    @Test
    void unknownDeclaredType() {
        CsvFormatException e = assertThrows(CsvFormatException.class, () -> load("d:date\n2026-01-01\n"));
        assertTrue(e.getMessage().contains("Unknown type 'date'"), e.getMessage());
    }

    @Test
    void headerNamesAreTrimmedAndLowerCased() throws IOException {
        Table t = load(" Customer ID ,Name\n1,a\n");
        assertEquals("customer id", t.schema().column(0).name());
        assertEquals("name", t.schema().column(1).name());
    }

    @Test
    void duplicateHeaderIsRejected() {
        CsvFormatException e = assertThrows(CsvFormatException.class, () -> load("id,ID\n1,2\n"));
        assertEquals("t.csv, line 1: Duplicate column name 'id'", e.getMessage());
    }

    @Test
    void blankHeaderIsRejected() {
        CsvFormatException e = assertThrows(CsvFormatException.class, () -> load("id,,name\n1,2,3\n"));
        assertTrue(e.getMessage().contains("Header column 2 has no name"));
    }

    @Test
    void raggedRowsAreRejectedWithLineNumber() {
        CsvFormatException e = assertThrows(CsvFormatException.class, () -> load("a,b\n1,2\n\"x\ny\",3,4\n"));
        assertEquals("t.csv, line 3: Expected 2 fields but found 3", e.getMessage());
    }

    @Test
    void emptyFile() {
        CsvFormatException e = assertThrows(CsvFormatException.class, () -> load(""));
        assertTrue(e.getMessage().contains("File is empty"));
    }

    @Test
    void headerOnlyGivesEmptyTextTable() throws IOException {
        Table t = load("a,b\n");
        assertEquals(0, t.rowCount());
        assertEquals(DataType.TEXT, t.schema().column(0).type());
    }

    @Test
    void schemaLookup() throws IOException {
        Schema s = load("id,name\n1,a\n").schema();
        assertEquals(1, s.indexOf("name"));
        assertTrue(s.find("missing").isEmpty());
        var e = assertThrows(com.minisql.error.CatalogException.class, () -> s.indexOf("nme"));
        assertEquals("Unknown column 'nme' (columns: id, name)", e.getMessage());
        assertEquals("(id INT, name TEXT)", s.toString());
    }
}
