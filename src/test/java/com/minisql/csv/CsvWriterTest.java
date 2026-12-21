package com.minisql.csv;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class CsvWriterTest {

    private static String write(List<List<String>> records) throws IOException {
        StringWriter out = new StringWriter();
        CsvWriter w = new CsvWriter(out);
        for (List<String> r : records) {
            w.write(r);
        }
        return out.toString();
    }

    private static List<List<String>> read(String text) throws IOException {
        List<List<String>> records = new ArrayList<>();
        try (CsvReader r = new CsvReader(new StringReader(text), "test.csv")) {
            List<String> rec;
            while ((rec = r.next()) != null) {
                records.add(rec);
            }
        }
        return records;
    }

    @Test
    void quotesOnlyWhenNeeded() {
        assertEquals("plain", CsvWriter.field("plain"));
        assertEquals("", CsvWriter.field(null));
        assertEquals("\"\"", CsvWriter.field(""));
        assertEquals("\"a,b\"", CsvWriter.field("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", CsvWriter.field("say \"hi\""));
        assertEquals("\"two\nlines\"", CsvWriter.field("two\nlines"));
        assertEquals("\" padded \"", CsvWriter.field(" padded "));
    }

    @Test
    void writesRecords() throws IOException {
        assertEquals("id,name\n1,\"Sharma, Ananya\"\n2,\n", write(List.of(
                List.of("id", "name"), List.of("1", "Sharma, Ananya"), Arrays.asList("2", null))));
    }

    @RepeatedTest(200)
    void randomRecordsReadBackUnchanged(RepetitionInfo info) throws IOException {
        Random random = new Random(info.getCurrentRepetition());
        // no \r: the reader stores every line break inside a value as \n
        String alphabet = "ab ,\"\n\tx1";
        int width = 1 + random.nextInt(4);
        List<List<String>> records = new ArrayList<>();
        for (int r = 0, n = 1 + random.nextInt(5); r < n; r++) {
            List<String> record = new ArrayList<>();
            for (int c = 0; c < width; c++) {
                // a record that is one NULL would be a blank line, which readers skip
                if (width > 1 && random.nextInt(5) == 0) {
                    record.add(null);
                    continue;
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0, len = random.nextInt(6); i < len; i++) {
                    sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
                }
                record.add(sb.toString());
            }
            records.add(record);
        }
        String text = write(records);
        assertEquals(records, read(text), text);
    }
}
